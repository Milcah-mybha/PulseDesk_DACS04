package com.pulsedesk.server.ai;

import com.pulsedesk.server.model.UserHabitProfileDocument;
import com.pulsedesk.server.repository.UserHabitProfileRepository;
import com.pulsedesk.server.security.ApiSessionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * Học thói quen cá nhân nhẹ nhàng ngay trên server (không gọi LLM):
 * - Chủ đề hay hỏi / tư vấn (tái sử dụng phân loại từ OrgKnowledgeInheritanceService)
 * - Câu mẫu / cụm từ thường gửi (đã ẩn danh PII)
 * - Cách xưng hô quen thuộc
 * - Khung giờ hoạt động thường xuyên (0..23)
 * Mỗi userId có 1 hồ sơ riêng biệt, hỗ trợ bật/tắt tự học và xóa từng mục hoặc toàn bộ.
 */
@Service
public class UserHabitLearningService {

    private static final Logger log = LoggerFactory.getLogger(UserHabitLearningService.class);
    private static final int MAX_TOPICS = 20;
    private static final int MAX_PHRASES = 40;
    private static final int MIN_PHRASE_LEN = 6;
    private static final int MAX_PHRASE_LEN = 160;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final UserHabitProfileRepository repository;

    public UserHabitLearningService(UserHabitProfileRepository repository) {
        this.repository = repository;
    }

    public UserHabitProfileDocument getOrCreateDefaultProfile(String rawUserId) {
        String key = ApiSessionManager.normalizeAccountKey(rawUserId);
        if (key.isBlank()) return new UserHabitProfileDocument("");
        return repository.findByUserId(key).orElseGet(() -> new UserHabitProfileDocument(key));
    }

    public void recordMessageAsync(String rawUserId, String rawText) {
        CompletableFuture.runAsync(() -> {
            try {
                recordMessage(rawUserId, rawText);
            } catch (Exception ex) {
                log.debug("Bỏ qua lỗi ghi nhận thói quen cá nhân: {}", ex.getMessage());
            }
        });
    }

    public synchronized UserHabitProfileDocument recordMessage(String rawUserId, String rawText) {
        return recordInternal(rawUserId, rawText, true);
    }

    public synchronized UserHabitProfileDocument recordTopicQuery(String rawUserId, String rawQuery) {
        return recordInternal(rawUserId, rawQuery, false);
    }

    private UserHabitProfileDocument recordInternal(String rawUserId, String rawText, boolean trackPhraseAndCount) {
        String key = ApiSessionManager.normalizeAccountKey(rawUserId);
        if (key.isBlank() || rawText == null) {
            return new UserHabitProfileDocument(key);
        }
        String trimmed = WHITESPACE.matcher(rawText.trim()).replaceAll(" ");
        if (trimmed.length() < 4 || trimmed.startsWith("/") || trimmed.startsWith("@AI")) {
            return getOrCreateDefaultProfile(key);
        }

        UserHabitProfileDocument profile = repository.findByUserId(key)
                .orElseGet(() -> new UserHabitProfileDocument(key));
        if (!profile.isLearningEnabled()) {
            return profile;
        }

        String redacted = PiiRedactor.redact(trimmed, null).redactedText().trim();
        String topic = OrgKnowledgeInheritanceService.inferCategory(redacted);
        if (topic != null && !topic.isBlank()) {
            profile.getTopicCounts().merge(topic, 1, Integer::sum);
            trimToTopEntries(profile.getTopicCounts(), MAX_TOPICS);
        }

        String hourKey = String.valueOf(LocalTime.now(ZoneId.systemDefault()).getHour());
        profile.getActiveHours().merge(hourKey, 1, Integer::sum);

        if (trackPhraseAndCount) {
            String detectedSalutation = detectSalutation(redacted);
            if (!detectedSalutation.isBlank()) {
                profile.setPreferredSalutation(detectedSalutation);
            }
            profile.setMessageCount(profile.getMessageCount() + 1);
            if (redacted.length() >= MIN_PHRASE_LEN && redacted.length() <= MAX_PHRASE_LEN) {
                profile.getPhraseCounts().merge(redacted, 1, Integer::sum);
                trimToTopEntries(profile.getPhraseCounts(), MAX_PHRASES);
            }
        }

        profile.setUpdatedAt(Instant.now());
        return repository.save(profile);
    }

    public synchronized UserHabitProfileDocument setLearningEnabled(String rawUserId, boolean enabled) {
        String key = ApiSessionManager.normalizeAccountKey(rawUserId);
        UserHabitProfileDocument profile = getOrCreateDefaultProfile(key);
        profile.setLearningEnabled(enabled);
        profile.setUpdatedAt(Instant.now());
        return repository.save(profile);
    }

