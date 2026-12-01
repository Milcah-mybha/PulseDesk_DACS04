package com.pulsedesk.server.service;

import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.ConversationStatus;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Dịch vụ quản lý ca trực (Shift & On-Duty) và khóa tiếp nhận hội thoại CSKH (Ticket Claim & Lock)
 * theo cơ chế Thread-Safe / Atomic cho môi trường TCP Server đa luồng.
 *
 * Bảo đảm các nguyên tắc:
 * 1. Một tên hiển thị thống nhất phía khách hàng ("Nhân viên tư vấn khách hàng"), nhiều phiên nội bộ độc lập.
 * 2. Chỉ nhân viên/admin đang ở trạng thái ON_DUTY mới được tiếp nhận hoặc trả lời hội thoại support_*.
 * 3. Tại một thời điểm, chỉ duy nhất 1 nhân viên/admin chiếm được khóa (ASSIGNED) của một hội thoại khách hàng.
 * 4. Tự động nhả khóa về hàng chờ WAITING khi người giữ mất kết nối hoặc rời ca (OFF_DUTY).
 */
@Service
public class SupportShiftAndLockService {

    private static final Logger log = LoggerFactory.getLogger(SupportShiftAndLockService.class);
    public static final String CUSTOMER_FACING_SUPPORT_NAME = "Nhân viên tư vấn khách hàng";

    @Autowired(required = false)
    private MongoTemplate mongoTemplate;

