package com.pulsedesk.server.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Model đại diện cho kho tài liệu tri thức (Knowledge Base) lưu trong bảng SQLite 'knowledge_base'.
 */
public class KnowledgeBaseDocument {

    private String id;

    private String title;

    private String content;

    private String source;
    private String category = "General";
    private String sourceUrl;
    private boolean internalOnly = false;

    private List<String> tags = new ArrayList<>();

    private List<Double> embeddingVector = new ArrayList<>();

    private int viewCount = 0;

    private int helpfulCount = 0;

    private Instant createdAt = Instant.now();

    private Instant updatedAt = Instant.now();

    public KnowledgeBaseDocument() {
    }

    public KnowledgeBaseDocument(String title, String content, String source, List<String> tags) {
        this.title = title;
        this.content = content;
        this.source = source;
        this.tags = tags != null ? tags : new ArrayList<>();
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    // Getters and Setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getSourceUrl() { return sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl; }

    public boolean isInternalOnly() { return internalOnly; }
    public void setInternalOnly(boolean internalOnly) { this.internalOnly = internalOnly; }

    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) { this.tags = tags; }

    public List<Double> getEmbeddingVector() { return embeddingVector; }
    public void setEmbeddingVector(List<Double> embeddingVector) { this.embeddingVector = embeddingVector; }

    public int getViewCount() { return viewCount; }
    public void setViewCount(int viewCount) { this.viewCount = viewCount; }

    public int getHelpfulCount() { return helpfulCount; }
    public void setHelpfulCount(int helpfulCount) { this.helpfulCount = helpfulCount; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
