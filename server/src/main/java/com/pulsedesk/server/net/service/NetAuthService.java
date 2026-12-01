package com.pulsedesk.server.net.service;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.net.storage.PulseChatRepository;
import com.pulsedesk.server.security.NonceChallengeManager;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Dịch vụ xác thực tài khoản & bảo mật phiên kết nối (Authentication & Session Service):
 * 1. Đăng ký tài khoản: Mã hóa mật khẩu bằng BCrypt (Salt ngẫu nhiên, work factor 12) - Không lưu plaintext.
 * 2. Đăng nhập: Áp dụng Nonce Challenge-Response (AP 4.0) chống tấn công phát lại (Replay/Playback Attack).
 * 3. Đăng xuất: Cập nhật trạng thái trực tuyến an toàn.
 */
@Service
public class NetAuthService {

    private static final Logger log = LoggerFactory.getLogger(NetAuthService.class);

    private final PulseChatRepository chatRepository;
    private final NonceChallengeManager nonceChallengeManager;

    public NetAuthService(PulseChatRepository chatRepository, NonceChallengeManager nonceChallengeManager) {
        this.chatRepository = chatRepository;
        this.nonceChallengeManager = nonceChallengeManager;
    }

    /**
     * Đăng ký tài khoản người dùng mới.
     */
    public synchronized UserDocument register(String email, String rawPassword, String fullName, UserRole role) {
        if (email == null || email.isBlank() || rawPassword == null || rawPassword.length() < 6) {
            throw new IllegalArgumentException("Email không được rỗng và Mật khẩu phải từ 6 ký tự trở lên!");
        }

        Optional<UserDocument> existing = chatRepository.findUserByEmailOrStaffId(email);
        if (existing.isPresent()) {
            throw new IllegalStateException("Tài khoản với email [" + email + "] đã tồn tại trong hệ thống!");
        }

        String passwordHash = SecurityCryptoUtils.hashPassword(rawPassword);
        String staffId = (role == UserRole.ADMIN ? "admin_" : "staff_") + email.split("@")[0];

        UserDocument newUser = new UserDocument(email, staffId, fullName, passwordHash, role != null ? role : UserRole.STAFF);
        UserDocument saved = chatRepository.saveUser(newUser);
        log.info("✅ Đăng ký thành công tài khoản: [{}] - Vai trò: [{}]", email, saved.getRole());
        return saved;
    }

    /**
     * Xác thực thông tin đăng nhập của Client.
     * Hỗ trợ cả kiểm tra Nonce một lần nếu client gửi kèm.
     */
    public UserDocument authenticate(String identifier, String rawPassword, String nonce) {
        if (identifier == null || rawPassword == null) {
            throw new SecurityException("Thông tin đăng nhập không đầy đủ!");
        }

        // Kiểm tra Nonce nếu có
        if (nonce != null && !nonce.isBlank()) {
            boolean validNonce = nonceChallengeManager.validateAndConsumeNonce(nonce, identifier);
            if (!validNonce) {
                log.warn("🛡️ Phát hiện Nonce không hợp lệ hoặc đã qua sử dụng từ Client [{}]: Playback Attack Blocked!", identifier);
                throw new SecurityException("Mã xác thực Nonce không hợp lệ hoặc phiên đăng nhập đã quá hạn!");
            }
        }

        Optional<UserDocument> userOpt = chatRepository.findUserByEmailOrStaffId(identifier);
        if (userOpt.isEmpty()) {
            log.warn("❌ Đăng nhập thất bại: Không tìm thấy tài khoản [{}]", identifier);
            throw new SecurityException("Email/Mã nhân viên hoặc mật khẩu không chính xác!");
        }

        UserDocument user = userOpt.get();
        boolean passwordMatch = SecurityCryptoUtils.verifyPassword(rawPassword, user.getPasswordHash());
        if (!passwordMatch) {
            log.warn("❌ Đăng nhập thất bại: Mật khẩu không khớp cho tài khoản [{}]", identifier);
            throw new SecurityException("Email/Mã nhân viên hoặc mật khẩu không chính xác!");
        }

        chatRepository.updateUserOnlineStatus(user.getId(), true);
        log.info("✅ Xác thực thành công Client: [{}] ({})", user.getFullName(), user.getEmail());
        return user;
    }

    /**
     * Đăng xuất và cập nhật trạng thái Offline.
     */
    public void logout(String userId) {
        if (userId != null) {
            chatRepository.updateUserOnlineStatus(userId, false);
            log.info("🚪 Đã đăng xuất User ID: [{}]", userId);
        }
    }
}
