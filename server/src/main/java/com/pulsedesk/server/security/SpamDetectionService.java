package com.pulsedesk.server.security;

import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ConversationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dịch vụ chống Spam & Mục Spam riêng theo từng người dùng (Full-stack Backend, kiểu Zalo).
 * Áp dụng bình đẳng cho mọi vai trò (CUSTOMER, STAFF, ADMIN):
 *  1) Chặn tin nhắn & tạm khóa gửi (cooldown 15s) đối với RIÊNG NGƯỜI GỬI theo cặp (conversationId, senderKey).
 *  2) Nhóm (grp_/group_): KHÔNG BAO GIỜ tự đẩy cả nhóm vào tab Spam của bất kỳ ai.
 *  3) Chat 1-1 (dm_A__B): chỉ gắn Spam cho phía NGƯỜI NHẬN (không đẩy người nhận vào tab Spam của người gửi).
 *  4) Hỗ trợ (support_<custKey>): khách spam -> gắn Spam cho đội CSKH (__SUPPORT_STAFF__);
 *     nhân viên/admin spam -> gắn Spam cho riêng khách (<custKey>).
 *  5) Đánh dấu / khôi phục Spam thủ công lưu riêng theo từng ownerKey; người gửi không thể tự gỡ cooldown bằng unspam.
 */
@Service
public class SpamDetectionService {

    public static final String CODE_SPAM_BLOCKED = "SPAM_BLOCKED";
    public static final String SCOPE_SUPPORT_STAFF = "__SUPPORT_STAFF__";

    private static final long FLOOD_WINDOW_MS = 10_000L;
    private static final int FLOOD_THRESHOLD = 5;
    private static final long DUPLICATE_WINDOW_MS = 30_000L;
    private static final int DUPLICATE_THRESHOLD = 3;
    private static final long COOLDOWN_MS = 15_000L;

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern URL_PATTERN = Pattern.compile("(?i)(https?://\\S+|www\\.\\S+|t\\.me/\\S+|bit\\.ly/\\S+|tinyurl\\.com/\\S+|zalo\\.me/\\S+)");
    private static final Pattern GARBAGE_REPEAT_PATTERN = Pattern.compile("(.)\\1{14,}");

    private static final List<String> PROMO_SPAM_PHRASES = List.of(
            "tai xiu", "ca do", "no hu", "nha cai", "choi bai doi thuong", "slot game",
            "vay tien nhanh", "vay von khong the chap", "viec nhe luong cao", "tuyen ctv tai nha",
            "tang 100k", "tang code", "nhan loc mien phi", "kiem tien online tai nha",
            "mua ban follow", "tang like gia re", "quang cao gia re", "inbox zalo nhan qua"
    );

    public record SpamCheckResult(
            boolean blocked,
            boolean newlyMovedToSpam,
            boolean conversationInSpam,
            String code,
            String reason,
            String userMessage,
            int retryAfterSeconds,
            int spamScore,
            List<String> recipientSpamOwnerKeys
    ) {
        public static SpamCheckResult clean(boolean currentlySpam, String existingReason) {
            return new SpamCheckResult(false, false, currentlySpam, "OK",
                    existingReason != null ? existingReason : "", "", 0, 0, List.of());
        }
    }

    public record SpamRecord(
            String ownerKey,
            String conversationId,
            boolean spam,
            String reason,
            int spamScore,
            long markedAtEpochMs,
            String markedBy
    ) {
        public SpamRecord(
                String conversationId,
                boolean spam,
                String reason,
                int spamScore,
                long markedAtEpochMs,
                String markedBy
        ) {
            this("", conversationId, spam, reason, spamScore, markedAtEpochMs, markedBy);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("ownerKey", ownerKey != null ? ownerKey : "");
            map.put("conversationId", conversationId);
            map.put("spam", spam);
            map.put("reason", reason != null ? reason : "");
            map.put("spamScore", spamScore);
            map.put("markedAt", markedAtEpochMs);
            map.put("markedBy", markedBy != null ? markedBy : "SYSTEM_ANTI_SPAM");
            return map;
        }
    }

    private record MessageSample(long timestampMs, String normalizedText) {}

