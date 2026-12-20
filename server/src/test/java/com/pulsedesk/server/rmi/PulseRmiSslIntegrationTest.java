package com.pulsedesk.server.rmi;

import com.pulsedesk.rmi.AuditEntryDto;
import com.pulsedesk.rmi.KnowledgeBaseRemoteService;
import com.pulsedesk.rmi.KnowledgeEntryDto;
import com.pulsedesk.rmi.RmiSslManager;
import com.pulsedesk.rmi.SecurityAuditRemoteService;
import com.pulsedesk.rmi.SecurityAuthRemoteService;
import com.pulsedesk.rmi.UserAuthToken;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.ApiSessionManager;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "pulsedesk.sqlite.path=build/test-sqlite/rmi_ssl_test.db",
        "pulsedesk.file-server.port=0",
        "pulsedesk.file-server.storage-dir=build/test-storage-rmi",
        "pulsedesk.tcp-server.port=0",
        "pulsedesk.udp-server.port=0",
        "pulsedesk.rmi.port=0",
        "pulsedesk.discovery.enabled=false"
})
class PulseRmiSslIntegrationTest {

    @Autowired
    private PulseRmiServerRegistry rmiRegistry;

    @Autowired
    private DatabaseService databaseService;

    @Autowired
    private ApiSessionManager apiSessionManager;

