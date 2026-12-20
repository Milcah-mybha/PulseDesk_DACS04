package com.pulsedesk.server.service;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.*;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Service trung gian bao bọc các thao tác truy xuất SQLite phía Server một cách bất đồng bộ.
 * Bảo đảm thứ tự khóa ngoại: luôn upsert 'conversations' trước khi lưu vào 'messages'.
 */
@Service
public class DatabaseService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseService.class);
    private static final Set<String> AUTO_SEEDED_EMAILS = Set.of("staff_01@pulsedesk.vn", "admin@pulsedesk.vn");
    private static final Set<String> AUTO_SEEDED_STAFF_IDS = Set.of("staff_01", "admin_01");

    private final SqliteDatabaseManager sqliteDatabaseManager;
    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final PasswordEncoder passwordEncoder;

    private volatile boolean dbConnected = true;
    private volatile long lastDbLatencyMs = 0L;
    private volatile String lastDbName;
    private volatile String lastDbMessage = "SQLite Server DB sẵn sàng";
    private volatile long lastDbCheckEpochMs = System.currentTimeMillis();

    private final ExecutorService dbExecutor = Executors.newFixedThreadPool(
            Math.max(4, Runtime.getRuntime().availableProcessors()),
            r -> {
                Thread t = new Thread(r, "pulsedesk-db-worker");
                t.setDaemon(true);
                return t;
            }
    );

    public DatabaseService(
            SqliteDatabaseManager sqliteDatabaseManager,
            UserRepository userRepository,
            ConversationRepository conversationRepository,
            MessageRepository messageRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            PasswordEncoder passwordEncoder) {
        this.sqliteDatabaseManager = sqliteDatabaseManager;
        this.userRepository = userRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.passwordEncoder = passwordEncoder;
        this.lastDbName = sqliteDatabaseManager.getDatabaseName();
    }

    public record PingResult(boolean success, long latencyMs, String databaseName, String message) {}

    public record MongoHealthSnapshot(
            boolean connected,
            long latencyMs,
            String databaseName,
            String message,
            long checkedAtEpochMs
    ) {}

    public MongoHealthSnapshot getCachedMongoHealth() {
        return new MongoHealthSnapshot(
                dbConnected,
                lastDbLatencyMs,
                lastDbName,
                lastDbMessage,
                lastDbCheckEpochMs
        );
    }

    public static boolean isMongoConnectivityException(Throwable ex) {
        return false;
    }

    public static String buildMongoUnavailableMessage(Throwable ex) {
        return "Không thể truy cập cơ sở dữ liệu SQLite phía Server.";
    }

    private <T> CompletableFuture<T> supplyDbAsync(Supplier<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                T result = action.get();
                this.dbConnected = true;
                this.lastDbCheckEpochMs = System.currentTimeMillis();
                return result;
            } catch (RuntimeException ex) {
                log.error("Lỗi thao tác SQLite: {}", ex.getMessage());
                this.lastDbMessage = ex.getMessage() != null ? ex.getMessage() : "Lỗi SQLite";
                this.lastDbCheckEpochMs = System.currentTimeMillis();
                throw ex;
            }
        }, dbExecutor);
    }

    public CompletableFuture<PingResult> pingAsync() {
        return CompletableFuture.supplyAsync(() -> {
            long start = System.currentTimeMillis();
            boolean ok = sqliteDatabaseManager.ping();
            long latency = System.currentTimeMillis() - start;
            String dbName = sqliteDatabaseManager.getDatabaseName();
            String msg = ok
                    ? "SQLite OK (journal_mode=" + sqliteDatabaseManager.getJournalMode() + ")"
                    : "SQLite không phản hồi";
            this.dbConnected = ok;
            this.lastDbLatencyMs = latency;
            this.lastDbName = dbName;
            this.lastDbMessage = msg;
            this.lastDbCheckEpochMs = System.currentTimeMillis();
            return new PingResult(ok, latency, dbName, msg);
        }, dbExecutor);
    }

    public CompletableFuture<Optional<UserDocument>> authenticateAsync(String identifier, String rawPassword) {
        return supplyDbAsync(() -> {
            Optional<UserDocument> userOpt = findUserByIdentifier(identifier);
            if (userOpt.isPresent()) {
                UserDocument user = userOpt.get();
                if (user.isActive() && passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
                    log.info("Xác thực thành công cho user: {} ({})", user.getEmail(), user.getRole());
                    return Optional.of(user);
                }
            }
            log.warn("Xác thực thất bại cho identifier: {}", identifier);
            return Optional.empty();
        });
    }

    public CompletableFuture<Optional<UserDocument>> updateUserRoleAsync(String identifier, UserRole newRole) {
        return supplyDbAsync(() -> {
            if (newRole == null) return Optional.empty();
            Optional<UserDocument> userOpt = findUserByIdentifier(identifier);
            if (userOpt.isEmpty()) return Optional.empty();
            return Optional.of(applyRoleAndPrefix(userOpt.get(), newRole, true));
        });
    }

    public CompletableFuture<Optional<UserDocument>> updateUserProfileAsync(
            String identifier,
            String fullName,
            String rawUsername
    ) {
        return supplyDbAsync(() -> {
            Optional<UserDocument> userOpt = findUserByIdentifierOrId(identifier);
            if (userOpt.isEmpty()) return Optional.empty();
            UserDocument user = userOpt.get();

            String trimmedName = fullName == null ? "" : fullName.trim();
            if (trimmedName.isEmpty()) {
                throw new IllegalArgumentException("Họ và tên không được để trống!");
            }
            if (trimmedName.length() > 100) {
                throw new IllegalArgumentException("Họ và tên tối đa 100 ký tự.");
            }

            if (rawUsername != null && !rawUsername.isBlank()) {
                String normalized = normalizeUsername(rawUsername);
                if (normalized.length() < 2) {
                    throw new IllegalArgumentException("Username cần tối thiểu 2 ký tự (chữ, số, ., _, -).");
                }
                Optional<UserDocument> existingOpt = userRepository.findByUsername(normalized);
                if (existingOpt.isPresent() && !existingOpt.get().getId().equals(user.getId())) {
                    throw new IllegalArgumentException("Username '@" + normalized + "' đã được sử dụng bởi tài khoản khác!");
                }
                user.setUsername(normalized);
            }

            user.setFullName(trimmedName);
            user.setUpdatedAt(Instant.now());
            return Optional.of(userRepository.save(user));
        });
    }

    public CompletableFuture<Boolean> changeUserPasswordAsync(
            String identifier,
            String currentPassword,
            String newPassword
    ) {
        return supplyDbAsync(() -> {
            Optional<UserDocument> userOpt = findUserByIdentifierOrId(identifier);
            if (userOpt.isEmpty()) {
                throw new IllegalArgumentException("Không tìm thấy tài khoản hiện tại.");
            }
            UserDocument user = userOpt.get();
            if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
                throw new IllegalArgumentException("Mật khẩu hiện tại không chính xác.");
            }
            if (newPassword == null || newPassword.length() < 4) {
                throw new IllegalArgumentException("Mật khẩu mới cần tối thiểu 4 ký tự.");
            }
            user.setPasswordHash(passwordEncoder.encode(newPassword));
            user.setUpdatedAt(Instant.now());
            userRepository.save(user);
            return true;
        });
    }

    private Optional<UserDocument> findUserByIdentifierOrId(String identifier) {
        if (identifier == null || identifier.isBlank()) return Optional.empty();
        String clean = identifier.trim();
        Optional<UserDocument> byId = userRepository.findById(clean);
        if (byId.isPresent()) return byId;
        return findUserByIdentifier(clean);
    }

    public static String normalizeUsername(String raw) {
        if (raw == null) return "";
        String clean = raw.trim().replaceFirst("^@+", "").toLowerCase(Locale.ROOT);
        clean = clean.replaceAll("[^a-z0-9._-]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^[._-]+|[._-]+$", "");
        return clean;
    }

    private String generateUniqueUsername(String preferred, String staffId, String email) {
        String base = normalizeUsername(preferred);
        if (base.isBlank() && staffId != null && !staffId.isBlank()) {
            base = normalizeUsername(staffId);
        }
        if (base.isBlank() && email != null && !email.isBlank()) {
            String local = email.contains("@") ? email.substring(0, email.indexOf('@')) : email;
            base = normalizeUsername(local);
        }
        if (base.isBlank()) {
            base = "user";
        }
        String candidate = base;
        int suffix = 2;
        while (userRepository.existsByUsername(candidate)) {
            candidate = base + "_" + suffix;
            suffix++;
        }
        return candidate;
    }

    private Optional<UserDocument> findUserByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) return Optional.empty();
        String clean = identifier.trim();
        String stripped = clean.replaceFirst("^@+", "");
        Optional<UserDocument> userOpt = userRepository.findByEmail(clean);
        if (userOpt.isPresent()) return userOpt;
        userOpt = userRepository.findByUsername(stripped);
        if (userOpt.isPresent()) return userOpt;
        userOpt = userRepository.findByStaffId(clean);
        if (userOpt.isPresent()) return userOpt;
        return userRepository.findAll().stream()
                .filter(u -> (u.getEmail() != null && u.getEmail().equalsIgnoreCase(clean))
                        || (u.getUsername() != null && u.getUsername().equalsIgnoreCase(stripped))
                        || (u.getStaffId() != null && u.getStaffId().equalsIgnoreCase(clean)))
                .findFirst();
    }

    private UserDocument applyRoleAndPrefix(UserDocument user, UserRole targetRole, boolean forceSave) {
        String targetStaffId = buildRolePrefixedStaffId(user, targetRole);
        boolean changed = user.getRole() != targetRole || !targetStaffId.equals(user.getStaffId());
        if (changed || forceSave) {
            user.setRole(targetRole);
            user.setStaffId(targetStaffId);
            user.setUpdatedAt(Instant.now());
            UserDocument saved = userRepository.save(user);
            if (changed) {
                log.info("🔐 Đã cập nhật phân quyền user [{}]: role={}, staffId={}",
                        saved.getEmail(), saved.getRole(), saved.getStaffId());
            }
            return saved;
        }
        return user;
    }

    private static String buildRolePrefixedStaffId(UserDocument user, UserRole role) {
        String email = user.getEmail() != null ? user.getEmail().trim() : "";
        String localPart;
        if (email.contains("@")) {
            localPart = email.substring(0, email.indexOf('@'));
        } else if (user.getStaffId() != null && !user.getStaffId().isBlank()) {
            localPart = user.getStaffId().trim().replaceFirst("^(admin_|staff_|user_)", "");
        } else {
            localPart = user.getId() != null ? user.getId() : "account";
        }
        localPart = localPart.replaceAll("[^a-zA-Z0-9._-]", "_");
        return role.getStaffIdPrefix() + localPart;
    }

    public CompletableFuture<UserDocument> registerUserAsync(
            String fullName,
            String email,
            String staffId,
            String rawPassword,
            UserRole role) {
        return registerUserAsync(fullName, email, staffId, null, rawPassword, role);
    }

    public CompletableFuture<UserDocument> registerUserAsync(
            String fullName,
            String email,
            String staffId,
            String rawUsername,
            String rawPassword,
            UserRole role) {
        return supplyDbAsync(() -> {
            if (userRepository.existsByEmail(email)) {
                throw new IllegalArgumentException("Email '" + email + "' đã tồn tại trong hệ thống!");
            }
            if (staffId != null && !staffId.isBlank() && userRepository.existsByStaffId(staffId)) {
                throw new IllegalArgumentException("Mã nhân viên / ID '" + staffId + "' đã tồn tại!");
            }
            String finalUsername;
            if (rawUsername != null && !rawUsername.isBlank()) {
                String normalized = normalizeUsername(rawUsername);
                if (normalized.length() < 2) {
                    throw new IllegalArgumentException("Username cần tối thiểu 2 ký tự (chữ, số, ., _, -).");
                }
                if (userRepository.existsByUsername(normalized)) {
                    throw new IllegalArgumentException("Username '@" + normalized + "' đã tồn tại trong hệ thống!");
                }
                finalUsername = normalized;
            } else {
                finalUsername = generateUniqueUsername(null, staffId, email);
            }
            String hashed = passwordEncoder.encode(rawPassword);
            UserDocument newUser = new UserDocument(email, staffId, fullName, hashed, role);
            newUser.setUsername(finalUsername);
            UserDocument saved = userRepository.save(newUser);
            log.info("🎉 Đã tạo và lưu người dùng mới vào SQLite Server: {} (@{}, Role: {})",
                    saved.getEmail(), saved.getUsername(), saved.getRole());
            return saved;
        });
    }

    public CompletableFuture<List<UserDocument>> getAllActiveUsersAsync() {
        return supplyDbAsync(() -> userRepository.findAll().stream()
                .filter(UserDocument::isActive)
                .filter(u -> u.getEmail() == null || !AUTO_SEEDED_EMAILS.contains(u.getEmail().toLowerCase()))
                .filter(u -> u.getStaffId() == null || !AUTO_SEEDED_STAFF_IDS.contains(u.getStaffId().toLowerCase()))
                .toList());
    }

    public CompletableFuture<Boolean> hasAnyAdminUserAsync() {
        return supplyDbAsync(() -> userRepository.findByRoleAndActiveTrue(UserRole.ADMIN).stream()
                .anyMatch(u -> u.getEmail() == null || !AUTO_SEEDED_EMAILS.contains(u.getEmail().toLowerCase())));
    }

    public CompletableFuture<MessageDocument> saveIncomingMessageAsync(
            String conversationId,
            String senderId,
            String senderName,
            SenderType senderType,
            String content,
            FileAttachmentInfo attachment) {
        return saveIncomingMessageAsync(null, conversationId, senderId, senderName, senderType, content, attachment);
    }

    public CompletableFuture<MessageDocument> saveIncomingMessageAsync(
            String preferredMessageId,
            String conversationId,
            String senderId,
            String senderName,
            SenderType senderType,
            String content,
            FileAttachmentInfo attachment) {
        return saveIncomingMessageAsync(preferredMessageId, conversationId, senderId, senderName,
                senderType, content, attachment, null, null, null, false, null);
    }

    public CompletableFuture<MessageDocument> saveIncomingMessageAsync(
            String preferredMessageId,
            String conversationId,
            String senderId,
            String senderName,
            SenderType senderType,
            String content,
            FileAttachmentInfo attachment,
            String replyToMessageId,
            String replyToSenderName,
            String replyToSnippet,
            boolean forwarded,
            String forwardedFromName) {

        return supplyDbAsync(() -> {
            String safeContent = content != null ? content : "";

            String snippet = safeContent;
            if (snippet.length() > 60) {
                snippet = snippet.substring(0, 57) + "...";
            }
            if (attachment != null && snippet.isBlank()) {
                snippet = "[Tệp: " + attachment.getFileName() + "]";
            }

            Instant msgTimestamp = Instant.now();

            // 1. Luôn upsert conversation TRƯỚC khi insert message để thỏa FOREIGN KEY(conversation_id)
            conversationRepository.upsertOnIncomingMessage(
                    conversationId,
                    senderId,
                    senderName,
                    snippet,
                    msgTimestamp,
                    senderType == SenderType.CUSTOMER
            );

            // 2. Lưu tin nhắn (giữ nguyên messageId ưu tiên từ Client nếu hợp lệ)
            MessageDocument message = new MessageDocument(
                    conversationId, senderId, senderName, senderType, safeContent, attachment
            );
            message.setTimestamp(msgTimestamp);
            if (preferredMessageId != null) {
                String cleanId = preferredMessageId.trim();
                if (!cleanId.isEmpty() && cleanId.length() <= 128) {
                    message.setId(cleanId);
                }
            }
            if (replyToMessageId != null && !replyToMessageId.isBlank()) {
                String rId = replyToMessageId.trim();
                String rSender = replyToSenderName != null ? replyToSenderName.trim() : "";
                String rSnippet = replyToSnippet != null ? replyToSnippet.trim() : "";
                if (rSender.isBlank() || rSnippet.isBlank()) {
                    messageRepository.findById(rId).ifPresent(orig -> {
                        if (rSender.isBlank()) {
                            message.setReplyToSenderName(orig.getSenderName() != null ? orig.getSenderName() : "Thành viên");
                        }
                        if (rSnippet.isBlank()) {
                            String origText = orig.isRecalled()
                                    ? "Tin nhắn đã được thu hồi"
                                    : (orig.getContent() != null && !orig.getContent().isBlank()
                                        ? orig.getContent().trim()
                                        : (orig.getAttachment() != null ? "[Tệp: " + orig.getAttachment().getFileName() + "]" : ""));
                            message.setReplyToSnippet(origText.length() > 100 ? origText.substring(0, 97) + "..." : origText);
                        }
                    });
                }
                message.setReplyToMessageId(rId);
                if (!rSender.isBlank()) message.setReplyToSenderName(rSender);
                if (!rSnippet.isBlank()) message.setReplyToSnippet(rSnippet.length() > 120 ? rSnippet.substring(0, 117) + "..." : rSnippet);
            }
            if (forwarded) {
                message.setForwarded(true);
                message.setForwardedFromName(forwardedFromName != null ? forwardedFromName.trim() : "");
            }
            return messageRepository.save(message);
        });
    }

    public CompletableFuture<List<MessageDocument>> getConversationMessagesAsync(String conversationId) {
        return supplyDbAsync(() ->
                messageRepository.findByConversationIdOrderByTimestampAsc(conversationId)
        );
    }

    public CompletableFuture<List<ConversationDocument>> getStaffConversationsAsync(String staffId) {
        return supplyDbAsync(() -> conversationRepository.findActiveTicketsForStaff(staffId));
    }

    public CompletableFuture<Void> updateConversationIssueTypeAsync(String conversationId, String issueType) {
        return CompletableFuture.runAsync(() -> {
            if (conversationId == null || conversationId.isBlank() || issueType == null || issueType.isBlank()) {
                return;
            }
            conversationRepository.updateIssueType(conversationId, issueType);
        });
    }

    public void persistSpamStateBestEffort(String conversationId, boolean isSpam, String reason, int score, String actor) {
        if (conversationId == null || conversationId.isBlank()) return;
        try {
            conversationRepository.findById(conversationId).ifPresent(conv -> {
                conv.setSpam(isSpam);
                conv.setSpamReason(isSpam ? reason : null);
                conv.setSpamScore(isSpam ? score : 0);
                conv.setSpamMarkedAt(isSpam ? Instant.now() : null);
                conv.setSpamMarkedBy(isSpam ? actor : null);
                conversationRepository.save(conv);
            });
        } catch (Exception ignored) {
            // Không chặn luồng chính nếu SQLite tạm thời offline
        }
    }

    public void upsertUserSpamBestEffort(
            String ownerKey,
            String conversationId,
            String reason,
            int score,
            long markedAtEpochMs,
            String actor
    ) {
        if (ownerKey == null || ownerKey.isBlank() || conversationId == null || conversationId.isBlank()) return;
        try {
            conversationRepository.upsertUserSpam(ownerKey, conversationId, reason, score, markedAtEpochMs, actor);
        } catch (Exception ignored) {
            // Không chặn luồng chính nếu SQLite tạm thời offline
        }
    }

    public void deleteUserSpamBestEffort(String ownerKey, String conversationId) {
        if (ownerKey == null || ownerKey.isBlank() || conversationId == null || conversationId.isBlank()) return;
        try {
            conversationRepository.deleteUserSpam(ownerKey, conversationId);
        } catch (Exception ignored) {
            // Không chặn luồng chính nếu SQLite tạm thời offline
        }
    }

    public CompletableFuture<List<KnowledgeBaseDocument>> findKnowledgeContextAsync(String queryText) {
        return searchKnowledgeBaseAsync(queryText, 5);
    }

    public CompletableFuture<List<KnowledgeBaseDocument>> searchKnowledgeBaseAsync(String queryText, int limit) {
        return supplyDbAsync(() -> knowledgeBaseRepository.searchByText(queryText, limit));
    }

    public CompletableFuture<Void> seedInitialDataIfEmptyAsync() {
        return CompletableFuture.runAsync(() -> {
            try {
                long deletedUsers = userRepository.deleteByEmailsOrStaffIds(AUTO_SEEDED_EMAILS, AUTO_SEEDED_STAFF_IDS);
                if (deletedUsers > 0) {
                    log.info("🧹 Đã dọn {} tài khoản mẫu tự tạo cũ trong SQLite.", deletedUsers);
                }

                if (knowledgeBaseRepository.count() == 0) {
                    KnowledgeBaseDocument kb1 = new KnowledgeBaseDocument(
                            "Chính sách bảo hành & đổi mới 1-1 trong 15 ngày (Laptop, Phụ kiện)",
                            "Sản phẩm Laptop, Màn hình, Bàn phím và Phụ kiện phát sinh lỗi phần cứng từ nhà sản xuất trong 15 ngày đầu được đổi mới 1-1 miễn phí. Yêu cầu có Phiếu bảo hành/Hóa đơn PDF xác thực SHA-256.",
                            "Bảo hành & Đổi trả",
                            List.of("baohanh", "doitra", "15ngay")
                    );
                    KnowledgeBaseDocument kb2 = new KnowledgeBaseDocument(
                            "Quy trình đối soát hoàn tiền & xử lý lỗi thanh toán trùng",
                            "Khi khách hàng bị trừ tiền 2 lần hoặc lỗi cổng QR: Nhân viên kiểm tra mã đơn hàng (#9876), đối soát log giao dịch và thực hiện hoàn tiền về tài khoản gốc trong 24 giờ làm việc.",
                            "Thanh toán & Hoàn tiền",
                            List.of("hoantien", "thanhtoan", "doisoat")
                    );
                    knowledgeBaseRepository.saveAll(List.of(kb1, kb2));
                    log.info("Đã khởi tạo 2 tài liệu Knowledge Base mặc định cho AI RAG.");
                }
                boolean hasInvoicePolicy = knowledgeBaseRepository.findAll().stream()
                        .anyMatch(doc -> doc.getTitle() != null && doc.getTitle().toLowerCase().contains("hóa đơn"));
                if (!hasInvoicePolicy) {
                    KnowledgeBaseDocument kbInvoice = new KnowledgeBaseDocument(
                            "Quy trình xuất hóa đơn điện tử VAT bản mềm (PDF) — Chỉ Admin phê duyệt",
                            "Khi khách hàng yêu cầu xuất hóa đơn bản mềm (PDF/VAT), Nhân viên CSKH thu thập: Mã đơn hàng, Tên cá nhân/công ty, Mã số thuế (MST), Email nhận hóa đơn và giá trị đơn hàng, sau đó bấm nút 'Yêu cầu hóa đơn' để AI bóc tách và gửi chờ Quản trị viên duyệt. Quy định bảo mật: Chỉ Quản trị viên (ADMIN) mới có quyền phê duyệt, ký số và xuất tệp PDF hóa đơn xác thực SHA-256 gửi trực tiếp vào khung chat khách hàng.",
                            "Hóa đơn & Chứng từ VAT",
                            List.of("hoadon", "vat", "banmem", "pdf", "xuathoadon", "admin")
                    );
                    knowledgeBaseRepository.save(kbInvoice);
                    log.info("Đã bổ sung tài liệu tri thức AI về Quy trình xuất hóa đơn bản mềm (chỉ Admin).");
                }
                this.dbConnected = true;
                this.lastDbName = sqliteDatabaseManager.getDatabaseName();
                this.lastDbMessage = "SQLite OK (journal_mode=" + sqliteDatabaseManager.getJournalMode() + ")";
                this.lastDbCheckEpochMs = System.currentTimeMillis();
            } catch (Exception ex) {
                log.warn("⚠️ Lỗi khởi tạo dữ liệu mặc định SQLite: {}", ex.getMessage());
            }
        }, dbExecutor);
    }
}
