package com.pulsedesk.client;

import com.pulsedesk.client.service.ClientSafetyFilter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientSafetyFilterTest {

    @Test
    void blocksStaffProfanityIncludingObfuscationAndRepeats() {
        var direct = ClientSafetyFilter.evaluate("Anh nói chuyện ngu quá", false, true);
        assertTrue(direct.shouldBlockSend());
        assertEquals(ClientSafetyFilter.Severity.WARNING, direct.severity());
        assertFalse(direct.suggestion().isBlank());

        var obfuscated = ClientSafetyFilter.evaluate("Sao bạn n.g.u thế này", false, true);
        assertTrue(obfuscated.shouldBlockSend());

        var abbr = ClientSafetyFilter.evaluate("bực quá đ.m khách hàng", false, true);
        assertTrue(abbr.shouldBlockSend());

        var repeated = ClientSafetyFilter.evaluate("Đúng là nguuuuu", false, false);
        assertTrue(repeated.shouldBlockSend());
    }

    @Test
    void allowsPoliteStaffMessageAndCustomerComplaintWithOtpCaution() {
        var polite = ClientSafetyFilter.evaluate("Dạ em đã tiếp nhận thông tin đơn hàng và đang kiểm tra ngay ạ!", false, true);
        assertEquals(ClientSafetyFilter.Severity.NONE, polite.severity());
        assertFalse(polite.shouldBlockSend());

        var customerComplaint = ClientSafetyFilter.evaluate("Dịch vụ chậm quá, tôi rất thất vọng", true, true);
        assertFalse(customerComplaint.shouldBlockSend());

        var otpWarn = ClientSafetyFilter.evaluate("Mã OTP là 123456, nhờ shop kiểm tra giúp", true, true);
        assertFalse(otpWarn.shouldBlockSend());
        assertEquals(ClientSafetyFilter.Severity.CAUTION, otpWarn.severity());
    }
}
