package com.pulsedesk.client.model;

public record ModerationReviewDto(
        String id,
        String messageId,
        String conversationId,
        String senderId,
        String content,
        String predictedLabel,
        double confidence,
        String modelSource,
        String reviewStatus,
        String reviewedBy,
        long createdAt
) {
    public boolean isPending() {
        return "PENDING".equalsIgnoreCase(reviewStatus);
    }

    public int confidencePercent() {
        return (int) Math.round(Math.max(0.0, Math.min(1.0, confidence)) * 100.0);
    }
}
