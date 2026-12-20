package com.pulsedesk.client.service;

import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.rmi.AuditEntryDto;
import com.pulsedesk.rmi.KnowledgeBaseRemoteService;
import com.pulsedesk.rmi.KnowledgeEntryDto;
import com.pulsedesk.rmi.RmiSslManager;
import com.pulsedesk.rmi.SecurityAuditRemoteService;
import com.pulsedesk.rmi.SecurityAuthRemoteService;
import com.pulsedesk.rmi.UserAuthToken;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.ArrayList;
import java.util.List;

/**
 * Client gọi trực tiếp các dịch vụ Java RMI over SSL/TLS (mặc định cổng 1099) trên PulseDesk Server.
 */
public final class PulseRmiClient {

    public static final String AUTH_SERVICE_NAME = "PulseDeskSecurityAuthService";
    public static final String KB_SERVICE_NAME = "PulseDeskKnowledgeBaseService";
    public static final String AUDIT_SERVICE_NAME = "PulseDeskSecurityAuditService";

    public record RmiDiagnosticResult(
            boolean success,
            long latencyMs,
            String serverBanner,
            boolean sessionValid,
            int totalVisibleDocs,
            List<String> matchedTitles,
            int recentAuditCount,
            String errorMessage
    ) {
    }

    private PulseRmiClient() {
    }

    public static Registry getRegistry(String host, int rmiPort) throws Exception {
        String targetHost = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        int targetPort = (rmiPort >= 1 && rmiPort <= 65535) ? rmiPort : 1099;
        RmiSslManager.configureRmiSslEnvironment();
        return LocateRegistry.getRegistry(targetHost, targetPort, RmiSslManager.createClientSocketFactory());
    }

    /**
     * Xác thực trực tiếp bằng Nonce Challenge-Response qua Java RMI over SSL/TLS.
     */
    public static UserAuthToken authenticateWithNonce(
            String host,
            int rmiPort,
            String identifier,
            String password
    ) throws Exception {
        Registry registry = getRegistry(host, rmiPort);
        SecurityAuthRemoteService authService = (SecurityAuthRemoteService) registry.lookup(AUTH_SERVICE_NAME);
        String nonce = authService.requestLoginNonce(identifier);
        return authService.authenticateWithNonce(identifier, nonce, password);
    }

    /**
     * Chạy kiểm thử toàn trình 3 dịch vụ RMI-SSL (Auth, KnowledgeBase, SecurityAudit).
     */
    public static RmiDiagnosticResult runDiagnostic(
            String host,
            int rmiPort,
            UserSession session,
            String sampleQuery
    ) {
        long startNs = System.nanoTime();
        try {
            Registry registry = getRegistry(host, rmiPort);

            SecurityAuthRemoteService authService = (SecurityAuthRemoteService) registry.lookup(AUTH_SERVICE_NAME);
            KnowledgeBaseRemoteService kbService = (KnowledgeBaseRemoteService) registry.lookup(KB_SERVICE_NAME);
            SecurityAuditRemoteService auditService = (SecurityAuditRemoteService) registry.lookup(AUDIT_SERVICE_NAME);

            String banner = authService.ping();
            String token = (session != null && session.token() != null) ? session.token() : "";
            boolean sessionValid = authService.verifySession(token, null);
            if (!sessionValid) {
                long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                return new RmiDiagnosticResult(false, latencyMs, banner, false, 0, List.of(), -1,
                        "Phiên đăng nhập hiện tại chưa được RMI Server xác nhận (vui lòng đăng nhập lại).");
            }

            int totalVisibleDocs = kbService.countAvailableDocs(token);
            String cleanQuery = (sampleQuery == null || sampleQuery.isBlank()) ? "bảo hành" : sampleQuery.trim();
            List<KnowledgeEntryDto> docs = kbService.queryContextForRag(token, cleanQuery, 3);
            List<String> matchedTitles = new ArrayList<>();
            if (docs != null) {
                for (KnowledgeEntryDto d : docs) {
                    if (d != null && d.title() != null) {
                        matchedTitles.add(d.title() + (d.isInternalOnly() ? " [Nội bộ]" : ""));
                    }
                }
            }

            String targetUserId = session.serverUserId();
            auditService.logSecurityAudit(
                    token,
                    "RMI_CLIENT_DIAGNOSTIC",
                    targetUserId,
                    "client-javafx",
                    "Kiểm thử kết nối Java RMI-SSL từ SettingsView (từ khóa: " + cleanQuery + ")",
                    true
            );

            int recentAuditCount = -1;
            if (session.isStaffOrAdmin()) {
                List<AuditEntryDto> audits = auditService.getRecentAudits(token, 5);
                recentAuditCount = audits != null ? audits.size() : 0;
            }

            long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
            return new RmiDiagnosticResult(true, latencyMs, banner, true, totalVisibleDocs, matchedTitles, recentAuditCount, "");
        } catch (Exception ex) {
            long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
            String msg = ex.getMessage();
            if (ex.getCause() != null && ex.getCause().getMessage() != null) {
                msg = ex.getCause().getMessage();
            }
            return new RmiDiagnosticResult(false, latencyMs, "", false, 0, List.of(), -1,
                    (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg);
        }
    }
}
