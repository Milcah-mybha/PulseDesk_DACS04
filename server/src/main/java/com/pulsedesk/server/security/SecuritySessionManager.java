package com.pulsedesk.server.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý phiên làm việc bảo mật (Secure Session Manager) cho từng kết nối TCP/RMI:
 * - Lưu khóa phiên đối xứng (Symmetric AES-256 Session Key) sau khi hoàn tất trao đổi khóa.
 * - Quản lý định danh người dùng và kiểm soát truy cập dựa trên vai trò (RBAC: ADMIN, STAFF, CUSTOMER).
 * - Cung cấp hàm mã hóa / giải mã payload bảo vệ tính bí mật (Confidentiality).
 */
@Component
public class SecuritySessionManager {

    private static final Logger log = LoggerFactory.getLogger(SecuritySessionManager.class);
    private static final long SESSION_TTL_SECONDS = 3600 * 8; // 8 tiếng

    public record SecureSession(
            String sessionId,
            String clientIp,
            byte[] aesSessionKey,
            String userId,
            String userEmail,
            String userRole,
            Instant createdAt,
            Instant expiresAt
    ) {
        public boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }

        public boolean hasRole(String requiredRole) {
            if (requiredRole == null || requiredRole.isBlank()) return true;
            if ("ADMIN".equalsIgnoreCase(userRole)) return true;
            if ("STAFF".equalsIgnoreCase(userRole)) {
                return "STAFF".equalsIgnoreCase(requiredRole) || "CUSTOMER".equalsIgnoreCase(requiredRole);
            }
            return requiredRole.equalsIgnoreCase(userRole);
        }
    }

    private final Map<String, SecureSession> activeSessions = new ConcurrentHashMap<>();

    /**
     * Đăng ký phiên bảo mật mới sau khi hoàn tất trao đổi khóa AES.
     */
    public SecureSession registerSession(String clientIp, byte[] aesSessionKey) {
        String sessionId = "PULSE-SEC-" + UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(SESSION_TTL_SECONDS);

        SecureSession session = new SecureSession(
                sessionId,
                clientIp,
                aesSessionKey,
                null,
                null,
                "ANONYMOUS",
                now,
                expiresAt
        );
        activeSessions.put(sessionId, session);
        log.debug("Khởi tạo phiên bảo mật mới: {} cho Client [{}]", sessionId, clientIp);
        return session;
    }

    /**
     * Cập nhật thông tin định danh và vai trò sau khi xác thực thành công.
     */
    public SecureSession bindUserToSession(String sessionId, String userId, String email, String role) {
        SecureSession current = activeSessions.get(sessionId);
        if (current == null) return null;

        SecureSession updated = new SecureSession(
                current.sessionId(),
                current.clientIp(),
                current.aesSessionKey(),
                userId,
                email,
                role != null ? role.toUpperCase() : "CUSTOMER",
                current.createdAt(),
                current.expiresAt()
        );
        activeSessions.put(sessionId, updated);
        log.info("Gắn người dùng [{}] ({}) vào phiên bảo mật {}", email, updated.userRole(), sessionId);
        return updated;
    }

    public SecureSession getSession(String sessionId) {
        if (sessionId == null) return null;
        SecureSession s = activeSessions.get(sessionId);
        if (s != null && s.isExpired()) {
            activeSessions.remove(sessionId);
            return null;
        }
        return s;
    }

    public void removeSession(String sessionId) {
        if (sessionId != null) {
            activeSessions.remove(sessionId);
        }
    }

    /**
     * Mã hóa thông điệp gửi cho client bằng khóa phiên AES-256-GCM.
     */
    public String encryptPayload(SecureSession session, String plainJson) {
        if (session == null || session.aesSessionKey() == null) {
            return plainJson; // Fallback nếu chưa bắt tay mã hóa
        }
        return SecurityCryptoUtils.encryptAesGcm(plainJson, session.aesSessionKey());
    }

    /**
     * Giải mã thông điệp nhận từ client bằng khóa phiên AES-256-GCM.
     */
    public String decryptPayload(SecureSession session, String base64CipherText) {
        if (session == null || session.aesSessionKey() == null) {
            return base64CipherText;
        }
        return SecurityCryptoUtils.decryptAesGcm(base64CipherText, session.aesSessionKey());
    }
}
