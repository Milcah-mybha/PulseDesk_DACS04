package com.pulsedesk.server;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MessageIdPreservationTest {

    @TempDir
    Path tempDir;

    private DatabaseService buildService() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("msg_id_test.db").toString());
        return new DatabaseService(
                db,
                new UserRepository(db),
                new ConversationRepository(db),
                new MessageRepository(db),
                new KnowledgeBaseRepository(db),
                new BCryptPasswordEncoder(10)
        );
    }

    @Test
    void preservesPreferredClientMessageIdWhenProvided() throws Exception {
        DatabaseService dbService = buildService();

        MessageDocument saved = dbService.saveIncomingMessageAsync(
                "  msg_179587_abcd1234  ",
                "support_test_smoke",
                "leobui12@gmail.com",
                "Leo Bui",
                SenderType.STAFF,
                "Xin chào anh/chị",
                null
        ).get();

        assertEquals("msg_179587_abcd1234", saved.getId());
    }

    @Test
    void generatesIdInSqliteWhenPreferredIdBlankOrNull() throws Exception {
        DatabaseService dbService = buildService();

        MessageDocument savedNull = dbService.saveIncomingMessageAsync(
                null,
                "support_test_smoke",
                "leobui12@gmail.com",
                "Leo Bui",
                SenderType.STAFF,
                "Tin nhắn 1",
                null
        ).get();
        assertNotNull(savedNull.getId());
        assertTrue(savedNull.getId().startsWith("msg_"));

        MessageDocument savedBlank = dbService.saveIncomingMessageAsync(
                "   ",
                "support_test_smoke",
                "leobui12@gmail.com",
                "Leo Bui",
                SenderType.STAFF,
                "Tin nhắn 2",
                null
        ).get();
        assertNotNull(savedBlank.getId());
        assertNotEquals(savedNull.getId(), savedBlank.getId());
    }
}
