package com.pulsedesk.server;

import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LoginRbacVerificationTest {

    @SuppressWarnings("unchecked")
    @Test
    void adminCannotLoginThroughStaffOrCustomerPortal() throws Exception {
        DatabaseService dbService = mock(DatabaseService.class);
        UserDocument adminUser = new UserDocument("leobui12@gmail.com", "admin_leobui12", "Leo Bui", "hashed", UserRole.ADMIN);
        adminUser.setId("6b0305fda3739b73d363f2c5");

        when(dbService.authenticateAsync("leobui12@gmail.com", "secret"))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(adminUser)));

        PulseDeskApiController controller = new PulseDeskApiController(
                dbService,
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                mock(KnowledgeBaseRepository.class),
                mock(SecureAiRagEngine.class),
                new SupportShiftAndLockService(),
                mock(PulseTcpSocketServer.class)
        );

        // 1. ADMIN chọn cổng STAFF -> bị chặn 403 FORBIDDEN + ROLE_MISMATCH
        ResponseEntity<?> staffAttempt = controller.login(Map.of(
                "identifier", "leobui12@gmail.com",
                "password", "secret",
                "expectedRole", "STAFF"
        )).get();
        assertEquals(HttpStatus.FORBIDDEN, staffAttempt.getStatusCode());
        Map<String, Object> staffBody = (Map<String, Object>) staffAttempt.getBody();
        assertNotNull(staffBody);
        assertEquals("FAILED", staffBody.get("status"));
        assertEquals("ROLE_MISMATCH", staffBody.get("code"));

        // 2. ADMIN chọn đúng cổng ADMIN -> 200 OK
        ResponseEntity<?> adminAttempt = controller.login(Map.of(
                "identifier", "leobui12@gmail.com",
                "password", "secret",
                "expectedRole", "ADMIN"
        )).get();
        assertEquals(HttpStatus.OK, adminAttempt.getStatusCode());
        Map<String, Object> adminBody = (Map<String, Object>) adminAttempt.getBody();
        assertNotNull(adminBody);
        assertEquals("SUCCESS", adminBody.get("status"));
        assertEquals("ADMIN", adminBody.get("role"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void staffCannotLoginThroughAdminPortal() throws Exception {
        DatabaseService dbService = mock(DatabaseService.class);
        UserDocument staffUser = new UserDocument("vuhk06@gmail.com", "staff_vuhk06", "Van Vu Nguyen", "hashed", UserRole.STAFF);
        staffUser.setId("6b030260dad9282d0f973d22");

        when(dbService.authenticateAsync("vuhk06@gmail.com", "secret"))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(staffUser)));

        PulseDeskApiController controller = new PulseDeskApiController(
                dbService,
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                mock(KnowledgeBaseRepository.class),
                mock(SecureAiRagEngine.class),
                new SupportShiftAndLockService(),
                mock(PulseTcpSocketServer.class)
        );

        ResponseEntity<?> adminAttempt = controller.login(Map.of(
                "identifier", "vuhk06@gmail.com",
                "password", "secret",
                "expectedRole", "ADMIN"
        )).get();
        assertEquals(HttpStatus.FORBIDDEN, adminAttempt.getStatusCode());
        Map<String, Object> body = (Map<String, Object>) adminAttempt.getBody();
        assertNotNull(body);
        assertEquals("ROLE_MISMATCH", body.get("code"));

        ResponseEntity<?> validAttempt = controller.login(Map.of(
                "identifier", "vuhk06@gmail.com",
                "password", "secret",
                "expectedRole", "STAFF"
        )).get();
        assertEquals(HttpStatus.OK, validAttempt.getStatusCode());
    }
}