    private final ConcurrentHashMap<String, Deque<MessageSample>> recentSamples = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> cooldownUntilMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> lastBlockReasonMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SpamRecord> spamRegistry = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private MlClassifierClient mlClassifierClient;

    public void setMlClassifierClient(MlClassifierClient mlClassifierClient) {
        this.mlClassifierClient = mlClassifierClient;
    }

    public static String normalizeOwnerKey(String ownerKey) {
        if (ownerKey == null || ownerKey.isBlank()) return "";
        if (SCOPE_SUPPORT_STAFF.equals(ownerKey.trim())) return SCOPE_SUPPORT_STAFF;
        return ApiSessionManager.normalizeAccountKey(ownerKey);
    }

    private static String registryKey(String ownerKey, String conversationId) {
        return normalizeOwnerKey(ownerKey) + "::" + (conversationId == null ? "" : conversationId.trim());
    }

    /**
     * Xác định danh sách chủ sở hữu Mục Spam (phía NGƯỜI NHẬN) khi phát hiện người gửi spam.
     * - Nhóm: trả rỗng (không bao giờ tự đẩy cả nhóm vào tab Spam).
     * - DM 1-1: trả khóa của người còn lại (không phải người gửi).
     * - Support: khách spam -> __SUPPORT_STAFF__; nhân viên/admin spam -> custKey.
     */
    public static List<String> resolveRecipientSpamOwnerKeys(
            String conversationId,
            Set<String> senderKeys,
            UserRole senderRole
    ) {
        if (conversationId == null || conversationId.isBlank()) {
            return List.of();
        }
        String conv = conversationId.trim();
        Set<String> normalizedSenders = normalizeKeySet(senderKeys);

        if (conv.startsWith("grp_") || conv.startsWith("group_")) {
            return List.of();
        }

        if (conv.startsWith("dm_")) {
            String rest = conv.substring(3);
            int sep = rest.indexOf("__");
            if (sep <= 0 || sep + 2 >= rest.length()) {
                return List.of();
            }
            String partA = ApiSessionManager.normalizeAccountKey(rest.substring(0, sep));
            String partB = ApiSessionManager.normalizeAccountKey(rest.substring(sep + 2));
            boolean senderIsA = normalizedSenders.contains(partA);
            boolean senderIsB = normalizedSenders.contains(partB);
            if (senderIsA && !senderIsB) return List.of(partB);
            if (senderIsB && !senderIsA) return List.of(partA);
            return List.of();
        }

        if (conv.startsWith("support_")) {
            if (senderRole == UserRole.CUSTOMER) {
                return List.of(SCOPE_SUPPORT_STAFF);
            }
            String custKey = ApiSessionManager.normalizeAccountKey(conv.substring("support_".length()));
            if (!custKey.isBlank() && !normalizedSenders.contains(custKey)) {
                return List.of(custKey);
            }
            return List.of();
        }

        return List.of();
    }

    private static Set<String> normalizeKeySet(Set<String> rawKeys) {
        if (rawKeys == null || rawKeys.isEmpty()) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (String k : rawKeys) {
            if (k != null && !k.isBlank()) {
                out.add(ApiSessionManager.normalizeAccountKey(k));
            }
        }
        return out;
    }

    /**
     * Đánh giá tin nhắn gửi đi có phải spam hay không.
     * Áp dụng bình đẳng cho mọi vai trò (CUSTOMER, STAFF, ADMIN).
     */
    // Chấm điểm spam theo tốc độ gửi, lặp nội dung, link rác và Python ML để cô lập theo từng tài khoản
    public SpamCheckResult evaluateIncomingMessage(
            String conversationId,
            String senderId,
            UserRole senderRole,
            String content
    ) {
        return evaluateIncomingMessageAt(conversationId, senderId, senderRole, content, System.currentTimeMillis());
    }

    public SpamCheckResult evaluateIncomingMessage(
            String conversationId,
            String senderId,
            Set<String> senderCandidateKeys,
            UserRole senderRole,
            String content
    ) {
        return evaluateIncomingMessageAt(
                conversationId, senderId, senderCandidateKeys, senderRole, content, System.currentTimeMillis());
    }