    public void setMongoTemplate(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    private final ExecutorService persistenceExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pulsedesk-lock-persist");
        t.setDaemon(true);
        return t;
    });

    @PostConstruct
    public void loadPersistedLocksAsync() {
        if (mongoTemplate == null) return;
        CompletableFuture.runAsync(this::loadPersistedLocksSync, persistenceExecutor);
    }

    public void loadPersistedLocksSync() {
        if (mongoTemplate == null) return;
        try {
            Query query = new Query(Criteria.where("lockState").in("WAITING", "ASSIGNED", "RESOLVED"));
            List<ConversationDocument> docs = mongoTemplate.find(query, ConversationDocument.class);
            if (docs == null) return;
            for (ConversationDocument doc : docs) {
                if (doc.getId() == null || doc.getId().isBlank() || doc.getLockState() == null) continue;
                TicketLockState state;
                try {
                    state = TicketLockState.valueOf(doc.getLockState().trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    continue;
                }
                long updatedMs = doc.getUpdatedAt() != null ? doc.getUpdatedAt().toEpochMilli() : System.currentTimeMillis();
                long version = Math.max(1L, doc.getLockVersion());
                ConversationLockRecord rec = new ConversationLockRecord(
                        doc.getId(),
                        state,
                        doc.getAssignedStaffId() != null ? doc.getAssignedStaffId() : "",
                        doc.getAssignedStaffName() != null ? doc.getAssignedStaffName() : "",
                        doc.getAssignedRole() != null ? doc.getAssignedRole() : "",
                        doc.getAssignedShiftCode() != null ? doc.getAssignedShiftCode() : "",
                        updatedMs,
                        version
                );
                conversationLocks.putIfAbsent(doc.getId(), rec);
            }
            if (!docs.isEmpty()) {
                log.info("Đã khôi phục {} trạng thái khóa/giải quyết ticket CSKH từ MongoDB.", docs.size());
            }
        } catch (Exception ex) {
            log.warn("Không thể tải trạng thái khóa ticket CSKH từ MongoDB lúc khởi động: {}", ex.getMessage());
        }
    }

    private void persistLocksAsync(List<ConversationLockRecord> locks) {
        if (mongoTemplate == null || locks == null || locks.isEmpty()) return;
        List<ConversationLockRecord> snapshot = new ArrayList<>(locks);
        CompletableFuture.runAsync(() -> persistLocksSync(snapshot), persistenceExecutor);
    }

    public void persistLocksSync(List<ConversationLockRecord> locks) {
        if (mongoTemplate == null || locks == null || locks.isEmpty()) return;
        for (ConversationLockRecord rec : locks) {
            if (rec == null || rec.conversationId() == null || rec.conversationId().isBlank()) continue;
            try {
                Query query = new Query(Criteria.where("_id").is(rec.conversationId()));
                ConversationStatus status = rec.state() == TicketLockState.RESOLVED
                        ? ConversationStatus.RESOLVED
                        : ConversationStatus.ACTIVE;
                Update update = new Update()
                        .set("lockState", rec.state().name())
                        .set("assignedStaffId", rec.assignedUserId() != null ? rec.assignedUserId() : "")
                        .set("assignedStaffName", rec.assignedInternalName() != null ? rec.assignedInternalName() : "")
                        .set("assignedRole", rec.assignedRole() != null ? rec.assignedRole() : "")
                        .set("assignedShiftCode", rec.assignedShiftCode() != null ? rec.assignedShiftCode() : "")
                        .set("lockVersion", rec.lockVersion())
                        .set("status", status)
                        .set("updatedAt", Instant.ofEpochMilli(rec.updatedAtMs()))
                        .setOnInsert("customerId", rec.conversationId())
                        .setOnInsert("createdAt", Instant.now());
                mongoTemplate.upsert(query, update, ConversationDocument.class);
            } catch (Exception ex) {
                log.warn("Không thể lưu trạng thái khóa hội thoại {} vào MongoDB: {}", rec.conversationId(), ex.getMessage());
            }
        }
    }

    public enum ShiftStatus {
        ON_DUTY,
        BREAK,
        OFF_DUTY;

        public static ShiftStatus fromString(String raw) {
            if (raw == null || raw.isBlank()) return OFF_DUTY;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return OFF_DUTY;
            }
        }
    }

    public enum TicketLockState {
        WAITING,
        ASSIGNED,
        RESOLVED
    }

    public record AgentShiftSession(
            String userId,
            String internalName,
            String role,
            String shiftCode,
            ShiftStatus shiftStatus,
            boolean online,
            long lastHeartbeatMs
    ) {}

    public record ConversationLockRecord(
            String conversationId,
            TicketLockState state,
            String assignedUserId,
            String assignedInternalName,
            String assignedRole,
            String assignedShiftCode,
            long updatedAtMs,
            long lockVersion
    ) {}

    public record LockOperationResult(
            boolean success,
            String code,
            String message,
            ConversationLockRecord lockRecord,
            List<ConversationLockRecord> changedLocks
    ) {}

    private final ConcurrentHashMap<String, AgentShiftSession> agentSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConversationLockRecord> conversationLocks = new ConcurrentHashMap<>();

    public static boolean isSupportConversation(String conversationId) {
        return conversationId != null && conversationId.startsWith("support_");
    }

    public static String normalizeKey(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean sameUser(String userA, String userB) {
        String a = normalizeKey(userA);
        String b = normalizeKey(userB);
        return !a.isEmpty() && a.equals(b);
    }

    /**
     * Đăng ký hoặc làm mới trạng thái ca trực khi nhân viên/admin kết nối hoặc chuyển ca.
     * Nếu chuyển sang OFF_DUTY, tự động nhả toàn bộ hội thoại đang giữ về hàng chờ WAITING.
     */
    public synchronized LockOperationResult setShiftStatus(
            String userId,
            String internalName,
            String role,
            String shiftCode,
            ShiftStatus status,
            boolean online
    ) {
        String key = normalizeKey(userId);
        if (key.isEmpty()) {
            return new LockOperationResult(false, "INVALID_USER", "Thiếu định danh nhân viên trực ca.", null, List.of());
        }

        long now = System.currentTimeMillis();
        String effectiveShift = (shiftCode != null && !shiftCode.isBlank()) ? shiftCode.trim() : "CA_SANG";
        String effectiveRole = (role != null && !role.isBlank()) ? role.trim().toUpperCase(Locale.ROOT) : "STAFF";
        String effectiveName = (internalName != null && !internalName.isBlank()) ? internalName.trim() : userId.trim();

        AgentShiftSession updatedSession = agentSessions.compute(key, (k, prev) -> new AgentShiftSession(
                userId.trim(),
                effectiveName,
                effectiveRole,
                effectiveShift,
                status != null ? status : ShiftStatus.ON_DUTY,
                online,
                now
        ));

        List<ConversationLockRecord> updatedLocks = new ArrayList<>(syncOwnerMetadataInternal(key, updatedSession, now));
        if (status == ShiftStatus.OFF_DUTY || !online) {
            updatedLocks.addAll(releaseAllOwnedByInternal(key, now));
        }
        persistLocksAsync(updatedLocks);

        return new LockOperationResult(
                true,
                "SHIFT_UPDATED",
                "Đã cập nhật trạng thái ca trực: " + (status != null ? status.name() : ShiftStatus.ON_DUTY.name()),
                null,
                updatedLocks
        );
    }

    private List<ConversationLockRecord> syncOwnerMetadataInternal(
            String normalizedOwnerKey,
            AgentShiftSession session,
            long now
    ) {
        if (session == null || session.internalName() == null || session.internalName().isBlank()) {
            return List.of();
        }
        List<ConversationLockRecord> changed = new ArrayList<>();
        for (String convId : conversationLocks.keySet()) {
            ConversationLockRecord updated = conversationLocks.computeIfPresent(convId, (id, existing) -> {
                if ((existing.state() == TicketLockState.ASSIGNED || existing.state() == TicketLockState.RESOLVED)
                        && sameUser(existing.assignedUserId(), normalizedOwnerKey)
                        && !session.internalName().equals(existing.assignedInternalName())) {
                    return new ConversationLockRecord(
                            id,
                            existing.state(),
                            session.userId(),
                            session.internalName(),
                            session.role(),
                            session.shiftCode(),
                            now,
                            existing.lockVersion() + 1
                    );
                }
                return existing;
            });
            if (updated != null && updated.updatedAtMs() == now
                    && session.internalName().equals(updated.assignedInternalName())
                    && sameUser(updated.assignedUserId(), normalizedOwnerKey)) {
                changed.add(updated);
            }
        }
        return changed;
    }

    /**
     * Cập nhật nhịp tim/trực tuyến từ kênh UDP nhanh hoặc TCP ping.
     */
    public AgentShiftSession recordHeartbeat(String userId) {
        String key = normalizeKey(userId);
        if (key.isEmpty()) return null;
        long now = System.currentTimeMillis();
        return agentSessions.computeIfPresent(key, (k, prev) -> new AgentShiftSession(
                prev.userId(),
                prev.internalName(),
                prev.role(),
                prev.shiftCode(),
                prev.shiftStatus(),
                true,
                now
        ));
    }

    /**
     * Đánh dấu nhân viên tạm offline khi đóng socket (chuyển tài khoản / tắt app),
     * nhưng vẫn giữ nguyên các hội thoại đã nhận (ASSIGNED) hoặc đã hoàn tất (RESOLVED).
     */
    public AgentShiftSession markAgentSocketClosed(String userId) {
        String key = normalizeKey(userId);
        if (key.isEmpty()) return null;

        long now = System.currentTimeMillis();
        return agentSessions.computeIfPresent(key, (k, prev) -> new AgentShiftSession(
                prev.userId(),
                prev.internalName(),
                prev.role(),
                prev.shiftCode(),
                prev.shiftStatus(),
                false,
                now
        ));
    }

    /**
     * Dọn dẹp khi nhân viên/admin mất kết nối TCP: đánh dấu offline và tự nhả mọi hội thoại đang giữ về WAITING.
     */
    public List<ConversationLockRecord> handleAgentDisconnect(String userId) {
        String key = normalizeKey(userId);
        if (key.isEmpty()) return List.of();

        long now = System.currentTimeMillis();
        agentSessions.computeIfPresent(key, (k, prev) -> new AgentShiftSession(
                prev.userId(),
                prev.internalName(),
                prev.role(),
                prev.shiftCode(),
                ShiftStatus.OFF_DUTY,
                false,
                now
        ));
        List<ConversationLockRecord> released = releaseAllOwnedByInternal(key, now);
        persistLocksAsync(released);
        return released;
    }

    private List<ConversationLockRecord> releaseAllOwnedByInternal(String normalizedOwnerKey, long now) {
        List<ConversationLockRecord> released = new ArrayList<>();
        for (String convId : conversationLocks.keySet()) {
            ConversationLockRecord updated = conversationLocks.computeIfPresent(convId, (id, existing) -> {
                if (existing.state() == TicketLockState.ASSIGNED && sameUser(existing.assignedUserId(), normalizedOwnerKey)) {
                    return new ConversationLockRecord(
                            id,
                            TicketLockState.WAITING,
                            "",
                            "",
                            "",
                            "",
                            now,
                            existing.lockVersion() + 1
                    );
                }
                return existing;
            });
            if (updated != null && updated.state() == TicketLockState.WAITING && updated.updatedAtMs() == now) {
                released.add(updated);
            }
        }
        return released;
    }

    /**
     * Chiếm quyền trả lời hội thoại (Thread-safe Atomic) để chống 2 nhân viên/admin trả lời trùng 1 khách.
     */
    public LockOperationResult claimConversation(
            String conversationId,
            String userId,
            String internalName,
            String role,
            String shiftCode
    ) {
        if (conversationId == null || conversationId.isBlank() || userId == null || userId.isBlank()) {
            return new LockOperationResult(false, "INVALID_REQUEST", "Thiếu conversationId hoặc userId.", null, List.of());
        }

        AgentShiftSession session = ensureOrGetSession(userId, internalName, role, shiftCode);
        if (session == null || !session.online() || session.shiftStatus() != ShiftStatus.ON_DUTY) {
            String currentStatus = session != null ? session.shiftStatus().name() : "OFF_DUTY";
            return new LockOperationResult(
                    false,
                    "SHIFT_NOT_ON_DUTY",
                    "Chỉ tư vấn viên đang trực ca (ON_DUTY) mới được nhận hội thoại (hiện tại: " + currentStatus + ").",
                    conversationLocks.get(conversationId),
                    List.of()
            );
        }

        long now = System.currentTimeMillis();
        AtomicBoolean acquired = new AtomicBoolean(false);
        AtomicReference<ConversationLockRecord> holderRef = new AtomicReference<>();

        ConversationLockRecord resultRecord = conversationLocks.compute(conversationId, (id, existing) -> {
            if (existing == null || existing.state() != TicketLockState.ASSIGNED || sameUser(existing.assignedUserId(), userId)) {
                acquired.set(true);
                long nextVer = existing != null ? existing.lockVersion() + 1 : 1L;
                return new ConversationLockRecord(
                        id,
                        TicketLockState.ASSIGNED,
                        session.userId(),
                        session.internalName(),
                        session.role(),
                        session.shiftCode(),
                        now,
                        nextVer
                );
            }
            holderRef.set(existing);
            return existing;
        });

        if (!acquired.get()) {
            ConversationLockRecord holder = holderRef.get() != null ? holderRef.get() : resultRecord;
            return new LockOperationResult(
                    false,
                    "CONVERSATION_LOCKED_BY_OTHER",
                    "Hội thoại này đang được " + holder.assignedInternalName() + " xử lý.",
                    holder,
                    List.of()
            );
        }

        persistLocksAsync(List.of(resultRecord));

        return new LockOperationResult(
                true,
                "CLAIMED",
                session.internalName() + " đã tiếp nhận hội thoại.",
                resultRecord,
                List.of(resultRecord)
        );
    }

    /**
     * Nhả khóa hội thoại về hàng chờ WAITING để người trực ca khác tiếp nhận.
     */
    public LockOperationResult releaseConversation(String conversationId, String userId) {
        if (conversationId == null || conversationId.isBlank() || userId == null || userId.isBlank()) {
            return new LockOperationResult(false, "INVALID_REQUEST", "Thiếu thông tin nhả khóa.", null, List.of());
        }

        long now = System.currentTimeMillis();
        AtomicBoolean released = new AtomicBoolean(false);
        ConversationLockRecord updated = conversationLocks.compute(conversationId, (id, existing) -> {
            if (existing == null) {
                released.set(true);
                return new ConversationLockRecord(id, TicketLockState.WAITING, "", "", "", "", now, 1L);
            }
            if (existing.state() == TicketLockState.ASSIGNED && !sameUser(existing.assignedUserId(), userId)) {
                return existing;
            }
            released.set(true);
            return new ConversationLockRecord(id, TicketLockState.WAITING, "", "", "", "", now, existing.lockVersion() + 1);
        });

        if (!released.get()) {
            return new LockOperationResult(
                    false,
                    "CONVERSATION_LOCKED_BY_OTHER",
                    "Chỉ người đang giữ hội thoại (" + updated.assignedInternalName() + ") mới có quyền nhả khóa.",
                    updated,
                    List.of()
            );
        }

        persistLocksAsync(List.of(updated));

        return new LockOperationResult(
                true,
                "RELEASED",
                "Đã nhả khóa hội thoại về hàng chờ.",
                updated,
                List.of(updated)
        );
    }

    /**
     * Chuyển giao hội thoại cho một nhân viên/admin khác đang ON_DUTY.
     */
    public LockOperationResult transferConversation(String conversationId, String fromUserId, String targetUserId) {
        if (conversationId == null || conversationId.isBlank() || targetUserId == null || targetUserId.isBlank()) {
            return new LockOperationResult(false, "INVALID_REQUEST", "Thiếu thông tin chuyển giao hội thoại.", null, List.of());
        }

        AgentShiftSession targetSession = agentSessions.get(normalizeKey(targetUserId));
        if (targetSession == null || !targetSession.online() || targetSession.shiftStatus() != ShiftStatus.ON_DUTY) {
            return new LockOperationResult(
                    false,
                    "TARGET_OFF_DUTY",
                    "Người nhận chuyển giao phải đang trực tuyến và ở trạng thái ON_DUTY.",
                    conversationLocks.get(conversationId),
                    List.of()
            );
        }

        long now = System.currentTimeMillis();
        AtomicBoolean transferred = new AtomicBoolean(false);
        ConversationLockRecord updated = conversationLocks.compute(conversationId, (id, existing) -> {
            if (existing != null && existing.state() == TicketLockState.ASSIGNED && !sameUser(existing.assignedUserId(), fromUserId)) {
                return existing;
            }
            transferred.set(true);
            long nextVer = existing != null ? existing.lockVersion() + 1 : 1L;
            return new ConversationLockRecord(
                    id,
                    TicketLockState.ASSIGNED,
                    targetSession.userId(),
                    targetSession.internalName(),
                    targetSession.role(),
                    targetSession.shiftCode(),
                    now,
                    nextVer
            );
        });

        if (!transferred.get()) {
            return new LockOperationResult(
                    false,
                    "CONVERSATION_LOCKED_BY_OTHER",
                    "Hội thoại đang bị " + updated.assignedInternalName() + " giữ khóa, không thể chuyển giao.",
                    updated,
                    List.of()
            );
        }

        persistLocksAsync(List.of(updated));

        return new LockOperationResult(
                true,
                "TRANSFERRED",
                "Đã chuyển giao hội thoại cho " + targetSession.internalName() + ".",
                updated,
                List.of(updated)
        );
    }

    /**
     * Đánh dấu hội thoại đã xử lý xong (RESOLVED) và lưu lại người đã hoàn tất xử lý.
     */
    public LockOperationResult resolveConversation(String conversationId, String userId, String role) {
        if (conversationId == null || conversationId.isBlank()) {
            return new LockOperationResult(false, "INVALID_REQUEST", "Thiếu conversationId.", null, List.of());
        }
        long now = System.currentTimeMillis();
        boolean isAdmin = role != null && role.toUpperCase(Locale.ROOT).contains("ADMIN");
        String cleanUserId = userId != null ? userId.trim() : "";
        AgentShiftSession session = !cleanUserId.isEmpty() ? agentSessions.get(normalizeKey(cleanUserId)) : null;
        AtomicBoolean resolved = new AtomicBoolean(false);

        ConversationLockRecord updated = conversationLocks.compute(conversationId, (id, existing) -> {
            if (existing != null && existing.state() == TicketLockState.ASSIGNED && !isAdmin && !sameUser(existing.assignedUserId(), cleanUserId)) {
                return existing;
            }
            resolved.set(true);
            long nextVer = existing != null ? existing.lockVersion() + 1 : 1L;
            String handlerUserId = session != null
                    ? session.userId()
                    : (!cleanUserId.isEmpty() ? cleanUserId : (existing != null ? existing.assignedUserId() : ""));
            String handlerName = (session != null && session.internalName() != null && !session.internalName().isBlank())
                    ? session.internalName()
                    : ((existing != null && existing.assignedInternalName() != null && !existing.assignedInternalName().isBlank())
                    ? existing.assignedInternalName()
                    : handlerUserId);
            String handlerRole = session != null
                    ? session.role()
                    : ((role != null && !role.isBlank())
                    ? role.trim().toUpperCase(Locale.ROOT)
                    : (existing != null ? existing.assignedRole() : ""));
            String handlerShift = session != null
                    ? session.shiftCode()
                    : (existing != null ? existing.assignedShiftCode() : "");
            return new ConversationLockRecord(
                    id,
                    TicketLockState.RESOLVED,
                    handlerUserId,
                    handlerName,
                    handlerRole,
                    handlerShift,
                    now,
                    nextVer
            );
        });

        if (!resolved.get()) {
            return new LockOperationResult(
                    false,
                    "CONVERSATION_LOCKED_BY_OTHER",
                    "Hội thoại đang được " + updated.assignedInternalName() + " xử lý.",
                    updated,
                    List.of()
            );
        }

        persistLocksAsync(List.of(updated));

        return new LockOperationResult(true, "RESOLVED", "Đã hoàn tất xử lý hội thoại.", updated, List.of(updated));
    }

    /**
     * Kiểm tra quyền trước khi gửi tin nhắn CHAT_SEND / MESSAGE trên luồng TCP.
     * - Khách hàng luôn gửi được; nếu ticket đang RESOLVED sẽ tự mở lại về WAITING.
     * - Nhân viên/Admin gửi vào support_*: bắt buộc đang ON_DUTY; nếu WAITING thì tự động claim; nếu người khác giữ thì từ chối CONVERSATION_LOCKED_BY_OTHER.
     */
    public LockOperationResult validateAndAcquireForSend(
            String conversationId,
            boolean isCustomerSender,
            String userId,
            String internalName,
            String role,
            String shiftCode
    ) {
        if (!isSupportConversation(conversationId)) {
            return new LockOperationResult(true, "OK", "Phòng nội bộ/nhóm không áp dụng khóa CSKH.", null, List.of());
        }

        long now = System.currentTimeMillis();
        if (isCustomerSender) {
            AtomicBoolean stateChanged = new AtomicBoolean(false);
            ConversationLockRecord record = conversationLocks.compute(conversationId, (id, existing) -> {
                if (existing == null) {
                    stateChanged.set(true);
                    return new ConversationLockRecord(id, TicketLockState.WAITING, "", "", "", "", now, 1L);
                }
                if (existing.state() == TicketLockState.RESOLVED) {
                    stateChanged.set(true);
                    return new ConversationLockRecord(id, TicketLockState.WAITING, "", "", "", "", now, existing.lockVersion() + 1);
                }
                return existing;
            });
            if (stateChanged.get()) {
                persistLocksAsync(List.of(record));
            }
            return new LockOperationResult(
                    true,
                    "CUSTOMER_ALLOWED",
                    "OK",
                    record,
                    stateChanged.get() ? List.of(record) : List.of()
            );
        }

        AgentShiftSession session = agentSessions.get(normalizeKey(userId));
        if (session == null || !session.online() || session.shiftStatus() != ShiftStatus.ON_DUTY) {
            return new LockOperationResult(
                    false,
                    "SHIFT_NOT_ON_DUTY",
                    "Bạn cần bật trạng thái 'Đang trực ca (ON_DUTY)' trước khi trả lời khách hàng.",
                    conversationLocks.get(conversationId),
                    List.of()
            );
        }

        AtomicBoolean allowed = new AtomicBoolean(false);
        AtomicBoolean autoClaimed = new AtomicBoolean(false);
        ConversationLockRecord record = conversationLocks.compute(conversationId, (id, existing) -> {
            if (existing != null && existing.state() == TicketLockState.ASSIGNED && !sameUser(existing.assignedUserId(), userId)) {
                return existing;
            }
            allowed.set(true);
            if (existing == null || existing.state() != TicketLockState.ASSIGNED) {
                autoClaimed.set(true);
                long nextVer = existing != null ? existing.lockVersion() + 1 : 1L;
                return new ConversationLockRecord(
                        id,
                        TicketLockState.ASSIGNED,
                        session.userId(),
                        session.internalName(),
                        session.role(),
                        session.shiftCode(),
                        now,
                        nextVer
                );
            }
            return existing;
        });

        if (!allowed.get()) {
            return new LockOperationResult(
                    false,
                    "CONVERSATION_LOCKED_BY_OTHER",
                    "Tin nhắn bị từ chối: Hội thoại đang được " + record.assignedInternalName() + " xử lý.",
                    record,
                    List.of()
            );
        }

        if (autoClaimed.get()) {
            persistLocksAsync(List.of(record));
        }

        return new LockOperationResult(
                true,
                autoClaimed.get() ? "AUTO_CLAIMED" : "AUTHORIZED",
                "Hợp lệ",
                record,
                autoClaimed.get() ? List.of(record) : List.of()
        );
    }

    private AgentShiftSession ensureOrGetSession(String userId, String internalName, String role, String shiftCode) {
        String key = normalizeKey(userId);
        if (key.isEmpty()) return null;
        return agentSessions.computeIfAbsent(key, k -> new AgentShiftSession(
                userId.trim(),
                (internalName != null && !internalName.isBlank()) ? internalName.trim() : userId.trim(),
                (role != null && !role.isBlank()) ? role.trim().toUpperCase(Locale.ROOT) : "STAFF",
                (shiftCode != null && !shiftCode.isBlank()) ? shiftCode.trim() : "CA_SANG",
                ShiftStatus.OFF_DUTY,
                true,
                System.currentTimeMillis()
        ));
    }

    public ConversationLockRecord getLock(String conversationId) {
        return conversationLocks.get(conversationId);
    }

    public List<ConversationLockRecord> getAllLocks() {
        return new ArrayList<>(conversationLocks.values());
    }

    public List<AgentShiftSession> getAllAgentSessions() {
        return new ArrayList<>(agentSessions.values());
    }

    public List<AgentShiftSession> getOnDutyAgents() {
        return agentSessions.values().stream()
                .filter(s -> s.online() && s.shiftStatus() == ShiftStatus.ON_DUTY)
                .toList();
    }

    public Map<String, Object> toLockMap(ConversationLockRecord rec) {
        if (rec == null) return Map.of();
        Map<String, Object> map = new HashMap<>();
        map.put("conversationId", rec.conversationId());
        map.put("state", rec.state().name());
        map.put("assignedUserId", rec.assignedUserId());
        map.put("assignedInternalName", rec.assignedInternalName());
        map.put("assignedRole", rec.assignedRole());
        map.put("assignedShiftCode", rec.assignedShiftCode());
        map.put("updatedAtMs", rec.updatedAtMs());
        map.put("lockVersion", rec.lockVersion());
        return map;
    }

    public Map<String, Object> toSessionMap(AgentShiftSession s) {
        if (s == null) return Map.of();
        Map<String, Object> map = new HashMap<>();
        map.put("userId", s.userId());
        map.put("internalName", s.internalName());
        map.put("role", s.role());
        map.put("shiftCode", s.shiftCode());
        map.put("shiftStatus", s.shiftStatus().name());
        map.put("online", s.online());
        map.put("lastHeartbeatMs", s.lastHeartbeatMs());
        return map;
    }
}
