package com.pulsedesk.server.rmi;

import com.pulsedesk.rmi.AuditEntryDto;
import com.pulsedesk.rmi.RmiSslManager;
import com.pulsedesk.rmi.SecurityAuditRemoteService;
import com.pulsedesk.rmi.UserAuthToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Triển khai Java RMI Service cho Dịch vụ Ghi & Tra cứu Nhật ký Kiểm toán An ninh.
 */
@Service
public class SecurityAuditRemoteServiceImpl extends UnicastRemoteObject implements SecurityAuditRemoteService {

    private static final Logger auditLog = LoggerFactory.getLogger("SECURITY_AUDIT_LOGGER");
    private static final int MAX_RECENT_AUDITS = 200;

    private final SecurityAuthRemoteServiceImpl authService;
    private final ConcurrentLinkedDeque<AuditEntryDto> recentAudits = new ConcurrentLinkedDeque<>();

    public SecurityAuditRemoteServiceImpl(SecurityAuthRemoteServiceImpl authService) throws RemoteException {
        super(0,
                RmiSslManager.isServerSslAvailable() ? RmiSslManager.createClientSocketFactory() : null,
                RmiSslManager.isServerSslAvailable() ? RmiSslManager.createServerSocketFactory() : null);
        this.authService = authService;
    }

    @Override
    public void logSecurityAudit(
            String sessionToken,
            String eventType,
            String targetUserId,
            String ipAddress,
            String detail,
            boolean success
    ) throws RemoteException {
        String actor = "ANONYMOUS";
        UserAuthToken token = authService.resolveSession(sessionToken);
        if (token != null) {
            String identity = (token.email() != null && !token.email().isBlank()) ? token.email() : token.userId();
            actor = identity + " (" + token.role() + ")";
        }

        Instant now = Instant.now();
        AuditEntryDto entry = new AuditEntryDto(
                now,
                eventType != null ? eventType.trim() : "UNKNOWN",
                actor,
                targetUserId != null ? targetUserId.trim() : "",
                ipAddress != null ? ipAddress.trim() : "",
                success,
                detail != null ? detail : ""
        );
        recentAudits.addFirst(entry);
        while (recentAudits.size() > MAX_RECENT_AUDITS) {
            recentAudits.pollLast();
        }

        auditLog.info("[AUDIT] Timestamp={}, Event={}, Actor={}, Target={}, IP={}, Status={}, Detail={}",
                now, entry.eventType(), actor, entry.targetUserId(), entry.ipAddress(),
                success ? "SUCCESS" : "FAILURE", entry.detail());
    }

    @Override
    public List<AuditEntryDto> getRecentAudits(String sessionToken, int limit) throws RemoteException {
        if (!authService.verifySession(sessionToken, "STAFF")) {
            throw new SecurityException("Chỉ Nhân viên hoặc Quản trị viên mới được xem nhật ký kiểm toán!");
        }
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        List<AuditEntryDto> out = new ArrayList<>(safeLimit);
        for (AuditEntryDto dto : recentAudits) {
            out.add(dto);
            if (out.size() >= safeLimit) {
                break;
            }
        }
        return out;
    }
}
