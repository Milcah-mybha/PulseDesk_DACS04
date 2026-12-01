package com.pulsedesk.server.model;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * MongoDB Document lưu trữ tri thức tư vấn được kế thừa từ toàn bộ tư vấn viên trong tổ chức/công ty.
 * Hỗ trợ: Ẩn danh PII, Phân quyền PUBLIC_CUSTOMER / INTERNAL_ONLY, Phát hiện xung đột phiên bản (v1 -> v2),
 * Vector Embedding và vòng lặp phản hồi chất lượng (👍 / 👎).
 */
@Document(collection = "org_consultation_memory")
public class ConsultationMemoryDocument {

    @Id
    private String id;

    private String canonicalQuestion;

    private String verifiedAnswer;

    @Indexed
    private String category = "Tư vấn CSKH";

    private String department = "Tổ CSKH";

    @Indexed
    private List<String> tags = new ArrayList<>();

    @Indexed
    private String contributorId;

    private String contributorName;

    private String contributorRole;

    @Indexed
    private String sourceConversationId;

    private String sourceMessageId;

    @Indexed
    private String scope = "PUBLIC_CUSTOMER"; // PUBLIC_CUSTOMER | INTERNAL_ONLY

    @Indexed
    private String approvalStatus = "PENDING_REVIEW"; // PENDING_REVIEW | APPROVED | REJECTED | NEEDS_REVIEW | SUPERSEDED

    private int version = 1;

    private String supersedesMemoryId;

    private String conflictWithMemoryId;

    private double conflictSimilarity = 0.0;

    private List<Double> embeddingVector = new ArrayList<>();

    private int reuseCount = 0;

    private int helpfulCount = 0;

    private int unhelpfulCount = 0;

    private boolean piiRedacted = true;

    private String reviewedBy;

    private Instant reviewedAt;

    @CreatedDate
    private Instant createdAt = Instant.now();

    @LastModifiedDate
    private Instant updatedAt = Instant.now();

    public ConsultationMemoryDocument() {
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getCanonicalQuestion() { return canonicalQuestion; }
    public void setCanonicalQuestion(String canonicalQuestion) { this.canonicalQuestion = canonicalQuestion; }

    public String getVerifiedAnswer() { return verifiedAnswer; }
    public void setVerifiedAnswer(String verifiedAnswer) { this.verifiedAnswer = verifiedAnswer; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getDepartment() { return department; }
    public void setDepartment(String department) { this.department = department; }

    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) { this.tags = tags != null ? tags : new ArrayList<>(); }

    public String getContributorId() { return contributorId; }
    public void setContributorId(String contributorId) { this.contributorId = contributorId; }

    public String getContributorName() { return contributorName; }
    public void setContributorName(String contributorName) { this.contributorName = contributorName; }

    public String getContributorRole() { return contributorRole; }
    public void setContributorRole(String contributorRole) { this.contributorRole = contributorRole; }

    public String getSourceConversationId() { return sourceConversationId; }
    public void setSourceConversationId(String sourceConversationId) { this.sourceConversationId = sourceConversationId; }

    public String getSourceMessageId() { return sourceMessageId; }
    public void setSourceMessageId(String sourceMessageId) { this.sourceMessageId = sourceMessageId; }

    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }

    public String getApprovalStatus() { return approvalStatus; }
    public void setApprovalStatus(String approvalStatus) { this.approvalStatus = approvalStatus; }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }

    public String getSupersedesMemoryId() { return supersedesMemoryId; }
    public void setSupersedesMemoryId(String supersedesMemoryId) { this.supersedesMemoryId = supersedesMemoryId; }

    public String getConflictWithMemoryId() { return conflictWithMemoryId; }
    public void setConflictWithMemoryId(String conflictWithMemoryId) { this.conflictWithMemoryId = conflictWithMemoryId; }

    public double getConflictSimilarity() { return conflictSimilarity; }
    public void setConflictSimilarity(double conflictSimilarity) { this.conflictSimilarity = conflictSimilarity; }

    public List<Double> getEmbeddingVector() { return embeddingVector; }
    public void setEmbeddingVector(List<Double> embeddingVector) {
        this.embeddingVector = embeddingVector != null ? embeddingVector : new ArrayList<>();
    }

    public int getReuseCount() { return reuseCount; }
    public void setReuseCount(int reuseCount) { this.reuseCount = reuseCount; }

    public int getHelpfulCount() { return helpfulCount; }
    public void setHelpfulCount(int helpfulCount) { this.helpfulCount = helpfulCount; }

    public int getUnhelpfulCount() { return unhelpfulCount; }
    public void setUnhelpfulCount(int unhelpfulCount) { this.unhelpfulCount = unhelpfulCount; }

    public boolean isPiiRedacted() { return piiRedacted; }
    public void setPiiRedacted(boolean piiRedacted) { this.piiRedacted = piiRedacted; }

    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }

    public Instant getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Instant reviewedAt) { this.reviewedAt = reviewedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
