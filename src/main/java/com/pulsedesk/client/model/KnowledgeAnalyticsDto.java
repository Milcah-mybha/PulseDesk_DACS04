package com.pulsedesk.client.model;

import java.util.List;

public record KnowledgeAnalyticsDto(
        int totalMemories,
        int approvedMemories,
        int pendingReviewCount,
        int needsReviewCount,
        int supersededCount,
        int totalQueries,
        int autoAnsweredCount,
        int copilotAssistCount,
        int escalatedCount,
        double deflectionRatePercent,
        int helpfulFeedbackCount,
        int unhelpfulFeedbackCount,
        double satisfactionRatePercent,
        List<ContributorStat> topContributors,
        List<GapStat> knowledgeGaps
) {
    public record ContributorStat(String name, String role, int approvedCount, int totalReuses, int helpfulCount) {}
    public record GapStat(String question, int askCount, double avgConfidence, String lastAskedAt) {}
}
