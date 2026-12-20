package com.pulsedesk.server.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ChatbotQueryLogDocument;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ChatbotQueryLogRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SqliteDatabaseManager db;

    public ChatbotQueryLogRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public ChatbotQueryLogDocument save(ChatbotQueryLogDocument log) {
        if (log.getId() == null || log.getId().isBlank()) {
            log.setId("qlog_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        if (log.getCreatedAt() == null) log.setCreatedAt(Instant.now());

        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO chatbot_query_logs (
                    id, user_id, user_role, question, answer_preview, confidence_score,
                    routing_decision, matched_memory_ids_json, matched_kb_ids_json,
                    contributor_names_json, feedback, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    feedback = excluded.feedback,
                    answer_preview = excluded.answer_preview,
                    confidence_score = excluded.confidence_score,
                    routing_decision = excluded.routing_decision
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, log.getId());
                ps.setString(2, log.getUserId());
                ps.setString(3, log.getUserRole());
                ps.setString(4, log.getQuestion());
                ps.setString(5, log.getAnswerPreview());
                ps.setDouble(6, log.getConfidenceScore());
                ps.setString(7, log.getRoutingDecision());
                ps.setString(8, toJson(log.getMatchedMemoryIds()));
                ps.setString(9, toJson(log.getMatchedKbIds()));
                ps.setString(10, toJson(log.getContributorNames()));
                ps.setString(11, log.getFeedback());
                ps.setLong(12, log.getCreatedAt().toEpochMilli());
                ps.executeUpdate();
            }
            return log;
        });
    }

    public Optional<ChatbotQueryLogDocument> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM chatbot_query_logs WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<ChatbotQueryLogDocument> findAllByOrderByCreatedAtDesc() {
        return db.withReadConnection(conn -> {
            List<ChatbotQueryLogDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM chatbot_query_logs ORDER BY created_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    public List<ChatbotQueryLogDocument> findTop100ByOrderByCreatedAtDesc() {
        return db.withReadConnection(conn -> {
            List<ChatbotQueryLogDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM chatbot_query_logs ORDER BY created_at DESC LIMIT 100");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    private ChatbotQueryLogDocument mapRow(ResultSet rs) throws SQLException {
        ChatbotQueryLogDocument d = new ChatbotQueryLogDocument();
        d.setId(rs.getString("id"));
        d.setUserId(rs.getString("user_id"));
        d.setUserRole(rs.getString("user_role"));
        d.setQuestion(rs.getString("question"));
        d.setAnswerPreview(rs.getString("answer_preview"));
        d.setConfidenceScore(rs.getDouble("confidence_score"));
        d.setRoutingDecision(rs.getString("routing_decision"));
        d.setMatchedMemoryIds(fromJsonList(rs.getString("matched_memory_ids_json")));
        d.setMatchedKbIds(fromJsonList(rs.getString("matched_kb_ids_json")));
        d.setContributorNames(fromJsonList(rs.getString("contributor_names_json")));
        d.setFeedback(rs.getString("feedback"));
        long cAt = rs.getLong("created_at");
        if (!rs.wasNull()) d.setCreatedAt(Instant.ofEpochMilli(cAt));
        return d;
    }

    private static String toJson(List<String> list) {
        try {
            return MAPPER.writeValueAsString(list != null ? list : List.of());
        } catch (Exception ex) {
            return "[]";
        }
    }

    private static List<String> fromJsonList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }
}
