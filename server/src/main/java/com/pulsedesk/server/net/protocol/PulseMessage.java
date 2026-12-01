package com.pulsedesk.server.net.protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Giao thức phân định khung thông điệp (Message Framing Protocol) qua TCP Stream:
 * Khắc phục triệt để hiện tượng Dính gói (Packet Merging) và Cắt/Xé gói (Packet Fragmentation) trong TCP.
 * 
 * Cấu trúc khung nhị phân chuẩn (TLV - Type Length Value):
 * +-------------------+--------------------+--------------------+-----------------------+
 * | Magic Header (2B) | Message Type (2B)  | Payload Length(4B) | UTF-8 Payload (NB)    |
 * | 0x50 0x44 ("PD")  | Short (1 .. 14)    | Int (0 .. 64KB)    | JSON / Raw String Data|
 * +-------------------+--------------------+--------------------+-----------------------+
 * 
 * Tham khảo: Chương 'Application Protocols & Framing' - Advanced Network Programming (Ciubotaru & Muntean).
 */
public class PulseMessage {

    public static final short MAGIC_HEADER = 0x5044; // "PD" - PulseDesk
    public static final int MAX_PAYLOAD_SIZE = 1024 * 1024; // 1MB bảo vệ chống DoS tràn bộ nhớ

    private final MessageType type;
    private final String payload;

    public PulseMessage(MessageType type, String payload) {
        this.type = type;
        this.payload = (payload != null) ? payload : "";
    }

    public MessageType getType() {
        return type;
    }

    public String getPayload() {
        return payload;
    }

    /**
     * Ghi khung thông điệp an toàn vào DataOutputStream của TCP Socket.
     * Sử dụng flush để đẩy dữ liệu ngay lập tức tránh trễ mạng (Nagle Algorithm).
     */
    public void writeTo(DataOutputStream out) throws IOException {
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        out.writeShort(MAGIC_HEADER);
        out.writeShort((short) type.getOpcode());
        out.writeInt(payloadBytes.length);
        if (payloadBytes.length > 0) {
            out.write(payloadBytes);
        }
        out.flush();
    }

    /**
     * Đọc chính xác 1 khung thông điệp từ DataInputStream của TCP Socket.
     * Sử dụng readFully để đảm bảo nhận đủ 100% số byte của payload theo đúng length.
     * 
     * @return PulseMessage hoặc null nếu đối phương đóng kết nối (EOF).
     */
    public static PulseMessage readFrom(DataInputStream in) throws IOException {
        short magic;
        try {
            magic = in.readShort();
        } catch (java.io.EOFException eof) {
            return null; // Client ngắt kết nối an toàn
        }

        if (magic != MAGIC_HEADER) {
            throw new IOException(String.format("Sai Magic Header TCP: 0x%04X (Kỳ vọng: 0x%04X) - Nghi ngờ gói tin rác!", magic, MAGIC_HEADER));
        }

        short opcode = in.readShort();
        int length = in.readInt();

        if (length < 0 || length > MAX_PAYLOAD_SIZE) {
            throw new IOException("Kích thước payload vượt ngưỡng cho phép: " + length + " bytes!");
        }

        byte[] payloadBytes = new byte[length];
        in.readFully(payloadBytes); // Chặn cho đến khi đọc đủ chính xác 'length' byte, không bị cắt gói

        MessageType type = MessageType.fromOpcode(opcode);
        String payload = new String(payloadBytes, StandardCharsets.UTF_8);
        return new PulseMessage(type, payload);
    }

    @Override
    public String toString() {
        return "PulseMessage{" +
                "type=" + type +
                ", length=" + payload.length() +
                ", payload='" + (payload.length() > 60 ? payload.substring(0, 60) + "..." : payload) + '\'' +
                '}';
    }
}
