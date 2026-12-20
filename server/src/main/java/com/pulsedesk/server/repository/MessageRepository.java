package com.pulsedesk.server.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.FileAttachmentInfo;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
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
public class MessageRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SqliteDatabaseManager db;

    public MessageRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public MessageDocument save(MessageDocument msg) {
        if (msg.getId() == null || msg.getId().isBlank()) {
            msg.setId("msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        if (msg.getTimestamp() == null) {
            msg.setTimestamp(Instant.now());
        }

        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO messages (
                    id, conversation_id, sender_id, sender_name, sender_type, content, attachment_json,
                    reply_to_message_id, reply_to_sender_name, reply_to_snippet,
                    forwarded, forwarded_from_name, edited, edited_at, recalled, recalled_by, pinned, timestamp
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    content = excluded.content,
                    attachment_json = excluded.attachment_json,
                    sender_name = excluded.sender_name,
                    sender_type = excluded.sender_type,
                    reply_to_message_id = excluded.reply_to_message_id,
                    reply_to_sender_name = excluded.reply_to_sender_name,
                    reply_to_snippet = excluded.reply_to_snippet,
                    forwarded = excluded.forwarded,
                    forwarded_from_name = excluded.forwarded_from_name,
                    edited = excluded.edited,
                    edited_at = excluded.edited_at,
                    recalled = excluded.recalled,
                    recalled_by = excluded.recalled_by,
                    pinned = excluded.pinned,
                    timestamp = excluded.timestamp
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, msg.getId());
                ps.setString(2, msg.getConversationId());
                ps.setString(3, msg.getSenderId());
                ps.setString(4, msg.getSenderName());
                ps.setString(5, msg.getSenderType() != null ? msg.getSenderType().name() : SenderType.CUSTOMER.name());
                ps.setString(6, msg.getContent() != null ? msg.getContent() : "");
                ps.setString(7, serializeAttachment(msg.getAttachment()));
                ps.setString(8, msg.getReplyToMessageId());
                ps.setString(9, msg.getReplyToSenderName());
                ps.setString(10, msg.getReplyToSnippet());
                ps.setInt(11, msg.isForwarded() ? 1 : 0);
                ps.setString(12, msg.getForwardedFromName());
                ps.setInt(13, msg.isEdited() ? 1 : 0);
                if (msg.getEditedAt() == null) ps.setNull(14, Types.BIGINT);
                else ps.setLong(14, msg.getEditedAt().toEpochMilli());
                ps.setInt(15, msg.isRecalled() ? 1 : 0);
                ps.setString(16, msg.getRecalledBy());
                ps.setInt(17, msg.isPinned() ? 1 : 0);
                ps.setLong(18, msg.getTimestamp().toEpochMilli());
                ps.executeUpdate();
            }
            return msg;
        });
    }

    public Optional<MessageDocument> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM messages WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<MessageDocument> findByConversationIdOrderByTimestampAsc(String conversationId) {
        return db.withReadConnection(conn -> {
            List<MessageDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM messages WHERE conversation_id = ? ORDER BY timestamp ASC, rowid ASC")) {
                ps.setString(1, conversationId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<MessageDocument> findByConversationIdOrderByTimestampDesc(String conversationId, int limit) {
        return db.withReadConnection(conn -> {
            List<MessageDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM messages WHERE conversation_id = ? ORDER BY timestamp DESC, rowid DESC LIMIT ?")) {
                ps.setString(1, conversationId);
                ps.setInt(2, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public long countByConversationId(String conversationId) {
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM messages WHERE conversation_id = ?")) {
                ps.setString(1, conversationId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        });
    }

    public void deleteByConversationId(String conversationId) {
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM messages WHERE conversation_id = ?")) {
                ps.setString(1, conversationId);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deleteById(String id) {
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM messages WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            return null;
        });
    }

    private MessageDocument mapRow(ResultSet rs) throws SQLException {
        MessageDocument m = new MessageDocument();
        m.setId(rs.getString("id"));
        m.setConversationId(rs.getString("conversation_id"));
        m.setSenderId(rs.getString("sender_id"));
        m.setSenderName(rs.getString("sender_name"));
        String typeStr = rs.getString("sender_type");
        try {
            m.setSenderType(typeStr != null ? SenderType.valueOf(typeStr) : SenderType.CUSTOMER);
        } catch (IllegalArgumentException ex) {
            m.setSenderType(SenderType.CUSTOMER);
        }
        m.setContent(rs.getString("content"));
        m.setAttachment(deserializeAttachment(rs.getString("attachment_json")));
        try {
            m.setReplyToMessageId(rs.getString("reply_to_message_id"));
            m.setReplyToSenderName(rs.getString("reply_to_sender_name"));
            m.setReplyToSnippet(rs.getString("reply_to_snippet"));
            m.setForwarded(rs.getInt("forwarded") != 0);
            m.setForwardedFromName(rs.getString("forwarded_from_name"));
            m.setEdited(rs.getInt("edited") != 0);
            long edTs = rs.getLong("edited_at");
            if (!rs.wasNull()) m.setEditedAt(Instant.ofEpochMilli(edTs));
            m.setRecalled(rs.getInt("recalled") != 0);
            m.setRecalledBy(rs.getString("recalled_by"));
            m.setPinned(rs.getInt("pinned") != 0);
        } catch (SQLException ignored) {
        }
        long ts = rs.getLong("timestamp");
        if (!rs.wasNull()) m.setTimestamp(Instant.ofEpochMilli(ts));
        return m;
    }

    private static String serializeAttachment(FileAttachmentInfo info) {
        if (info == null) return null;
        try {
            return MAPPER.writeValueAsString(info);
        } catch (Exception ex) {
            return null;
        }
    }

    private static FileAttachmentInfo deserializeAttachment(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return MAPPER.readValue(json, FileAttachmentInfo.class);
        } catch (Exception ex) {
            return null;
        }
    }
}
