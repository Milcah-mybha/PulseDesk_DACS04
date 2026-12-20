package com.pulsedesk.server.repository;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.service.InvoiceWorkflowService.InvoiceRequestRecord;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class InvoiceRequestRepository {

    private final SqliteDatabaseManager db;

    public InvoiceRequestRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public InvoiceRequestRecord save(InvoiceRequestRecord rec) {
        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO invoice_requests (
                    id, conversation_id, order_code, buyer_name, tax_code, buyer_email,
                    item_summary, subtotal_vnd, vat_percent, vat_amount_vnd, total_vnd,
                    status, requested_by_id, requested_by_name, requested_at,
                    reviewed_by_name, reviewed_at, reject_reason, invoice_number,
                    pdf_file_id, pdf_file_name, pdf_sha256, pdf_size_bytes,
                    digital_signature, signer_key_fingerprint
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    status = excluded.status,
                    reviewed_by_name = excluded.reviewed_by_name,
                    reviewed_at = excluded.reviewed_at,
                    reject_reason = excluded.reject_reason,
                    invoice_number = excluded.invoice_number,
                    pdf_file_id = excluded.pdf_file_id,
                    pdf_file_name = excluded.pdf_file_name,
                    pdf_sha256 = excluded.pdf_sha256,
                    pdf_size_bytes = excluded.pdf_size_bytes,
                    digital_signature = excluded.digital_signature,
                    signer_key_fingerprint = excluded.signer_key_fingerprint
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rec.id());
                ps.setString(2, rec.conversationId());
                ps.setString(3, rec.orderCode());
                ps.setString(4, rec.buyerName());
                ps.setString(5, rec.taxCode());
                ps.setString(6, rec.buyerEmail());
                ps.setString(7, rec.itemSummary());
                ps.setLong(8, rec.subtotalVnd());
                ps.setInt(9, rec.vatPercent());
                ps.setLong(10, rec.vatAmountVnd());
                ps.setLong(11, rec.totalVnd());
                ps.setString(12, rec.status());
                ps.setString(13, rec.requestedById());
                ps.setString(14, rec.requestedByName());
                ps.setLong(15, rec.requestedAtEpochMs());
                ps.setString(16, rec.reviewedByName());
                ps.setLong(17, rec.reviewedAtEpochMs());
                ps.setString(18, rec.rejectReason());
                ps.setString(19, rec.invoiceNumber());
                ps.setString(20, rec.pdfFileId());
                ps.setString(21, rec.pdfFileName());
                ps.setString(22, rec.pdfSha256());
                ps.setLong(23, rec.pdfSizeBytes());
                ps.setString(24, rec.digitalSignature() != null ? rec.digitalSignature() : "");
                ps.setString(25, rec.signerKeyFingerprint() != null ? rec.signerKeyFingerprint() : "");
                ps.executeUpdate();
            }
            return rec;
        });
    }

    public Optional<InvoiceRequestRecord> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM invoice_requests WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<InvoiceRequestRecord> findAllOrderByRequestedAtDesc() {
        return db.withReadConnection(conn -> {
            List<InvoiceRequestRecord> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM invoice_requests ORDER BY requested_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    public List<InvoiceRequestRecord> findByConversationIdOrderByRequestedAtDesc(String conversationId) {
        return db.withReadConnection(conn -> {
            List<InvoiceRequestRecord> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM invoice_requests WHERE conversation_id = ? ORDER BY requested_at DESC")) {
                ps.setString(1, conversationId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public long countByStatus(String status) {
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM invoice_requests WHERE status = ?")) {
                ps.setString(1, status);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        });
    }

    private InvoiceRequestRecord mapRow(ResultSet rs) throws SQLException {
        return new InvoiceRequestRecord(
                rs.getString("id"),
                rs.getString("conversation_id"),
                rs.getString("order_code"),
                rs.getString("buyer_name"),
                rs.getString("tax_code"),
                rs.getString("buyer_email"),
                rs.getString("item_summary"),
                rs.getLong("subtotal_vnd"),
                rs.getInt("vat_percent"),
                rs.getLong("vat_amount_vnd"),
                rs.getLong("total_vnd"),
                rs.getString("status"),
                rs.getString("requested_by_id"),
                rs.getString("requested_by_name"),
                rs.getLong("requested_at"),
                rs.getString("reviewed_by_name"),
                rs.getLong("reviewed_at"),
                rs.getString("reject_reason"),
                rs.getString("invoice_number"),
                rs.getString("pdf_file_id"),
                rs.getString("pdf_file_name"),
                rs.getString("pdf_sha256"),
                rs.getLong("pdf_size_bytes"),
                nonNull(rs.getString("digital_signature")),
                nonNull(rs.getString("signer_key_fingerprint"))
        );
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