    public SpamCheckResult evaluateIncomingMessageAt(
            String conversationId,
            String senderId,
            UserRole senderRole,
            String content,
            long nowMs
    ) {
        Set<String> fallbackKeys = (senderId == null || senderId.isBlank())
                ? Set.of()
                : Set.of(ApiSessionManager.normalizeAccountKey(senderId));
        return evaluateIncomingMessageAt(conversationId, senderId, fallbackKeys, senderRole, content, nowMs);
    }

    public SpamCheckResult evaluateIncomingMessageAt(
            String conversationId,
            String senderId,
            Set<String> senderCandidateKeys,
            UserRole senderRole,
            String content,
            long nowMs
    ) {
        if (conversationId == null || conversationId.isBlank()) {
            return SpamCheckResult.clean(false, "");
        }

        Set<String> effectiveSenderKeys = new LinkedHashSet<>(normalizeKeySet(senderCandidateKeys));
        if (senderId != null && !senderId.isBlank()) {
            effectiveSenderKeys.add(ApiSessionManager.normalizeAccountKey(senderId));
        }
        String senderKey = (senderId == null || senderId.isBlank())
                ? "anon"
                : ApiSessionManager.normalizeAccountKey(senderId);
        String trackerKey = conversationId.trim() + "::" + senderKey;

        // 1. Kiểm tra nếu chính người gửi đang trong thời gian cooldown chặn spam
        Long cooldownUntil = cooldownUntilMap.get(trackerKey);
        if (cooldownUntil != null && nowMs < cooldownUntil) {
            int remainingSec = (int) Math.max(1L, (cooldownUntil - nowMs + 999L) / 1000L);
            String reason = lastBlockReasonMap.getOrDefault(trackerKey, "Gửi tin nhắn quá nhanh (Spam)");
            return new SpamCheckResult(
                    true,
                    false,
                    false,
                    CODE_SPAM_BLOCKED,
                    reason,
                    "Hệ thống tạm khóa gửi tin do phát hiện hành vi spam (" + reason + "). Vui lòng thử lại sau " + remainingSec + " giây.",
                    remainingSec,
                    90,
                    List.of()
            );
        }

        String rawText = content == null ? "" : content.trim();
        String normalizedText = normalizeForSpam(rawText);

        // 2. Kiểm tra nội dung quảng cáo / cờ bạc / link rác / ký tự lặp vô nghĩa
        String contentSpamReason = detectContentSpamReason(rawText, normalizedText);
        if (contentSpamReason != null) {
            return blockAndNotifyRecipients(
                    conversationId.trim(),
                    trackerKey,
                    effectiveSenderKeys,
                    senderRole,
                    contentSpamReason,
                    95,
                    "SYSTEM_ANTI_SPAM",
                    "Tin nhắn bị chặn do hệ thống nhận diện là nội dung Spam (" + contentSpamReason + "). Tạm khóa gửi trong 15 giây.",
                    nowMs
            );
        }

        // 2b. Nếu luật cứng Java chưa bắt, tham khảo microservice ML (TF-IDF + LogisticRegression) khi đang bật
        if (mlClassifierClient != null && rawText.length() >= 8) {
            var mlOpt = mlClassifierClient.predictSpam(rawText);
            if (mlOpt.isPresent()) {
                var pred = mlOpt.get();
                if (pred.isSpam() && pred.confidence() >= 0.80) {
                    int score = (int) Math.min(99, Math.max(80, Math.round(pred.confidence() * 100.0)));
                    String mlReason = "ML TF-IDF phát hiện tin rác (" + score + "%)";
                    return blockAndNotifyRecipients(
                            conversationId.trim(),
                            trackerKey,
                            effectiveSenderKeys,
                            senderRole,
                            mlReason,
                            score,
                            "ML_TFIDF_ANTI_SPAM",
                            "Tin nhắn bị chặn do mô hình phân loại nhận diện là Spam (" + mlReason + "). Tạm khóa gửi trong 15 giây.",
                            nowMs
                    );
                }
            }
        }

        // 3. Kiểm tra tốc độ gửi (Flood) và lặp nội dung (Duplicate)
        Deque<MessageSample> history = recentSamples.computeIfAbsent(trackerKey, k -> new ArrayDeque<>());
        synchronized (history) {
            long cutoff = nowMs - DUPLICATE_WINDOW_MS;
            while (!history.isEmpty() && history.peekFirst().timestampMs() < cutoff) {
                history.pollFirst();
            }

            history.addLast(new MessageSample(nowMs, normalizedText));

            int countInFloodWindow = 0;
            int duplicateCount = 0;
            for (MessageSample sample : history) {
                if (nowMs - sample.timestampMs() <= FLOOD_WINDOW_MS) {
                    countInFloodWindow++;
                }
                if (!normalizedText.isBlank() && normalizedText.equals(sample.normalizedText())) {
                    duplicateCount++;
                }
            }

            if (countInFloodWindow >= FLOOD_THRESHOLD) {
                String reason = "Gửi dồn dập " + countInFloodWindow + " tin trong 10 giây";
                return blockAndNotifyRecipients(
                        conversationId.trim(),
                        trackerKey,
                        effectiveSenderKeys,
                        senderRole,
                        reason,
                        85,
                        "SYSTEM_ANTI_SPAM",
                        "Bạn đang gửi tin nhắn quá nhanh (" + reason + "). Hệ thống tạm khóa gửi trong 15 giây.",
                        nowMs
                );
            }

            if (duplicateCount >= DUPLICATE_THRESHOLD) {
                String reason = "Lặp lại cùng một nội dung " + duplicateCount + " lần liên tiếp";
                return blockAndNotifyRecipients(
                        conversationId.trim(),
                        trackerKey,
                        effectiveSenderKeys,
                        senderRole,
                        reason,
                        80,
                        "SYSTEM_ANTI_SPAM",
                        "Tin nhắn bị chặn do lặp lại cùng một nội dung quá nhiều lần. Hệ thống tạm khóa gửi trong 15 giây.",
                        nowMs
                );
            }
        }

        return SpamCheckResult.clean(false, "");
    }

