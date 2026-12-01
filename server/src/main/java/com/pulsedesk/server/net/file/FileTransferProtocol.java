package com.pulsedesk.server.net.file;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Giao thức nhị phân chuyên biệt cho kênh Truyền & Tải Tệp (Dedicated File Transfer Protocol).
 * Tách biệt hoàn toàn khỏi luồng Chat TCP thời gian thực để không gây nghẽn (Head-of-Line Blocking).
 *
 * Cấu trúc Header điều khiển:
 * - Magic Short: 0x5046 ("PF" - PulseFile)
 * - Command Byte: 1 = UPLOAD, 2 = DOWNLOAD
 */
public final class FileTransferProtocol {

    public static final short MAGIC_FILE_HEADER = 0x5046; // "PF"
    public static final byte CMD_UPLOAD = 1;
    public static final byte CMD_DOWNLOAD = 2;

    // Mã trạng thái phản hồi (Status Codes)
    public static final int STATUS_READY = 100;           // Server chấp nhận metadata, sẵn sàng nhận luồng byte
    public static final int STATUS_OK = 200;              // Hoàn tất & khớp SHA-256
    public static final int STATUS_ERR_BAD_REQUEST = 400; // Dữ liệu đầu vào không hợp lệ
    public static final int STATUS_ERR_NOT_FOUND = 404;   // Không tìm thấy tệp yêu cầu tải
    public static final int STATUS_ERR_SIZE_LIMIT = 413;  // Vượt quá dung lượng tối đa cho phép
    public static final int STATUS_ERR_CHECKSUM = 422;    // Lỗi toàn vẹn dữ liệu: Sai lệch mã băm SHA-256
    public static final int STATUS_ERR_IO = 500;          // Lỗi đọc/ghi hoặc đứt kết nối giữa chừng

    public static final int DEFAULT_CHUNK_SIZE = 8192;    // 8 KB mỗi chunk
    public static final long DEFAULT_MAX_FILE_SIZE = 25L * 1024L * 1024L; // Mặc định tối đa 25 MB

    private FileTransferProtocol() {
    }

    /**
     * Khởi tạo bộ băm SHA-256 chuẩn.
     */
    public static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM không hỗ trợ thuật toán SHA-256", e);
        }
    }

    /**
     * Tính mã băm SHA-256 của một tệp theo cơ chế đọc luồng (streaming chunks),
     * đảm bảo không tràn RAM khi băm tệp dung lượng lớn.
     */
    public static String computeFileSha256(File file) throws IOException {
        MessageDigest digest = newSha256Digest();
        byte[] buffer = new byte[DEFAULT_CHUNK_SIZE];
        try (InputStream in = new FileInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return bytesToHex(digest.digest());
    }

    /**
     * Chuyển mảng byte kết quả băm sang chuỗi Hex chữ thường 64 ký tự.
     */
    public static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Làm sạch tên tệp để ngăn chặn lỗ hổng Path Traversal (ví dụ "../").
     */
    public static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "unnamed_file.bin";
        }
        String baseName = new File(rawName).getName();
        String cleaned = baseName.replaceAll("[^a-zA-Z0-9._\\-() ]", "_").trim();
        return cleaned.isEmpty() ? "attachment.bin" : cleaned;
    }
}
