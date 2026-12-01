package com.pulsedesk.server.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý cơ chế Thách đố - Phản hồi (Challenge-Response Nonce) chống Playback / Replay Attack:
 * - Khi Client gửi yêu cầu đăng nhập, Server cấp 1 Nonce ngẫu nhiên có hiệu lực ngắn (TTL 60 giây).
 * - Client băm mật khẩu cùng Nonce gửi lên.
 * - Server kiểm tra tính hợp lệ và HỦY NONCE NGAY LẬP TỨC (Single-Use Token).
 * - Mọi gói tin gửi lại (replay) có cùng Nonce đều bị từ chối dứt khoát.
 */
@Component
public class NonceChallengeManager {

    private static final Logger log = LoggerFactory.getLogger(NonceChallengeManager.class);
    private static final long NONCE_VALIDITY_SECONDS = 60; // Nonce chỉ có giá trị trong 60s

    public record NonceRecord(String nonce, Instant expiresAt, String identifier) {}

    // Lưu trữ Nonce trong bộ nhớ đồng thời an toàn (Thread-Safe Cache)
    private final Map<String, NonceRecord> activeNonces = new ConcurrentHashMap<>();

    /**
     * Cấp phát Nonce mới cho một người dùng hoặc phiên kết nối.
     */
    public String issueNonce(String identifier) {
        cleanExpiredNonces();
        String nonce = SecurityCryptoUtils.generateSecureNonce();
        Instant expiresAt = Instant.now().plusSeconds(NONCE_VALIDITY_SECONDS);
        activeNonces.put(nonce, new NonceRecord(nonce, expiresAt, identifier));
        log.debug("Cấp Nonce mới cho {}: [{}], hết hạn sau 60s", identifier, nonce);
        return nonce;
    }

    /**
     * Xác thực Nonce: Kiểm tra còn tồn tại, chưa hết hạn và đúng identifier.
     * Tự động tiêu hủy (consume) sau khi dùng xong để ngăn tuyệt đối replay.
     */
    public boolean validateAndConsumeNonce(String nonce, String expectedIdentifier) {
        if (nonce == null || nonce.isBlank()) return false;

        NonceRecord record = activeNonces.remove(nonce); // Lấy và xóa ngay khỏi bảng (One-Time Use)
        if (record == null) {
            log.warn("⚠️ Cảnh báo bảo mật: Phát hiện Nonce không tồn tại hoặc đã bị dùng trước đó! [Nonce: {}]", nonce);
            return false;
        }

        if (Instant.now().isAfter(record.expiresAt())) {
            log.warn("⚠️ Cảnh báo bảo mật: Nonce đã hết hạn hiệu lực (> 60 giây)! [Nonce: {}]", nonce);
            return false;
        }

        if (expectedIdentifier != null && !expectedIdentifier.equalsIgnoreCase(record.identifier())) {
            log.warn("⚠️ Cảnh báo bảo mật: Nonce cấp cho [{}] nhưng lại được gửi từ [{}]!", record.identifier(), expectedIdentifier);
            return false;
        }

        log.debug("✅ Xác thực Nonce hợp lệ cho [{}]!", expectedIdentifier);
        return true;
    }

    /**
     * Dọn dẹp các Nonce quá hạn định kỳ.
     */
    private void cleanExpiredNonces() {
        if (activeNonces.size() > 500) {
            Instant now = Instant.now();
            activeNonces.entrySet().removeIf(entry -> now.isAfter(entry.getValue().expiresAt()));
        }
    }
}
