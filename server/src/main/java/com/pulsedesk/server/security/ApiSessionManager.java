package com.pulsedesk.server.security;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý phiên xác thực HTTP Bearer Token và quyền truy cập phòng hội thoại trên Backend.
 */
@Component
public class ApiSessionManager {

    private static final Duration SESSION_TTL = Duration.ofHours(24);
    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, ApiSession> sessionsByToken = new ConcurrentHashMap<>();

    public record ApiSession(
            String token,
            String userId,
            String email,
            String staffId,
            String fullName,
            UserRole role,
            Instant expiresAt
    ) {
        public String preferredSenderId() {
            if (email != null && !email.isBlank()) return email;
            if (staffId != null && !staffId.isBlank()) return staffId;
            return userId != null ? userId : "";
        }

        public String preferredDisplayName() {
            if (fullName != null && !fullName.isBlank()) return fullName.trim();
            if (email != null && !email.isBlank()) return email;
            return (staffId != null && !staffId.isBlank()) ? staffId : "Người dùng PulseDesk";
        }
    }

    public ApiSession issueSession(UserDocument user) {
        if (user == null) {
            throw new IllegalArgumentException("User must not be null");
        }
        return issueSession(
                user.getId() != null ? user.getId() : "",
                user.getEmail() != null ? user.getEmail() : "",
                user.getStaffId() != null ? user.getStaffId() : "",
                user.getFullName() != null ? user.getFullName() : "",
                user.getRole() != null ? user.getRole() : UserRole.CUSTOMER
        );
    }

    public ApiSession issueSession(String userId, String email, String staffId, String fullName, UserRole role) {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        ApiSession session = new ApiSession(
                token,
                userId != null ? userId : "",
                email != null ? email.trim() : "",
                staffId != null ? staffId.trim() : "",
                fullName != null ? fullName.trim() : "",
                role != null ? role : UserRole.CUSTOMER,
                Instant.now().plus(SESSION_TTL)
        );
        sessionsByToken.put(token, session);
        if (sessionsByToken.size() > 2048) {
            Instant now = Instant.now();
            sessionsByToken.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
        }
        return session;
    }

    public Optional<ApiSession> resolveAuthorizationHeader(String authHeader) {
        if (authHeader == null || authHeader.isBlank()) {
            return Optional.empty();
        }
        String trimmed = authHeader.trim();
        if (trimmed.length() <= 7 || !trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        return resolveToken(trimmed.substring(7).trim());
    }

    public Optional<ApiSession> resolveToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        ApiSession session = sessionsByToken.get(token.trim());
        if (session == null) {
            return Optional.empty();
        }
        if (session.expiresAt().isBefore(Instant.now())) {
            sessionsByToken.remove(token.trim(), session);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public Optional<ApiSession> updateSessionFullName(String authHeader, String newFullName) {
        if (authHeader == null || authHeader.isBlank()) {
            return Optional.empty();
        }
        String trimmed = authHeader.trim();
        if (trimmed.length() <= 7 || !trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String token = trimmed.substring(7).trim();
        Optional<ApiSession> existingOpt = resolveToken(token);
        if (existingOpt.isEmpty()) {
            return Optional.empty();
        }
        ApiSession cur = existingOpt.get();
        String safeName = newFullName == null ? cur.fullName() : newFullName.trim();
        ApiSession updated = new ApiSession(
                cur.token(), cur.userId(), cur.email(), cur.staffId(),
                safeName, cur.role(), cur.expiresAt()
        );
        sessionsByToken.put(token, updated);
        return Optional.of(updated);
    }

    public void revokeAuthorizationHeader(String authHeader) {
        if (authHeader == null || authHeader.isBlank()) {
            return;
        }
        String trimmed = authHeader.trim();
        if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            sessionsByToken.remove(trimmed.substring(7).trim());
        }
    }

    public static String normalizeAccountKey(String value) {
        if (value == null || value.isBlank()) {
            return "user";
        }
        String clean = value.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        return clean.isBlank() ? "user" : clean;
    }

    public static Set<String> candidateAccountKeys(String email, String staffId, String userId) {
        Set<String> keys = new HashSet<>();
        if (email != null && !email.isBlank()) {
            keys.add(normalizeAccountKey(email));
        }
        if (staffId != null && !staffId.isBlank()) {
            keys.add(normalizeAccountKey(staffId));
        }
        if (userId != null && !userId.isBlank()) {
            keys.add(normalizeAccountKey(userId));
        }
        return keys;
    }

    public static boolean canAccessConversation(ApiSession session, String conversationId) {
        if (session == null) return false;
        return canAccessConversation(session.role(), session.email(), session.staffId(), session.userId(), conversationId);
    }

    public static boolean canAccessConversation(
            UserRole role,
            String email,
            String staffId,
            String userId,
            String conversationId
    ) {
        if (role == null || conversationId == null || conversationId.isBlank()) {
            return false;
        }
        String conv = conversationId.trim();
        boolean isStaffOrAdmin = role == UserRole.STAFF || role == UserRole.ADMIN;
        Set<String> keys = candidateAccountKeys(email, staffId, userId);

        if (conv.startsWith("support_")) {
            if (isStaffOrAdmin) {
                return true;
            }
            String convKey = conv.substring("support_".length());
            return keys.contains(convKey);
        }

        if (conv.startsWith("dm_")) {
            String rest = conv.substring(3);
            int sep = rest.indexOf("__");
            if (sep <= 0) {
                return false;
            }
            String partA = rest.substring(0, sep);
            String partB = rest.substring(sep + 2);
            return keys.contains(partA) || keys.contains(partB);
        }

        if (conv.startsWith("grp_") || conv.startsWith("group_")) {
            // Quyền thành viên thực tế của từng nhóm được kiểm tra ở Controller & TCP Server theo memberIds
            return true;
        }

        return isStaffOrAdmin || keys.contains(normalizeAccountKey(conv));
    }
}
