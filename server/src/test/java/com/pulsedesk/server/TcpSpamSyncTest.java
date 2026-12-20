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
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class TcpSpamSyncTest {

    @TempDir
    Path tempDir;

    private record TestEnv(
            ConversationRepository convRepo,
            MessageRepository msgRepo,
            ApiSessionManager sessionManager,
            SpamDetectionService spamService,
            PulseTcpSocketServer tcpServer
    ) {}

    private TestEnv startTestServer(String dbName) throws Exception {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve(dbName).toString());
        UserRepository userRepo = new UserRepository(db);
        ConversationRepository convRepo = new ConversationRepository(db);
        MessageRepository msgRepo = new MessageRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        DatabaseService dbService = new DatabaseService(db, userRepo, convRepo, msgRepo, kbRepo, new BCryptPasswordEncoder(10));

        ApiSessionManager sessionManager = new ApiSessionManager();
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

        long deadline = System.currentTimeMillis() + 5000L;
        while (tcpServer.getBoundPort() <= 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L);
        }
        assertTrue(tcpServer.getBoundPort() > 0, "TCP test server should bind an ephemeral port");
        return new TestEnv(convRepo, msgRepo, sessionManager, spamService, tcpServer);
    }

    @Test
    void tcpGroupSpamBlocksSenderOnlyWithoutMovingGroupToSpam() throws Exception {
        TestEnv env = startTestServer("tcp_group_spam.db");
        try {
            ConversationDocument group = new ConversationDocument();
            group.setId("grp_tcp_spam_test");
            group.setCustomerName("Nhóm Test Spam TCP");
            group.setGroup(true);
            group.setGroupCode("999001");
            group.setOwnerId("admin_minh@pulsedesk.vn");
            group.setMemberIds(List.of("admin_minh@pulsedesk.vn", "staff_lan@pulsedesk.vn"));
            env.convRepo().save(group);

            String adminToken = env.sessionManager().issueSession(
                    "uid_admin_minh", "admin_minh@pulsedesk.vn", "admin_minh", "Trần Minh Quân", UserRole.ADMIN
            ).token();

            try (Socket socket = new Socket("127.0.0.1", env.tcpServer().getBoundPort());
                 BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                socket.setSoTimeout(5000);
                assertEquals("SYSTEM", new JSONObject(reader.readLine()).optString("type"));

                sendPacket(writer, new JSONObject().put("action", "AUTH_TOKEN").put("token", adminToken));
                assertNotNull(readUntilType(reader, "AUTH_TOKEN_OK"));

                for (int i = 1; i <= 2; i++) {
                    String expectedId = "msg_" + i;
                    sendPacket(writer, new JSONObject()
                            .put("action", "CHAT_SEND")
                            .put("id", expectedId)
                            .put("conversationId", "grp_tcp_spam_test")
                            .put("senderName", "Trần Minh Quân")
                            .put("message", "hehe"));
                    waitForSavedMessage(env.msgRepo(), "grp_tcp_spam_test", expectedId);
                }

                sendPacket(writer, new JSONObject()
                        .put("action", "CHAT_SEND")
                        .put("id", "msg_3")
                        .put("conversationId", "grp_tcp_spam_test")
                        .put("senderName", "Trần Minh Quân")
                        .put("message", "hehe"));

                JSONObject spamBlocked = readUntilType(reader, "SPAM_BLOCKED");
                assertNotNull(spamBlocked, "Expected SPAM_BLOCKED on 3rd identical message");
                assertEquals("grp_tcp_spam_test", spamBlocked.optString("conversationId"));
                assertEquals("msg_3", spamBlocked.optString("messageId"));
                assertFalse(spamBlocked.optBoolean("movedToSpam"),
                        "Group chat must NEVER be auto-moved to Spam when 1 member spams");

                socket.setSoTimeout(300);
                assertNull(tryReadType(reader, "SPAM_STATUS_UPDATE"),
                        "Sender must NOT receive SPAM_STATUS_UPDATE for a group chat");
            }

            assertTrue(env.convRepo().findAllUserSpams().isEmpty(),
                    "user_spam_conversations must stay empty on group auto-spam");
            List<MessageDocument> savedMessages = env.msgRepo().findByConversationIdOrderByTimestampAsc("grp_tcp_spam_test");
            assertEquals(List.of("msg_1", "msg_2"), savedMessages.stream().map(MessageDocument::getId).toList());
        } finally {
            env.tcpServer().stopServer();
        }
    }

    @Test
    void tcpDmSpamBlocksSenderAndMovesOnlyRecipientToSpamInSqlite() throws Exception {
        TestEnv env = startTestServer("tcp_dm_spam.db");
        try {
            String dmId = "dm_admin_minh_pulsedesk_vn__staff_lan_pulsedesk_vn";
            String adminToken = env.sessionManager().issueSession(
                    "uid_admin_minh", "admin_minh@pulsedesk.vn", "admin_minh", "Trần Minh Quân", UserRole.ADMIN
            ).token();
            String staffToken = env.sessionManager().issueSession(
                    "uid_staff_lan", "staff_lan@pulsedesk.vn", "staff_lan", "Nguyễn Lan", UserRole.STAFF
            ).token();

            try (Socket adminSocket = new Socket("127.0.0.1", env.tcpServer().getBoundPort());
                 BufferedReader adminReader = new BufferedReader(new InputStreamReader(adminSocket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter adminWriter = new BufferedWriter(new OutputStreamWriter(adminSocket.getOutputStream(), StandardCharsets.UTF_8));
                 Socket staffSocket = new Socket("127.0.0.1", env.tcpServer().getBoundPort());
                 BufferedReader staffReader = new BufferedReader(new InputStreamReader(staffSocket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter staffWriter = new BufferedWriter(new OutputStreamWriter(staffSocket.getOutputStream(), StandardCharsets.UTF_8))) {

                adminSocket.setSoTimeout(5000);
                staffSocket.setSoTimeout(5000);
                assertEquals("SYSTEM", new JSONObject(adminReader.readLine()).optString("type"));
                assertEquals("SYSTEM", new JSONObject(staffReader.readLine()).optString("type"));

                sendPacket(adminWriter, new JSONObject().put("action", "AUTH_TOKEN").put("token", adminToken));
                assertNotNull(readUntilType(adminReader, "AUTH_TOKEN_OK"));

                sendPacket(staffWriter, new JSONObject().put("action", "AUTH_TOKEN").put("token", staffToken));
                assertNotNull(readUntilType(staffReader, "AUTH_TOKEN_OK"));

                for (int i = 1; i <= 2; i++) {
                    String expectedId = "dm_msg_" + i;
                    sendPacket(adminWriter, new JSONObject()
                            .put("action", "CHAT_SEND")
                            .put("id", expectedId)
                            .put("conversationId", dmId)
                            .put("senderName", "Trần Minh Quân")
                            .put("message", "hehe"));
                    waitForSavedMessage(env.msgRepo(), dmId, expectedId);
                }

                sendPacket(adminWriter, new JSONObject()
                        .put("action", "CHAT_SEND")
                        .put("id", "dm_msg_3")
                        .put("conversationId", dmId)
                        .put("senderName", "Trần Minh Quân")
                        .put("message", "hehe"));

                JSONObject spamBlocked = readUntilType(adminReader, "SPAM_BLOCKED");
                assertNotNull(spamBlocked, "Expected SPAM_BLOCKED for ADMIN sender");
                assertEquals(dmId, spamBlocked.optString("conversationId"));
                assertEquals("dm_msg_3", spamBlocked.optString("messageId"));
                assertTrue(spamBlocked.optBoolean("movedToSpam"));

                adminSocket.setSoTimeout(300);
                assertNull(tryReadType(adminReader, "SPAM_STATUS_UPDATE"),
                        "Sender must NEVER receive SPAM_STATUS_UPDATE pushing recipient into sender's Spam tab");

                JSONObject staffSpamStatus = readUntilType(staffReader, "SPAM_STATUS_UPDATE");
                assertNotNull(staffSpamStatus, "Recipient STAFF must receive SPAM_STATUS_UPDATE");
                assertEquals(dmId, staffSpamStatus.optString("conversationId"));
                assertTrue(staffSpamStatus.optBoolean("spam"));
            }

            List<ConversationRepository.UserSpamRow> rows = env.convRepo().findAllUserSpams();
            assertEquals(1, rows.size(), "Only the recipient should have a Spam row persisted");
            ConversationRepository.UserSpamRow row = rows.get(0);
            assertEquals("staff_lan_pulsedesk_vn", row.ownerKey());
            assertEquals(dmId, row.conversationId());
            assertTrue(row.spam());
            assertEquals("SYSTEM_ANTI_SPAM", row.markedBy());

            SpamDetectionService restartedService = new SpamDetectionService();
            restartedService.hydrateFromUserSpamRows(rows);
            assertTrue(restartedService.isConversationSpamForViewer(dmId, Set.of("staff_lan_pulsedesk_vn"), UserRole.STAFF));
            assertFalse(restartedService.isConversationSpamForViewer(dmId, Set.of("admin_minh_pulsedesk_vn"), UserRole.ADMIN));
        } finally {
            env.tcpServer().stopServer();
        }
    }

    private static void sendPacket(BufferedWriter writer, JSONObject packet) throws Exception {
        writer.write(packet.toString());
        writer.newLine();
        writer.flush();
    }

    private static void waitForSavedMessage(MessageRepository msgRepo, String convId, String expectedId) throws Exception {
        long saveDeadline = System.currentTimeMillis() + 5000L;
        while (msgRepo.findByConversationIdOrderByTimestampAsc(convId).stream()
                .noneMatch(m -> expectedId.equals(m.getId()))
                && System.currentTimeMillis() < saveDeadline) {
            Thread.sleep(25L);
        }
        assertTrue(msgRepo.findByConversationIdOrderByTimestampAsc(convId).stream()
                .anyMatch(m -> expectedId.equals(m.getId())),
                "Expected message " + expectedId + " to be persisted in SQLite");
    }

    private static JSONObject readUntilType(BufferedReader reader, String expectedType) throws Exception {
        for (int i = 0; i < 12; i++) {
            String line = reader.readLine();
            if (line == null) return null;
            JSONObject obj = new JSONObject(line);
            if (expectedType.equals(obj.optString("type"))) {
                return obj;
            }
        }
        return null;
    }

    private static JSONObject tryReadType(BufferedReader reader, String expectedType) throws Exception {
        try {
            return readUntilType(reader, expectedType);
        } catch (SocketTimeoutException ignored) {
            return null;
        }
    }
}
