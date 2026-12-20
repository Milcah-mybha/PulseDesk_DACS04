package com.pulsedesk.server.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.UserHabitProfileDocument;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Repository
public class UserHabitProfileRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SqliteDatabaseManager db;

    public UserHabitProfileRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public UserHabitProfileDocument save(UserHabitProfileDocument doc) {
        if (doc == null || doc.getUserId() == null || doc.getUserId().isBlank()) {
            throw new IllegalArgumentException("userId không được để trống");
        }
        if (doc.getUpdatedAt() == null) {
            doc.setUpdatedAt(Instant.now());
        }
        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO user_habit_profiles (
                    user_id, learning_enabled, preferred_salutation,
                    topic_counts_json, phrase_counts_json, active_hours_json,
                    message_count, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET
                    learning_enabled = excluded.learning_enabled,
                    preferred_salutation = excluded.preferred_salutation,
                    topic_counts_json = excluded.topic_counts_json,
                    phrase_counts_json = excluded.phrase_counts_json,
                    active_hours_json = excluded.active_hours_json,
                    message_count = excluded.message_count,
                    updated_at = excluded.updated_at
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, doc.getUserId());
                ps.setInt(2, doc.isLearningEnabled() ? 1 : 0);
                ps.setString(3, doc.getPreferredSalutation());
                ps.setString(4, toJson(doc.getTopicCounts()));
                ps.setString(5, toJson(doc.getPhraseCounts()));
                ps.setString(6, toJson(doc.getActiveHours()));
                ps.setInt(7, doc.getMessageCount());
                ps.setLong(8, doc.getUpdatedAt().toEpochMilli());
                ps.executeUpdate();
            }
            return doc;
        });
    }

    public Optional<UserHabitProfileDocument> findByUserId(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM user_habit_profiles WHERE user_id = ?")) {
                ps.setString(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    private UserHabitProfileDocument mapRow(ResultSet rs) throws SQLException {
        UserHabitProfileDocument d = new UserHabitProfileDocument(rs.getString("user_id"));
        d.setLearningEnabled(rs.getInt("learning_enabled") != 0);
        d.setPreferredSalutation(rs.getString("preferred_salutation"));
        d.setTopicCounts(fromJsonMap(rs.getString("topic_counts_json")));
        d.setPhraseCounts(fromJsonMap(rs.getString("phrase_counts_json")));
        d.setActiveHours(fromJsonMap(rs.getString("active_hours_json")));
        d.setMessageCount(rs.getInt("message_count"));
        long uAt = rs.getLong("updated_at");
        if (!rs.wasNull()) d.setUpdatedAt(Instant.ofEpochMilli(uAt));
        return d;
    }

    private static String toJson(Map<String, Integer> map) {
        try {
            return MAPPER.writeValueAsString(map != null ? map : Map.of());
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static Map<String, Integer> fromJsonMap(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            return MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }
}
