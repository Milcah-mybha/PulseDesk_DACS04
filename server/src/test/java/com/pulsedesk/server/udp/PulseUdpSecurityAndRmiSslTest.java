package com.pulsedesk.server.udp;

import com.pulsedesk.server.rmi.RmiSslManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

public class PulseUdpSecurityAndRmiSslTest {

    @Test
    @DisplayName("Kiểm tra gói tin UDP 91-Bytes có HMAC-SHA256 Token hợp lệ")
    void testValidUdpPacketWithHmac() {
        PresencePacket originalPacket = new PresencePacket(
                PresencePacket.TYPE_HEARTBEAT,
                101,
                System.currentTimeMillis(),
                "staff_leobui@pulsedesk.vn",
                PresencePacket.STATUS_ONLINE,
                0L
        );

        byte[] rawBytes = originalPacket.toBytes();
        assertEquals(PresencePacket.PACKET_SIZE_V2, rawBytes.length, "Kích thước gói tin UDP v2 phải là 91 bytes");

        // Server deserialize và kiểm tra
        PresencePacket parsed = PresencePacket.fromBytes(rawBytes, rawBytes.length);
        assertNotNull(parsed);
        assertEquals(101, parsed.sequenceNumber());
        assertEquals("staff_leobui@pulsedesk.vn", parsed.userId());
        assertEquals(PresencePacket.STATUS_ONLINE, parsed.status());
        assertNotNull(parsed.hmacSignature());
        assertEquals(32, parsed.hmacSignature().length, "HMAC-SHA256 phải đúng 32 bytes");

        System.out.println("✅ Gói tin UDP v2 (91 bytes) đã vượt qua kiểm tra CRC32 và chữ ký HMAC-SHA256 thành công!");
    }

    @Test
    @DisplayName("Phát hiện và ngăn chặn giả mạo gói tin UDP (UDP Spoofing / Tampering Detection)")
    void testDetectUdpSpoofingAndTampering() {
        PresencePacket originalPacket = new PresencePacket(
                PresencePacket.TYPE_HEARTBEAT,
                102,
                System.currentTimeMillis(),
                "staff_leobui@pulsedesk.vn",
                PresencePacket.STATUS_ONLINE,
                0L
        );

        byte[] rawBytes = originalPacket.toBytes();

        // Kẻ tấn công cố tình sửa đổi byte status từ ONLINE sang OFFLINE hoặc đổi UserID mà không có secret key
        rawBytes[50] = PresencePacket.STATUS_BUSY; // Sửa status
        // Kẻ tấn công tính lại CRC32 để qua mặt kiểm tra CRC32
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(rawBytes, 0, 51);
        long newCrc = crc.getValue();
        java.nio.ByteBuffer.wrap(rawBytes, 51, 8).putLong(newCrc);

        // Server giải mã -> Phải bị chặn bởi HMAC-SHA256 Token!
        SecurityException thrown = assertThrows(SecurityException.class, () -> {
            PresencePacket.fromBytes(rawBytes, rawBytes.length);
        });

        System.out.println("🛡️ Kết quả phòng vệ an ninh UDP:");
        System.out.println(" - Ngoại lệ kích hoạt: " + thrown.getMessage());
        assertTrue(thrown.getMessage().contains("HMAC-SHA256"), "Phải phát hiện lỗi chữ ký HMAC-SHA256");
    }

    @Test
    @DisplayName("Kiểm tra nạp chứng chỉ số Keystore & TrustStore SSL cho Java RMI")
    void testRmiSslConfiguration() {
        RmiSslManager.configureRmiSslEnvironment();

        String keyStoreProp = System.getProperty("javax.net.ssl.keyStore");
        String trustStoreProp = System.getProperty("javax.net.ssl.trustStore");

        assertNotNull(keyStoreProp, "keyStore phải được cấu hình trong System Properties");
        assertNotNull(trustStoreProp, "trustStore phải được cấu hình trong System Properties");

        System.out.println("✅ Cấu hình môi trường Java RMI over SSL hoàn tất:");
        System.out.println(" - KeyStore Path: " + keyStoreProp);
        System.out.println(" - TrustStore Path: " + trustStoreProp);
        System.out.println(" - KeyStore Type: " + System.getProperty("javax.net.ssl.keyStoreType"));
    }
}
