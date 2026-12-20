package com.pulsedesk.server;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.AttachmentRepository;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.InvoiceRequestRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.InvoiceWorkflowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqliteServerPersistenceTest {

    @TempDir
    Path tempDir;

    @Test
    void sqliteEnablesWalModeAndForeignKeys() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("wal_fk.db").toString());
        assertEquals("wal", db.getJournalMode().toLowerCase());
        assertTrue(db.ping());

        // Cố tình chèn message không có conversation cha -> phải bị FOREIGN KEY chặn
        assertThrows(RuntimeException.class, () -> db.withWriteConnection(conn -> {
            try (Statement st = conn.createStatement()) {
                st.execute("INSERT INTO messages (id, conversation_id, content) VALUES ('m_orphan', 'no_such_conv', 'hi')");
            }
            return null;
        }));
    }

    @Test
    void persistsUsersConversationsMessagesAndInvoiceRequestsAcrossRestart() throws Exception {
        String dbFile = tempDir.resolve("server_persist.db").toString();

        // Instance 1
        SqliteDatabaseManager db1 = new SqliteDatabaseManager(dbFile);
        UserRepository users1 = new UserRepository(db1);
        ConversationRepository convs1 = new ConversationRepository(db1);
        MessageRepository msgs1 = new MessageRepository(db1);
        KnowledgeBaseRepository kb1 = new KnowledgeBaseRepository(db1);
        InvoiceRequestRepository invRepo1 = new InvoiceRequestRepository(db1);
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);

        DatabaseService svc1 = new DatabaseService(db1, users1, convs1, msgs1, kb1, encoder);
        svc1.seedInitialDataIfEmptyAsync().get();

        UserDocument registered = svc1.registerUserAsync("Bùi Hà My", "mybh@vku.udn.vn", "staff_mybh", "Secret@123", UserRole.STAFF).get();
        assertNotNull(registered.getId());
        assertTrue(svc1.authenticateAsync("mybh@vku.udn.vn", "Secret@123").get().isPresent());
        assertTrue(svc1.authenticateAsync("mybh@vku.udn.vn", "wrong").get().isEmpty());

        MessageDocument savedMsg = svc1.saveIncomingMessageAsync(
                "msg_persist_01",
                "support_kh_01",
                "kh01@gmail.com",
                "Khách Hàng 1",
                SenderType.CUSTOMER,
                "Xuất giúp em hóa đơn VAT đơn #DH2026 10 triệu",
                null
        ).get();
        assertEquals("msg_persist_01", savedMsg.getId());

        ConversationDocument grp = new ConversationDocument();
        grp.setId("grp_test_1");
        grp.setGroup(true);
        grp.setGroupCode("TEAM01");
        grp.setCustomerName("Tổ CSKH");
        grp.setMemberIds(List.of("staff_mybh", "admin_01"));
        convs1.save(grp);

        InvoiceWorkflowService invSvc1 = new InvoiceWorkflowService();
        invSvc1.setInvoiceRequestRepository(invRepo1);
        var req = invSvc1.createRequest(
                "support_kh_01", "#DH2026", "Công ty VKU", "0101234567",
                "ketoan@vku.vn", "Laptop Pro", 10_000_000L, 8, "staff_mybh", "Bùi Hà My"
        );
        invSvc1.markIssued(req, "Admin Leo", invSvc1.nextInvoiceNumber(), "file_inv_1", "HoaDon_DH2026.pdf", "a".repeat(64), 2048L);

        // Instance 2 (giả lập khởi động lại Server đọc từ cùng file SQLite)
        SqliteDatabaseManager db2 = new SqliteDatabaseManager(dbFile);
        UserRepository users2 = new UserRepository(db2);
        ConversationRepository convs2 = new ConversationRepository(db2);
        MessageRepository msgs2 = new MessageRepository(db2);
        InvoiceRequestRepository invRepo2 = new InvoiceRequestRepository(db2);
        AttachmentRepository attRepo2 = new AttachmentRepository(db2);

        assertTrue(users2.findByEmail("mybh@vku.udn.vn").isPresent());
        assertEquals(1, msgs2.findByConversationIdOrderByTimestampAsc("support_kh_01").size());
        assertTrue(convs2.findById("grp_test_1").isPresent());
        assertNotNull(attRepo2);

        InvoiceWorkflowService invSvc2 = new InvoiceWorkflowService();
        invSvc2.setInvoiceRequestRepository(invRepo2);
        invSvc2.loadPersistedRequests();

        var reloaded = invSvc2.findById(req.id());
        assertTrue(reloaded.isPresent());
        assertEquals(InvoiceWorkflowService.STATUS_ISSUED, reloaded.get().status());
        assertEquals("HoaDon_DH2026.pdf", reloaded.get().pdfFileName());
        assertEquals(10_800_000L, reloaded.get().totalVnd());
    }
}
