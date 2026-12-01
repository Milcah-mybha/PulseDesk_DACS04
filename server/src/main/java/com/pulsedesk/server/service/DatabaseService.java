package com.pulsedesk.server.service;

import com.mongodb.MongoException;
import com.pulsedesk.server.model.*;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.TextCriteria;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Service trung gian bao bọc các thao tác truy xuất MongoDB một cách bất đồng bộ (Non-blocking),
 * an toàn để tầng TCP Socket Server (Netty/NIO worker pool) gọi mà không làm tắc nghẽn luồng mạng.
 */
@Service
public class DatabaseService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseService.class);
    private static final Set<String> AUTO_SEEDED_EMAILS = Set.of("staff_01@pulsedesk.vn", "admin@pulsedesk.vn");
    private static final Set<String> AUTO_SEEDED_STAFF_IDS = Set.of("staff_01", "admin_01");

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final PasswordEncoder passwordEncoder;

    private volatile boolean mongoConnected = false;
    private volatile long lastMongoLatencyMs = 0L;
    private volatile String lastMongoDatabase = "pulsedesk";
    private volatile String lastMongoMessage = "Đang khởi tạo kiểm tra kết nối MongoDB Atlas...";
    private volatile long lastMongoCheckEpochMs = 0L;

    // Dedicated Thread Pool dành riêng cho các tác vụ I/O cơ sở dữ liệu
    private final ExecutorService dbExecutor = Executors.newFixedThreadPool(
            Math.max(8, Runtime.getRuntime().availableProcessors() * 2),
            r -> {
                Thread t = new Thread(r, "pulsedesk-db-worker");
                t.setDaemon(true);
                return t;
            }
    );

    public DatabaseService(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            ConversationRepository conversationRepository,
            MessageRepository messageRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            PasswordEncoder passwordEncoder) {
        this.mongoTemplate = mongoTemplate;
        this.userRepository = userRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * DTO kết quả kiểm tra ping cơ sở dữ liệu.
     */
    public record PingResult(boolean success, long latencyMs, String databaseName, String message) {}

    /**
     * Ảnh chụp trạng thái kết nối MongoDB Atlas gần nhất (không gây block cho /api/health/server).
     */
    public record MongoHealthSnapshot(
            boolean connected,
            long latencyMs,
            String databaseName,
            String message,
            long checkedAtEpochMs
    ) {}

    public MongoHealthSnapshot getCachedMongoHealth() {
        return new MongoHealthSnapshot(
                mongoConnected,
                lastMongoLatencyMs,
                lastMongoDatabase,
                lastMongoMessage,
                lastMongoCheckEpochMs
        );
    }

    public static boolean isMongoConnectivityException(Throwable ex) {
        Throwable curr = ex;
        int depth = 0;
        while (curr != null && depth++ < 16) {
            if (curr instanceof DataAccessException || curr instanceof MongoException) {
                return true;
            }
            Throwable next = curr.getCause();
            if (next == curr) {
                break;
            }
            curr = next;
        }
        return false;
    }

    public static String buildMongoUnavailableMessage(Throwable ex) {
        return "Backend Server đã tự động khởi động (Port 8080/8888), nhưng không thể kết nối MongoDB Atlas (kiểm tra mạng hoặc thêm IP hiện tại vào MongoDB Atlas Network Access rồi thử lại).";
    }

    private void markMongoConnectedIfNeeded(String dbName) {
        this.lastMongoCheckEpochMs = System.currentTimeMillis();
        if (dbName != null && !dbName.isBlank()) {
            this.lastMongoDatabase = dbName;
        }
        if (!this.mongoConnected) {
            this.mongoConnected = true;
            this.lastMongoMessage = "Kết nối MongoDB Atlas hoạt động bình thường";
        }
    }

    private void markMongoFailure(Throwable ex) {
        this.mongoConnected = false;
        this.lastMongoCheckEpochMs = System.currentTimeMillis();
        String concise = extractConciseError(ex);
        this.lastMongoMessage = concise.isBlank() ? "MongoDB Atlas không phản hồi" : concise;
    }

    private static String extractConciseError(Throwable ex) {
        if (ex == null) return "";
        Throwable curr = ex;
        int depth = 0;
        while (curr.getCause() != null && curr.getCause() != curr && depth++ < 8) {
            if (curr instanceof MongoException) break;
            curr = curr.getCause();
        }
        String msg = curr.getMessage();
        if (msg == null) return curr.getClass().getSimpleName();
        return msg.length() > 240 ? msg.substring(0, 240) + "..." : msg;
    }

    private <T> CompletableFuture<T> supplyMongoAsync(Supplier<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                T result = action.get();
                markMongoConnectedIfNeeded(null);
                return result;
            } catch (RuntimeException ex) {
                if (isMongoConnectivityException(ex)) {
                    markMongoFailure(ex);
                }
                throw ex;
            }
        }, dbExecutor);
    }

    /**
     * Kiểm tra ping kết nối MongoDB bất đồng bộ.
     */
    public CompletableFuture<PingResult> pingAsync() {
        return CompletableFuture.supplyAsync(() -> {
            long start = System.currentTimeMillis();
            try {
                Document ping = mongoTemplate.getDb().runCommand(new Document("ping", 1));
                long latency = System.currentTimeMillis() - start;
                String dbName = mongoTemplate.getDb().getName();
                String okMsg = "Pong: " + ping.get("ok");
                this.mongoConnected = true;
                this.lastMongoLatencyMs = latency;
                this.lastMongoDatabase = dbName;
                this.lastMongoMessage = okMsg;
                this.lastMongoCheckEpochMs = System.currentTimeMillis();
                return new PingResult(true, latency, dbName, okMsg);
            } catch (Exception ex) {
                long latency = System.currentTimeMillis() - start;
                this.mongoConnected = false;
                this.lastMongoLatencyMs = latency;
                this.lastMongoMessage = extractConciseError(ex);
                this.lastMongoCheckEpochMs = System.currentTimeMillis();
                log.warn("⚠️ Ping MongoDB Atlas không thành công ({} ms): {}", latency, this.lastMongoMessage);
                return new PingResult(false, latency, "N/A", this.lastMongoMessage);
            }
        }, dbExecutor);
    }

    /**
     * Xác thực thông tin đăng nhập của nhân viên/admin qua Staff ID hoặc Email.
     * So khớp mật khẩu với BCrypt Hash an toàn.
     */
    public CompletableFuture<Optional<UserDocument>> authenticateAsync(String identifier, String rawPassword) {
        return supplyMongoAsync(() -> {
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

    /**
     * Cập nhật vai trò (ADMIN / STAFF / CUSTOMER) và chuẩn hóa staffId theo prefix vai trò trên MongoDB Atlas.
     */
    public CompletableFuture<Optional<UserDocument>> updateUserRoleAsync(String identifier, UserRole newRole) {
        return supplyMongoAsync(() -> {
            if (newRole == null) {
                return Optional.empty();
            }
            Optional<UserDocument> userOpt = findUserByIdentifier(identifier);
            if (userOpt.isEmpty()) {
                return Optional.empty();
            }
            UserDocument updated = applyRoleAndPrefix(userOpt.get(), newRole, true);
            return Optional.of(updated);
        });
    }

    private Optional<UserDocument> findUserByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        String clean = identifier.trim();
        Optional<UserDocument> userOpt = userRepository.findByEmail(clean);
        if (userOpt.isPresent()) {
            return userOpt;
        }
        userOpt = userRepository.findByStaffId(clean);
        if (userOpt.isPresent()) {
            return userOpt;
        }
        return userRepository.findAll().stream()
                .filter(u -> (u.getEmail() != null && u.getEmail().equalsIgnoreCase(clean))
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

    /**
     * Đăng ký tài khoản người dùng mới và lưu trực tiếp vào MongoDB Atlas.
     */
    public CompletableFuture<UserDocument> registerUserAsync(
            String fullName,
            String email,
            String staffId,
            String rawPassword,
            UserRole role) {
        return supplyMongoAsync(() -> {
            if (userRepository.existsByEmail(email)) {
                throw new IllegalArgumentException("Email '" + email + "' đã tồn tại trong hệ thống!");
            }
            if (staffId != null && !staffId.isBlank() && userRepository.existsByStaffId(staffId)) {
                throw new IllegalArgumentException("Mã nhân viên / ID '" + staffId + "' đã tồn tại!");
            }

            String hashed = passwordEncoder.encode(rawPassword);
            UserDocument newUser = new UserDocument(email, staffId, fullName, hashed, role);
            UserDocument saved = userRepository.save(newUser);
            log.info("🎉 Đã tạo và lưu người dùng mới vào MongoDB Atlas: {} (Role: {})", saved.getEmail(), saved.getRole());
            return saved;
        });
    }

    /**
     * Lấy danh sách tất cả tài khoản đang hoạt động từ MongoDB Atlas
     */
    public CompletableFuture<java.util.List<UserDocument>> getAllActiveUsersAsync() {
        return supplyMongoAsync(() -> userRepository.findAll().stream()
                .filter(UserDocument::isActive)
                .filter(u -> u.getEmail() == null || !AUTO_SEEDED_EMAILS.contains(u.getEmail().toLowerCase()))
                .filter(u -> u.getStaffId() == null || !AUTO_SEEDED_STAFF_IDS.contains(u.getStaffId().toLowerCase()))
                .toList());
    }

    /**
     * Kiểm tra xem trong hệ thống đã tồn tại ít nhất một tài khoản ADMIN đang hoạt động hay chưa.
     */
    public CompletableFuture<Boolean> hasAnyAdminUserAsync() {
        return supplyMongoAsync(() -> userRepository.findByRoleAndActiveTrue(UserRole.ADMIN).stream()
                .anyMatch(u -> u.getEmail() == null || !AUTO_SEEDED_EMAILS.contains(u.getEmail().toLowerCase())));
    }

    /**
     * Lưu tin nhắn thời gian thực và cập nhật đồng thời trạng thái của Conversation
     * (tin nhắn cuối, thời gian cuối, tăng unreadCount).
     */
    public CompletableFuture<MessageDocument> saveIncomingMessageAsync(
            String conversationId,
            String senderId,
            String senderName,
            SenderType senderType,
            String content,
            FileAttachmentInfo attachment) {
        return saveIncomingMessageAsync(null, conversationId, senderId, senderName, senderType, content, attachment);
    }

    /**
     * Lưu tin nhắn thời gian thực với Message ID ưu tiên từ Client (giúp RAM/SQLite/TCP/MongoDB dùng chung một ID,
     * tránh nhân bản 2 dòng khi đồng bộ lại lịch sử).
     */
    public CompletableFuture<MessageDocument> saveIncomingMessageAsync(
            String preferredMessageId,
            String conversationId,
            String senderId,
            String senderName,
            SenderType senderType,
            String content,
            FileAttachmentInfo attachment) {

        return supplyMongoAsync(() -> {
            String safeContent = content != null ? content : "";

            // 1. Tạo và lưu message vào collection 'messages' (giữ nguyên client id nếu hợp lệ)
            MessageDocument message = new MessageDocument(
                    conversationId, senderId, senderName, senderType, safeContent, attachment
            );
            if (preferredMessageId != null) {
                String cleanId = preferredMessageId.trim();
                if (!cleanId.isEmpty() && cleanId.length() <= 128) {
                    message.setId(cleanId);
                }
            }
            MessageDocument savedMessage = messageRepository.save(message);

            // 2. Trích xuất snippet nội dung cho danh sách bên trái
            String snippet = safeContent;
            if (snippet.length() > 60) {
                snippet = snippet.substring(0, 57) + "...";
            }
            if (attachment != null && snippet.isBlank()) {
                snippet = "[Tệp: " + attachment.getFileName() + "]";
            }

            // 3. Cập nhật hoặc tự động tạo mới Conversation (Atomic Upsert) đảm bảo toàn vẹn tham chiếu trên MongoDB Atlas
            Query convQuery = new Query(Criteria.where("_id").is(conversationId));
            Update convUpdate = new Update()
                    .set("lastMessageSnippet", snippet)
                    .set("lastMessageAt", savedMessage.getTimestamp())
                    .set("updatedAt", Instant.now())
                    .setOnInsert("customerId", senderId)
                    .setOnInsert("customerName", senderName != null && !senderName.isBlank() ? senderName : "Khách hàng PulseDesk")
                    .setOnInsert("status", ConversationStatus.ACTIVE)
                    .setOnInsert("issueType", conversationId.startsWith("grp_") ? "Thảo luận nhóm nội bộ" : "Hỗ trợ CSKH trực tuyến")
                    .setOnInsert("group", conversationId.startsWith("grp_"))
                    .setOnInsert("createdAt", Instant.now());

            if (senderType == SenderType.CUSTOMER) {
                convUpdate.inc("unreadCount", 1);
            }

            mongoTemplate.upsert(convQuery, convUpdate, ConversationDocument.class);

            return savedMessage;
        });
    }

    /**
     * Tải lịch sử tin nhắn của một cuộc hội thoại theo thứ tự thời gian tăng dần.
     */
    public CompletableFuture<List<MessageDocument>> getConversationMessagesAsync(String conversationId) {
        return supplyMongoAsync(() ->
                messageRepository.findByConversationIdOrderByTimestampAsc(conversationId)
        );
    }

    /**
     * Lấy danh sách cuộc hội thoại đang hoạt động của nhân viên.
     */
    public CompletableFuture<List<ConversationDocument>> getStaffConversationsAsync(String staffId) {
        return CompletableFuture.supplyAsync(() ->
                conversationRepository.findActiveTicketsForStaff(staffId),
                dbExecutor
        );
    }

    /**
     * Tìm kiếm kho tri thức phục vụ gợi ý phản hồi AI RAG (Retrieval-Augmented Generation).
     */
    public CompletableFuture<List<KnowledgeBaseDocument>> findKnowledgeContextAsync(String queryText) {
        return searchKnowledgeBaseAsync(queryText, 5);
    }

    public CompletableFuture<List<KnowledgeBaseDocument>> searchKnowledgeBaseAsync(String queryText, int limit) {
        return CompletableFuture.supplyAsync(() -> {
            if (queryText == null || queryText.isBlank()) {
                return knowledgeBaseRepository.findAllByOrderByViewCountDesc(PageRequest.of(0, limit));
            }
            try {
                TextCriteria criteria = TextCriteria.forDefaultLanguage().matchingAny(queryText);
                return knowledgeBaseRepository.findAllBy(criteria, PageRequest.of(0, limit));
            } catch (Exception ex) {
                log.warn("Text search fallback: {}", ex.getMessage());
                return knowledgeBaseRepository.findAllByOrderByViewCountDesc(PageRequest.of(0, limit));
            }
        }, dbExecutor);
    }

    /**
     * Dọn dẹp tài khoản/hội thoại mẫu tự tạo (nếu từng tồn tại) và chỉ khởi tạo kho tri thức RAG khi trống.
     * Không tự động tạo bất kỳ tài khoản User/Staff/Admin nào.
     */
    public CompletableFuture<Void> seedInitialDataIfEmptyAsync() {
        return CompletableFuture.runAsync(() -> {
            try {
                Query mockUsersQuery = new Query(new Criteria().orOperator(
                        Criteria.where("email").in(AUTO_SEEDED_EMAILS),
                        Criteria.where("staffId").in(AUTO_SEEDED_STAFF_IDS)
                ));
                long deletedUsers = mongoTemplate.remove(mockUsersQuery, UserDocument.class).getDeletedCount();

                Query mockConvsQuery = new Query(new Criteria().orOperator(
                        Criteria.where("customerId").is("cust_01"),
                        Criteria.where("_id").in("conv_1", "conv_2", "conv_3", "conv_4"),
                        Criteria.where("_id").regex("staff_01_pulsedesk_vn|admin_pulsedesk_vn")
                ));
                List<String> mockConvIds = new ArrayList<>(mongoTemplate.find(mockConvsQuery, ConversationDocument.class).stream()
                        .map(ConversationDocument::getId)
                        .toList());
                mockConvIds.addAll(List.of("conv_1", "conv_2", "conv_3", "conv_4"));

                Query mockMsgsQuery = new Query(new Criteria().orOperator(
                        Criteria.where("conversationId").in(mockConvIds),
                        Criteria.where("conversationId").regex("staff_01_pulsedesk_vn|admin_pulsedesk_vn"),
                        Criteria.where("senderId").in("cust_01", "staff_01", "admin_01", "staff_01@pulsedesk.vn", "admin@pulsedesk.vn")
                ));
                long deletedMsgs = mongoTemplate.remove(mockMsgsQuery, MessageDocument.class).getDeletedCount();
                long deletedConvs = mongoTemplate.remove(mockConvsQuery, ConversationDocument.class).getDeletedCount();

                if (deletedUsers > 0 || deletedConvs > 0 || deletedMsgs > 0) {
                    log.info("🧹 Đã xóa dữ liệu mẫu tự tạo trên MongoDB Atlas: {} users, {} conversations, {} messages.",
                            deletedUsers, deletedConvs, deletedMsgs);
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
                markMongoConnectedIfNeeded(null);
            } catch (Exception ex) {
                markMongoFailure(ex);
                log.warn("⚠️ Bỏ qua đồng bộ khởi tạo MongoDB Atlas lúc boot (Backend vẫn hoạt động): {}", extractConciseError(ex));
            }
        }, dbExecutor);
    }
}
