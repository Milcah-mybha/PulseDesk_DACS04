package com.pulsedesk.server.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Quản lý cặp khóa bất đối xứng RSA (2048-bit) của PulseDesk Server:
 * - Bảo đảm Confidentiality trong bước trao đổi khóa phiên (Session Key Exchange) chống MITM / Sniffing.
 * - Hỗ trợ ký số (Digital Signature SHA-256 with RSA) để bảo đảm Non-repudiation (Chống chối bỏ).
 * - Cung cấp Public Key (dưới dạng Base64 X.509) cho Client xác thực độ tin cậy.
 */
@Component
public class RsaKeyManager {

    private static final Logger log = LoggerFactory.getLogger(RsaKeyManager.class);
    private static final int RSA_KEY_SIZE = 2048;

    private final KeyPair serverKeyPair;
    private final String publicKeyBase64;

    public RsaKeyManager() {
        try {
            KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
            keyGen.initialize(RSA_KEY_SIZE, new SecureRandom());
            this.serverKeyPair = keyGen.generateKeyPair();
            this.publicKeyBase64 = Base64.getEncoder().encodeToString(serverKeyPair.getPublic().getEncoded());
            log.info("🔑 Khởi tạo cặp khóa RSA 2048-bit cho PulseDesk Server thành công (Public Key Fingerprint: {})",
                    SecurityCryptoUtils.calculateSha256(serverKeyPair.getPublic().getEncoded()).substring(0, 16));
        } catch (Exception e) {
            throw new RuntimeException("Không thể khởi tạo cặp khóa RSA Server", e);
        }
    }

    public PublicKey getPublicKey() {
        return serverKeyPair.getPublic();
    }

    public String getPublicKeyBase64() {
        return publicKeyBase64;
    }

    /**
     * Giải mã khóa phiên đối xứng (AES Session Key) mà Client đã mã hóa bằng Public Key của Server.
     */
    public byte[] decryptWithPrivateKey(String base64EncryptedData) {
        try {
            byte[] encryptedBytes = Base64.getDecoder().decode(base64EncryptedData);
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.DECRYPT_MODE, serverKeyPair.getPrivate());
            return cipher.doFinal(encryptedBytes);
        } catch (Exception e) {
            throw new SecurityException("Giải mã RSA bằng Private Key thất bại: " + e.getMessage(), e);
        }
    }

    /**
     * Ký số thông điệp bằng Private Key của Server (SHA-256 with RSA) -> Chống chối bỏ (Non-repudiation).
     */
    public String signData(String data) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(serverKeyPair.getPrivate());
            signature.update(data.getBytes(StandardCharsets.UTF_8));
            byte[] signedBytes = signature.sign();
            return Base64.getEncoder().encodeToString(signedBytes);
        } catch (Exception e) {
            throw new RuntimeException("Lỗi tạo chữ ký số RSA", e);
        }
    }

    /**
     * Xác thực chữ ký số bằng Public Key của bên gửi.
     */
    public static boolean verifySignature(String data, String base64Signature, PublicKey publicKey) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(publicKey);
            signature.update(data.getBytes(StandardCharsets.UTF_8));
            byte[] sigBytes = Base64.getDecoder().decode(base64Signature);
            return signature.verify(sigBytes);
        } catch (Exception e) {
            return false;
        }
    }
}
