package com.pulsedesk.server.repository;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ModerationReviewDocument;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ModerationReviewRepository {

    private final SqliteDatabaseManager db;

    public ModerationReviewRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public ModerationReviewDocument save(ModerationReviewDocument doc) {
        if (doc.getId() == null || doc.getId().isBlank()) {
            doc.setId("mod_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        if (doc.getCreatedAt() == null) {
            doc.setCreatedAt(Instant.now());
        }
        if (doc.getReviewStatus() == null || doc.getReviewStatus().isBlank()) {
            doc.setReviewStatus(ModerationReviewDocument.STATUS_PENDING);
        }
        String safeContent = doc.getContent() == null ? "" : doc.getContent();
        if (safeContent.length() > 1000) {
            safeContent = safeContent.substring(0, 1000);
            doc.setContent(safeContent);
        }

        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO moderation_reviews (
                    id, message_id, conversation_id, sender_id, content,
                    predicted_label, confidence, model_source, review_status,
                    reviewed_by, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    predicted_label = excluded.predicted_label,
                    confidence = excluded.confidence,
                    model_source = excluded.model_source,
                    review_status = excluded.review_status,
                    reviewed_by = excluded.reviewed_by
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, doc.getId());
                ps.setString(2, doc.getMessageId() != null ? doc.getMessageId() : "");
                ps.setString(3, doc.getConversationId() != null ? doc.getConversationId() : "");
                ps.setString(4, doc.getSenderId() != null ? doc.getSenderId() : "");
                ps.setString(5, doc.getContent() != null ? doc.getContent() : "");
                ps.setString(6, doc.getPredictedLabel() != null ? doc.getPredictedLabel() : "");
                ps.setDouble(7, doc.getConfidence());
                ps.setString(8, doc.getModelSource() != null ? doc.getModelSource() : "");
                ps.setString(9, doc.getReviewStatus());
                ps.setString(10, doc.getReviewedBy() != null ? doc.getReviewedBy() : "");
                ps.setLong(11, doc.getCreatedAt().toEpochMilli());
                ps.executeUpdate();
            }
            return doc;
        });
    }

    public Optional<ModerationReviewDocument> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM moderation_reviews WHERE id = ?")) {
                ps.setString(1, id.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<ModerationReviewDocument> findAll(String statusFilter, int limit) {
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        String cleanStatus = statusFilter == null ? "ALL" : statusFilter.trim().toUpperCase(Locale.ROOT);
        boolean filterByStatus = !cleanStatus.isEmpty() && !"ALL".equals(cleanStatus);

        return db.withReadConnection(conn -> {
            String sql = filterByStatus
                    ? "SELECT * FROM moderation_reviews WHERE UPPER(review_status) = ? ORDER BY created_at DESC LIMIT ?"
                    : "SELECT * FROM moderation_reviews ORDER BY created_at DESC LIMIT ?";
            List<ModerationReviewDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                if (filterByStatus) {
                    ps.setString(1, cleanStatus);
                    ps.setInt(2, safeLimit);
                } else {
                    ps.setInt(1, safeLimit);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        list.add(mapRow(rs));
                    }
                }
            }
            return list;
        });
    }

    public Optional<ModerationReviewDocument> updateDecision(String id, String reviewStatus, String reviewedBy) {
        if (id == null || id.isBlank() || reviewStatus == null || reviewStatus.isBlank()) {
            return Optional.empty();
        }
        int updated = db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE moderation_reviews SET review_status = ?, reviewed_by = ? WHERE id = ?")) {
                ps.setString(1, reviewStatus.trim());
                ps.setString(2, reviewedBy != null ? reviewedBy.trim() : "");
                ps.setString(3, id.trim());
                return ps.executeUpdate();
            }
        });
        return updated > 0 ? findById(id) : Optional.empty();
    }

    public long countPending() {
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM moderation_reviews WHERE UPPER(review_status) = 'PENDING'");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    private static ModerationReviewDocument mapRow(ResultSet rs) throws SQLException {
        ModerationReviewDocument d = new ModerationReviewDocument();
        d.setId(rs.getString("id"));
        d.setMessageId(rs.getString("message_id"));
        d.setConversationId(rs.getString("conversation_id"));
        d.setSenderId(rs.getString("sender_id"));
        d.setContent(rs.getString("content"));
        d.setPredictedLabel(rs.getString("predicted_label"));
        d.setConfidence(rs.getDouble("confidence"));
        d.setModelSource(rs.getString("model_source"));
        d.setReviewStatus(rs.getString("review_status"));
        d.setReviewedBy(rs.getString("reviewed_by"));
        long ts = rs.getLong("created_at");
        if (!rs.wasNull()) {
            d.setCreatedAt(Instant.ofEpochMilli(ts));
        }
        return d;
    }
}
