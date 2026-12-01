package com.pulsedesk.server;

import com.mongodb.client.result.UpdateResult;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class MessageIdPreservationTest {

    @Test
    void preservesPreferredClientMessageIdWhenProvided() throws Exception {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        MessageRepository messageRepository = mock(MessageRepository.class);
        DatabaseService dbService = new DatabaseService(
                mongoTemplate,
                mock(UserRepository.class),
                mock(ConversationRepository.class),
                messageRepository,
                mock(KnowledgeBaseRepository.class),
                mock(PasswordEncoder.class)
        );

        when(messageRepository.save(any(MessageDocument.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(mongoTemplate.upsert(any(Query.class), any(Update.class), eq(com.pulsedesk.server.model.ConversationDocument.class)))
                .thenReturn(UpdateResult.unacknowledged());

        MessageDocument saved = dbService.saveIncomingMessageAsync(
                "  msg_179587_abcd1234  ",
                "support_test_smoke",
                "leobui12@gmail.com",
                "Leo Bui",
                SenderType.STAFF,
                "Xin chào anh/chị",
                null
        ).get();

        ArgumentCaptor<MessageDocument> captor = ArgumentCaptor.forClass(MessageDocument.class);
        verify(messageRepository).save(captor.capture());
        assertEquals("msg_179587_abcd1234", captor.getValue().getId());
        assertEquals("msg_179587_abcd1234", saved.getId());
    }

    @Test
    void leavesIdNullForMongoGenerationWhenPreferredIdBlankOrNull() throws Exception {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        MessageRepository messageRepository = mock(MessageRepository.class);
        DatabaseService dbService = new DatabaseService(
                mongoTemplate,
                mock(UserRepository.class),
                mock(ConversationRepository.class),
                messageRepository,
                mock(KnowledgeBaseRepository.class),
                mock(PasswordEncoder.class)
        );

        when(messageRepository.save(any(MessageDocument.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(mongoTemplate.upsert(any(Query.class), any(Update.class), eq(com.pulsedesk.server.model.ConversationDocument.class)))
                .thenReturn(UpdateResult.unacknowledged());

        MessageDocument savedNull = dbService.saveIncomingMessageAsync(
                null,
                "support_test_smoke",
                "leobui12@gmail.com",
                "Leo Bui",
                SenderType.STAFF,
                "Tin nhắn 1",
                null
        ).get();
        assertNull(savedNull.getId());

        MessageDocument savedBlank = dbService.saveIncomingMessageAsync(
                "   ",
                "support_test_smoke",
                "leobui12@gmail.com",
                "Leo Bui",
                SenderType.STAFF,
                "Tin nhắn 2",
                null
        ).get();
        assertNull(savedBlank.getId());
    }
}
