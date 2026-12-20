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
    void enforcesEqualAntiSpamAcrossCustomerStaffAndAdminWithPerSenderIsolation() {
        SpamDetectionService service = new SpamDetectionService();
        long now = 1_700_000_000_000L;

        // Customer duplicate 3 times in 30s
        String dupConv = "support_dup_cust";
        assertFalse(service.evaluateIncomingMessageAt(dupConv, "cust2", UserRole.CUSTOMER, "Cho em hỏi đơn hàng", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt(dupConv, "cust2", UserRole.CUSTOMER, "Cho em hỏi đơn hàng", now + 4000L).blocked());
        var thirdDup = service.evaluateIncomingMessageAt(dupConv, "cust2", UserRole.CUSTOMER, "Cho em hỏi đơn hàng", now + 8000L);
        assertTrue(thirdDup.blocked());
        assertEquals(SpamDetectionService.CODE_SPAM_BLOCKED, thirdDup.code());
        assertTrue(service.isConversationSpam(dupConv));

        // Promo/gambling/garbage spam blocked immediately for CUSTOMER, STAFF, and ADMIN
        var promo = service.evaluateIncomingMessageAt("support_promo", "cust3", UserRole.CUSTOMER, "Chơi tài xỉu nổ hũ tặng 100k ngay", now);
        assertTrue(promo.blocked());
        assertTrue(service.isConversationSpam("support_promo"));

        var staffPromo = service.evaluateIncomingMessageAt("grp_staff_promo", "staff1", UserRole.STAFF, "Chơi tài xỉu nổ hũ tặng 100k ngay", now);
        assertTrue(staffPromo.blocked());
        assertTrue(service.isConversationSpam("grp_staff_promo"));

        var adminPromo = service.evaluateIncomingMessageAt("grp_admin_promo", "admin1", UserRole.ADMIN, "Nhận lộc miễn phí vay tiền nhanh", now);
        assertTrue(adminPromo.blocked());
        assertTrue(service.isConversationSpam("grp_admin_promo"));

        var garbage = service.evaluateIncomingMessageAt("support_junk", "cust4", UserRole.CUSTOMER, "aaaaaaaaaaaaaaaaaaaa", now);
        assertTrue(garbage.blocked());
        assertTrue(service.isConversationSpam("support_junk"));

        // Normal messages for CUSTOMER, STAFF, and ADMIN are clean
        assertFalse(service.evaluateIncomingMessageAt("support_normal", "cust5", UserRole.CUSTOMER, "Shop kiểm tra giúp em đơn hàng #DH123 với ạ", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt("support_normal", "staff1", UserRole.STAFF, "Dạ em kiểm tra ngay cho anh/chị ạ", now + 500L).blocked());
        assertFalse(service.evaluateIncomingMessageAt("support_normal", "admin1", UserRole.ADMIN, "Đã ghi nhận yêu cầu của anh/chị", now + 1000L).blocked());
        assertFalse(service.isConversationSpam("support_normal"));

        // ADMIN sending 3 identical messages in 30s in a shared group is blocked equally
        String teamConv = "grp_team";
        assertFalse(service.evaluateIncomingMessageAt(teamConv, "admin_minh", UserRole.ADMIN, "hehe", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt(teamConv, "admin_minh", UserRole.ADMIN, "hehe", now + 2000L).blocked());
        var adminThirdDup = service.evaluateIncomingMessageAt(teamConv, "admin_minh", UserRole.ADMIN, "hehe", now + 4000L);
        assertTrue(adminThirdDup.blocked());
        assertTrue(adminThirdDup.newlyMovedToSpam());
        assertEquals(SpamDetectionService.CODE_SPAM_BLOCKED, adminThirdDup.code());
        assertTrue(service.isConversationSpam(teamConv));

        // Per-sender isolation: another member (STAFF) in the same group is NOT blocked by ADMIN's cooldown
        var otherMemberMsg = service.evaluateIncomingMessageAt(teamConv, "staff_lan", UserRole.STAFF, "Mọi người kiểm tra tiến độ giúp em nhé", now + 4500L);
        assertFalse(otherMemberMsg.blocked());

        // STAFF sending 5 messages in 10s triggers flood spam equally
        String staffFloodConv = "grp_staff_flood";
        for (int i = 1; i <= 4; i++) {
            var res = service.evaluateIncomingMessageAt(staffFloodConv, "staff1", UserRole.STAFF, "Cập nhật tiến độ " + i, now + i * 500L);
            assertFalse(res.blocked(), "Staff message " + i + " should not be blocked yet");
        }
        var staffFifth = service.evaluateIncomingMessageAt(staffFloodConv, "staff1", UserRole.STAFF, "Cập nhật tiến độ 5", now + 2500L);
        assertTrue(staffFifth.blocked());
        assertEquals(SpamDetectionService.CODE_SPAM_BLOCKED, staffFifth.code());
        assertTrue(service.isConversationSpam(staffFloodConv));
    }
}
