package com.pulsedesk.server;

import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.SpamDetectionService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpamDetectionServiceTest {

    @Test
    void detectsFloodSpamAndMovesConversationToSpamFolder() {
        SpamDetectionService service = new SpamDetectionService();
        String convId = "support_flood_cust";
        long baseTime = 1_700_000_000_000L;

        for (int i = 1; i <= 4; i++) {
            var res = service.evaluateIncomingMessageAt(convId, "cust1", UserRole.CUSTOMER, "Tin nhắn " + i, baseTime + i * 500L);
            assertFalse(res.blocked(), "Message " + i + " should not be blocked yet");
        }

        // 5th message within 10s triggers flood spam + moves to Spam folder
        var fifth = service.evaluateIncomingMessageAt(convId, "cust1", UserRole.CUSTOMER, "Tin nhắn 5", baseTime + 2500L);
        assertTrue(fifth.blocked());
        assertTrue(fifth.newlyMovedToSpam());
        assertTrue(fifth.conversationInSpam());
        assertEquals(SpamDetectionService.CODE_SPAM_BLOCKED, fifth.code());
        assertTrue(service.isConversationSpam(convId));

        // Follow-up within cooldown is also blocked
        var duringCooldown = service.evaluateIncomingMessageAt(convId, "cust1", UserRole.CUSTOMER, "Alo", baseTime + 4000L);
        assertTrue(duringCooldown.blocked());
        assertTrue(duringCooldown.retryAfterSeconds() >= 1);

        // Staff unmarks spam -> restored and cooldown cleared
        service.unmarkConversationSpam(convId, "Nhân Viên 1");
        assertFalse(service.isConversationSpam(convId));
        var afterRestore = service.evaluateIncomingMessageAt(convId, "cust1", UserRole.CUSTOMER, "Dạ em cảm ơn shop", baseTime + 5000L);
        assertFalse(afterRestore.blocked());
    }

    @Test
    void detectsDuplicateAndPromoSpamWithoutFlaggingStaffOrNormalCustomer() {
        SpamDetectionService service = new SpamDetectionService();
        long now = 1_700_000_000_000L;

        // Duplicate 3 times in 30s
        String dupConv = "support_dup_cust";
        assertFalse(service.evaluateIncomingMessageAt(dupConv, "cust2", UserRole.CUSTOMER, "Cho em hỏi đơn hàng", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt(dupConv, "cust2", UserRole.CUSTOMER, "Cho em hỏi đơn hàng", now + 4000L).blocked());
        var thirdDup = service.evaluateIncomingMessageAt(dupConv, "cust2", UserRole.CUSTOMER, "Cho em hỏi đơn hàng", now + 8000L);
        assertTrue(thirdDup.blocked());
        assertTrue(service.isConversationSpam(dupConv));

        // Promo/gambling/garbage spam blocked immediately
        var promo = service.evaluateIncomingMessageAt("support_promo", "cust3", UserRole.CUSTOMER, "Chơi tài xỉu nổ hũ tặng 100k ngay", now);
        assertTrue(promo.blocked());
        assertTrue(service.isConversationSpam("support_promo"));

        var garbage = service.evaluateIncomingMessageAt("support_junk", "cust4", UserRole.CUSTOMER, "aaaaaaaaaaaaaaaaaaaa", now);
        assertTrue(garbage.blocked());
        assertTrue(service.isConversationSpam("support_junk"));

        // Normal customer message is clean
        var normal = service.evaluateIncomingMessageAt("support_normal", "cust5", UserRole.CUSTOMER, "Shop kiểm tra giúp em đơn hàng #DH123 với ạ", now);
        assertFalse(normal.blocked());
        assertFalse(service.isConversationSpam("support_normal"));

        // Staff rapid replies are never auto-blocked as spam
        for (int i = 0; i < 8; i++) {
            var staffRes = service.evaluateIncomingMessageAt("support_normal", "staff1", UserRole.STAFF, "Dạ em kiểm tra ngay", now + i * 200L);
            assertFalse(staffRes.blocked());
        }
    }
}