    public synchronized UserHabitProfileDocument setPreferredSalutation(String rawUserId, String salutation) {
        String key = ApiSessionManager.normalizeAccountKey(rawUserId);
        UserHabitProfileDocument profile = getOrCreateDefaultProfile(key);
        String clean = salutation == null ? "" : salutation.replaceAll("\\s+", " ").trim();
        if (clean.length() > 40) {
            clean = clean.substring(0, 40).trim();
        }
        profile.setPreferredSalutation(clean);
        profile.setUpdatedAt(Instant.now());
        return repository.save(profile);
    }

    public synchronized UserHabitProfileDocument removeHabitItem(String rawUserId, String type, String value) {
        String key = ApiSessionManager.normalizeAccountKey(rawUserId);
        UserHabitProfileDocument profile = getOrCreateDefaultProfile(key);
        String normType = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        String cleanVal = value == null ? "" : value.trim();

        switch (normType) {
            case "all" -> {
                profile.setPreferredSalutation("");
                profile.getTopicCounts().clear();
                profile.getPhraseCounts().clear();
                profile.getActiveHours().clear();
                profile.setMessageCount(0);
            }
            case "topic" -> profile.getTopicCounts().remove(cleanVal);
            case "phrase" -> profile.getPhraseCounts().remove(cleanVal);
            case "salutation" -> profile.setPreferredSalutation("");
            case "hour" -> profile.getActiveHours().remove(cleanVal);
            default -> {
                return profile;
            }
        }
        profile.setUpdatedAt(Instant.now());
        return repository.save(profile);
    }

    public String buildPersonalizationHint(String rawUserId) {
        String key = ApiSessionManager.normalizeAccountKey(rawUserId);
        if (key.isBlank()) return "";
        Optional<UserHabitProfileDocument> opt = repository.findByUserId(key);
        if (opt.isEmpty()) return "";
        UserHabitProfileDocument p = opt.get();
        if (!p.isLearningEnabled() || (p.getMessageCount() < 2 && p.getTopicCounts().isEmpty())) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        if (!p.getPreferredSalutation().isBlank()) {
            parts.add("xưng hô quen thuộc: " + p.getPreferredSalutation());
        }
        List<String> topTopics = sortedTopKeys(p.getTopicCounts(), 3);
        if (!topTopics.isEmpty()) {
            parts.add("chủ đề thường quan tâm: " + String.join(", ", topTopics));
        }
        if (parts.isEmpty()) return "";
        return "Thói quen giao tiếp cá nhân của chính người hỏi (" + String.join("; ", parts) + ").";
    }

    public Map<String, Object> toResponseMap(UserHabitProfileDocument p) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", p.getUserId() != null ? p.getUserId() : "");
        out.put("learningEnabled", p.isLearningEnabled());
        out.put("preferredSalutation", p.getPreferredSalutation());
        out.put("messageCount", p.getMessageCount());
        out.put("topTopics", toSortedEntryList(p.getTopicCounts(), 8));
        out.put("topPhrases", toSortedEntryList(p.getPhraseCounts(), 10));
        out.put("activeHours", p.getActiveHours());
        out.put("peakHour", computePeakHour(p.getActiveHours()));
        out.put("updatedAt", p.getUpdatedAt() != null ? p.getUpdatedAt().toString() : "");
        return out;
    }

    static String detectSalutation(String text) {
        String lower = " " + text.toLowerCase(Locale.ROOT) + " ";
        if (lower.contains(" dạ ") && (lower.contains(" anh") || lower.contains(" chị") || lower.contains(" ạ"))) {
            return "Dạ / Anh-Chị";
        }
        if (lower.contains(" em ") && (lower.contains(" anh") || lower.contains(" chị"))) {
            return "Em / Anh-Chị";
        }
        if (lower.contains(" mình ") && lower.contains(" bạn ")) {
            return "Mình / Bạn";
        }
        if (lower.contains(" tôi ") && lower.contains(" bạn ")) {
            return "Tôi / Bạn";
        }
        return "";
    }

    private static int computePeakHour(Map<String, Integer> hours) {
        int bestHour = -1;
        int bestCount = 0;
        for (Map.Entry<String, Integer> e : hours.entrySet()) {
            try {
                int h = Integer.parseInt(e.getKey());
                int c = e.getValue() != null ? e.getValue() : 0;
                if (c > bestCount) {
                    bestCount = c;
                    bestHour = h;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return bestHour;
    }

    private static List<String> sortedTopKeys(Map<String, Integer> counts, int limit) {
        return counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
    }

    private static List<Map<String, Object>> toSortedEntryList(Map<String, Integer> counts, int limit) {
        return counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(limit)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("label", e.getKey());
                    m.put("count", e.getValue());
                    return m;
                })
                .toList();
    }

    private static void trimToTopEntries(Map<String, Integer> map, int maxSize) {
        if (map.size() <= maxSize) return;
        List<Map.Entry<String, Integer>> sorted = map.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(maxSize)
                .toList();
        map.clear();
        for (Map.Entry<String, Integer> e : sorted) {
            map.put(e.getKey(), e.getValue());
        }
    }
}