    @Test
    @DisplayName("Kiểm tra toàn trình Java RMI over SSL/TLS: Auth Nonce, KnowledgeBase RBAC, Bearer Token và SecurityAudit")
    void testEndToEndRmiOverSslWorkflows() throws Exception {
        assertTrue(RmiSslManager.isServerSslAvailable(), "Chứng chỉ RMI Server SSL phải khả dụng");
        assertTrue(rmiRegistry.isRunning(), "PulseRmiServerRegistry phải đang chạy");
        assertTrue(rmiRegistry.isSslEnabled(), "PulseRmiServerRegistry phải bật SSL/TLS");
        assertTrue(rmiRegistry.getBoundPort() > 0, "RMI boundPort phải > 0");
        assertNotNull(System.getProperty("javax.net.ssl.keyStore"));
        assertNotNull(System.getProperty("javax.net.ssl.trustStore"));

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String adminEmail = "rmi_admin_" + suffix + "@pulsedesk.vn";
        String custEmail = "rmi_cust_" + suffix + "@customer.vn";

        UserDocument adminUser = databaseService.registerUserAsync(
                "Quản trị RMI", adminEmail, "ADM_" + suffix, "AdminPass@123", UserRole.ADMIN
        ).get();
        UserDocument custUser = databaseService.registerUserAsync(
                "Khách hàng RMI", custEmail, null, "CustPass@123", UserRole.CUSTOMER
        ).get();

        Registry clientRegistry = LocateRegistry.getRegistry(
                "127.0.0.1",
                rmiRegistry.getBoundPort(),
                RmiSslManager.createClientSocketFactory()
        );

        SecurityAuthRemoteService authStub = (SecurityAuthRemoteService)
                clientRegistry.lookup(PulseRmiServerRegistry.AUTH_SERVICE_NAME);
        KnowledgeBaseRemoteService kbStub = (KnowledgeBaseRemoteService)
                clientRegistry.lookup(PulseRmiServerRegistry.KB_SERVICE_NAME);
        SecurityAuditRemoteService auditStub = (SecurityAuditRemoteService)
                clientRegistry.lookup(PulseRmiServerRegistry.AUDIT_SERVICE_NAME);

        // 1. Ping & Nonce Challenge-Response Authentication + chống Replay
        String banner = authStub.ping();
        assertTrue(banner.contains("RMI-SSL"), "Banner phải xác nhận RMI-SSL");

        String adminNonce = authStub.requestLoginNonce(adminEmail);
        UserAuthToken adminToken = authStub.authenticateWithNonce(adminEmail, adminNonce, "AdminPass@123");
        assertNotNull(adminToken);
        assertEquals("ADMIN", adminToken.role());
        assertTrue(adminToken.token().startsWith("PULSE-RMI-"));
        assertTrue(authStub.verifySession(adminToken.token(), "ADMIN"));
        assertTrue(authStub.verifySession(adminToken.token(), "STAFF"));

        // Thử replay lại Nonce vừa tiêu thụ -> phải ném SecurityException
        assertThrows(SecurityException.class,
                () -> authStub.authenticateWithNonce(adminEmail, adminNonce, "AdminPass@123"));

        String custNonce = authStub.requestLoginNonce(custEmail);
        UserAuthToken custToken = authStub.authenticateWithNonce(custEmail, custNonce, "CustPass@123");
        assertEquals("CUSTOMER", custToken.role());
        assertTrue(authStub.verifySession(custToken.token(), null));
        assertFalse(authStub.verifySession(custToken.token(), "STAFF"));
        assertFalse(authStub.verifySession(custToken.token(), "ADMIN"));

        // 2. HTTP Bearer Token từ ApiSessionManager cũng xác thực được qua RMI-SSL
        var bearerSession = apiSessionManager.issueSession(adminUser);
        assertTrue(authStub.verifySession(bearerSession.token(), "ADMIN"));
        assertTrue(kbStub.countAvailableDocs(bearerSession.token()) >= 0);

        // 3. KnowledgeBase Remote Service: Admin sync internal + public doc, Customer chỉ xem được public
        String uniqueKey = "rmisync" + suffix;
        KnowledgeEntryDto publicDoc = new KnowledgeEntryDto(
                null,
                "Hướng dẫn công khai " + uniqueKey,
                "Chính sách chung",
                "Nội dung hướng dẫn công khai " + uniqueKey + " dành cho mọi khách hàng.",
                List.of(uniqueKey, "public"),
                "https://pulsedesk.local/public",
                false
        );
        KnowledgeEntryDto internalDoc = new KnowledgeEntryDto(
                null,
                "Quy trình mật nội bộ " + uniqueKey,
                "Nội bộ CSKH",
                "Tài liệu nội bộ " + uniqueKey + " chỉ dành cho Nhân viên và Quản trị viên.",
                List.of(uniqueKey, "internal"),
                "https://pulsedesk.local/internal",
                true
        );

        assertTrue(kbStub.syncKnowledgeItem(adminToken.token(), publicDoc));
        assertTrue(kbStub.syncKnowledgeItem(adminToken.token(), internalDoc));

        // Customer không được phép ghi tri thức
        assertThrows(SecurityException.class, () -> kbStub.syncKnowledgeItem(custToken.token(), publicDoc));

        List<KnowledgeEntryDto> adminResults = kbStub.queryContextForRag(adminToken.token(), uniqueKey, 10);
        assertTrue(adminResults.stream().anyMatch(d -> d.title().contains("Hướng dẫn công khai " + uniqueKey)));
        assertTrue(adminResults.stream().anyMatch(d -> d.title().contains("Quy trình mật nội bộ " + uniqueKey)));

        List<KnowledgeEntryDto> custResults = kbStub.queryContextForRag(custToken.token(), uniqueKey, 10);
        assertTrue(custResults.stream().anyMatch(d -> d.title().contains("Hướng dẫn công khai " + uniqueKey)));
        assertTrue(custResults.stream().noneMatch(KnowledgeEntryDto::isInternalOnly),
                "Khách hàng tuyệt đối không được thấy tài liệu internalOnly qua RMI");

        // 4. SecurityAudit Remote Service + RBAC getRecentAudits
        auditStub.logSecurityAudit(
                adminToken.token(),
                "RMI_INTEGRATION_VERIFY",
                custUser.getId(),
                "127.0.0.1",
                "Kiểm thử ghi audit RMI-SSL " + suffix,
                true
        );

        List<AuditEntryDto> audits = auditStub.getRecentAudits(adminToken.token(), 5);
        assertFalse(audits.isEmpty());
        assertTrue(audits.stream().anyMatch(a ->
                "RMI_INTEGRATION_VERIFY".equals(a.eventType()) && a.detail().contains(suffix)));

        assertThrows(SecurityException.class, () -> auditStub.getRecentAudits(custToken.token(), 5));
    }
}
