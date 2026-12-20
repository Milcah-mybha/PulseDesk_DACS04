package com.pulsedesk.server.security;

import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.UserRole;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dịch vụ chống Spam & tự động phân loại hội thoại vào Mục Spam (Full-stack Backend).
 * Phát hiện:
 *  1) Flood / gửi dồn dập (>= 5 tin trong 10 giây)
 *  2) Lặp cùng một nội dung (>= 3 tin giống hệt nhau trong 30 giây)
 *  3) Tin rác quảng cáo / cờ bạc / link spam / chuỗi ký tự lặp vô nghĩa (>= 15 ký tự giống nhau)
 * Khi phát hiện spam: chặn tin nhắn (SPAM_BLOCKED) và tự động đưa hội thoại vào Mục Spam
 * để không làm nhiễu danh sách Hội thoại CSKH chính. Nhân viên/Admin có thể đánh dấu hoặc khôi phục thủ công.
 */
@Service
public class SpamDetectionService {

    public static final String CODE_SPAM_BLOCKED = "SPAM_BLOCKED";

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
            int spamScore
    ) {
        public static SpamCheckResult clean(boolean currentlySpam, String existingReason) {
            return new SpamCheckResult(false, false, currentlySpam, "OK",
                    existingReason != null ? existingReason : "", "", 0, 0);
        }
    }

    public record SpamRecord(
            String conversationId,
            boolean spam,
            String reason,
            int spamScore,
            long markedAtEpochMs,
            String markedBy
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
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
    private final ConcurrentHashMap<String, SpamRecord> spamRegistry = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private MlClassifierClient mlClassifierClient;

    public void setMlClassifierClient(MlClassifierClient mlClassifierClient) {
        this.mlClassifierClient = mlClassifierClient;
    }

    /**
     * Đánh giá tin nhắn gửi đi có phải spam hay không.
     * Chỉ áp dụng chống spam tự động cho Khách hàng (CUSTOMER) để không cản trở nhân viên CSKH.
     */
    public SpamCheckResult evaluateIncomingMessage(
            String conversationId,
            String senderId,
            UserRole senderRole,
            String content
    ) {
        return evaluateIncomingMessageAt(conversationId, senderId, senderRole, content, System.currentTimeMillis());
    }

    public SpamCheckResult evaluateIncomingMessageAt(
            String conversationId,
            String senderId,
            UserRole senderRole,
            String content,
            long nowMs
    ) {
        if (conversationId == null || conversationId.isBlank()) {
            return SpamCheckResult.clean(false, "");
        }
        SpamRecord existingSpam = spamRegistry.get(conversationId);
        boolean alreadySpam = existingSpam != null && existingSpam.spam();

        // Nhân viên / Quản trị không bị hệ thống chống spam tự động chặn
        if (senderRole == UserRole.STAFF || senderRole == UserRole.ADMIN) {
            return SpamCheckResult.clean(alreadySpam, existingSpam != null ? existingSpam.reason() : "");
        }

        String trackerKey = conversationId + "::" + (senderId == null ? "anon" : senderId.trim().toLowerCase(Locale.ROOT));

        // 1. Kiểm tra nếu người gửi đang trong thời gian cooldown chặn spam
        Long cooldownUntil = cooldownUntilMap.get(trackerKey);
        if (cooldownUntil != null && nowMs < cooldownUntil) {
            int remainingSec = (int) Math.max(1L, (cooldownUntil - nowMs + 999L) / 1000L);
            String reason = existingSpam != null && !existingSpam.reason().isBlank()
                    ? existingSpam.reason()
                    : "Gửi tin nhắn quá nhanh (Spam)";
            return new SpamCheckResult(
                    true,
                    false,
                    true,
                    CODE_SPAM_BLOCKED,
                    reason,
                    "Hệ thống tạm chặn gửi tin do phát hiện hành vi spam (" + reason + "). Vui lòng thử lại sau " + remainingSec + " giây.",
                    remainingSec,
                    existingSpam != null ? existingSpam.spamScore() : 90
            );
        }

        String rawText = content == null ? "" : content.trim();
        String normalizedText = normalizeForSpam(rawText);

        // 2. Kiểm tra nội dung quảng cáo / cờ bạc / link rác / ký tự lặp vô nghĩa
        String contentSpamReason = detectContentSpamReason(rawText, normalizedText);
        if (contentSpamReason != null) {
            boolean newlyMarked = markInternal(conversationId, contentSpamReason, 95, "SYSTEM_ANTI_SPAM", nowMs);
            cooldownUntilMap.put(trackerKey, nowMs + COOLDOWN_MS);
            return new SpamCheckResult(
                    true,
                    newlyMarked,
                    true,
                    CODE_SPAM_BLOCKED,
                    contentSpamReason,
                    "Tin nhắn bị chặn do hệ thống nhận diện là Spam (" + contentSpamReason + "). Hội thoại đã được chuyển vào mục Spam.",
                    (int) (COOLDOWN_MS / 1000L),
                    95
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
                    boolean newlyMarked = markInternal(conversationId, mlReason, score, "ML_TFIDF_ANTI_SPAM", nowMs);
                    cooldownUntilMap.put(trackerKey, nowMs + COOLDOWN_MS);
                    return new SpamCheckResult(
                            true,
                            newlyMarked,
                            true,
                            CODE_SPAM_BLOCKED,
                            mlReason,
                            "Tin nhắn bị chặn do mô hình phân loại nhận diện là Spam (" + mlReason + "). Hội thoại đã được chuyển vào mục Spam.",
                            (int) (COOLDOWN_MS / 1000L),
                            score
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
                boolean newlyMarked = markInternal(conversationId, reason, 85, "SYSTEM_ANTI_SPAM", nowMs);
                cooldownUntilMap.put(trackerKey, nowMs + COOLDOWN_MS);
                return new SpamCheckResult(
                        true,
                        newlyMarked,
                        true,
                        CODE_SPAM_BLOCKED,
                        reason,
                        "Bạn đang gửi tin nhắn quá nhanh (" + reason + "). Hệ thống tạm chặn 15 giây và chuyển hội thoại vào mục Spam.",
                        (int) (COOLDOWN_MS / 1000L),
                        85
                );
            }

            if (duplicateCount >= DUPLICATE_THRESHOLD) {
                String reason = "Lặp lại cùng một nội dung " + duplicateCount + " lần liên tiếp";
                boolean newlyMarked = markInternal(conversationId, reason, 80, "SYSTEM_ANTI_SPAM", nowMs);
                cooldownUntilMap.put(trackerKey, nowMs + COOLDOWN_MS);
                return new SpamCheckResult(
                        true,
                        newlyMarked,
                        true,
                        CODE_SPAM_BLOCKED,
                        reason,
                        "Tin nhắn bị chặn do lặp lại cùng một nội dung quá nhiều lần. Hội thoại đã được chuyển vào mục Spam.",
                        (int) (COOLDOWN_MS / 1000L),
                        80
                );
            }
        }

        return SpamCheckResult.clean(alreadySpam, existingSpam != null ? existingSpam.reason() : "");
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

    private boolean markInternal(String conversationId, String reason, int score, String markedBy, long nowMs) {
        SpamRecord prev = spamRegistry.get(conversationId);
        boolean newlyMarked = prev == null || !prev.spam();
        spamRegistry.put(conversationId, new SpamRecord(conversationId, true, reason, score, nowMs, markedBy));
        return newlyMarked;
    }

    public SpamRecord markConversationSpam(String conversationId, String reason, String markedBy) {
        String effectiveReason = (reason == null || reason.isBlank()) ? "Nhân viên đánh dấu thủ công" : reason.trim();
        String actor = (markedBy == null || markedBy.isBlank()) ? "STAFF" : markedBy.trim();
        SpamRecord record = new SpamRecord(conversationId, true, effectiveReason, 100, System.currentTimeMillis(), actor);
        spamRegistry.put(conversationId, record);
        return record;
    }

    public SpamRecord unmarkConversationSpam(String conversationId, String unmarkedBy) {
        spamRegistry.remove(conversationId);
        // Xóa cooldown và lịch sử spam của hội thoại này để khách nhắn bình thường lại ngay
        String prefix = conversationId + "::";
        cooldownUntilMap.keySet().removeIf(k -> k.startsWith(prefix));
        recentSamples.keySet().removeIf(k -> k.startsWith(prefix));
        return new SpamRecord(
                conversationId,
                false,
                "",
                0,
                System.currentTimeMillis(),
                unmarkedBy != null ? unmarkedBy : "STAFF"
        );
    }

    public boolean isConversationSpam(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return false;
        SpamRecord rec = spamRegistry.get(conversationId);
        return rec != null && rec.spam();
    }

    public Optional<SpamRecord> getSpamRecord(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return Optional.empty();
        return Optional.ofNullable(spamRegistry.get(conversationId)).filter(SpamRecord::spam);
    }

    public List<SpamRecord> getAllSpamRecords() {
        return spamRegistry.values().stream()
                .filter(SpamRecord::spam)
                .sorted(Comparator.comparingLong(SpamRecord::markedAtEpochMs).reversed())
                .toList();
    }

    public void hydrateFromConversations(List<ConversationDocument> conversations) {
        if (conversations == null) return;
        for (ConversationDocument conv : conversations) {
            if (conv != null && conv.getId() != null && conv.isSpam()) {
                spamRegistry.putIfAbsent(conv.getId(), new SpamRecord(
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
        String stripped = COMBINING_MARKS.matcher(lower).replaceAll("")
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
        return stripped;
    }
}
