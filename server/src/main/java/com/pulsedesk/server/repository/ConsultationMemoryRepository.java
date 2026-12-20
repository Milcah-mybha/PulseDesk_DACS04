package com.pulsedesk.server.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ConsultationMemoryDocument;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ConsultationMemoryRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SqliteDatabaseManager db;

    public ConsultationMemoryRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public ConsultationMemoryDocument save(ConsultationMemoryDocument doc) {
        if (doc.getId() == null || doc.getId().isBlank()) {
            doc.setId("mem_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        Instant now = Instant.now();
        if (doc.getCreatedAt() == null) doc.setCreatedAt(now);
        if (doc.getUpdatedAt() == null) doc.setUpdatedAt(now);

        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO consultation_memories (
                    id, canonical_question, verified_answer, category, department, tags_json,
                    contributor_id, contributor_name, contributor_role, source_conversation_id,
                    source_message_id, scope, owner_user_id, target_conversation_id, approval_status,
                    version, supersedes_memory_id, conflict_with_memory_id, conflict_similarity,
                    embedding_json, reuse_count, helpful_count, unhelpful_count, pii_redacted,
                    reviewed_by, reviewed_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    canonical_question = excluded.canonical_question,
                    verified_answer = excluded.verified_answer,
                    category = excluded.category,
                    department = excluded.department,
                    tags_json = excluded.tags_json,
                    scope = excluded.scope,
                    owner_user_id = excluded.owner_user_id,
                    target_conversation_id = excluded.target_conversation_id,
                    approval_status = excluded.approval_status,
                    version = excluded.version,
                    supersedes_memory_id = excluded.supersedes_memory_id,
                    conflict_with_memory_id = excluded.conflict_with_memory_id,
                    conflict_similarity = excluded.conflict_similarity,
                    embedding_json = excluded.embedding_json,
                    reuse_count = excluded.reuse_count,
                    helpful_count = excluded.helpful_count,
                    unhelpful_count = excluded.unhelpful_count,
                    pii_redacted = excluded.pii_redacted,
                    reviewed_by = excluded.reviewed_by,
                    reviewed_at = excluded.reviewed_at,
                    updated_at = excluded.updated_at
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, doc.getId());
                ps.setString(2, doc.getCanonicalQuestion());
                ps.setString(3, doc.getVerifiedAnswer());
                ps.setString(4, doc.getCategory());
                ps.setString(5, doc.getDepartment());
                ps.setString(6, toJson(doc.getTags()));
                ps.setString(7, doc.getContributorId());
                ps.setString(8, doc.getContributorName());
                ps.setString(9, doc.getContributorRole());
                ps.setString(10, doc.getSourceConversationId());
                ps.setString(11, doc.getSourceMessageId());
                ps.setString(12, doc.getScope());
                ps.setString(13, doc.getOwnerUserId());
                ps.setString(14, doc.getTargetConversationId());
                ps.setString(15, doc.getApprovalStatus());
                ps.setInt(16, doc.getVersion());
                ps.setString(17, doc.getSupersedesMemoryId());
                ps.setString(18, doc.getConflictWithMemoryId());
                ps.setDouble(19, doc.getConflictSimilarity());
                ps.setString(20, toJson(doc.getEmbeddingVector()));
                ps.setInt(21, doc.getReuseCount());
                ps.setInt(22, doc.getHelpfulCount());
                ps.setInt(23, doc.getUnhelpfulCount());
                ps.setInt(24, doc.isPiiRedacted() ? 1 : 0);
                ps.setString(25, doc.getReviewedBy());
                if (doc.getReviewedAt() == null) ps.setNull(26, Types.BIGINT);
                else ps.setLong(26, doc.getReviewedAt().toEpochMilli());
                ps.setLong(27, doc.getCreatedAt().toEpochMilli());
                ps.setLong(28, doc.getUpdatedAt().toEpochMilli());
                ps.executeUpdate();
            }
            return doc;
        });
    }

    public Optional<ConsultationMemoryDocument> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM consultation_memories WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<ConsultationMemoryDocument> findByApprovalStatusOrderByUpdatedAtDesc(String status) {
        return db.withReadConnection(conn -> {
            List<ConsultationMemoryDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM consultation_memories WHERE approval_status = ? ORDER BY updated_at DESC")) {
                ps.setString(1, status);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<ConsultationMemoryDocument> findAllByOrderByUpdatedAtDesc() {
        return db.withReadConnection(conn -> {
            List<ConsultationMemoryDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM consultation_memories ORDER BY updated_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    public List<ConsultationMemoryDocument> findBySourceConversationId(String convId) {
        return db.withReadConnection(conn -> {
            List<ConsultationMemoryDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM consultation_memories WHERE source_conversation_id = ?")) {
                ps.setString(1, convId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public void deleteById(String id) {
        if (id == null || id.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM consultation_memories WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            return null;
        });
    }

    private ConsultationMemoryDocument mapRow(ResultSet rs) throws SQLException {
        ConsultationMemoryDocument d = new ConsultationMemoryDocument();
        d.setId(rs.getString("id"));
        d.setCanonicalQuestion(rs.getString("canonical_question"));
        d.setVerifiedAnswer(rs.getString("verified_answer"));
        d.setCategory(rs.getString("category"));
        d.setDepartment(rs.getString("department"));
        d.setTags(fromJsonStringList(rs.getString("tags_json")));
        d.setContributorId(rs.getString("contributor_id"));
        d.setContributorName(rs.getString("contributor_name"));
        d.setContributorRole(rs.getString("contributor_role"));
        d.setSourceConversationId(rs.getString("source_conversation_id"));
        d.setSourceMessageId(rs.getString("source_message_id"));
        d.setScope(rs.getString("scope"));
        d.setOwnerUserId(rs.getString("owner_user_id"));
        d.setTargetConversationId(rs.getString("target_conversation_id"));
        d.setApprovalStatus(rs.getString("approval_status"));
        d.setVersion(rs.getInt("version"));
        d.setSupersedesMemoryId(rs.getString("supersedes_memory_id"));
        d.setConflictWithMemoryId(rs.getString("conflict_with_memory_id"));
        d.setConflictSimilarity(rs.getDouble("conflict_similarity"));
        d.setEmbeddingVector(fromJsonDoubleList(rs.getString("embedding_json")));
        d.setReuseCount(rs.getInt("reuse_count"));
        d.setHelpfulCount(rs.getInt("helpful_count"));
        d.setUnhelpfulCount(rs.getInt("unhelpful_count"));
        d.setPiiRedacted(rs.getInt("pii_redacted") != 0);
        d.setReviewedBy(rs.getString("reviewed_by"));
        long revAt = rs.getLong("reviewed_at");
        if (!rs.wasNull()) d.setReviewedAt(Instant.ofEpochMilli(revAt));
        long cAt = rs.getLong("created_at");
        if (!rs.wasNull()) d.setCreatedAt(Instant.ofEpochMilli(cAt));
        long uAt = rs.getLong("updated_at");
        if (!rs.wasNull()) d.setUpdatedAt(Instant.ofEpochMilli(uAt));
        return d;
    }

    private static String toJson(Object obj) {
        try {
            return MAPPER.writeValueAsString(obj != null ? obj : List.of());
        } catch (Exception ex) {
            return "[]";
        }
    }

    private static List<String> fromJsonStringList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }

    private static List<Double> fromJsonDoubleList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }
}
