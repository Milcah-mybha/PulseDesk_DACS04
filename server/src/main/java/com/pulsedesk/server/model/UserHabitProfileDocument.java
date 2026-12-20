package com.pulsedesk.server.model;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Hồ sơ thói quen sử dụng và giao tiếp cá nhân của từng người dùng (bảng SQLite 'user_habit_profiles').
 * Chỉ thuộc về đúng userId, hỗ trợ bật/tắt tự học và xóa từng mục hoặc toàn bộ.
 */
public class UserHabitProfileDocument {

    private String userId;
    private boolean learningEnabled = true;
    private String preferredSalutation = "";
    private Map<String, Integer> topicCounts = new LinkedHashMap<>();
    private Map<String, Integer> phraseCounts = new LinkedHashMap<>();
    private Map<String, Integer> activeHours = new LinkedHashMap<>();
    private int messageCount = 0;
    private Instant updatedAt = Instant.now();

    public UserHabitProfileDocument() {
    }

    public UserHabitProfileDocument(String userId) {
        this.userId = userId;
        this.updatedAt = Instant.now();
    }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public boolean isLearningEnabled() { return learningEnabled; }
    public void setLearningEnabled(boolean learningEnabled) { this.learningEnabled = learningEnabled; }

    public String getPreferredSalutation() { return preferredSalutation != null ? preferredSalutation : ""; }
    public void setPreferredSalutation(String preferredSalutation) {
        this.preferredSalutation = preferredSalutation != null ? preferredSalutation : "";
    }

    public Map<String, Integer> getTopicCounts() {
        if (topicCounts == null) topicCounts = new LinkedHashMap<>();
        return topicCounts;
    }

    public void setTopicCounts(Map<String, Integer> topicCounts) {
        this.topicCounts = topicCounts != null ? new LinkedHashMap<>(topicCounts) : new LinkedHashMap<>();
    }

    public Map<String, Integer> getPhraseCounts() {
        if (phraseCounts == null) phraseCounts = new LinkedHashMap<>();
        return phraseCounts;
    }

    public void setPhraseCounts(Map<String, Integer> phraseCounts) {
        this.phraseCounts = phraseCounts != null ? new LinkedHashMap<>(phraseCounts) : new LinkedHashMap<>();
    }

    public Map<String, Integer> getActiveHours() {
        if (activeHours == null) activeHours = new LinkedHashMap<>();
        return activeHours;
    }

    public void setActiveHours(Map<String, Integer> activeHours) {
        this.activeHours = activeHours != null ? new LinkedHashMap<>(activeHours) : new LinkedHashMap<>();
    }

    public int getMessageCount() { return messageCount; }
    public void setMessageCount(int messageCount) { this.messageCount = messageCount; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
