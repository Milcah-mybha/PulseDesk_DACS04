package com.pulsedesk.server.repository;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class AttachmentRepository {

    private final SqliteDatabaseManager db;

    public AttachmentRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public FileAttachmentRecord save(FileAttachmentRecord rec) {
        long uploadedMs = rec.getUploadedAt() != null ? rec.getUploadedAt().toEpochMilli() : System.currentTimeMillis();
        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO attachments (
                    file_id, conversation_id, message_id, sender_id, sender_name,
                    original_file_name, mime_type, file_size_bytes, sha256_hash, storage_path, uploaded_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(file_id) DO UPDATE SET
                    conversation_id = excluded.conversation_id,
                    message_id = excluded.message_id,
                    original_file_name = excluded.original_file_name,
                    mime_type = excluded.mime_type,
                    file_size_bytes = excluded.file_size_bytes,
                    sha256_hash = excluded.sha256_hash,
                    storage_path = excluded.storage_path,
                    uploaded_at = excluded.uploaded_at
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rec.getFileId());
                ps.setString(2, rec.getConversationId());
                ps.setString(3, rec.getMessageId());
                ps.setString(4, rec.getSenderId());
                ps.setString(5, rec.getSenderName());
                ps.setString(6, rec.getOriginalFileName());
                ps.setString(7, rec.getMimeType());
                ps.setLong(8, rec.getFileSizeBytes());
                ps.setString(9, rec.getSha256Hash());
                ps.setString(10, rec.getStoragePath());
                ps.setLong(11, uploadedMs);
                ps.executeUpdate();
            }
            return rec;
        });
    }

    public Optional<FileAttachmentRecord> findById(String fileId) {
        if (fileId == null || fileId.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM attachments WHERE file_id = ?")) {
                ps.setString(1, fileId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<FileAttachmentRecord> findByConversationId(String conversationId) {
        return db.withReadConnection(conn -> {
            List<FileAttachmentRecord> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM attachments WHERE conversation_id = ? ORDER BY uploaded_at DESC")) {
                ps.setString(1, conversationId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    private FileAttachmentRecord mapRow(ResultSet rs) throws SQLException {
        return new FileAttachmentRecord(
                rs.getString("file_id"),
                rs.getString("conversation_id"),
                rs.getString("message_id"),
                rs.getString("sender_id"),
                rs.getString("sender_name"),
                rs.getString("original_file_name"),
                rs.getString("mime_type"),
                rs.getLong("file_size_bytes"),
                rs.getString("sha256_hash"),
                rs.getString("storage_path")
        );
    }
}
