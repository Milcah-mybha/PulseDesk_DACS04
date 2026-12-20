package com.pulsedesk.client;

import com.pulsedesk.client.model.RegisteredUserDto;
import com.pulsedesk.client.model.UserSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UserSessionTest {

    @Test
    void canonicalKeyPreservesFullEmailDomainAndPreventsCollision() {
        UserSession gmailUser = new UserSession(
                "u1", "an@gmail.com", "user_an1", "An Gmail", "CUSTOMER", "Khách hàng", "tok1", "OFF_DUTY", "CA_SANG"
        );
        UserSession companyUser = new UserSession(
                "u2", "an@company.vn", "user_an2", "An Company", "CUSTOMER", "Khách hàng", "tok2", "OFF_DUTY", "CA_SANG"
        );

        assertEquals("an_gmail_com", gmailUser.canonicalKey());
        assertEquals("an_company_vn", companyUser.canonicalKey());
        assertNotEquals(gmailUser.canonicalKey(), companyUser.canonicalKey());

        assertEquals("an@gmail.com", gmailUser.serverUserId());
        assertEquals("an@company.vn", companyUser.serverUserId());

        RegisteredUserDto dtoGmail = new RegisteredUserDto("u1", "an@gmail.com", "user_an1", "An Gmail", "CUSTOMER", "");
        RegisteredUserDto dtoCompany = new RegisteredUserDto("u2", "an@company.vn", "user_an2", "An Company", "CUSTOMER", "");
        assertEquals("an_gmail_com", dtoGmail.canonicalKey());
        assertEquals("an_company_vn", dtoCompany.canonicalKey());
        assertNotEquals(dtoGmail.canonicalKey(), dtoCompany.canonicalKey());
    }

    @Test
    void normalizeAccountKeyMatchesServerRuleAndMatchesUserIdRejectsDifferentDomain() {
        assertEquals("my_test_vku_udn_vn", UserSession.normalizeAccountKey("  My.Test@vku.udn.vn  "));
        assertEquals("staff_01", UserSession.normalizeAccountKey("staff_01"));
        assertEquals("user", UserSession.normalizeAccountKey("   "));

        UserSession staff = new UserSession(
                "id_123", "an@gmail.com", "staff_an", "An Staff", "STAFF", "Nhân viên", "tok", "ON_DUTY", "CA_SANG"
        );
        assertTrue(staff.matchesUserId("an@gmail.com"));
        assertTrue(staff.matchesUserId("AN@GMAIL.COM"));
        assertTrue(staff.matchesUserId("an_gmail_com"));
        assertTrue(staff.matchesUserId("staff_an"));
        assertTrue(staff.matchesUserId("id_123"));
        assertFalse(staff.matchesUserId("an@company.vn"));
        assertFalse(staff.matchesUserId("an_company_vn"));
        assertFalse(staff.matchesUserId(""));
    }
}
