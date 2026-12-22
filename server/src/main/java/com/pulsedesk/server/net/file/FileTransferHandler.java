package com.pulsedesk.server.net.file;

import com.pulsedesk.server.net.model.FileAttachmentRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.net.Socket;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.UUID;

/**
 * Luồng xử lý truyền & tải tệp độc lập (Dedicated File Transfer Worker).
 * Kiểm soát dung lượng tối đa, băm SHA-256 theo luồng chunk 8KB và dọn tệp tạm (.part) khi lỗi.
 */
public class FileTransferHandler implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(FileTransferHandler.class);

    private final Socket socket;
    private final Path storageDir;
    private final long maxFileSizeBytes;
    private final PulseFileTransferServer ownerServer;

    public FileTransferHandler(Socket socket,
                               Path storageDir,
                               long maxFileSizeBytes,
                               PulseFileTransferServer ownerServer) {
        this.socket = socket;
        this.storageDir = storageDir;
        this.maxFileSizeBytes = maxFileSizeBytes;
        this.ownerServer = ownerServer;
    }

    @Override
    public void run() {
        try (Socket autoCloseSocket = this.socket;
             DataInputStream in = new DataInputStream(new BufferedInputStream(autoCloseSocket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(autoCloseSocket.getOutputStream()))) {

            short magic = in.readShort();
            if (magic != FileTransferProtocol.MAGIC_FILE_HEADER) {
                sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_BAD_REQUEST,
                        String.format("Sai Magic Header kênh tệp: 0x%04X", magic));
                return;
            }

            byte command = in.readByte();
            if (command == FileTransferProtocol.CMD_UPLOAD) {
                handleUpload(in, out);
            } else if (command == FileTransferProtocol.CMD_DOWNLOAD) {
                handleDownload(in, out);
            } else {
                sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_BAD_REQUEST,
                        "Lệnh truyền tệp không hợp lệ: " + command);
            }

        } catch (EOFException | SocketException disconnectEx) {
            log.warn("⚠️ Kết nối truyền tệp bị ngắt đột ngột từ phía Client [{}]: {}",
                    socket.getRemoteSocketAddress(), disconnectEx.getMessage());
        } catch (IOException ioEx) {
            log.error("❌ Lỗi I/O trên kênh truyền tệp [{}]: {}",
                    socket.getRemoteSocketAddress(), ioEx.getMessage());
        } catch (Exception ex) {
            log.error("❌ Lỗi không xác định trong FileTransferHandler", ex);
        }
    }

    // Nhận tệp theo từng khối 8KB vào file tạm .part, băm SHA-256 song song và chỉ lưu chính thức khi khớp mã băm
    private void handleUpload(DataInputStream in, DataOutputStream out) throws IOException {
        String conversationId = in.readUTF();
        String senderId = in.readUTF();
        String senderName = in.readUTF();
        in.readUTF(); // recipientId (giữ nguyên tương thích wire protocol)
        in.readBoolean(); // isGroup (giữ nguyên tương thích wire protocol)
        String originalFileName = in.readUTF();
        String mimeType = in.readUTF();
        long declaredFileSize = in.readLong();
        String expectedSha256 = in.readUTF().trim().toLowerCase();

        String safeFileName = FileTransferProtocol.sanitizeFileName(originalFileName);

        if (declaredFileSize <= 0) {
            sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_BAD_REQUEST,
                    "Tệp rỗng hoặc kích thước tệp không hợp lệ (" + declaredFileSize + " bytes).");
            return;
        }

        if (declaredFileSize > maxFileSizeBytes) {
            log.warn("🚫 Từ chối nhận tệp [{}] từ [{}]: Dung lượng {} bytes vượt giới hạn {} bytes",
                    safeFileName, senderId, declaredFileSize, maxFileSizeBytes);
            sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_SIZE_LIMIT,
                    String.format("Dung lượng tệp (%d bytes) vượt quá giới hạn tối đa cho phép (%d bytes).",
                            declaredFileSize, maxFileSizeBytes));
            return;
        }

        if (expectedSha256.length() != 64) {
            sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_BAD_REQUEST,
                    "Mã băm SHA-256 khai báo không hợp lệ (cần 64 ký tự hex).");
            return;
        }

        out.writeInt(FileTransferProtocol.STATUS_READY);
        out.writeUTF("READY_FOR_CHUNKS");
        out.flush();

        String fileId = "file_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Path tempPartFile = storageDir.resolve(fileId + ".part");
        Path finalStorageFile = storageDir.resolve(fileId + "_" + safeFileName);

        boolean uploadSuccess = false;
        long totalReceived = 0L;
        MessageDigest sha256Digest = FileTransferProtocol.newSha256Digest();

        try {
            try (OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(tempPartFile))) {
                byte[] buffer = new byte[FileTransferProtocol.DEFAULT_CHUNK_SIZE];
                while (totalReceived < declaredFileSize) {
                    int bytesToRead = (int) Math.min(buffer.length, declaredFileSize - totalReceived);
                    int bytesRead = in.read(buffer, 0, bytesToRead);
                    if (bytesRead == -1) {
                        throw new EOFException(String.format(
                                "Ngắt kết nối giữa chừng khi truyền tệp [%s]: Đã nhận %d/%d bytes.",
                                safeFileName, totalReceived, declaredFileSize));
                    }

                    totalReceived += bytesRead;
                    if (totalReceived > maxFileSizeBytes) {
                        throw new IOException("Luồng dữ liệu thực tế vượt quá giới hạn dung lượng tối đa cho phép!");
                    }

                    fileOut.write(buffer, 0, bytesRead);
                    sha256Digest.update(buffer, 0, bytesRead);
                }
                fileOut.flush();
            }

            String actualSha256 = FileTransferProtocol.bytesToHex(sha256Digest.digest());
            if (!actualSha256.equalsIgnoreCase(expectedSha256)) {
                log.warn("❌ Sai lệch mã băm SHA-256 cho tệp [{}]! Kỳ vọng: {}, Thực tế: {}",
                        safeFileName, expectedSha256, actualSha256);
                sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_CHECKSUM,
                        String.format("Kiểm tra toàn vẹn SHA-256 thất bại! Expected=%s, Actual=%s",
                                expectedSha256, actualSha256));
                return;
            }

            Files.move(tempPartFile, finalStorageFile, StandardCopyOption.REPLACE_EXISTING);
            uploadSuccess = true;

            String messageId = "msg_" + UUID.randomUUID().toString().substring(0, 8);
            FileAttachmentRecord attachmentRecord = new FileAttachmentRecord(
                    fileId,
                    conversationId,
                    messageId,
                    senderId,
                    senderName,
                    safeFileName,
                    mimeType,
                    totalReceived,
                    actualSha256,
                    finalStorageFile.toAbsolutePath().toString()
            );
            ownerServer.saveAttachment(attachmentRecord);

            out.writeInt(FileTransferProtocol.STATUS_OK);
            out.writeUTF("Tải tệp lên thành công và đã xác thực toàn vẹn SHA-256.");
            out.writeUTF(fileId);
            out.writeUTF(messageId);
            out.writeUTF(actualSha256);
            out.writeLong(totalReceived);
            out.flush();

            log.info("✅ Hoàn tất nhận tệp [{}] ({} bytes, SHA-256: {}) từ [{}]",
                    safeFileName, totalReceived, actualSha256.substring(0, 12) + "...", senderId);

        } finally {
            if (!uploadSuccess) {
                try {
                    if (Files.deleteIfExists(tempPartFile)) {
                        log.info("🧹 Đã dọn dẹp tệp tạm dở dang: {}", tempPartFile.getFileName());
                    }
                } catch (IOException cleanupEx) {
                    log.warn("Không thể xóa tệp tạm {}: {}", tempPartFile, cleanupEx.getMessage());
                }
            }
        }
    }

    // Kiểm tra tệp đính kèm trên kho lưu trữ Server rồi truyền luồng byte nhị phân về Client
    private void handleDownload(DataInputStream in, DataOutputStream out) throws IOException {
        String requestedFileId = in.readUTF().trim();

        Optional<FileAttachmentRecord> recordOpt = ownerServer.findAttachment(requestedFileId);
        if (recordOpt.isEmpty()) {
            sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_NOT_FOUND,
                    "Không tìm thấy bản ghi tệp đính kèm với mã: " + requestedFileId);
            return;
        }

        FileAttachmentRecord record = recordOpt.get();
        Path filePath = Path.of(record.getStoragePath());
        if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_NOT_FOUND,
                    "Tệp vật lý không tồn tại trên kho lưu trữ Server: " + record.getOriginalFileName());
            return;
        }

        long actualSize = Files.size(filePath);
        if (actualSize > maxFileSizeBytes) {
            sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_SIZE_LIMIT,
                    "Tệp yêu cầu tải vượt quá giới hạn dung lượng cho phép.");
            return;
        }

        out.writeInt(FileTransferProtocol.STATUS_OK);
        out.writeUTF("READY_TO_DOWNLOAD");
        out.writeUTF(record.getFileId());
        out.writeUTF(record.getOriginalFileName());
        out.writeUTF(record.getMimeType());
        out.writeLong(actualSize);
        out.writeUTF(record.getSha256Hash());
        out.flush();

        byte[] buffer = new byte[FileTransferProtocol.DEFAULT_CHUNK_SIZE];
        long totalSent = 0L;
        try (InputStream fileIn = new BufferedInputStream(Files.newInputStream(filePath))) {
            int read;
            while ((read = fileIn.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                totalSent += read;
            }
            out.flush();
        }

        log.info("📤 Đã truyền xong tệp [{}] ({} bytes) về Client [{}]",
                record.getOriginalFileName(), totalSent, socket.getRemoteSocketAddress());
    }

    private void sendErrorResponse(DataOutputStream out, int statusCode, String message) throws IOException {
        out.writeInt(statusCode);
        out.writeUTF(message);
        out.flush();
    }
}
