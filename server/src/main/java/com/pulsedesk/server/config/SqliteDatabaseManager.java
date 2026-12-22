package com.pulsedesk.server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Quản lý cơ sở dữ liệu SQLite phía Server (pulsedesk_server.db).
 * Bật WAL mode, busy_timeout 5000ms, foreign_keys ON để phục vụ nhiều luồng REST/TCP đồng thời an toàn.
 */
@Configuration
public class SqliteDatabaseManager {

    private static final Logger log = LoggerFactory.getLogger(SqliteDatabaseManager.class);

    @FunctionalInterface
    public interface SqlFunction<T, R> {
        R apply(T connection) throws SQLException;
    }

    private final String dbPath;
    private final String jdbcUrl;
    private final String databaseName;
    private final Object writeLock = new Object();

    @Autowired
    public SqliteDatabaseManager(@Value("${pulsedesk.sqlite.path:pulsedesk_server.db}") String dbPath) {
        this.dbPath = (dbPath == null || dbPath.isBlank()) ? "pulsedesk_server.db" : dbPath.trim();
        this.jdbcUrl = "jdbc:sqlite:" + this.dbPath;
        Path p = Path.of(this.dbPath);
        this.databaseName = p.getFileName() != null ? p.getFileName().toString() : this.dbPath;
        initSchema();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    public String getDbPath() {
        return dbPath;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    // Mở kết nối SQLite và bật WAL mode, khóa ngoại cùng thời gian chờ khóa 5 giây cho truy cập đồng thời
    public Connection openConnection() throws SQLException {
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA busy_timeout=5000;");
            stmt.execute("PRAGMA journal_mode=WAL;");
            stmt.execute("PRAGMA synchronous=NORMAL;");
            stmt.execute("PRAGMA foreign_keys=ON;");
        }
        return conn;
    }

    // Đồng bộ mọi giao dịch ghi SQLite qua writeLock để tránh xung đột ghi giữa REST, TCP và RMI
    public <T> T withWriteConnection(SqlFunction<Connection, T> action) {
        synchronized (writeLock) {
            try (Connection conn = openConnection()) {
                return action.apply(conn);
            } catch (SQLException ex) {
                throw new RuntimeException("Lỗi ghi SQLite (" + databaseName + "): " + ex.getMessage(), ex);
            }
        }
    }

    public <T> T withReadConnection(SqlFunction<Connection, T> action) {
        try (Connection conn = openConnection()) {
            return action.apply(conn);
        } catch (SQLException ex) {
            throw new RuntimeException("Lỗi đọc SQLite (" + databaseName + "): " + ex.getMessage(), ex);
        }
    }

    private void migrateUsersRoleToUniformUser(Statement st) throws SQLException {
        int updated = st.executeUpdate(
                "UPDATE users SET role = 'USER' WHERE role IS NULL OR UPPER(TRIM(role)) != 'USER'"
        );
        if (updated > 0) {
            log.info("Đã đồng bộ {} tài khoản trong SQLite ({}) về vai trò thống nhất USER.", updated, databaseName);
        }
    }

    public boolean ping() {
        try {
            return withReadConnection(conn -> {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT 1")) {
                    return rs.next() && rs.getInt(1) == 1;
                }
            });
        } catch (Exception ex) {
            return false;
        }
    }

