package com.pulsedesk.client.service;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.TransferProgressDto;

import java.awt.Desktop;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Client truyền & tải tệp nhị phân qua TCP (mặc định port 8890), kiểm tra SHA-256 theo từng chunk 8KB.
 */
public final class FileTransferClient {

    public static final short MAGIC_FILE_HEADER = 0x5046;
    public static final byte CMD_UPLOAD = 1;
    public static final byte CMD_DOWNLOAD = 2;

    public static final int STATUS_READY = 100;
    public static final int STATUS_OK = 200;

    public static final int CHUNK_SIZE = 8192;
    public static final long MAX_FILE_SIZE_BYTES = 25L * 1024L * 1024L;

    private FileTransferClient() {}

    public static String computeSha256Hex(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[CHUNK_SIZE];
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(file))) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return toHex(digest.digest());
    }

    public static String formatFileSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    public static ChatMessageItem.AttachmentItem uploadFile(
            File file,
            String conversationId,
            String senderId,
            String senderName,
            String recipientId,
            boolean isGroup,
            Consumer<TransferProgressDto> onProgress
    ) throws IOException {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        return uploadFile(file, conversationId, senderId, senderName, recipientId, isGroup,
                ep.host(), ep.filePort(), MAX_FILE_SIZE_BYTES, onProgress);
    }

    // Tính trước mã SHA-256 của tệp cục bộ rồi mở luồng TCP cổng 8890 tải tệp lên Server
    public static ChatMessageItem.AttachmentItem uploadFile(
            File file,
            String conversationId,
            String senderId,
            String senderName,
            String recipientId,
            boolean isGroup,
            String host,
            int port,
            long maxBytes,
            Consumer<TransferProgressDto> onProgress
    ) throws IOException {
        String transferId = "up_" + UUID.randomUUID().toString().substring(0, 8);
        if (file == null || !file.isFile()) {
            throw new IOException("Tệp không tồn tại hoặc không hợp lệ.");
        }
        long fileSize = file.length();
        if (fileSize <= 0L) {
            throw new IOException("Không thể gửi tệp rỗng (0 byte): " + file.getName());
        }
        if (fileSize > maxBytes) {
            throw new IOException("Tệp '" + file.getName() + "' (" + formatFileSize(fileSize)
                    + ") vượt quá giới hạn tối đa " + formatFileSize(maxBytes) + ".");
        }

        emit(onProgress, transferId, file.getName(), "UPLOAD", "HASHING_SHA256", 0L, fileSize, 0, false, null);
        final String expectedSha;
        try {
            expectedSha = computeSha256Hex(file);
        } catch (Exception e) {
            throw new IOException("Không thể tính mã kiểm tra SHA-256: " + e.getMessage(), e);
        }

        try (Socket socket = new Socket()) {
            socket.setSoTimeout(30_000);
            socket.connect(new InetSocketAddress(host, port), 5_000);

            try (DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {

                out.writeShort(MAGIC_FILE_HEADER);
                out.writeByte(CMD_UPLOAD);
                out.writeUTF(conversationId);
                out.writeUTF(senderId);
                out.writeUTF(senderName);
                out.writeUTF(recipientId == null ? "" : recipientId);
                out.writeBoolean(isGroup);
                out.writeUTF(file.getName());
                out.writeUTF(guessMimeType(file.getName()));
                out.writeLong(fileSize);
                out.writeUTF(expectedSha);
                out.flush();

                int readyStatus = in.readInt();
                String readyMsg = in.readUTF();
                if (readyStatus != STATUS_READY) {
                    throw new IOException("Máy chủ từ chối nhận tệp [" + readyStatus + "]: " + readyMsg);
                }

                byte[] buf = new byte[CHUNK_SIZE];
                long sent = 0L;
                int lastPct = -1;
                try (BufferedInputStream fileIn = new BufferedInputStream(new FileInputStream(file))) {
                    int read;
                    while ((read = fileIn.read(buf)) != -1) {
                        out.write(buf, 0, read);
                        sent += read;
                        int pct = (int) Math.min(100L, (sent * 100L) / fileSize);
                        if (pct != lastPct || sent == fileSize) {
                            lastPct = pct;
                            emit(onProgress, transferId, file.getName(), "UPLOAD", "TRANSFERRING", sent, fileSize, pct, false, null);
                        }
                    }
                }
                out.flush();

                int finalStatus = in.readInt();
                String finalMsg = in.readUTF();
                if (finalStatus != STATUS_OK) {
                    throw new IOException("Lỗi xác nhận tệp từ máy chủ [" + finalStatus + "]: " + finalMsg);
                }

                String remoteFileId = in.readUTF();
                in.readUTF(); // remoteMessageId
                String serverSha = in.readUTF();
                long serverBytes = in.readLong();

                if (!serverSha.equalsIgnoreCase(expectedSha) || serverBytes != fileSize) {
                    throw new IOException("Đối soát toàn vẹn SHA-256 không khớp sau khi tải lên.");
                }

                emit(onProgress, transferId, file.getName(), "UPLOAD", "COMPLETED", serverBytes, fileSize, 100, true, null);
                String shortHash = serverSha.length() >= 12 ? serverSha.substring(0, 12) : serverSha;
                return new ChatMessageItem.AttachmentItem(
                        remoteFileId,
                        file.getName(),
                        formatFileSize(fileSize),
                        fileSize,
                        "#sha256_" + shortHash,
                        true,
                        file.getAbsolutePath()
                );
            }
        } catch (IOException ex) {
            emit(onProgress, transferId, file.getName(), "UPLOAD", "FAILED", 0L, fileSize, 0, false, ex.getMessage());
            throw ex;
        }
    }

    public static File downloadFile(
            String fileId,
            File targetDirectory,
            Consumer<TransferProgressDto> onProgress
    ) throws IOException {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        return downloadFile(fileId, targetDirectory, ep.host(), ep.filePort(), MAX_FILE_SIZE_BYTES, onProgress);
    }

    // Kết nối kênh File cổng 8890 để tải tệp về máy và đối soát lại mã SHA-256 trước khi lưu
    public static File downloadFile(
            String fileId,
            File targetDirectory,
            String host,
            int port,
            long maxBytes,
            Consumer<TransferProgressDto> onProgress
    ) throws IOException {
        String transferId = "dl_" + UUID.randomUUID().toString().substring(0, 8);
        if (!targetDirectory.exists()) {
            targetDirectory.mkdirs();
        }
        File partFile = null;
        boolean success = false;
        try (Socket socket = new Socket()) {
            socket.setSoTimeout(30_000);
            socket.connect(new InetSocketAddress(host, port), 5_000);

            try (DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {

                out.writeShort(MAGIC_FILE_HEADER);
                out.writeByte(CMD_DOWNLOAD);
                out.writeUTF(fileId);
                out.flush();

                int status = in.readInt();
                String msg = in.readUTF();
                if (status != STATUS_OK) {
                    throw new IOException("Không thể tải tệp [" + status + "]: " + msg);
                }

                String resolvedId = in.readUTF();
                String origName = in.readUTF();
                in.readUTF(); // mimeType
                long totalBytes = in.readLong();
                String expectedSha = in.readUTF().trim().toLowerCase();

                if (totalBytes <= 0L || totalBytes > maxBytes) {
                    throw new IOException("Dung lượng tệp không hợp lệ hoặc vượt quá giới hạn cho phép.");
                }

                String safeName = sanitizeFileName(origName);
                partFile = new File(targetDirectory, resolvedId + "_" + safeName + ".part");
                File finalFile = new File(targetDirectory, safeName);

                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buf = new byte[CHUNK_SIZE];
                long received = 0L;
                int lastPct = -1;
                try (BufferedOutputStream fileOut = new BufferedOutputStream(new FileOutputStream(partFile))) {
                    while (received < totalBytes) {
                        int toRead = (int) Math.min(buf.length, totalBytes - received);
                        int read = in.read(buf, 0, toRead);
                        if (read == -1) {
                            throw new EOFException("Đứt kết nối giữa chừng khi đang tải tệp '" + origName + "'.");
                        }
                        fileOut.write(buf, 0, read);
                        digest.update(buf, 0, read);
                        received += read;
                        int pct = (int) Math.min(100L, (received * 100L) / totalBytes);
                        if (pct != lastPct || received == totalBytes) {
                            lastPct = pct;
                            emit(onProgress, transferId, origName, "DOWNLOAD", "TRANSFERRING", received, totalBytes, pct, false, null);
                        }
                    }
                    fileOut.flush();
                }

                String actualSha = toHex(digest.digest());
                if (!actualSha.equalsIgnoreCase(expectedSha)) {
                    throw new IOException("Cảnh báo an toàn: Mã kiểm tra SHA-256 tệp tải về không khớp.");
                }

                Files.move(partFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                success = true;
                emit(onProgress, transferId, origName, "DOWNLOAD", "COMPLETED", received, totalBytes, 100, true, null);
                return finalFile;
            }
        } catch (IOException ex) {
            emit(onProgress, transferId, fileId, "DOWNLOAD", "FAILED", 0L, 0L, 0, false, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            emit(onProgress, transferId, fileId, "DOWNLOAD", "FAILED", 0L, 0L, 0, false, ex.getMessage());
            throw new IOException("Lỗi tải tệp: " + ex.getMessage(), ex);
        } finally {
            if (!success && partFile != null && partFile.exists()) {
                partFile.delete();
            }
        }
    }

    public static File resolveLocalFile(ChatMessageItem.AttachmentItem att) {
        if (att == null) return null;
        if (att.localPath() != null && !att.localPath().isBlank()) {
            File f = new File(att.localPath());
            if (f.isFile()) return f;
        }
        File downloads = defaultDownloadDir();
        String safe = sanitizeFileName(att.fileName());
        File direct = new File(downloads, safe);
        if (direct.isFile()) return direct;
        File orig = new File(downloads, att.fileName());
        if (orig.isFile()) return orig;
        return null;
    }

    public static File defaultDownloadDir() {
        String custom = ServerEndpointConfig.getLocalConfig().get("downloads.dir", "");
        if (!custom.isBlank()) {
            return new File(custom);
        }
        return systemDefaultDownloadDir();
    }

    public static File systemDefaultDownloadDir() {
        return new File(System.getProperty("user.home"), "Downloads/PulseDesk");
    }

    public static boolean openWithSystem(File file) {
        if (file == null || !file.exists()) return false;
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("linux")) {
                new ProcessBuilder("xdg-open", file.getAbsolutePath()).start();
                return true;
            }
            if (os.contains("mac")) {
                new ProcessBuilder("open", file.getAbsolutePath()).start();
                return true;
            }
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(file);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) return "file.bin";
        return name.replaceAll("[^a-zA-Z0-9._\\-() ]", "_");
    }

    private static String guessMimeType(String name) {
        String lower = name == null ? "" : name.toLowerCase();
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".txt") || lower.endsWith(".log")) return "text/plain";
        if (lower.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static void emit(Consumer<TransferProgressDto> cb, String id, String name, String dir,
                             String phase, long done, long total, int pct, boolean verified, String err) {
        if (cb != null) {
            cb.accept(new TransferProgressDto(id, name, dir, phase, done, total, pct, verified, err));
        }
    }
}
