package com.pulsedesk.server;

import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import com.pulsedesk.server.security.ApiSessionManager;
import com.pulsedesk.server.security.NonceChallengeManager;
import com.pulsedesk.server.security.RateLimiterFilter;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.security.SecuritySessionManager;
import com.pulsedesk.server.security.SpamDetectionService;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class TcpSpamSyncTest {

    @TempDir
    Path tempDir;

    @Test
    void tcpPathBlocksAdminDuplicateSpamAndPersistsFlagToSqlite() throws Exception {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("tcp_spam_sync.db").toString());
        UserRepository userRepo = new UserRepository(db);
        ConversationRepository convRepo = new ConversationRepository(db);
        MessageRepository msgRepo = new MessageRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        DatabaseService dbService = new DatabaseService(db, userRepo, convRepo, msgRepo, kbRepo, new BCryptPasswordEncoder(10));

        ConversationDocument group = new ConversationDocument();
        group.setId("grp_tcp_spam_test");
        group.setCustomerName("Nhóm Test Spam TCP");
        group.setGroup(true);
        group.setGroupCode("999001");
        group.setOwnerId("admin_minh@pulsedesk.vn");
        group.setMemberIds(List.of("admin_minh@pulsedesk.vn", "staff_lan@pulsedesk.vn"));
        convRepo.save(group);

        ApiSessionManager sessionManager = new ApiSessionManager();
        String adminToken = sessionManager.issueSession(
                "uid_admin_minh", "admin_minh@pulsedesk.vn", "admin_minh", "Trần Minh Quân", UserRole.ADMIN
        ).token();

        SpamDetectionService spamService = new SpamDetectionService();
        PulseTcpSocketServer tcpServer = new PulseTcpSocketServer(
                dbService,
                mock(NonceChallengeManager.class),
                mock(SecureAiRagEngine.class),
                new RsaKeyManager(),
                new SecuritySessionManager(),
                new RateLimiterFilter(),
                new SupportShiftAndLockService()
        );
        tcpServer.setConversationRepository(convRepo);
        tcpServer.setApiSessionManager(sessionManager);
        tcpServer.setSpamDetectionService(spamService);

        tcpServer.startServer();
        try {
            long deadline = System.currentTimeMillis() + 5000L;
            while (tcpServer.getBoundPort() <= 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25L);
            }
            int port = tcpServer.getBoundPort();
            assertTrue(port > 0, "TCP test server should bind an ephemeral port");

            try (Socket socket = new Socket("127.0.0.1", port);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                socket.setSoTimeout(5000);

                // Read welcome packet
                JSONObject welcome = new JSONObject(reader.readLine());
                assertEquals("SYSTEM", welcome.optString("type"));

                // Authenticate as ADMIN via AUTH_TOKEN
                writer.write(new JSONObject()
                        .put("action", "AUTH_TOKEN")
                        .put("token", adminToken)
                        .toString());
                writer.newLine();
                writer.flush();
                JSONObject authOk = readUntilType(reader, "AUTH_TOKEN_OK");
                assertNotNull(authOk, "Expected AUTH_TOKEN_OK packet");

                // Send 2 identical messages -> allowed & persisted (sender does not receive CHAT_MESSAGE echo)
                for (int i = 1; i <= 2; i++) {
                    String expectedId = "msg_" + i;
                    writer.write(new JSONObject()
                            .put("action", "CHAT_SEND")
                            .put("id", expectedId)
                            .put("conversationId", "grp_tcp_spam_test")
                            .put("senderName", "Trần Minh Quân")
                            .put("message", "hehe")
                            .toString());
                    writer.newLine();
                    writer.flush();
                    long saveDeadline = System.currentTimeMillis() + 5000L;
                    while (msgRepo.findByConversationIdOrderByTimestampAsc("grp_tcp_spam_test").stream()
                            .noneMatch(m -> expectedId.equals(m.getId()))
                            && System.currentTimeMillis() < saveDeadline) {
                        Thread.sleep(25L);
                    }
                    assertTrue(msgRepo.findByConversationIdOrderByTimestampAsc("grp_tcp_spam_test").stream()
                            .anyMatch(m -> expectedId.equals(m.getId())),
                            "Expected message " + expectedId + " to be persisted in SQLite");
                }

                // Send 3rd identical message -> blocked + SPAM_STATUS_UPDATE + persisted in SQLite
                writer.write(new JSONObject()
                        .put("action", "CHAT_SEND")
                        .put("id", "msg_3")
                        .put("conversationId", "grp_tcp_spam_test")
                        .put("senderName", "Trần Minh Quân")
                        .put("message", "hehe")
                        .toString());
                writer.newLine();
                writer.flush();

                JSONObject spamBlocked = null;
                JSONObject spamStatus = null;
                for (int i = 0; i < 6 && (spamBlocked == null || spamStatus == null); i++) {
                    String line = reader.readLine();
                    assertNotNull(line, "Unexpected EOF waiting for SPAM_BLOCKED and SPAM_STATUS_UPDATE");
                    JSONObject obj = new JSONObject(line);
                    String type = obj.optString("type");
                    if ("SPAM_BLOCKED".equals(type)) {
                        spamBlocked = obj;
                    } else if ("SPAM_STATUS_UPDATE".equals(type)) {
                        spamStatus = obj;
                    }
                }

                assertNotNull(spamBlocked, "Expected SPAM_BLOCKED packet on 3rd identical message");
                assertEquals("grp_tcp_spam_test", spamBlocked.optString("conversationId"));
                assertEquals("msg_3", spamBlocked.optString("messageId"));
                assertTrue(spamBlocked.optBoolean("movedToSpam"));

                assertNotNull(spamStatus, "Expected SPAM_STATUS_UPDATE packet");
                assertEquals("grp_tcp_spam_test", spamStatus.optString("conversationId"));
                assertTrue(spamStatus.optBoolean("spam"));
            }

            ConversationDocument persisted = convRepo.findById("grp_tcp_spam_test").orElseThrow();
            assertTrue(persisted.isSpam(), "SQLite conversation must persist spam=1 on TCP path");
            assertNotNull(persisted.getSpamReason());
            assertFalse(persisted.getSpamReason().isBlank());
            assertTrue(persisted.getSpamScore() > 0);
            assertNotNull(persisted.getSpamMarkedAt());
            assertEquals("SYSTEM_ANTI_SPAM", persisted.getSpamMarkedBy());

            List<MessageDocument> savedMessages = msgRepo.findByConversationIdOrderByTimestampAsc("grp_tcp_spam_test");
            assertEquals(2, savedMessages.size(), "Blocked 3rd message must NOT be saved in SQLite");
            assertEquals(List.of("msg_1", "msg_2"), savedMessages.stream().map(MessageDocument::getId).toList());

            SpamDetectionService restartedService = new SpamDetectionService();
            restartedService.hydrateFromConversations(convRepo.findAll());
            assertTrue(restartedService.isConversationSpam("grp_tcp_spam_test"),
                    "Fresh SpamDetectionService hydrated from SQLite must know conversation is spam");
        } finally {
            tcpServer.stopServer();
        }
    }

    private static JSONObject readUntilType(BufferedReader reader, String expectedType) throws Exception {
        for (int i = 0; i < 10; i++) {
            String line = reader.readLine();
            if (line == null) return null;
            JSONObject obj = new JSONObject(line);
            if (expectedType.equals(obj.optString("type"))) {
                return obj;
            }
        }
        return null;
    }
}