    private SpamCheckResult blockAndNotifyRecipients(
            String conversationId,
            String trackerKey,
            Set<String> senderKeys,
            UserRole senderRole,
            String reason,
            int score,
            String markedBy,
            String userMessage,
            long nowMs
    ) {
        lastBlockReasonMap.put(trackerKey, reason);
        cooldownUntilMap.put(trackerKey, nowMs + COOLDOWN_MS);
        List<String> targetOwners = resolveRecipientSpamOwnerKeys(conversationId, senderKeys, senderRole);
        boolean anyNewlyMarked = false;
        for (String ownerKey : targetOwners) {
            if (markInternal(ownerKey, conversationId, reason, score, markedBy, nowMs)) {
                anyNewlyMarked = true;
            }
        }
        return new SpamCheckResult(
                true,
                anyNewlyMarked,
                !targetOwners.isEmpty(),
                CODE_SPAM_BLOCKED,
                reason,
                userMessage,
                (int) (COOLDOWN_MS / 1000L),
                score,
                targetOwners
        );
    }

    private String detectContentSpamReason(String rawText, String normalizedText) {
        if (rawText.isBlank()) return null;

        if (GARBAGE_REPEAT_PATTERN.matcher(rawText).find()) {
            return "Chuỗi ký tự lặp vô nghĩa";
        }

        for (String phrase : PROMO_SPAM_PHRASES) {
            if (normalizedText.contains(phrase)) {
                return "Nội dung quảng cáo / rác (" + phrase + ")";
            }
        }

        Matcher urlMatcher = URL_PATTERN.matcher(rawText);
        int urlCount = 0;
        boolean hasShortLink = false;
        while (urlMatcher.find()) {
            urlCount++;
            String matched = urlMatcher.group().toLowerCase(Locale.ROOT);
            if (matched.contains("t.me/") || matched.contains("bit.ly/") || matched.contains("tinyurl.com/")) {
                hasShortLink = true;
            }
        }
        if (urlCount >= 2) {
            return "Chứa nhiều đường dẫn quảng cáo/spam";
        }
        if (hasShortLink && (normalizedText.contains("nhan qua") || normalizedText.contains("mien phi")
                || normalizedText.contains("click") || normalizedText.contains("dang ky")
                || normalizedText.contains("khuyen mai") || normalizedText.contains("link"))) {
            return "Đường dẫn rút gọn nghi ngờ spam";
        }

        return null;
    }