    public String getJournalMode() {
        return withReadConnection(conn -> {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA journal_mode;")) {
                return rs.next() ? rs.getString(1) : "unknown";
            }
        });
    }

    private void initSchema() {
        try {
            Path p = Path.of(dbPath).toAbsolutePath().getParent();
            if (p != null) {
                Files.createDirectories(p);
            }
        } catch (Exception ex) {
            log.warn("Không thể tạo thư mục chứa SQLite DB {}: {}", dbPath, ex.getMessage());
        }

        withWriteConnection(conn -> {
            try (Statement st = conn.createStatement()) {
                st.execute("""
                    CREATE TABLE IF NOT EXISTS users (
                        id TEXT PRIMARY KEY,
                        email TEXT UNIQUE NOT NULL,
                        staff_id TEXT,
                        username TEXT,
                        full_name TEXT,
                        password_hash TEXT NOT NULL,
                        role TEXT NOT NULL DEFAULT 'USER',
                        active INTEGER NOT NULL DEFAULT 1,
                        avatar_url TEXT,
                        created_at INTEGER,
                        updated_at INTEGER
                    );
                """);
                migrateUsersUsernameColumn(conn, st);
                migrateUsersRoleToUniformUser(st);
                st.execute("CREATE INDEX IF NOT EXISTS idx_users_staff_id ON users(staff_id);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS conversations (
                        id TEXT PRIMARY KEY,
                        customer_id TEXT,
                        customer_name TEXT,
                        customer_email TEXT,
                        assigned_staff_id TEXT,
                        assigned_staff_name TEXT,
                        status TEXT NOT NULL DEFAULT 'ACTIVE',
                        issue_type TEXT,
                        last_message_snippet TEXT,
                        last_message_at INTEGER,
                        unread_count INTEGER NOT NULL DEFAULT 0,
                        is_group INTEGER NOT NULL DEFAULT 0,
                        group_code TEXT,
                        member_ids_json TEXT,
                        member_nicknames_json TEXT,
                        owner_id TEXT,
                        member_roles_json TEXT,
                        muted_members_json TEXT,
                        only_admins_can_send INTEGER NOT NULL DEFAULT 0,
                        only_admins_can_edit_info INTEGER NOT NULL DEFAULT 0,
                        only_admins_can_add_members INTEGER NOT NULL DEFAULT 0,
                        pinned_message_id TEXT,
                        lock_state TEXT,
                        assigned_role TEXT,
                        assigned_shift_code TEXT,
                        lock_version INTEGER NOT NULL DEFAULT 0,
                        spam INTEGER NOT NULL DEFAULT 0,
                        spam_reason TEXT,
                        spam_score INTEGER NOT NULL DEFAULT 0,
                        spam_marked_at INTEGER,
                        spam_marked_by TEXT,
                        created_at INTEGER,
                        updated_at INTEGER
                    );
                """);
                migrateConversationNicknamesColumn(conn, st);
                migrateConversationAdminColumns(conn, st);
                st.execute("CREATE INDEX IF NOT EXISTS idx_conv_staff_status ON conversations(assigned_staff_id, status);");
                st.execute("CREATE INDEX IF NOT EXISTS idx_conv_customer_updated ON conversations(customer_id, updated_at DESC);");
                st.execute("CREATE INDEX IF NOT EXISTS idx_conv_group_code ON conversations(group_code);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS conversation_members (
                        conversation_id TEXT NOT NULL,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY (conversation_id, user_id),
                        FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
                    );
                """);

                st.execute("""
                    CREATE TABLE IF NOT EXISTS user_spam_conversations (
                        owner_key TEXT NOT NULL,
                        conversation_id TEXT NOT NULL,
                        spam INTEGER NOT NULL DEFAULT 1,
                        reason TEXT,
                        spam_score INTEGER NOT NULL DEFAULT 0,
                        marked_at INTEGER,
                        marked_by TEXT,
                        PRIMARY KEY (owner_key, conversation_id)
                    );
                """);
                st.execute("CREATE INDEX IF NOT EXISTS idx_user_spam_owner ON user_spam_conversations(owner_key);");
                st.execute("CREATE INDEX IF NOT EXISTS idx_user_spam_conv ON user_spam_conversations(conversation_id);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS messages (
                        id TEXT PRIMARY KEY,
                        conversation_id TEXT NOT NULL,
                        sender_id TEXT,
                        sender_name TEXT,
                        sender_type TEXT,
                        content TEXT,
                        attachment_json TEXT,
                        reply_to_message_id TEXT,
                        reply_to_sender_name TEXT,
                        reply_to_snippet TEXT,
                        forwarded INTEGER NOT NULL DEFAULT 0,
                        forwarded_from_name TEXT,
                        edited INTEGER NOT NULL DEFAULT 0,
                        edited_at INTEGER,
                        recalled INTEGER NOT NULL DEFAULT 0,
                        recalled_by TEXT,
                        pinned INTEGER NOT NULL DEFAULT 0,
                        timestamp INTEGER,
                        FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
                    );
                """);
                migrateMessagesRichColumns(conn, st);
                st.execute("CREATE INDEX IF NOT EXISTS idx_messages_conv_time ON messages(conversation_id, timestamp);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS attachments (
                        file_id TEXT PRIMARY KEY,
                        conversation_id TEXT,
                        message_id TEXT,
                        sender_id TEXT,
                        sender_name TEXT,
                        original_file_name TEXT,
                        mime_type TEXT,
                        file_size_bytes INTEGER,
                        sha256_hash TEXT,
                        storage_path TEXT,
                        uploaded_at INTEGER
                    );
                """);
                st.execute("CREATE INDEX IF NOT EXISTS idx_attachments_conv ON attachments(conversation_id);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS consultation_memories (
                        id TEXT PRIMARY KEY,
                        canonical_question TEXT,
                        verified_answer TEXT,
                        category TEXT,
                        department TEXT,
                        tags_json TEXT,
                        contributor_id TEXT,
                        contributor_name TEXT,
                        contributor_role TEXT,
                        source_conversation_id TEXT,
                        source_message_id TEXT,
                        scope TEXT,
                        approval_status TEXT,
                        version INTEGER,
                        supersedes_memory_id TEXT,
                        conflict_with_memory_id TEXT,
                        conflict_similarity REAL,
                        embedding_json TEXT,
                        reuse_count INTEGER,
                        helpful_count INTEGER,
                        unhelpful_count INTEGER,
                        pii_redacted INTEGER,
                        reviewed_by TEXT,
                        reviewed_at INTEGER,
                        created_at INTEGER,
                        updated_at INTEGER
                    );
                """);
                migrateConsultationMemoryScopeColumns(conn, st);
                st.execute("CREATE INDEX IF NOT EXISTS idx_mem_status_updated ON consultation_memories(approval_status, updated_at DESC);");
                st.execute("CREATE INDEX IF NOT EXISTS idx_mem_scope_owner ON consultation_memories(scope, owner_user_id);");
                st.execute("CREATE INDEX IF NOT EXISTS idx_mem_scope_group ON consultation_memories(scope, target_conversation_id);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS user_habit_profiles (
                        user_id TEXT PRIMARY KEY,
                        learning_enabled INTEGER NOT NULL DEFAULT 1,
                        preferred_salutation TEXT,
                        topic_counts_json TEXT,
                        phrase_counts_json TEXT,
                        active_hours_json TEXT,
                        message_count INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER
                    );
                """);

                st.execute("""
                    CREATE TABLE IF NOT EXISTS knowledge_base (
                        id TEXT PRIMARY KEY,
                        title TEXT,
                        content TEXT,
                        source TEXT,
                        category TEXT,
                        source_url TEXT,
                        internal_only INTEGER,
                        tags_json TEXT,
                        embedding_json TEXT,
                        view_count INTEGER,
                        helpful_count INTEGER,
                        created_at INTEGER,
                        updated_at INTEGER
                    );
                """);

                st.execute("""
                    CREATE TABLE IF NOT EXISTS chatbot_query_logs (
                        id TEXT PRIMARY KEY,
                        user_id TEXT,
                        user_role TEXT,
                        question TEXT,
                        answer_preview TEXT,
                        confidence_score REAL,
                        routing_decision TEXT,
                        matched_memory_ids_json TEXT,
                        matched_kb_ids_json TEXT,
                        contributor_names_json TEXT,
                        feedback TEXT,
                        created_at INTEGER
                    );
                """);
                st.execute("CREATE INDEX IF NOT EXISTS idx_qlog_created ON chatbot_query_logs(created_at DESC);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS invoice_requests (
                        id TEXT PRIMARY KEY,
                        conversation_id TEXT,
                        order_code TEXT,
                        buyer_name TEXT,
                        tax_code TEXT,
                        buyer_email TEXT,
                        item_summary TEXT,
                        subtotal_vnd INTEGER,
                        vat_percent INTEGER,
                        vat_amount_vnd INTEGER,
                        total_vnd INTEGER,
                        status TEXT,
                        requested_by_id TEXT,
                        requested_by_name TEXT,
                        requested_at INTEGER,
                        reviewed_by_name TEXT,
                        reviewed_at INTEGER,
                        reject_reason TEXT,
                        invoice_number TEXT,
                        pdf_file_id TEXT,
                        pdf_file_name TEXT,
                        pdf_sha256 TEXT,
                        pdf_size_bytes INTEGER,
                        digital_signature TEXT,
                        signer_key_fingerprint TEXT
                    );
                """);
                migrateInvoiceSignatureColumns(conn, st);
                st.execute("CREATE INDEX IF NOT EXISTS idx_invoice_conv ON invoice_requests(conversation_id);");

                st.execute("""
                    CREATE TABLE IF NOT EXISTS moderation_reviews (
                        id TEXT PRIMARY KEY,
                        message_id TEXT,
                        conversation_id TEXT,
                        sender_id TEXT,
                        content TEXT,
                        predicted_label TEXT,
                        confidence REAL,
                        model_source TEXT,
                        review_status TEXT,
                        reviewed_by TEXT,
                        created_at INTEGER
                    );
                """);
            }
            return null;
        });

        String mode = getJournalMode();
        log.info("🗄️ SQLite Server DB đã sẵn sàng tại '{}' (journal_mode={}, foreign_keys=ON, busy_timeout=5000ms)",
                Path.of(dbPath).toAbsolutePath(), mode);
    }

    private void migrateUsersUsernameColumn(Connection conn, Statement st) throws SQLException {
        boolean hasUsername = false;
        try (ResultSet rs = st.executeQuery("PRAGMA table_info(users)")) {
            while (rs.next()) {
                if ("username".equalsIgnoreCase(rs.getString("name"))) {
                    hasUsername = true;
                    break;
                }
            }
        }
        if (!hasUsername) {
            st.execute("ALTER TABLE users ADD COLUMN username TEXT;");
            log.info("Đã bổ sung cột 'username' vào bảng users.");
        }
        st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_users_username ON users(lower(username)) WHERE username IS NOT NULL AND username <> '';");

        Set<String> taken = new HashSet<>();
        List<String[]> missing = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("SELECT id, email, staff_id, username FROM users ORDER BY created_at ASC")) {
            while (rs.next()) {
                String id = rs.getString("id");
                String email = rs.getString("email");
                String staffId = rs.getString("staff_id");
                String username = rs.getString("username");
                if (username != null && !username.isBlank()) {
                    taken.add(username.trim().toLowerCase(Locale.ROOT));
                } else {
                    missing.add(new String[]{id, email, staffId});
                }
            }
        }
        if (!missing.isEmpty()) {
            try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET username = ? WHERE id = ?")) {
                for (String[] row : missing) {
                    String id = row[0];
                    String email = row[1];
                    String staffId = row[2];
                    String rawBase = (staffId != null && !staffId.isBlank()) ? staffId
                            : ((email != null && email.contains("@")) ? email.substring(0, email.indexOf('@')) : email);
                    String base = rawBase == null ? "" : rawBase.trim().replaceFirst("^@+", "").toLowerCase(Locale.ROOT)
                            .replaceAll("[^a-z0-9._-]", "_")
                            .replaceAll("_+", "_")
                            .replaceAll("^[._-]+|[._-]+$", "");
                    if (base.isBlank()) {
                        base = "user";
                    }
                    String candidate = base;
                    int suffix = 2;
                    while (taken.contains(candidate.toLowerCase(Locale.ROOT))) {
                        candidate = base + "_" + suffix;
                        suffix++;
                    }
                    taken.add(candidate.toLowerCase(Locale.ROOT));
                    ps.setString(1, candidate);
                    ps.setString(2, id);
                    ps.executeUpdate();
                }
            }
            log.info("Đã tự động tạo username duy nhất cho {} tài khoản hiện có.", missing.size());
        }
    }

    private void migrateConversationNicknamesColumn(Connection conn, Statement st) throws SQLException {
        boolean hasNicknames = false;
        try (ResultSet rs = st.executeQuery("PRAGMA table_info(conversations)")) {
            while (rs.next()) {
                if ("member_nicknames_json".equalsIgnoreCase(rs.getString("name"))) {
                    hasNicknames = true;
                    break;
                }
            }
        }
        if (!hasNicknames) {
            st.execute("ALTER TABLE conversations ADD COLUMN member_nicknames_json TEXT;");
            log.info("Đã bổ sung cột 'member_nicknames_json' vào bảng conversations.");
        }
    }

    private void migrateConversationAdminColumns(Connection conn, Statement st) throws SQLException {
        Set<String> cols = readTableColumns(st, "conversations");
        addColumnIfMissing(st, cols, "conversations", "owner_id", "TEXT");
        addColumnIfMissing(st, cols, "conversations", "member_roles_json", "TEXT");
        addColumnIfMissing(st, cols, "conversations", "muted_members_json", "TEXT");
        addColumnIfMissing(st, cols, "conversations", "only_admins_can_send", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(st, cols, "conversations", "only_admins_can_edit_info", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(st, cols, "conversations", "only_admins_can_add_members", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(st, cols, "conversations", "pinned_message_id", "TEXT");
    }

    private void migrateMessagesRichColumns(Connection conn, Statement st) throws SQLException {
        Set<String> cols = readTableColumns(st, "messages");
        addColumnIfMissing(st, cols, "messages", "reply_to_message_id", "TEXT");
        addColumnIfMissing(st, cols, "messages", "reply_to_sender_name", "TEXT");
        addColumnIfMissing(st, cols, "messages", "reply_to_snippet", "TEXT");
        addColumnIfMissing(st, cols, "messages", "forwarded", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(st, cols, "messages", "forwarded_from_name", "TEXT");
        addColumnIfMissing(st, cols, "messages", "edited", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(st, cols, "messages", "edited_at", "INTEGER");
        addColumnIfMissing(st, cols, "messages", "recalled", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(st, cols, "messages", "recalled_by", "TEXT");
        addColumnIfMissing(st, cols, "messages", "pinned", "INTEGER NOT NULL DEFAULT 0");
    }

    private void migrateInvoiceSignatureColumns(Connection conn, Statement st) throws SQLException {
        Set<String> cols = readTableColumns(st, "invoice_requests");
        addColumnIfMissing(st, cols, "invoice_requests", "digital_signature", "TEXT");
        addColumnIfMissing(st, cols, "invoice_requests", "signer_key_fingerprint", "TEXT");
    }

    private void migrateConsultationMemoryScopeColumns(Connection conn, Statement st) throws SQLException {
        Set<String> cols = readTableColumns(st, "consultation_memories");
        addColumnIfMissing(st, cols, "consultation_memories", "owner_user_id", "TEXT");
        addColumnIfMissing(st, cols, "consultation_memories", "target_conversation_id", "TEXT");
    }

    private Set<String> readTableColumns(Statement st, String tableName) throws SQLException {
        Set<String> cols = new HashSet<>();
        try (ResultSet rs = st.executeQuery("PRAGMA table_info(" + tableName + ")")) {
            while (rs.next()) {
                cols.add(rs.getString("name").toLowerCase(Locale.ROOT));
            }
        }
        return cols;
    }

    private void addColumnIfMissing(Statement st, Set<String> existingCols, String tableName, String colName, String colDef) throws SQLException {
        if (!existingCols.contains(colName.toLowerCase(Locale.ROOT))) {
            st.execute("ALTER TABLE " + tableName + " ADD COLUMN " + colName + " " + colDef + ";");
            log.info("Đã bổ sung cột '{}' vào bảng {}.", colName, tableName);
        }
    }
}
