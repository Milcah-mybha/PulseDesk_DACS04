package com.pulsedesk.server.model;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * MongoDB Document ghi nhận nhật ký truy vấn Chatbot RAG (phục vụ đo lường Deflection Rate,
 * phát hiện Knowledge Gaps và vòng lặp đánh giá 👍 / 👎).
 */
@Document(collection = "chatbot_query_logs")
public class ChatbotQueryLogDocument {

    @Id
    private String id;

    @Indexed
    private String userId;

    private String userRole;

    private String question;

    private String answerPreview;

    private double confidenceScore = 0.0;

    @Indexed
    private String routingDecision = "AUTO_ANSWERED"; // AUTO_ANSWERED | COPILOT_ASSIST | ESCALATED_TO_HUMAN | SECURITY_BLOCKED

    private List<String> matchedMemoryIds = new ArrayList<>();

    private List<String> matchedKbIds = new ArrayList<>();

    private List<String> contributorNames = new ArrayList<>();

    private String feedback = "NONE"; // NONE | HELPFUL | UNHELPFUL

    @CreatedDate
    @Indexed
    private Instant createdAt = Instant.now();

    public ChatbotQueryLogDocument() {
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public String getUserRole() { return userRole; }
    public void setUserRole(String userRole) { this.userRole = userRole; }

    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }

    public String getAnswerPreview() { return answerPreview; }
    public void setAnswerPreview(String answerPreview) { this.answerPreview = answerPreview; }

    public double getConfidenceScore() { return confidenceScore; }
    public void setConfidenceScore(double confidenceScore) { this.confidenceScore = confidenceScore; }

    public String getRoutingDecision() { return routingDecision; }
    public void setRoutingDecision(String routingDecision) { this.routingDecision = routingDecision; }

    public List<String> getMatchedMemoryIds() { return matchedMemoryIds; }
    public void setMatchedMemoryIds(List<String> matchedMemoryIds) {
        this.matchedMemoryIds = matchedMemoryIds != null ? matchedMemoryIds : new ArrayList<>();
    }

    public List<String> getMatchedKbIds() { return matchedKbIds; }
    public void setMatchedKbIds(List<String> matchedKbIds) {
        this.matchedKbIds = matchedKbIds != null ? matchedKbIds : new ArrayList<>();
    }

    public List<String> getContributorNames() { return contributorNames; }
    public void setContributorNames(List<String> contributorNames) {
        this.contributorNames = contributorNames != null ? contributorNames : new ArrayList<>();
    }

    public String getFeedback() { return feedback; }
    public void setFeedback(String feedback) { this.feedback = feedback; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