    private boolean markInternal(
            String ownerKey,
            String conversationId,
            String reason,
            int score,
            String markedBy,
            long nowMs
    ) {
        String rKey = registryKey(ownerKey, conversationId);
        SpamRecord prev = spamRegistry.get(rKey);
        boolean newlyMarked = prev == null || !prev.spam();
        spamRegistry.put(rKey, new SpamRecord(normalizeOwnerKey(ownerKey), conversationId, true, reason, score, nowMs, markedBy));
        return newlyMarked;
    }

    public SpamRecord markConversationSpamForUser(String ownerKey, String conversationId, String reason, String markedBy) {
        String normOwner = normalizeOwnerKey(ownerKey);
        String effectiveReason = (reason == null || reason.isBlank()) ? "Đánh dấu thủ công" : reason.trim();
        String actor = (markedBy == null || markedBy.isBlank()) ? "USER" : markedBy.trim();
        SpamRecord record = new SpamRecord(normOwner, conversationId, true, effectiveReason, 100, System.currentTimeMillis(), actor);
        spamRegistry.put(registryKey(normOwner, conversationId), record);
        return record;
    }

    public SpamRecord unmarkConversationSpamForUser(
            String ownerKey,
            Set<String> actorKeys,
            String conversationId,
            String unmarkedBy
    ) {
        String normOwner = normalizeOwnerKey(ownerKey);
        Set<String> normalizedActors = normalizeKeySet(actorKeys);
        spamRegistry.remove(registryKey(normOwner, conversationId));
        for (String key : normalizedActors) {
            spamRegistry.remove(registryKey(key, conversationId));
        }
        // Chỉ xóa cooldown / lịch sử spam của NGƯỜI KHÁC để tránh người gửi tự gỡ cooldown của chính mình
        String prefix = conversationId + "::";
        cooldownUntilMap.keySet().removeIf(k -> k.startsWith(prefix) && !normalizedActors.contains(k.substring(prefix.length())));
        recentSamples.keySet().removeIf(k -> k.startsWith(prefix) && !normalizedActors.contains(k.substring(prefix.length())));
        lastBlockReasonMap.keySet().removeIf(k -> k.startsWith(prefix) && !normalizedActors.contains(k.substring(prefix.length())));
        return new SpamRecord(
                normOwner,
                conversationId,
                false,
                "",
                0,
                System.currentTimeMillis(),
                unmarkedBy != null ? unmarkedBy : "USER"
        );
    }

    public SpamRecord markConversationSpam(String conversationId, String reason, String markedBy) {
        return markConversationSpamForUser(SCOPE_SUPPORT_STAFF, conversationId, reason, markedBy);
    }

    public SpamRecord unmarkConversationSpam(String conversationId, String unmarkedBy) {
        return unmarkConversationSpamForUser(SCOPE_SUPPORT_STAFF, Set.of(), conversationId, unmarkedBy);
    }

