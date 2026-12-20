package com.pulsedesk.server;

import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.SpamDetectionService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SpamDetectionServiceTest {

    @Test
    void detectsCustomerFloodOnSupportAndMovesOnlyStaffViewToSpam() {
        SpamDetectionService service = new SpamDetectionService();
        String convId = "support_flood_cust";
        long baseTime = 1_700_000_000_000L;

        for (int i = 1; i <= 4; i++) {
            var res = service.evaluateIncomingMessageAt(
                    convId, "flood_cust", Set.of("flood_cust"), UserRole.CUSTOMER, "Tin nhắn " + i, baseTime + i * 500L);
            assertFalse(res.blocked(), "Message " + i + " should not be blocked yet");
        }

        // 5th message within 10s blocks customer & flags Spam ONLY for CSKH (__SUPPORT_STAFF__), NOT the customer
        var fifth = service.evaluateIncomingMessageAt(
                convId, "flood_cust", Set.of("flood_cust"), UserRole.CUSTOMER, "Tin nhắn 5", baseTime + 2500L);
        assertTrue(fifth.blocked());
        assertTrue(fifth.newlyMovedToSpam());
        assertTrue(fifth.conversationInSpam());
        assertEquals(SpamDetectionService.CODE_SPAM_BLOCKED, fifth.code());
        assertEquals(List.of(SpamDetectionService.SCOPE_SUPPORT_STAFF), fifth.recipientSpamOwnerKeys());

        assertFalse(service.isConversationSpamForViewer(convId, Set.of("flood_cust"), UserRole.CUSTOMER));
        assertTrue(service.isConversationSpamForViewer(convId, Set.of("staff_1"), UserRole.STAFF));

        // Follow-up within cooldown is also blocked without re-marking spam
        var duringCooldown = service.evaluateIncomingMessageAt(
                convId, "flood_cust", Set.of("flood_cust"), UserRole.CUSTOMER, "Alo", baseTime + 4000L);
        assertTrue(duringCooldown.blocked());
        assertTrue(duringCooldown.retryAfterSeconds() >= 1);
        assertTrue(duringCooldown.recipientSpamOwnerKeys().isEmpty());

        // Customer trying to unspam cannot bypass their own cooldown
        service.unmarkConversationSpamForUser("flood_cust", Set.of("flood_cust"), convId, "Khách");
        assertTrue(service.isConversationSpamForViewer(convId, Set.of("staff_1"), UserRole.STAFF));
        assertTrue(service.evaluateIncomingMessageAt(
                convId, "flood_cust", Set.of("flood_cust"), UserRole.CUSTOMER, "Thử lại", baseTime + 4500L).blocked());

        // Staff unmarks spam -> restored for CSKH AND clears customer's cooldown
        service.unmarkConversationSpamForUser(
                SpamDetectionService.SCOPE_SUPPORT_STAFF, Set.of("staff_1"), convId, "Nhân Viên 1");
        assertFalse(service.isConversationSpamForViewer(convId, Set.of("staff_1"), UserRole.STAFF));
        var afterRestore = service.evaluateIncomingMessageAt(
                convId, "flood_cust", Set.of("flood_cust"), UserRole.CUSTOMER, "Dạ em cảm ơn shop", baseTime + 5000L);
        assertFalse(afterRestore.blocked());
    }

    @Test
    void enforcesEqualAntiSpamWithPerUserSpamAndSenderOnlyCooldown() {
        SpamDetectionService service = new SpamDetectionService();
        long now = 1_700_000_000_000L;

        // 1. DM duplicate spam by ADMIN -> ADMIN is blocked + on cooldown (NOT seeing B in Spam), STAFF sees ADMIN in Spam
        String dmConv = "dm_admin_minh_pulsedesk_vn__staff_lan_pulsedesk_vn";
        Set<String> adminKeys = Set.of("admin_minh_pulsedesk_vn", "uid_admin");
        Set<String> staffKeys = Set.of("staff_lan_pulsedesk_vn", "uid_staff");

        assertFalse(service.evaluateIncomingMessageAt(dmConv, "admin_minh_pulsedesk_vn", adminKeys, UserRole.ADMIN, "hehe", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt(dmConv, "admin_minh_pulsedesk_vn", adminKeys, UserRole.ADMIN, "hehe", now + 2000L).blocked());
        var dmBlocked = service.evaluateIncomingMessageAt(dmConv, "admin_minh_pulsedesk_vn", adminKeys, UserRole.ADMIN, "hehe", now + 4000L);
        assertTrue(dmBlocked.blocked());
        assertTrue(dmBlocked.conversationInSpam());
        assertEquals(List.of("staff_lan_pulsedesk_vn"), dmBlocked.recipientSpamOwnerKeys());
        assertFalse(service.isConversationSpamForViewer(dmConv, adminKeys, UserRole.ADMIN),
                "Sender must NEVER see the recipient in their own Spam tab");
        assertTrue(service.isConversationSpamForViewer(dmConv, staffKeys, UserRole.STAFF),
                "Recipient should see the spammer's DM in their own Spam tab");

        // Sender calling unspam cannot clear their own cooldown or recipient's spam flag
        service.unmarkConversationSpamForUser("admin_minh_pulsedesk_vn", adminKeys, dmConv, "Admin");
        assertTrue(service.isConversationSpamForViewer(dmConv, staffKeys, UserRole.STAFF));
        assertTrue(service.evaluateIncomingMessageAt(dmConv, "admin_minh_pulsedesk_vn", adminKeys, UserRole.ADMIN, "lại nè", now + 5000L).blocked());

        // Recipient calling unspam clears their own Spam flag AND clears sender's cooldown
        service.unmarkConversationSpamForUser("staff_lan_pulsedesk_vn", staffKeys, dmConv, "Lan");
        assertFalse(service.isConversationSpamForViewer(dmConv, staffKeys, UserRole.STAFF));
        assertFalse(service.evaluateIncomingMessageAt(dmConv, "admin_minh_pulsedesk_vn", adminKeys, UserRole.ADMIN, "xin lỗi nhé", now + 5500L).blocked());

        // 2. Promo/gambling/garbage spam blocked equally for CUSTOMER, STAFF, and ADMIN
        assertTrue(service.evaluateIncomingMessageAt("support_promo", "cust3", UserRole.CUSTOMER, "Chơi tài xỉu nổ hũ tặng 100k ngay", now).blocked());
        assertTrue(service.evaluateIncomingMessageAt("grp_staff_promo", "staff1", UserRole.STAFF, "Chơi tài xỉu nổ hũ tặng 100k ngay", now).blocked());
        assertTrue(service.evaluateIncomingMessageAt("grp_admin_promo", "admin1", UserRole.ADMIN, "Nhận lộc miễn phí vay tiền nhanh", now).blocked());
        assertTrue(service.evaluateIncomingMessageAt("support_junk", "cust4", UserRole.CUSTOMER, "aaaaaaaaaaaaaaaaaaaa", now).blocked());
        assertFalse(service.isConversationSpam("grp_staff_promo"), "Group must NEVER auto-move to Spam on promo spam");
        assertFalse(service.isConversationSpam("grp_admin_promo"), "Group must NEVER auto-move to Spam on promo spam");

        // 3. Normal messages for CUSTOMER, STAFF, and ADMIN are clean
        assertFalse(service.evaluateIncomingMessageAt("support_normal", "cust5", UserRole.CUSTOMER, "Shop kiểm tra giúp em đơn hàng #DH123 với ạ", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt("support_normal", "staff1", UserRole.STAFF, "Dạ em kiểm tra ngay cho anh/chị ạ", now + 500L).blocked());
        assertFalse(service.evaluateIncomingMessageAt("support_normal", "admin1", UserRole.ADMIN, "Đã ghi nhận yêu cầu của anh/chị", now + 1000L).blocked());

        // 4. Shared group duplicate spam by ADMIN & flood by STAFF -> sender blocked ONLY, group NOT moved to Spam for anyone
        String teamConv = "grp_team";
        assertFalse(service.evaluateIncomingMessageAt(teamConv, "admin_minh", UserRole.ADMIN, "hehe", now).blocked());
        assertFalse(service.evaluateIncomingMessageAt(teamConv, "admin_minh", UserRole.ADMIN, "hehe", now + 2000L).blocked());
        var adminThirdDup = service.evaluateIncomingMessageAt(teamConv, "admin_minh", UserRole.ADMIN, "hehe", now + 4000L);
        assertTrue(adminThirdDup.blocked());
        assertFalse(adminThirdDup.conversationInSpam());
        assertTrue(adminThirdDup.recipientSpamOwnerKeys().isEmpty());
        assertFalse(service.isConversationSpamForViewer(teamConv, Set.of("admin_minh"), UserRole.ADMIN));
        assertFalse(service.isConversationSpamForViewer(teamConv, Set.of("staff_lan"), UserRole.STAFF));

        // Another member in the same group is unaffected
        assertFalse(service.evaluateIncomingMessageAt(teamConv, "staff_lan", UserRole.STAFF, "Mọi người kiểm tra tiến độ giúp em nhé", now + 4500L).blocked());

        // Manual mark by one member affects ONLY that member
        service.markConversationSpamForUser("staff_lan", teamConv, "Tự ẩn tạm", "Lan");
        assertTrue(service.isConversationSpamForViewer(teamConv, Set.of("staff_lan"), UserRole.STAFF));
        assertFalse(service.isConversationSpamForViewer(teamConv, Set.of("admin_minh"), UserRole.ADMIN));

        // STAFF flood in group -> blocked, still never auto-moved to Spam
        String staffFloodConv = "grp_staff_flood";
        for (int i = 1; i <= 4; i++) {
            assertFalse(service.evaluateIncomingMessageAt(staffFloodConv, "staff1", UserRole.STAFF, "Cập nhật tiến độ " + i, now + i * 500L).blocked());
        }
        var staffFifth = service.evaluateIncomingMessageAt(staffFloodConv, "staff1", UserRole.STAFF, "Cập nhật tiến độ 5", now + 2500L);
        assertTrue(staffFifth.blocked());
        assertTrue(staffFifth.recipientSpamOwnerKeys().isEmpty());
        assertFalse(service.isConversationSpam(staffFloodConv));
    }
}
