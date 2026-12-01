package com.pulsedesk.server.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Lớp tiện ích mã hóa và an toàn thông tin (Security Layer) cho PulseDesk:
 * - Băm mật khẩu một chiều BCrypt kết hợp Salt ngẫu nhiên.
 * - Cấp phát Nonce ngẫu nhiên cryptographically secure chống Playback/Replay attack.
 * - Kiểm tra tính toàn vẹn gói tin / tệp tin qua SHA-256 và HMAC-SHA256.
 * - Hỗ trợ mã hóa đối xứng AES-256-GCM cho payload bảo mật cao.
 */
public final class SecurityCryptoUtils {

    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder(12);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int GCM_TAG_LENGTH = 128;
    private static final int GCM_IV_LENGTH = 12;

    private SecurityCryptoUtils() {}

    /**
     * Băm mật khẩu khi đăng ký người dùng bằng BCrypt với work-factor 12.
     */
    public static String hashPassword(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("Mật khẩu không được để trống!");
        }
        return BCRYPT.encode(rawPassword);
    }

    /**
     * Kiểm tra mật khẩu khớp với mã băm BCrypt.
     */
    public static boolean verifyPassword(String rawPassword, String passwordHash) {
        if (rawPassword == null || passwordHash == null) return false;
        return BCRYPT.matches(rawPassword, passwordHash);
    }

    /**
     * Sinh Nonce ngẫu nhiên 32 ký tự an toàn tuyệt đối (Cryptographically Strong Pseudo-Random).
     */
    public static String generateSecureNonce() {
        byte[] nonceBytes = new byte[24];
        SECURE_RANDOM.nextBytes(nonceBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
    }

    /**
     * Tính mã băm SHA-256 (Hex) để kiểm tra toàn vẹn tệp tin (File Integrity Checksum).
     */
    public static String calculateSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            return bytesToHex(hash);
        } catch (Exception e) {
            throw new RuntimeException("Lỗi tính mã băm SHA-256", e);
        }
    }

    /**
     * Tính mã băm SHA-256 từ luồng dữ liệu InputStream (dùng cho truyền file lớn).
     */
    public static String calculateSha256(InputStream inputStream) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
            return bytesToHex(digest.digest());
        } catch (Exception e) {
            throw new RuntimeException("Lỗi tính mã băm SHA-256 cho InputStream", e);
        }
    }

    /**
     * Tính mã xác thực thông điệp HMAC-SHA256 nhị phân (32 bytes) cho mảng byte.
     */
    public static byte[] computeHmacSha256Bytes(byte[] data, int offset, int length, byte[] secretKey) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(secretKey, "HmacSHA256");
            mac.init(secretKeySpec);
            mac.update(data, offset, length);
            return mac.doFinal();
        } catch (Exception e) {
            throw new RuntimeException("Lỗi tính HMAC-SHA256", e);
        }
    }

    /**
     * Kiểm tra tính hợp lệ của mã HMAC-SHA256 bằng thuật toán Constant-Time so sánh chống Timing Attack.
     */
    public static boolean verifyHmacSha256(byte[] data, int offset, int length, byte[] secretKey, byte[] expectedHmac) {
        byte[] computed = computeHmacSha256Bytes(data, offset, length, secretKey);
        return MessageDigest.isEqual(computed, expectedHmac);
    }

    /**
     * Tính mã xác thực thông điệp HMAC-SHA256 (chống giả mạo gói tin và chống replay).
     */
    public static String computeHmacSha256(String data, String secretKey) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKeySpec);
            byte[] rawHmac = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(rawHmac);
        } catch (Exception e) {
            throw new RuntimeException("Lỗi tính HMAC-SHA256", e);
        }
    }

    /**
     * Mã hóa thông điệp bằng AES-256-GCM với IV ngẫu nhiên.
     */
    public static String encryptAesGcm(String plainText, byte[] secretKey256) {
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            SecretKeySpec keySpec = new SecretKeySpec(secretKey256, "AES");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, spec);

            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            // Ghép IV (12 bytes) + CipherText để truyền tải
            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);

            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new RuntimeException("Lỗi mã hóa AES-256-GCM", e);
        }
    }

    /**
     * Giải mã thông điệp AES-256-GCM.
     */
    public static String decryptAesGcm(String base64CipherText, byte[] secretKey256) {
        try {
            byte[] combined = Base64.getDecoder().decode(base64CipherText);
            if (combined.length < GCM_IV_LENGTH) {
                throw new IllegalArgumentException("Dữ liệu bản mã không hợp lệ!");
            }

            byte[] iv = new byte[GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);

            int cipherTextLength = combined.length - GCM_IV_LENGTH;
            byte[] cipherText = new byte[cipherTextLength];
            System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherTextLength);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            SecretKeySpec keySpec = new SecretKeySpec(secretKey256, "AES");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, spec);

            byte[] plainText = cipher.doFinal(cipherText);
            return new String(plainText, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("Lỗi giải mã AES-256-GCM", e);
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder hexString = new StringBuilder(2 * bytes.length);
        for (byte b : bytes) {
            String hex = Integer.toHexString(0xff & b);
            if (hex.length() == 1) {
                hexString.append('0');
            }
            hexString.append(hex);
        }
        return hexString.toString();
    }
}
