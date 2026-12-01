package com.pulsedesk.server.rmi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.time.Instant;

/**
 * Triển khai Java RMI Service cho Dịch vụ Ghi nhật ký An ninh & Kiểm toán (SecurityAuditRemoteService).
 */
@Service
public class SecurityAuditRemoteServiceImpl extends UnicastRemoteObject implements SecurityAuditRemoteService {

    private static final Logger auditLog = LoggerFactory.getLogger("SECURITY_AUDIT_LOGGER");
    private final SecurityAuthRemoteServiceImpl authService;

    public SecurityAuditRemoteServiceImpl(SecurityAuthRemoteServiceImpl authService) throws RemoteException {
        super();
        this.authService = authService;
    }

    @Override
    public void logSecurityAudit(String sessionToken, String eventType, String targetUserId, String ipAddress, String detail, boolean success) throws RemoteException {
        String actor = "ANONYMOUS";
        if (sessionToken != null) {
            UserAuthToken token = authService.getSession(sessionToken);
            if (token != null) {
                actor = token.email() + " (" + token.role() + ")";
            }
        }

        auditLog.info("[AUDIT] Timestamp={}, Event={}, Actor={}, Target={}, IP={}, Status={}, Detail={}",
                Instant.now(), eventType, actor, targetUserId, ipAddress, success ? "SUCCESS" : "FAILURE", detail);
    }
}