    public Optional<SpamRecord> getSpamRecordForOwner(String ownerKey, String conversationId) {
        if (ownerKey == null || ownerKey.isBlank() || conversationId == null || conversationId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(spamRegistry.get(registryKey(ownerKey, conversationId))).filter(SpamRecord::spam);
    }

    public Optional<SpamRecord> getSpamRecordForViewer(String conversationId, Set<String> viewerKeys, UserRole viewerRole) {
        if (conversationId == null || conversationId.isBlank()) return Optional.empty();
        for (String key : normalizeKeySet(viewerKeys)) {
            SpamRecord rec = spamRegistry.get(registryKey(key, conversationId));
            if (rec != null && rec.spam()) {
                return Optional.of(rec);
            }
        }
        boolean isStaffOrAdmin = viewerRole == UserRole.STAFF || viewerRole == UserRole.ADMIN;
        if (isStaffOrAdmin && conversationId.trim().startsWith("support_")) {
            SpamRecord staffRec = spamRegistry.get(registryKey(SCOPE_SUPPORT_STAFF, conversationId));
            if (staffRec != null && staffRec.spam()) {
                return Optional.of(staffRec);
            }
        }
        return Optional.empty();
    }

    public boolean isConversationSpamForViewer(String conversationId, Set<String> viewerKeys, UserRole viewerRole) {
        return getSpamRecordForViewer(conversationId, viewerKeys, viewerRole).isPresent();
    }

    public List<SpamRecord> getSpamRecordsForViewer(Set<String> viewerKeys, UserRole viewerRole) {
        Set<String> normalizedViewers = normalizeKeySet(viewerKeys);
        boolean isStaffOrAdmin = viewerRole == UserRole.STAFF || viewerRole == UserRole.ADMIN;
        Map<String, SpamRecord> byConv = new LinkedHashMap<>();
        List<SpamRecord> matching = spamRegistry.values().stream()
                .filter(SpamRecord::spam)
                .filter(r -> normalizedViewers.contains(normalizeOwnerKey(r.ownerKey()))
                        || (isStaffOrAdmin
                        && SCOPE_SUPPORT_STAFF.equals(r.ownerKey())
                        && r.conversationId() != null
                        && r.conversationId().startsWith("support_")))
                .sorted(Comparator.comparingLong(SpamRecord::markedAtEpochMs).reversed())
                .toList();
        for (SpamRecord rec : matching) {
            byConv.putIfAbsent(rec.conversationId(), rec);
        }
        return new ArrayList<>(byConv.values());
    }

    public boolean isConversationSpam(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return false;
        String suffix = "::" + conversationId.trim();
        return spamRegistry.entrySet().stream()
                .anyMatch(e -> e.getKey().endsWith(suffix) && e.getValue().spam());
    }

    public Optional<SpamRecord> getSpamRecord(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return Optional.empty();
        String suffix = "::" + conversationId.trim();
        return spamRegistry.entrySet().stream()
                .filter(e -> e.getKey().endsWith(suffix) && e.getValue().spam())
                .map(Map.Entry::getValue)
                .findFirst();
    }

    public List<SpamRecord> getAllSpamRecords() {
        return spamRegistry.values().stream()
                .filter(SpamRecord::spam)
                .sorted(Comparator.comparingLong(SpamRecord::markedAtEpochMs).reversed())
                .toList();
    }

    public void hydrateFromUserSpamRows(List<ConversationRepository.UserSpamRow> rows) {
        if (rows == null) return;
        for (ConversationRepository.UserSpamRow row : rows) {
            if (row != null && row.spam() && row.ownerKey() != null && !row.ownerKey().isBlank()
                    && row.conversationId() != null && !row.conversationId().isBlank()) {
                String normOwner = normalizeOwnerKey(row.ownerKey());
                spamRegistry.putIfAbsent(registryKey(normOwner, row.conversationId()), new SpamRecord(
                        normOwner,
                        row.conversationId(),
                        true,
                        row.reason() != null ? row.reason() : "Đã đánh dấu Spam",
                        row.spamScore(),
                        row.markedAtEpochMs() > 0 ? row.markedAtEpochMs() : System.currentTimeMillis(),
                        row.markedBy() != null ? row.markedBy() : "SYSTEM_ANTI_SPAM"
                ));
            }
        }
    }

    public void hydrateFromConversations(List<ConversationDocument> conversations) {
        if (conversations == null) return;
        for (ConversationDocument conv : conversations) {
            if (conv != null && conv.getId() != null && conv.isSpam() && conv.getId().startsWith("support_")) {
                spamRegistry.putIfAbsent(registryKey(SCOPE_SUPPORT_STAFF, conv.getId()), new SpamRecord(
                        SCOPE_SUPPORT_STAFF,
                        conv.getId(),
                        true,
                        conv.getSpamReason() != null ? conv.getSpamReason() : "Đã đánh dấu Spam",
                        conv.getSpamScore(),
                        conv.getSpamMarkedAt() != null ? conv.getSpamMarkedAt().toEpochMilli() : System.currentTimeMillis(),
                        conv.getSpamMarkedBy() != null ? conv.getSpamMarkedBy() : "SYSTEM_ANTI_SPAM"
                ));
            }
        }
    }

    private String normalizeForSpam(String input) {
        if (input == null || input.isBlank()) return "";
        String lower = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replace('đ', 'd')
                .replace('Đ', 'd');
        return COMBINING_MARKS.matcher(lower).replaceAll("")
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }
}
