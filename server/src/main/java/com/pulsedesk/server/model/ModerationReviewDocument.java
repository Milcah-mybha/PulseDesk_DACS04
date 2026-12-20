package com.pulsedesk.server.model;

import java.time.Instant;

/**
 * Model bản ghi cảnh báo/duyệt lại kiểm duyệt ngôn từ (bảng SQLite 'moderation_reviews').
 */
public class ModerationReviewDocument {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_CONFIRMED = "CONFIRMED_VIOLATION";
    public static final String STATUS_DISMISSED = "DISMISSED_FALSE_POSITIVE";

    private String id;
    private String messageId;
    private String conversationId;
    private String senderId;
    private String content;
    private String predictedLabel;
    private double confidence;
    private String modelSource;
    private String reviewStatus = STATUS_PENDING;
    private String reviewedBy = "";
    private Instant createdAt = Instant.now();

    public ModerationReviewDocument() {
    }

    public ModerationReviewDocument(
            String messageId,
            String conversationId,
            String senderId,
            String content,
            String predictedLabel,
            double confidence,
            String modelSource
    ) {
        this.messageId = messageId;
        this.conversationId = conversationId;
        this.senderId = senderId;
        this.content = content;
        this.predictedLabel = predictedLabel;
        this.confidence = confidence;
        this.modelSource = modelSource;
        this.reviewStatus = STATUS_PENDING;
        this.reviewedBy = "";
        this.createdAt = Instant.now();
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getMessageId() { return messageId; }
    public void setMessageId(String messageId) { this.messageId = messageId; }

    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }

    public String getSenderId() { return senderId; }
    public void setSenderId(String senderId) { this.senderId = senderId; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public String getPredictedLabel() { return predictedLabel; }
    public void setPredictedLabel(String predictedLabel) { this.predictedLabel = predictedLabel; }

    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }

    public String getModelSource() { return modelSource; }
    public void setModelSource(String modelSource) { this.modelSource = modelSource; }

    public String getReviewStatus() { return reviewStatus; }
    public void setReviewStatus(String reviewStatus) { this.reviewStatus = reviewStatus; }

    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
