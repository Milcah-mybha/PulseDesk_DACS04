package com.pulsedesk.data.local

import com.pulsedesk.data.MockData
import com.pulsedesk.model.*
import java.sql.Connection
import java.sql.DriverManager

/**
 * Quản lý cơ sở dữ liệu cục bộ SQLite (Offline Cache & Persistence Layer) cho PulseDesk Desktop.
 * Tối ưu hiệu năng đồng thời với WAL Mode, đánh chỉ mục truy vấn, toàn vẹn khóa ngoại
 * và lưu trữ đầy đủ Chat 1-1, Chat Nhóm, Tệp đính kèm SHA-256 và Tài liệu RAG.
 */
object DatabaseManager {
    private val profileSuffix: String = (
        System.getProperty("pulsedesk.profile")
            ?: System.getenv("PULSEDESK_PROFILE")
            ?: ""
    ).trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")

    private val DB_FILE: String = if (profileSuffix.isBlank()) "pulsedesk.db" else "pulsedesk_$profileSuffix.db"
    private val DB_URL: String = "jdbc:sqlite:$DB_FILE"
    private const val CURRENT_SCHEMA_VERSION = "4"

    init {
        initDatabase()
    }

    private fun getConnection(): Connection {
        val conn = DriverManager.getConnection(DB_URL)
        conn.createStatement().use { stmt ->
            stmt.execute("PRAGMA synchronous=NORMAL;")
            stmt.execute("PRAGMA foreign_keys=ON;")
            stmt.execute("PRAGMA busy_timeout=5000;")
        }
        return conn
    }

    @Synchronized
    private fun initDatabase() {
        getConnection().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("PRAGMA journal_mode=WAL;")
                stmt.execute(
                    """
                    CREATE TABLE IF NOT EXISTS settings (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    );
                    """.trimIndent()
                )
            }

