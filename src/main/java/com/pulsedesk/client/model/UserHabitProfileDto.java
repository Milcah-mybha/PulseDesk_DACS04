package com.pulsedesk.client.model;

import java.util.List;

public record UserHabitProfileDto(
        String userId,
        boolean learningEnabled,
        String preferredSalutation,
        int messageCount,
        int peakHour,
        List<HabitEntry> topTopics,
        List<HabitEntry> topPhrases,
        String updatedAt
) {
    public record HabitEntry(String label, int count) {}
}
