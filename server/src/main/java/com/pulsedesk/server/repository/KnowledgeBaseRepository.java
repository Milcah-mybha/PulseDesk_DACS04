package com.pulsedesk.server.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.KnowledgeBaseDocument;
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
public class KnowledgeBaseRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SqliteDatabaseManager db;

    public KnowledgeBaseRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public KnowledgeBaseDocument save(KnowledgeBaseDocument doc) {
        if (doc.getId() == null || doc.getId().isBlank()) {
            doc.setId("kb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        Instant now = Instant.now();
        if (doc.getCreatedAt() == null) doc.setCreatedAt(now);
        if (doc.getUpdatedAt() == null) doc.setUpdatedAt(now);

        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO knowledge_base (
                    id, title, content, source, category, source_url, internal_only,
                    tags_json, embedding_json, view_count, helpful_count, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    title = excluded.title,
                    content = excluded.content,
                    source = excluded.source,
                    category = excluded.category,
                    source_url = excluded.source_url,
                    internal_only = excluded.internal_only,
                    tags_json = excluded.tags_json,
                    embedding_json = excluded.embedding_json,
                    view_count = excluded.view_count,
                    helpful_count = excluded.helpful_count,
                    updated_at = excluded.updated_at
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, doc.getId());
                ps.setString(2, doc.getTitle());
                ps.setString(3, doc.getContent());
                ps.setString(4, doc.getSource());
                ps.setString(5, doc.getCategory());
                ps.setString(6, doc.getSourceUrl());
                ps.setInt(7, doc.isInternalOnly() ? 1 : 0);
                ps.setString(8, toJson(doc.getTags()));
                ps.setString(9, toJson(doc.getEmbeddingVector()));
                ps.setInt(10, doc.getViewCount());
                ps.setInt(11, doc.getHelpfulCount());
                ps.setLong(12, doc.getCreatedAt().toEpochMilli());
                ps.setLong(13, doc.getUpdatedAt().toEpochMilli());
                ps.executeUpdate();
            }
            return doc;
        });
    }

    public List<KnowledgeBaseDocument> saveAll(List<KnowledgeBaseDocument> docs) {
        if (docs == null) return List.of();
        List<KnowledgeBaseDocument> saved = new ArrayList<>();
        for (KnowledgeBaseDocument doc : docs) saved.add(save(doc));
        return saved;
    }

    public Optional<KnowledgeBaseDocument> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM knowledge_base WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<KnowledgeBaseDocument> findAll() {
        return db.withReadConnection(conn -> {
            List<KnowledgeBaseDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM knowledge_base ORDER BY updated_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    public boolean existsById(String id) {
        return findById(id).isPresent();
    }

    public void deleteById(String id) {
        if (id == null || id.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM knowledge_base WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public long count() {
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM knowledge_base");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    public List<KnowledgeBaseDocument> findAllOrderByViewCountDesc(int limit) {
        return db.withReadConnection(conn -> {
            List<KnowledgeBaseDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM knowledge_base ORDER BY view_count DESC, updated_at DESC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<KnowledgeBaseDocument> searchByText(String queryText, int limit) {
        if (queryText == null || queryText.isBlank()) {
            return findAllOrderByViewCountDesc(limit);
        }
        String[] tokens = queryText.toLowerCase(Locale.ROOT).trim().split("\\s+");
        return findAll().stream()
                .map(doc -> {
                    String hay = ((doc.getTitle() != null ? doc.getTitle() : "") + " "
                            + (doc.getContent() != null ? doc.getContent() : "") + " "
                            + String.join(" ", doc.getTags() != null ? doc.getTags() : List.of())).toLowerCase(Locale.ROOT);
                    int score = 0;
                    for (String t : tokens) {
                        if (t.length() >= 2 && hay.contains(t)) score++;
                    }
                    return new Object[]{doc, score};
                })
                .filter(pair -> (int) pair[1] > 0)
                .sorted((a, b) -> Integer.compare((int) b[1], (int) a[1]))
                .limit(Math.max(1, limit))
                .map(pair -> (KnowledgeBaseDocument) pair[0])
                .toList();
    }

    private KnowledgeBaseDocument mapRow(ResultSet rs) throws SQLException {
        KnowledgeBaseDocument d = new KnowledgeBaseDocument();
        d.setId(rs.getString("id"));
        d.setTitle(rs.getString("title"));
        d.setContent(rs.getString("content"));
        d.setSource(rs.getString("source"));
        d.setCategory(rs.getString("category"));
        d.setSourceUrl(rs.getString("source_url"));
        d.setInternalOnly(rs.getInt("internal_only") != 0);
        d.setTags(fromJsonStringList(rs.getString("tags_json")));
        d.setEmbeddingVector(fromJsonDoubleList(rs.getString("embedding_json")));
        d.setViewCount(rs.getInt("view_count"));
        d.setHelpfulCount(rs.getInt("helpful_count"));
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
