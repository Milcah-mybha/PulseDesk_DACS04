package com.pulsedesk.server;

import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.MessageModerationService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MessageModerationServiceTest {

    private final MessageModerationService service = new MessageModerationService();

    @Test
    void blocksStaffAndAdminOffensiveAndEvasionMessages() {
        String[] blockedSamples = {
                "Anh hỏi ngu thế",
                "Khách gì mà nguuuu vậy",
                "Đồ n.g.u không biết đọc à",
                "d_m khách hàng này",
                "địt mẹ mày",
                "Nói chuyện vcl",
                "Cút đi chỗ khác mà mua"
        };

        for (String sample : blockedSamples) {
            MessageModerationService.ModerationResult staffRes =
                    service.evaluateOutgoingMessage(sample, UserRole.STAFF, "support_cust1");
            assertFalse(staffRes.allowed(), "Expected STAFF to be blocked for: " + sample);
            assertEquals("MESSAGE_MODERATION_BLOCKED", staffRes.code());
            assertFalse(staffRes.matchedTerms().isEmpty(), "Expected matched terms for: " + sample);
            assertNotNull(staffRes.politeSuggestion());
            assertFalse(staffRes.politeSuggestion().isBlank());

            MessageModerationService.ModerationResult adminRes =
                    service.evaluateOutgoingMessage(sample, UserRole.ADMIN, "support_cust1");
            assertFalse(adminRes.allowed(), "Expected ADMIN to be blocked for: " + sample);
        }
    }

    @Test
    void allowsNormalVietnameseBusinessPhrasesWithoutFalsePositives() {
        String[] safeSamples = {
                "Dạ em hỗ trợ đặt lại đơn hàng cho anh/chị ạ",
                "Đơn đã gửi qua cục bưu điện quận 1 rồi ạ",
                "Em xin lỗi vì bị lộn mã vận đơn, em kiểm tra lại ngay",
                "Chúc anh/chị buổi tối ngủ ngon ạ",
                "Em xin phép CC anh Vũ và phòng kế toán vào email nhé",
                "Chai dung dịch vệ sinh màn hình dung tích 500 ml ạ",
                "Anh/chị vui lòng cung cấp mã đơn để em xử lý hoàn tiền"
        };

        for (String sample : safeSamples) {
            MessageModerationService.ModerationResult res =
                    service.evaluateOutgoingMessage(sample, UserRole.STAFF, "support_cust1");
            assertTrue(res.allowed(), "False positive on safe business text: " + sample + " -> " + res.matchedTerms());
            assertFalse(res.masked());
            assertEquals(sample, res.processedContent());
        }
    }

    @Test
    void customerComplaintsPassThroughWhileSevereProfanityIsMasked() {
        String complaint = "Shop làm ăn chậm quá, giao hàng kiểu này như lừa đảo";
        MessageModerationService.ModerationResult complaintRes =
                service.evaluateOutgoingMessage(complaint, UserRole.CUSTOMER, "support_cust1");
        assertTrue(complaintRes.allowed());
        assertFalse(complaintRes.masked());
        assertEquals(complaint, complaintRes.processedContent());

        String profaneCustomer = "Giao hàng chậm vcl, địt mẹ shop";
        MessageModerationService.ModerationResult profaneRes =
                service.evaluateOutgoingMessage(profaneCustomer, UserRole.CUSTOMER, "support_cust1");
        assertTrue(profaneRes.allowed());
        assertTrue(profaneRes.masked());
        assertTrue(profaneRes.processedContent().contains("***"));
        assertFalse(profaneRes.processedContent().toLowerCase().contains("địt"));
        assertFalse(profaneRes.processedContent().toLowerCase().contains("vcl"));
    }
}
