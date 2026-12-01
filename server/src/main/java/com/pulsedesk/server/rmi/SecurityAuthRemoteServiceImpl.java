package com.pulsedesk.server.rmi;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.security.NonceChallengeManager;
import com.pulsedesk.server.service.DatabaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Triển khai Java RMI Service cho Dịch vụ Bảo mật & Xác thực (SecurityAuthRemoteService).
 */
@Service
public class SecurityAuthRemoteServiceImpl extends UnicastRemoteObject implements SecurityAuthRemoteService {

    private static final Logger log = LoggerFactory.getLogger(SecurityAuthRemoteServiceImpl.class);

    private final DatabaseService databaseService;
    private final NonceChallengeManager nonceChallengeManager;

    // Quản lý active sessions: Token -> UserAuthToken
    private final Map<String, UserAuthToken> activeSessions = new ConcurrentHashMap<>();

    public SecurityAuthRemoteServiceImpl(
            DatabaseService databaseService,
            NonceChallengeManager nonceChallengeManager
    ) throws RemoteException {
        super();
        this.databaseService = databaseService;
        this.nonceChallengeManager = nonceChallengeManager;
    }

    @Override
    public String requestLoginNonce(String identifier) throws RemoteException {
        return nonceChallengeManager.issueNonce(identifier);
    }

    @Override
    public UserAuthToken authenticateWithNonce(String identifier, String nonce, String password) throws RemoteException {
        // 1. Kiểm tra và tiêu hủy Nonce (chống Replay Attack)
        boolean nonceValid = nonceChallengeManager.validateAndConsumeNonce(nonce, identifier);
        if (!nonceValid) {
            log.warn("🛡️ RMI Security: Từ chối đăng nhập do Nonce không hợp lệ hoặc đã bị replay! Identifier: {}", identifier);
            throw new SecurityException("Mã Nonce thách đố không hợp lệ hoặc đã quá hạn!");
        }

        // 2. Xác thực thông tin đăng nhập với MongoDB Atlas
        try {
            var userOpt = databaseService.authenticateAsync(identifier, password).get();
            if (userOpt.isEmpty()) {
                throw new SecurityException("Thông tin định danh hoặc mật khẩu không chính xác!");
            }

            UserDocument user = userOpt.get();
            String sessionToken = "PULSE-RMI-" + UUID.randomUUID().toString().replace("-", "");
            Instant expiresAt = Instant.now().plusSeconds(3600 * 8); // Phiên làm việc 8 tiếng

            UserAuthToken token = new UserAuthToken(
                    sessionToken,
                    user.getId(),
                    user.getEmail(),
                    user.getFullName(),
                    user.getRole().name(),
                    expiresAt
            );

            activeSessions.put(sessionToken, token);
            log.info("✅ RMI Auth: Cấp phiên làm việc thành công cho User [{}] ({})", user.getFullName(), user.getRole());
            return token;
        } catch (Exception e) {
            if (e instanceof SecurityException) throw (SecurityException) e;
            throw new RemoteException("Lỗi hệ thống khi xác thực RMI: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean verifySession(String sessionToken, String requiredRole) throws RemoteException {
        if (sessionToken == null || sessionToken.isBlank()) return false;
        UserAuthToken token = activeSessions.get(sessionToken);
        if (token == null) return false;

        if (Instant.now().isAfter(token.expiresAt())) {
            activeSessions.remove(sessionToken);
            return false;
        }

        if (requiredRole == null || requiredRole.isBlank()) {
            return true;
        }

        // Kiểm tra quyền hạn vai trò (Role-Based Access Control)
        if ("ADMIN".equalsIgnoreCase(requiredRole)) {
            return "ADMIN".equalsIgnoreCase(token.role());
        }
        if ("STAFF".equalsIgnoreCase(requiredRole)) {
            return "ADMIN".equalsIgnoreCase(token.role()) || "STAFF".equalsIgnoreCase(token.role()) || "SUPERVISOR".equalsIgnoreCase(token.role());
        }

        return true;
    }

    public UserAuthToken getSession(String sessionToken) {
        return activeSessions.get(sessionToken);
    }
}
