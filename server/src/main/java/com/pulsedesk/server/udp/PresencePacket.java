package com.pulsedesk.server.udp;

import com.pulsedesk.server.security.SecurityCryptoUtils;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * Định dạng gói tin nhị phân UDP Bảo mật cao (Binary Presence Packet Protocol v2):
 * ---------------------------------------------------------------------------------
 * | Field            | Offset | Size (Bytes) | Mô tả                             |
 * |------------------|--------|--------------|-----------------------------------|
 * | Magic Header     | 0      | 4            | 'P','D','S','K' (0x5044534B)      |
 * | Protocol Version | 4      | 1            | 0x02 (Kèm HMAC Token chống giả mạo)|
 * | Packet Type      | 5      | 1            | 0x01=HEARTBEAT, 0x02=STATUS, 0x03=ACK |
 * | Sequence Number  | 6      | 4            | Số thứ tự gói tin (chống lặp/đảo) |
 * | Timestamp        | 10     | 8            | Epoch Millis (kiểm tra độ tươi)   |
 * | User ID          | 18     | 32           | Chuỗi ID người dùng (zero-padded) |
 * | Presence Status  | 50     | 1            | 1=ONLINE, 2=AWAY, 3=BUSY, 0=OFFLINE |
 * | Checksum (CRC32) | 51     | 8            | Kiểm tra toàn vẹn bit vật lý      |
 * | HMAC-SHA256 Sig  | 59     | 32           | Chữ ký mật mã chống Spoofing & Tamper|
 * ---------------------------------------------------------------------------------
 * Tổng kích thước chuẩn: 91 bytes (v2) hoặc 59 bytes (v1 legacy).
 */
public record PresencePacket(
        byte packetType,
        int sequenceNumber,
        long timestamp,
        String userId,
        byte status,
        long checksum,
        byte[] hmacSignature
) {
    public static final byte[] MAGIC = new byte[]{'P', 'D', 'S', 'K'};
    public static final byte VERSION_V1 = 0x01;
    public static final byte VERSION_V2 = 0x02;

    public static final byte TYPE_HEARTBEAT = 0x01;
    public static final byte TYPE_STATUS_CHANGE = 0x02;
    public static final byte TYPE_ACK = 0x03;

    public static final byte STATUS_OFFLINE = 0x00;
    public static final byte STATUS_ONLINE = 0x01;
    public static final byte STATUS_AWAY = 0x02;
    public static final byte STATUS_BUSY = 0x03;

    public static final int PACKET_SIZE_V1 = 59;
    public static final int PACKET_SIZE_V2 = 91;
    public static final int PACKET_SIZE = PACKET_SIZE_V2;

    public static final byte[] DEFAULT_UDP_SECRET = "PulseDesk-Secure-UDP-Key-2026!".getBytes(StandardCharsets.UTF_8);

    public PresencePacket(byte packetType, int sequenceNumber, long timestamp, String userId, byte status, long checksum) {
        this(packetType, sequenceNumber, timestamp, userId, status, checksum, null);
    }

    /**
     * Đóng gói thành mảng byte nhị phân 91 bytes có ký HMAC-SHA256 Token chống Spoofing.
     */
    public byte[] toBytes() {
        return toBytes(DEFAULT_UDP_SECRET);
    }

    public byte[] toBytes(byte[] secretKey) {
        ByteBuffer buffer = ByteBuffer.allocate(PACKET_SIZE_V2);
        buffer.put(MAGIC);
        buffer.put(VERSION_V2);
        buffer.put(packetType);
        buffer.putInt(sequenceNumber);
        buffer.putLong(timestamp);

        // Ghi User ID cố định 32 bytes
        byte[] userBytes = userId != null ? userId.getBytes(StandardCharsets.UTF_8) : new byte[0];
        byte[] paddedUser = new byte[32];
        System.arraycopy(userBytes, 0, paddedUser, 0, Math.min(userBytes.length, 32));
        buffer.put(paddedUser);

        buffer.put(status);

        // 1. Tính CRC32 cho 51 bytes đầu
        CRC32 crc = new CRC32();
        crc.update(buffer.array(), 0, 51);
        long computedChecksum = crc.getValue();
        buffer.putLong(computedChecksum);

        // 2. Tính HMAC-SHA256 cho toàn bộ 59 bytes đầu bằng Secret Key
        byte[] computedHmac = SecurityCryptoUtils.computeHmacSha256Bytes(buffer.array(), 0, 59, secretKey);
        buffer.put(computedHmac);

        return buffer.array();
    }

    /**
     * Mở gói (Deserialize) và kiểm tra toàn vẹn CRC32 + Xác thực chữ ký HMAC-SHA256.
     */
    public static PresencePacket fromBytes(byte[] data, int length) {
        return fromBytes(data, length, DEFAULT_UDP_SECRET);
    }

    public static PresencePacket fromBytes(byte[] data, int length, byte[] secretKey) {
        if (length < PACKET_SIZE_V1) {
            throw new IllegalArgumentException("Kích thước gói tin UDP quá ngắn: " + length + " bytes (yêu cầu tối thiểu " + PACKET_SIZE_V1 + " bytes)");
        }

        ByteBuffer buffer = ByteBuffer.wrap(data, 0, length);

        // 1. Kiểm tra Magic Header
        byte[] magic = new byte[4];
        buffer.get(magic);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new SecurityException("Magic Header UDP không khớp! Gói tin bị giả mạo hoặc sai định dạng.");
        }

        // 2. Kiểm tra Version
        byte version = buffer.get();
        if (version != VERSION_V1 && version != VERSION_V2) {
            throw new IllegalArgumentException("Phiên bản giao thức UDP không tương thích: " + version);
        }

        byte type = buffer.get();
        int seq = buffer.getInt();
        long ts = buffer.getLong();

        // 3. Đọc User ID
        byte[] userBytes = new byte[32];
        buffer.get(userBytes);
        int validLen = 0;
        while (validLen < 32 && userBytes[validLen] != 0) validLen++;
        String uid = new String(userBytes, 0, validLen, StandardCharsets.UTF_8);

        byte userStatus = buffer.get();
        long receivedChecksum = buffer.getLong();

        // 4. Kiểm tra tính toàn vẹn Checksum CRC32
        CRC32 crc = new CRC32();
        crc.update(data, 0, 51);
        long computedChecksum = crc.getValue();

        if (computedChecksum != receivedChecksum) {
            throw new SecurityException("CRC32 Checksum UDP sai lệch! Gói tin bị biến dạng hoặc lỗi đường truyền.");
        }

        // 5. Nếu là Version 2 (91 bytes): Kiểm tra chữ ký mật mã HMAC-SHA256 Token
        byte[] hmac = null;
        if (version == VERSION_V2) {
            if (length < PACKET_SIZE_V2) {
                throw new SecurityException("Gói tin UDP v2 thiếu trường chữ ký HMAC-SHA256!");
            }
            hmac = new byte[32];
            buffer.get(hmac);

            byte[] expectedHmac = SecurityCryptoUtils.computeHmacSha256Bytes(data, 0, 59, secretKey);
            if (!MessageDigest.isEqual(hmac, expectedHmac)) {
                throw new SecurityException("🛡️ Chữ ký HMAC-SHA256 gói UDP không hợp lệ! Phát hiện giả mạo danh tính (UDP Spoofing Detected).");
            }
        }

        return new PresencePacket(type, seq, ts, uid, userStatus, receivedChecksum, hmac);
    }
}
