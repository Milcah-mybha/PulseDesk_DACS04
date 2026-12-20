package com.pulsedesk.server.rmi;

import com.pulsedesk.rmi.RmiSslManager;
import com.pulsedesk.rmi.SecurityAuthRemoteService;
import com.pulsedesk.rmi.UserAuthToken;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.security.ApiSessionManager;
import com.pulsedesk.server.security.NonceChallengeManager;
import com.pulsedesk.server.service.DatabaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Triển khai Java RMI Service cho Dịch vụ Bảo mật & Xác thực từ xa (SQLite Server + Nonce + RBAC).
 */
@Service
public class SecurityAuthRemoteServiceImpl extends UnicastRemoteObject implements SecurityAuthRemoteService {

    private static final Logger log = LoggerFactory.getLogger(SecurityAuthRemoteServiceImpl.class);

    private final DatabaseService databaseService;
    private final NonceChallengeManager nonceChallengeManager;

    @Autowired(required = false)
    private ApiSessionManager apiSessionManager;

    private final Map<String, UserAuthToken> activeSessions = new ConcurrentHashMap<>();

    public SecurityAuthRemoteServiceImpl(
            DatabaseService databaseService,
            NonceChallengeManager nonceChallengeManager
    ) throws RemoteException {
        super(0,
                RmiSslManager.isServerSslAvailable() ? RmiSslManager.createClientSocketFactory() : null,
                RmiSslManager.isServerSslAvailable() ? RmiSslManager.createServerSocketFactory() : null);
        this.databaseService = databaseService;
        this.nonceChallengeManager = nonceChallengeManager;
    }

    public void setApiSessionManager(ApiSessionManager apiSessionManager) {
        this.apiSessionManager = apiSessionManager;
    }

    @Override
    public String requestLoginNonce(String identifier) throws RemoteException {
        String cleanId = identifier == null ? "" : identifier.trim();
        return nonceChallengeManager.issueNonce(cleanId);
    }

    @Override
    public UserAuthToken authenticateWithNonce(String identifier, String nonce, String password) throws RemoteException {
        String cleanId = identifier == null ? "" : identifier.trim();
        boolean nonceValid = nonceChallengeManager.validateAndConsumeNonce(nonce, cleanId);
        if (!nonceValid) {
            log.warn("RMI Security: Từ chối đăng nhập do Nonce không hợp lệ hoặc đã replay! Identifier: {}", cleanId);
            throw new SecurityException("Mã Nonce thách đố không hợp lệ hoặc đã quá hạn!");
        }

        try {
            var userOpt = databaseService.authenticateAsync(cleanId, password).get(5, TimeUnit.SECONDS);
            if (userOpt.isEmpty()) {
                throw new SecurityException("Thông tin định danh hoặc mật khẩu không chính xác!");
            }

            UserDocument user = userOpt.get();
            String sessionToken = "PULSE-RMI-" + UUID.randomUUID().toString().replace("-", "");
            Instant expiresAt = Instant.now().plusSeconds(3600L * 8L);

            UserAuthToken token = new UserAuthToken(
                    sessionToken,
                    user.getId() != null ? user.getId() : "",
                    user.getEmail() != null ? user.getEmail() : "",
                    user.getFullName() != null ? user.getFullName() : "",
                    user.getRole() != null ? user.getRole().name() : "CUSTOMER",
                    expiresAt
            );

            activeSessions.put(sessionToken, token);
            log.info("RMI Auth: Cấp phiên làm việc thành công cho User [{}] ({})", user.getFullName(), token.role());
            return token;
        } catch (SecurityException se) {
            throw se;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof SecurityException se) {
                throw se;
            }
            throw new RemoteException("Lỗi hệ thống khi xác thực RMI: " + ex.getMessage(), ex);
        } catch (Exception ex) {
            throw new RemoteException("Lỗi hệ thống khi xác thực RMI: " + ex.getMessage(), ex);
        }
    }

    @Override
    public boolean verifySession(String sessionToken, String requiredRole) throws RemoteException {
        UserAuthToken token = resolveSession(sessionToken);
        if (token == null) {
            return false;
        }

        if (requiredRole == null || requiredRole.isBlank()) {
            return true;
        }

        if ("ADMIN".equalsIgnoreCase(requiredRole)) {
            return "ADMIN".equalsIgnoreCase(token.role());
        }
        if ("STAFF".equalsIgnoreCase(requiredRole)) {
            return "ADMIN".equalsIgnoreCase(token.role())
                    || "STAFF".equalsIgnoreCase(token.role())
                    || "SUPERVISOR".equalsIgnoreCase(token.role());
        }
        return true;
    }

    @Override
    public String ping() throws RemoteException {
        return "PulseDesk RMI-SSL Ready (SQLite WAL • Java 17)";
    }

    /**
     * Tra cứu phiên từ cả RMI Token nội bộ và HTTP Bearer Token do JavaFX client đăng nhập.
     */
    public UserAuthToken resolveSession(String sessionToken) {
        if (sessionToken == null || sessionToken.isBlank()) {
            return null;
        }
        String cleanToken = sessionToken.trim();
        UserAuthToken rmiToken = activeSessions.get(cleanToken);
        if (rmiToken != null) {
            if (rmiToken.expiresAt() != null && Instant.now().isAfter(rmiToken.expiresAt())) {
                activeSessions.remove(cleanToken, rmiToken);
            } else {
                return rmiToken;
            }
        }

        if (apiSessionManager != null) {
            var apiOpt = apiSessionManager.resolveToken(cleanToken);
            if (apiOpt.isPresent()) {
                var apiSession = apiOpt.get();
                return new UserAuthToken(
                        apiSession.token(),
                        apiSession.userId(),
                        apiSession.email(),
                        apiSession.preferredDisplayName(),
                        apiSession.role().name(),
                        apiSession.expiresAt()
                );
            }
        }
        return null;
    }
}
