package com.pulsedesk.server.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.ConversationStatus;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ConversationRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SqliteDatabaseManager db;

    public ConversationRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public ConversationDocument save(ConversationDocument conv) {
        if (conv.getId() == null || conv.getId().isBlank()) {
            conv.setId("conv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        Instant now = Instant.now();
        if (conv.getCreatedAt() == null) conv.setCreatedAt(now);
        if (conv.getUpdatedAt() == null) conv.setUpdatedAt(now);

        return db.withWriteConnection(conn -> {
            upsertFullInternal(conn, conv);
            syncMembersInternal(conn, conv.getId(), conv.getMemberIds());
            return conv;
        });
    }

    private void upsertFullInternal(Connection conn, ConversationDocument conv) throws SQLException {
        String sql = """
            INSERT INTO conversations (
                id, customer_id, customer_name, customer_email, assigned_staff_id, assigned_staff_name,
                status, issue_type, last_message_snippet, last_message_at, unread_count, is_group,
                group_code, member_ids_json, member_nicknames_json,
                owner_id, member_roles_json, muted_members_json,
                only_admins_can_send, only_admins_can_edit_info, only_admins_can_add_members, pinned_message_id,
                lock_state, assigned_role, assigned_shift_code,
                lock_version, spam, spam_reason, spam_score, spam_marked_at, spam_marked_by,
                created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                customer_id = excluded.customer_id,
                customer_name = excluded.customer_name,
                customer_email = excluded.customer_email,
                assigned_staff_id = excluded.assigned_staff_id,
                assigned_staff_name = excluded.assigned_staff_name,
                status = excluded.status,
                issue_type = excluded.issue_type,
                last_message_snippet = excluded.last_message_snippet,
                last_message_at = excluded.last_message_at,
                unread_count = excluded.unread_count,
                is_group = excluded.is_group,
                group_code = excluded.group_code,
                member_ids_json = excluded.member_ids_json,
                member_nicknames_json = excluded.member_nicknames_json,
                owner_id = excluded.owner_id,
                member_roles_json = excluded.member_roles_json,
                muted_members_json = excluded.muted_members_json,
                only_admins_can_send = excluded.only_admins_can_send,
                only_admins_can_edit_info = excluded.only_admins_can_edit_info,
                only_admins_can_add_members = excluded.only_admins_can_add_members,
                pinned_message_id = excluded.pinned_message_id,
                lock_state = excluded.lock_state,
                assigned_role = excluded.assigned_role,
                assigned_shift_code = excluded.assigned_shift_code,
                lock_version = excluded.lock_version,
                spam = excluded.spam,
                spam_reason = excluded.spam_reason,
                spam_score = excluded.spam_score,
                spam_marked_at = excluded.spam_marked_at,
                spam_marked_by = excluded.spam_marked_by,
                updated_at = excluded.updated_at
        """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, conv.getId());
            ps.setString(2, conv.getCustomerId());
            ps.setString(3, conv.getCustomerName());
            ps.setString(4, conv.getCustomerEmail());
            ps.setString(5, conv.getAssignedStaffId());
            ps.setString(6, conv.getAssignedStaffName());
            ps.setString(7, conv.getStatus() != null ? conv.getStatus().name() : ConversationStatus.ACTIVE.name());
            ps.setString(8, conv.getIssueType());
            ps.setString(9, conv.getLastMessageSnippet());
            setNullableEpoch(ps, 10, conv.getLastMessageAt());
            ps.setInt(11, conv.getUnreadCount());
            ps.setInt(12, conv.isGroup() ? 1 : 0);
            ps.setString(13, conv.getGroupCode());
            ps.setString(14, toJson(conv.getMemberIds()));
            ps.setString(15, toJsonMap(conv.getMemberNicknames()));
            ps.setString(16, conv.getOwnerId());
            ps.setString(17, toJsonMap(conv.getMemberRoles()));
            ps.setString(18, toJson(conv.getMutedMemberIds()));
            ps.setInt(19, conv.isOnlyAdminsCanSend() ? 1 : 0);
            ps.setInt(20, conv.isOnlyAdminsCanEditInfo() ? 1 : 0);
            ps.setInt(21, conv.isOnlyAdminsCanAddMembers() ? 1 : 0);
            ps.setString(22, conv.getPinnedMessageId());
            ps.setString(23, conv.getLockState());
            ps.setString(24, conv.getAssignedRole());
            ps.setString(25, conv.getAssignedShiftCode());
            ps.setLong(26, conv.getLockVersion());
            ps.setInt(27, conv.isSpam() ? 1 : 0);
            ps.setString(28, conv.getSpamReason());
            ps.setInt(29, conv.getSpamScore());
            setNullableEpoch(ps, 30, conv.getSpamMarkedAt());
            ps.setString(31, conv.getSpamMarkedBy());
            setNullableEpoch(ps, 32, conv.getCreatedAt());
            setNullableEpoch(ps, 33, conv.getUpdatedAt());
            ps.executeUpdate();
        }
    }

    private void syncMembersInternal(Connection conn, String convId, List<String> members) throws SQLException {
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM conversation_members WHERE conversation_id = ?")) {
            del.setString(1, convId);
            del.executeUpdate();
        }
        if (members == null || members.isEmpty()) return;
        try (PreparedStatement ins = conn.prepareStatement(
                "INSERT OR IGNORE INTO conversation_members (conversation_id, user_id) VALUES (?, ?)")) {
            for (String m : members) {
                if (m != null && !m.isBlank()) {
                    ins.setString(1, convId);
                    ins.setString(2, m.trim());
                    ins.addBatch();
                }
            }
            ins.executeBatch();
        }
    }

    public void upsertOnIncomingMessage(
            String conversationId,
            String senderId,
            String senderName,
            String snippet,
            Instant messageTimestamp,
            boolean incrementUnread
    ) {
        long msgEpoch = messageTimestamp != null ? messageTimestamp.toEpochMilli() : System.currentTimeMillis();
        long now = System.currentTimeMillis();
        boolean isGrp = conversationId != null && conversationId.startsWith("grp_");
        String defaultName = (senderName != null && !senderName.isBlank()) ? senderName : "Khách hàng PulseDesk";
        String defaultIssue = isGrp ? "Thảo luận nhóm nội bộ" : "Hỗ trợ CSKH trực tuyến";

        db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO conversations (
                    id, customer_id, customer_name, status, issue_type,
                    last_message_snippet, last_message_at, unread_count, is_group,
                    created_at, updated_at
                ) VALUES (?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    last_message_snippet = excluded.last_message_snippet,
                    last_message_at = excluded.last_message_at,
                    unread_count = conversations.unread_count + ?,
                    updated_at = excluded.updated_at
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, conversationId);
                ps.setString(2, senderId);
                ps.setString(3, defaultName);
                ps.setString(4, defaultIssue);
                ps.setString(5, snippet);
                ps.setLong(6, msgEpoch);
                ps.setInt(7, incrementUnread ? 1 : 0);
                ps.setInt(8, isGrp ? 1 : 0);
                ps.setLong(9, now);
                ps.setLong(10, now);
                ps.setInt(11, incrementUnread ? 1 : 0);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void upsertLockState(
            String conversationId,
            String lockState,
            String assignedStaffId,
            String assignedStaffName,
            String assignedRole,
            String assignedShiftCode,
            long lockVersion,
            ConversationStatus status,
            long updatedAtMs
    ) {
        long now = System.currentTimeMillis();
        db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO conversations (
                    id, customer_id, status, lock_state, assigned_staff_id, assigned_staff_name,
                    assigned_role, assigned_shift_code, lock_version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    lock_state = excluded.lock_state,
                    assigned_staff_id = excluded.assigned_staff_id,
                    assigned_staff_name = excluded.assigned_staff_name,
                    assigned_role = excluded.assigned_role,
                    assigned_shift_code = excluded.assigned_shift_code,
                    lock_version = excluded.lock_version,
                    status = excluded.status,
                    updated_at = excluded.updated_at
                WHERE excluded.lock_version >= conversations.lock_version
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, conversationId);
                ps.setString(2, conversationId);
                ps.setString(3, status != null ? status.name() : ConversationStatus.ACTIVE.name());
                ps.setString(4, lockState);
                ps.setString(5, assignedStaffId != null ? assignedStaffId : "");
                ps.setString(6, assignedStaffName != null ? assignedStaffName : "");
                ps.setString(7, assignedRole != null ? assignedRole : "");
                ps.setString(8, assignedShiftCode != null ? assignedShiftCode : "");
                ps.setLong(9, lockVersion);
                ps.setLong(10, now);
                ps.setLong(11, updatedAtMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void updateIssueType(String conversationId, String issueType) {
        if (conversationId == null || conversationId.isBlank() || issueType == null || issueType.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE conversations SET issue_type = ?, updated_at = ? WHERE id = ?")) {
                ps.setString(1, issueType.trim());
                ps.setLong(2, System.currentTimeMillis());
                ps.setString(3, conversationId);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<ConversationDocument> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM conversations WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<ConversationDocument> findByGroupCode(String groupCode) {
        if (groupCode == null || groupCode.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM conversations WHERE is_group = 1 AND UPPER(group_code) = UPPER(?) LIMIT 1")) {
                ps.setString(1, groupCode.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public void resetUnreadCount(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE conversations SET unread_count = 0 WHERE id = ?")) {
                ps.setString(1, conversationId.trim());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<ConversationDocument> findAll() {
        return db.withReadConnection(conn -> {
            List<ConversationDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM conversations ORDER BY updated_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    public List<ConversationDocument> findByAssignedStaffIdOrderByUpdatedAtDesc(String staffId) {
        return queryList("SELECT * FROM conversations WHERE assigned_staff_id = ? ORDER BY updated_at DESC", staffId);
    }

    public List<ConversationDocument> findByCustomerIdOrderByUpdatedAtDesc(String customerId) {
        return queryList("SELECT * FROM conversations WHERE customer_id = ? ORDER BY updated_at DESC", customerId);
    }

    public List<ConversationDocument> findByStatusOrderByUpdatedAtDesc(ConversationStatus status) {
        return queryList("SELECT * FROM conversations WHERE status = ? ORDER BY updated_at DESC",
                status != null ? status.name() : ConversationStatus.ACTIVE.name());
    }

    public List<ConversationDocument> findByAssignedStaffIdAndStatus(String staffId, ConversationStatus status) {
        return db.withReadConnection(conn -> {
            List<ConversationDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM conversations WHERE assigned_staff_id = ? AND status = ?")) {
                ps.setString(1, staffId);
                ps.setString(2, status != null ? status.name() : ConversationStatus.ACTIVE.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<ConversationDocument> findActiveTicketsForStaff(String staffId) {
        return db.withReadConnection(conn -> {
            List<ConversationDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM conversations WHERE (assigned_staff_id = ? OR assigned_staff_id IS NULL OR assigned_staff_id = '') AND status IN ('ACTIVE', 'PENDING') ORDER BY updated_at DESC")) {
                ps.setString(1, staffId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<ConversationDocument> findAllOrderByUpdatedAtDesc(int limit) {
        return db.withReadConnection(conn -> {
            List<ConversationDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM conversations ORDER BY updated_at DESC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<ConversationDocument> findByLockStateIn(Collection<String> states) {
        if (states == null || states.isEmpty()) return List.of();
        return db.withReadConnection(conn -> {
            String placeholders = String.join(",", states.stream().map(s -> "?").toList());
            List<ConversationDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM conversations WHERE lock_state IN (" + placeholders + ")")) {
                int i = 1;
                for (String s : states) ps.setString(i++, s);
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
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM user_spam_conversations WHERE conversation_id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM conversations WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public record UserSpamRow(
            String ownerKey,
            String conversationId,
            boolean spam,
            String reason,
            int spamScore,
            long markedAtEpochMs,
            String markedBy
    ) {}

    public void upsertUserSpam(
            String ownerKey,
            String conversationId,
            String reason,
            int spamScore,
            long markedAtEpochMs,
            String markedBy
    ) {
        if (ownerKey == null || ownerKey.isBlank() || conversationId == null || conversationId.isBlank()) return;
        db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO user_spam_conversations (owner_key, conversation_id, spam, reason, spam_score, marked_at, marked_by)
                VALUES (?, ?, 1, ?, ?, ?, ?)
                ON CONFLICT(owner_key, conversation_id) DO UPDATE SET
                    spam = 1,
                    reason = excluded.reason,
                    spam_score = excluded.spam_score,
                    marked_at = excluded.marked_at,
                    marked_by = excluded.marked_by
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, ownerKey);
                ps.setString(2, conversationId);
                ps.setString(3, reason != null ? reason : "");
                ps.setInt(4, spamScore);
                ps.setLong(5, markedAtEpochMs);
                ps.setString(6, markedBy != null ? markedBy : "SYSTEM_ANTI_SPAM");
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deleteUserSpam(String ownerKey, String conversationId) {
        if (ownerKey == null || ownerKey.isBlank() || conversationId == null || conversationId.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM user_spam_conversations WHERE owner_key = ? AND conversation_id = ?")) {
                ps.setString(1, ownerKey);
                ps.setString(2, conversationId);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deleteAllUserSpamForConversation(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM user_spam_conversations WHERE conversation_id = ?")) {
                ps.setString(1, conversationId);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<UserSpamRow> findAllUserSpams() {
        return db.withReadConnection(conn -> {
            List<UserSpamRow> list = new ArrayList<>();
            String sql = """
                SELECT owner_key, conversation_id, spam, reason, spam_score, marked_at, marked_by
                FROM user_spam_conversations
                WHERE spam != 0
                ORDER BY marked_at DESC
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new UserSpamRow(
                            rs.getString("owner_key"),
                            rs.getString("conversation_id"),
                            rs.getInt("spam") != 0,
                            rs.getString("reason"),
                            rs.getInt("spam_score"),
                            rs.getLong("marked_at"),
                            rs.getString("marked_by")
                    ));
                }
            }
            return list;
        });
    }

    private List<ConversationDocument> queryList(String sql, String param) {
        return db.withReadConnection(conn -> {
            List<ConversationDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, param);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    private ConversationDocument mapRow(ResultSet rs) throws SQLException {
        ConversationDocument c = new ConversationDocument();
        c.setId(rs.getString("id"));
        c.setCustomerId(rs.getString("customer_id"));
        c.setCustomerName(rs.getString("customer_name"));
        c.setCustomerEmail(rs.getString("customer_email"));
        c.setAssignedStaffId(rs.getString("assigned_staff_id"));
        c.setAssignedStaffName(rs.getString("assigned_staff_name"));
        String statusStr = rs.getString("status");
        try {
            c.setStatus(statusStr != null ? ConversationStatus.valueOf(statusStr) : ConversationStatus.ACTIVE);
        } catch (IllegalArgumentException ex) {
            c.setStatus(ConversationStatus.ACTIVE);
        }
        c.setIssueType(rs.getString("issue_type"));
        c.setLastMessageSnippet(rs.getString("last_message_snippet"));
        c.setLastMessageAt(getNullableEpoch(rs, "last_message_at"));
        c.setUnreadCount(rs.getInt("unread_count"));
        c.setGroup(rs.getInt("is_group") != 0);
        c.setGroupCode(rs.getString("group_code"));
        c.setMemberIds(fromJsonList(rs.getString("member_ids_json")));
        try {
            c.setMemberNicknames(fromJsonMap(rs.getString("member_nicknames_json")));
        } catch (SQLException ignored) {
            c.setMemberNicknames(new LinkedHashMap<>());
        }
        try {
            c.setOwnerId(rs.getString("owner_id"));
            c.setMemberRoles(fromJsonMap(rs.getString("member_roles_json")));
            c.setMutedMemberIds(fromJsonList(rs.getString("muted_members_json")));
            c.setOnlyAdminsCanSend(rs.getInt("only_admins_can_send") != 0);
            c.setOnlyAdminsCanEditInfo(rs.getInt("only_admins_can_edit_info") != 0);
            c.setOnlyAdminsCanAddMembers(rs.getInt("only_admins_can_add_members") != 0);
            c.setPinnedMessageId(rs.getString("pinned_message_id"));
        } catch (SQLException ignored) {
        }
        c.setLockState(rs.getString("lock_state"));
        c.setAssignedRole(rs.getString("assigned_role"));
        c.setAssignedShiftCode(rs.getString("assigned_shift_code"));
        c.setLockVersion(rs.getLong("lock_version"));
        c.setSpam(rs.getInt("spam") != 0);
        c.setSpamReason(rs.getString("spam_reason"));
        c.setSpamScore(rs.getInt("spam_score"));
        c.setSpamMarkedAt(getNullableEpoch(rs, "spam_marked_at"));
        c.setSpamMarkedBy(rs.getString("spam_marked_by"));
        c.setCreatedAt(getNullableEpoch(rs, "created_at"));
        c.setUpdatedAt(getNullableEpoch(rs, "updated_at"));
        return c;
    }

    private static void setNullableEpoch(PreparedStatement ps, int index, Instant instant) throws SQLException {
        if (instant == null) ps.setNull(index, Types.BIGINT);
        else ps.setLong(index, instant.toEpochMilli());
    }

    private static Instant getNullableEpoch(ResultSet rs, String col) throws SQLException {
        long val = rs.getLong(col);
        return rs.wasNull() ? null : Instant.ofEpochMilli(val);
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

    private static String toJsonMap(Map<String, String> map) {
        try {
            return MAPPER.writeValueAsString(map != null ? map : Map.of());
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static Map<String, String> fromJsonMap(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            Map<String, String> parsed = MAPPER.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
            return parsed != null ? parsed : new LinkedHashMap<>();
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }
}