            val existingVersion = getSettingInternal(conn, "schema_version", "1")
            if (existingVersion != CURRENT_SCHEMA_VERSION) {
                migrateSchemaToV3(conn)
            } else {
                createSchemaTables(conn)
                seedIfEmpty(conn)
            }
            purgeAutoCreatedMockData(conn)
            deduplicateLegacyLocalTwins(conn)
        }
    }

    private fun deduplicateLegacyLocalTwins(conn: Connection) {
        conn.createStatement().use { stmt ->
            stmt.execute(
                """
                DELETE FROM messages
                WHERE (id LIKE 'msg_%' OR id LIKE 'sock_%')
                  AND EXISTS (
                      SELECT 1 FROM messages m2
                      WHERE m2.conversation_id = messages.conversation_id
                        AND m2.id <> messages.id
                        AND m2.id NOT LIKE 'msg_%'
                        AND m2.id NOT LIKE 'sock_%'
                        AND m2.sender_type = messages.sender_type
                        AND LOWER(TRIM(m2.sender_name, ' ' || CHAR(10) || CHAR(13) || CHAR(9))) = LOWER(TRIM(messages.sender_name, ' ' || CHAR(10) || CHAR(13) || CHAR(9)))
                        AND TRIM(m2.message, ' ' || CHAR(10) || CHAR(13) || CHAR(9)) = TRIM(messages.message, ' ' || CHAR(10) || CHAR(13) || CHAR(9))
                        AND COALESCE(m2.file_name, '') = COALESCE(messages.file_name, '')
                        AND m2.timestamp = messages.timestamp
                  );
                """.trimIndent()
            )
        }
    }

    private fun purgeAutoCreatedMockData(conn: Connection) {
        conn.createStatement().use { stmt ->
            stmt.execute(
                """
                DELETE FROM messages
                WHERE conversation_id IN ('conv_1', 'conv_2', 'conv_3', 'conv_4')
                   OR conversation_id LIKE '%staff_01_pulsedesk_vn%'
                   OR conversation_id LIKE '%admin_pulsedesk_vn%';
                """.trimIndent()
            )
            stmt.execute(
                """
                DELETE FROM conversations
                WHERE id IN ('conv_1', 'conv_2', 'conv_3', 'conv_4')
                   OR id LIKE '%staff_01_pulsedesk_vn%'
                   OR id LIKE '%admin_pulsedesk_vn%';
                """.trimIndent()
            )
        }
    }

    private fun migrateSchemaToV3(conn: Connection) {
        createSchemaTables(conn)
        ensureColumnExists(conn, "conversations", "is_group", "INTEGER NOT NULL DEFAULT 0")
        ensureColumnExists(conn, "conversations", "group_code", "TEXT NOT NULL DEFAULT ''")
        ensureColumnExists(conn, "conversations", "member_count", "INTEGER NOT NULL DEFAULT 1")
        ensureColumnExists(conn, "conversations", "members_csv", "TEXT NOT NULL DEFAULT ''")
        ensureColumnExists(conn, "messages", "sender_name", "TEXT NOT NULL DEFAULT ''")
        ensureColumnExists(conn, "messages", "sender_avatar", "TEXT NOT NULL DEFAULT ''")
        seedIfEmpty(conn)
        saveSettingInternal(conn, "schema_version", CURRENT_SCHEMA_VERSION)
    }

    private fun ensureColumnExists(conn: Connection, tableName: String, columnName: String, columnDef: String) {
        val existingCols = mutableSetOf<String>()
        conn.createStatement().use { stmt ->
            val rs = stmt.executeQuery("PRAGMA table_info($tableName);")
            while (rs.next()) {
                existingCols.add(rs.getString("name").lowercase())
            }
        }
        if (columnName.lowercase() !in existingCols) {
            conn.createStatement().use { stmt ->
                stmt.execute("ALTER TABLE $tableName ADD COLUMN $columnName $columnDef;")
            }
        }
    }

    private fun createSchemaTables(conn: Connection) {
        conn.createStatement().use { stmt ->
            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS conversations (
                    id TEXT PRIMARY KEY,
                    customer_name TEXT NOT NULL,
                    topic TEXT NOT NULL,
                    is_vip INTEGER NOT NULL DEFAULT 0,
                    is_online INTEGER NOT NULL DEFAULT 0,
                    last_message TEXT NOT NULL,
                    timestamp TEXT NOT NULL,
                    unread_count INTEGER NOT NULL DEFAULT 0,
                    category TEXT NOT NULL,
                    avatar_initials TEXT NOT NULL,
                    avatar_color_index INTEGER NOT NULL DEFAULT 0,
                    is_group INTEGER NOT NULL DEFAULT 0,
                    group_code TEXT NOT NULL DEFAULT '',
                    member_count INTEGER NOT NULL DEFAULT 1,
                    members_csv TEXT NOT NULL DEFAULT ''
                );
                """.trimIndent()
            )

            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS messages (
                    id TEXT PRIMARY KEY,
                    conversation_id TEXT NOT NULL,
                    sender_type TEXT NOT NULL,
                    message TEXT NOT NULL,
                    timestamp TEXT NOT NULL,
                    is_delivered INTEGER NOT NULL DEFAULT 1,
                    file_id TEXT,
                    file_name TEXT,
                    file_size TEXT,
                    verification_hash TEXT,
                    sender_name TEXT NOT NULL DEFAULT '',
                    sender_avatar TEXT NOT NULL DEFAULT '',
                    FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
                );
                """.trimIndent()
            )

            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS knowledge_articles (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    category TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    tags_csv TEXT NOT NULL,
                    last_updated TEXT NOT NULL,
                    views_count INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent()
            )

            // Đánh chỉ mục tối ưu tốc độ truy xuất lịch sử chat và lọc nhóm
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_conv_time ON messages(conversation_id);")
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_conversations_group ON conversations(is_group, group_code);")
        }
    }

    private fun seedIfEmpty(conn: Connection) {
        val convCount = conn.createStatement().use { stmt ->
            val rs = stmt.executeQuery("SELECT COUNT(*) FROM conversations")
            if (rs.next()) rs.getInt(1) else 0
        }
        if (convCount == 0) {
            MockData.conversations.forEach { conv ->
                insertConversationInternal(conn, conv)
                MockData.getMessagesFor(conv.id).forEach { msg ->
                    insertMessageInternal(conn, msg)
                }
            }
        }

        val kbCount = conn.createStatement().use { stmt ->
            val rs = stmt.executeQuery("SELECT COUNT(*) FROM knowledge_articles")
            if (rs.next()) rs.getInt(1) else 0
        }
        if (kbCount == 0) {
            MockData.knowledgeBase.forEach { item ->
                insertKnowledgeInternal(conn, item)
            }
        }
    }

    private fun insertConversationInternal(conn: Connection, conv: Conversation) {
        val sql = """
            INSERT INTO conversations 
            (id, customer_name, topic, is_vip, is_online, last_message, timestamp, unread_count, category, avatar_initials, avatar_color_index, is_group, group_code, member_count, members_csv)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                customer_name = excluded.customer_name,
                topic = excluded.topic,
                is_vip = excluded.is_vip,
                is_online = excluded.is_online,
                last_message = excluded.last_message,
                timestamp = excluded.timestamp,
                unread_count = excluded.unread_count,
                category = excluded.category,
                avatar_initials = excluded.avatar_initials,
                avatar_color_index = excluded.avatar_color_index,
                is_group = excluded.is_group,
                group_code = excluded.group_code,
                member_count = excluded.member_count,
                members_csv = excluded.members_csv
        """.trimIndent()
        conn.prepareStatement(sql).use { pstmt ->
            pstmt.setString(1, conv.id)
            pstmt.setString(2, conv.customerName)
            pstmt.setString(3, conv.topic)
            pstmt.setInt(4, if (conv.isVip) 1 else 0)
            pstmt.setInt(5, if (conv.isOnline) 1 else 0)
            pstmt.setString(6, conv.lastMessage)
            pstmt.setString(7, conv.timestamp)
            pstmt.setInt(8, conv.unreadCount)
            pstmt.setString(9, conv.category.name)
            pstmt.setString(10, conv.avatarInitials)
            pstmt.setInt(11, conv.avatarColorIndex)
            pstmt.setInt(12, if (conv.isGroup) 1 else 0)
            pstmt.setString(13, conv.groupCode)
            pstmt.setInt(14, conv.memberCount)
            pstmt.setString(15, conv.members.joinToString("|"))
            pstmt.executeUpdate()
        }
    }

    private fun insertMessageInternal(conn: Connection, msg: ChatMessage) {
        // Đảm bảo khóa ngoại conversation_id luôn tồn tại trước khi chèn tin nhắn
        val exists = conn.prepareStatement("SELECT 1 FROM conversations WHERE id = ?").use { chk ->
            chk.setString(1, msg.conversationId)
            chk.executeQuery().next()
        }
        if (!exists) {
            val fallbackConv = Conversation(
                id = msg.conversationId,
                customerName = if (msg.conversationId.startsWith("grp_")) "Nhóm hội thoại mới" else "Khách hàng PulseDesk",
                avatarInitials = if (msg.conversationId.startsWith("grp_")) "👥" else "KH",
                topic = "Trao đổi trực tuyến",
                lastMessage = msg.message.ifBlank { msg.fileAttachment?.fileName ?: "" },
                timestamp = msg.timestamp,
                isOnline = true,
                isGroup = msg.conversationId.startsWith("grp_")
            )
            insertConversationInternal(conn, fallbackConv)
        }

        val sql = """
            INSERT OR REPLACE INTO messages 
            (id, conversation_id, sender_type, message, timestamp, is_delivered, file_id, file_name, file_size, verification_hash, sender_name, sender_avatar)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()
        conn.prepareStatement(sql).use { pstmt ->
            pstmt.setString(1, msg.id)
            pstmt.setString(2, msg.conversationId)
            pstmt.setString(3, msg.senderType.name)
            pstmt.setString(4, msg.message)
            pstmt.setString(5, msg.timestamp)
            pstmt.setInt(6, if (msg.isDelivered) 1 else 0)
            pstmt.setString(7, msg.fileAttachment?.fileId)
            pstmt.setString(8, msg.fileAttachment?.fileName)
            pstmt.setString(9, msg.fileAttachment?.fileSize)
            pstmt.setString(10, msg.fileAttachment?.verificationHash)
            pstmt.setString(11, msg.senderName)
            pstmt.setString(12, msg.senderAvatar)
            pstmt.executeUpdate()
        }
    }

    private fun insertKnowledgeInternal(conn: Connection, item: KnowledgeItem) {
        val sql = """
            INSERT OR REPLACE INTO knowledge_articles 
            (id, title, category, summary, tags_csv, last_updated, views_count)
            VALUES (?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()
        conn.prepareStatement(sql).use { pstmt ->
            pstmt.setString(1, item.id)
            pstmt.setString(2, item.title)
            pstmt.setString(3, item.category)
            pstmt.setString(4, item.summary)
            pstmt.setString(5, item.tags.joinToString(","))
            pstmt.setString(6, item.lastUpdated)
            pstmt.setInt(7, item.viewsCount)
            pstmt.executeUpdate()
        }
    }

    fun getAllConversations(): List<Conversation> {
        val list = mutableListOf<Conversation>()
        getConnection().use { conn ->
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT * FROM conversations ORDER BY rowid ASC")
                while (rs.next()) {
                    val catStr = rs.getString("category")
                    val cat = runCatching { ConversationCategory.valueOf(catStr) }.getOrDefault(ConversationCategory.ALL)
                    val membersRaw = rs.getString("members_csv") ?: ""
                    val membersList = if (membersRaw.isBlank()) emptyList() else membersRaw.split("|")
                    list.add(
                        Conversation(
                            id = rs.getString("id"),
                            customerName = rs.getString("customer_name"),
                            topic = rs.getString("topic"),
                            isVip = rs.getInt("is_vip") == 1,
                            isOnline = rs.getInt("is_online") == 1,
                            lastMessage = rs.getString("last_message"),
                            timestamp = rs.getString("timestamp"),
                            unreadCount = rs.getInt("unread_count"),
                            category = cat,
                            avatarInitials = rs.getString("avatar_initials"),
                            avatarColorIndex = rs.getInt("avatar_color_index"),
                            isGroup = rs.getInt("is_group") == 1,
                            groupCode = rs.getString("group_code") ?: "",
                            memberCount = rs.getInt("member_count"),
                            members = membersList
                        )
                    )
                }
            }
        }
        return list
    }

    fun getMessagesForConversation(convId: String): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        getConnection().use { conn ->
            val sql = "SELECT * FROM messages WHERE conversation_id = ? ORDER BY rowid ASC"
            conn.prepareStatement(sql).use { pstmt ->
                pstmt.setString(1, convId)
                val rs = pstmt.executeQuery()
                while (rs.next()) {
                    val senderStr = rs.getString("sender_type")
                    val sender = runCatching { MessageSenderType.valueOf(senderStr) }.getOrDefault(MessageSenderType.CUSTOMER)
                    val fileName = rs.getString("file_name")
                    val attachment = if (!fileName.isNullOrBlank()) {
                        FileAttachment(
                            fileId = rs.getString("file_id") ?: "sample_return_receipt",
                            fileName = fileName,
                            fileSize = rs.getString("file_size") ?: "1.0 MB",
                            isVerified = true,
                            verificationHash = rs.getString("verification_hash") ?: ""
                        )
                    } else null

                    list.add(
                        ChatMessage(
                            id = rs.getString("id"),
                            conversationId = rs.getString("conversation_id"),
                            senderType = sender,
                            message = rs.getString("message"),
                            timestamp = rs.getString("timestamp"),
                            isDelivered = rs.getInt("is_delivered") == 1,
                            fileAttachment = attachment,
                            senderName = rs.getString("sender_name") ?: "",
                            senderAvatar = rs.getString("sender_avatar") ?: ""
                        )
                    )
                }
            }
        }
        return list
    }

    fun saveMessage(msg: ChatMessage) {
        getConnection().use { conn ->
            insertMessageInternal(conn, msg)
        }
    }

    @Synchronized
    fun saveMessagesBatch(messages: List<ChatMessage>) {
        if (messages.isEmpty()) return
        getConnection().use { conn ->
            val autoCommitPrev = conn.autoCommit
            conn.autoCommit = false
            try {
                val ensuredConvIds = HashSet<String>()
                messages.forEach { msg ->
                    if (ensuredConvIds.add(msg.conversationId)) {
                        ensureConversationForMessage(conn, msg)
                    }
                }
                val sql = """
                    INSERT OR REPLACE INTO messages 
                    (id, conversation_id, sender_type, message, timestamp, is_delivered, file_id, file_name, file_size, verification_hash, sender_name, sender_avatar)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
                conn.prepareStatement(sql).use { pstmt ->
                    messages.forEach { msg ->
                        bindMessageStatement(pstmt, msg)
                        pstmt.addBatch()
                    }
                    pstmt.executeBatch()
                }
                conn.commit()
            } catch (ex: Exception) {
                runCatching { conn.rollback() }
                throw ex
            } finally {
                conn.autoCommit = autoCommitPrev
            }
        }
    }

    private fun ensureConversationForMessage(conn: Connection, msg: ChatMessage) {
        val exists = conn.prepareStatement("SELECT 1 FROM conversations WHERE id = ?").use { chk ->
            chk.setString(1, msg.conversationId)
            chk.executeQuery().next()
        }
        if (!exists) {
            val fallbackConv = Conversation(
                id = msg.conversationId,
                customerName = if (msg.conversationId.startsWith("grp_")) "Nhóm hội thoại mới" else "Khách hàng PulseDesk",
                avatarInitials = if (msg.conversationId.startsWith("grp_")) "👥" else "KH",
                topic = "Trao đổi trực tuyến",
                lastMessage = msg.message.ifBlank { msg.fileAttachment?.fileName ?: "" },
                timestamp = msg.timestamp,
                isOnline = true,
                isGroup = msg.conversationId.startsWith("grp_")
            )
            insertConversationInternal(conn, fallbackConv)
        }
    }

    private fun bindMessageStatement(pstmt: java.sql.PreparedStatement, msg: ChatMessage) {
        pstmt.setString(1, msg.id)
        pstmt.setString(2, msg.conversationId)
        pstmt.setString(3, msg.senderType.name)
        pstmt.setString(4, msg.message)
        pstmt.setString(5, msg.timestamp)
        pstmt.setInt(6, if (msg.isDelivered) 1 else 0)
        pstmt.setString(7, msg.fileAttachment?.fileId)
        pstmt.setString(8, msg.fileAttachment?.fileName)
        pstmt.setString(9, msg.fileAttachment?.fileSize)
        pstmt.setString(10, msg.fileAttachment?.verificationHash)
        pstmt.setString(11, msg.senderName)
        pstmt.setString(12, msg.senderAvatar)
    }

    fun deleteMessagesByIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        getConnection().use { conn ->
            val autoCommitPrev = conn.autoCommit
            conn.autoCommit = false
            try {
                conn.prepareStatement("DELETE FROM messages WHERE id = ?").use { pstmt ->
                    ids.forEach { id ->
                        if (id.isNotBlank()) {
                            pstmt.setString(1, id)
                            pstmt.addBatch()
                        }
                    }
                    pstmt.executeBatch()
                }
                conn.commit()
            } catch (ex: Exception) {
                runCatching { conn.rollback() }
                throw ex
            } finally {
                conn.autoCommit = autoCommitPrev
            }
        }
    }

    fun updateUserMessagesProfile(oldSenderName: String, newSenderName: String, newSenderAvatar: String) {
        if (oldSenderName.isBlank()) return
        getConnection().use { conn ->
            val sql = "UPDATE messages SET sender_name = ?, sender_avatar = ? WHERE LOWER(sender_name) = LOWER(?)"
            conn.prepareStatement(sql).use { pstmt ->
                pstmt.setString(1, newSenderName)
                pstmt.setString(2, newSenderAvatar)
                pstmt.setString(3, oldSenderName.trim())
                pstmt.executeUpdate()
            }
        }
    }

    fun updateConversation(conv: Conversation) {
        getConnection().use { conn ->
            insertConversationInternal(conn, conv)
        }
    }

    fun markAsRead(convId: String) {
        getConnection().use { conn ->
            val sql = "UPDATE conversations SET unread_count = 0 WHERE id = ?"
            conn.prepareStatement(sql).use { pstmt ->
                pstmt.setString(1, convId)
                pstmt.executeUpdate()
            }
        }
    }

    fun getAllKnowledgeArticles(): List<KnowledgeItem> {
        val list = mutableListOf<KnowledgeItem>()
        getConnection().use { conn ->
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT * FROM knowledge_articles ORDER BY rowid ASC")
                while (rs.next()) {
                    val tagsRaw = rs.getString("tags_csv") ?: ""
                    val tags = tagsRaw.split(",").map { it.trim() }.filter { it.isNotBlank() }
                    list.add(
                        KnowledgeItem(
                            id = rs.getString("id"),
                            title = rs.getString("title"),
                            category = rs.getString("category"),
                            summary = rs.getString("summary"),
                            tags = tags,
                            lastUpdated = rs.getString("last_updated"),
                            viewsCount = rs.getInt("views_count")
                        )
                    )
                }
            }
        }
        return list
    }

    fun saveKnowledgeArticle(item: KnowledgeItem) {
        getConnection().use { conn ->
            insertKnowledgeInternal(conn, item)
        }
    }

    fun getSetting(key: String, defaultValue: String): String {
        getConnection().use { conn ->
            return getSettingInternal(conn, key, defaultValue)
        }
    }

    fun saveSetting(key: String, value: String) {
        getConnection().use { conn ->
            saveSettingInternal(conn, key, value)
        }
    }

    private fun getSettingInternal(conn: Connection, key: String, defaultValue: String): String {
        val sql = "SELECT value FROM settings WHERE key = ?"
        conn.prepareStatement(sql).use { pstmt ->
            pstmt.setString(1, key)
            val rs = pstmt.executeQuery()
            if (rs.next()) return rs.getString("value")
        }
        return defaultValue
    }

    private fun saveSettingInternal(conn: Connection, key: String, value: String) {
        val sql = "INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)"
        conn.prepareStatement(sql).use { pstmt ->
            pstmt.setString(1, key)
            pstmt.setString(2, value)
            pstmt.executeUpdate()
        }
    }
}
