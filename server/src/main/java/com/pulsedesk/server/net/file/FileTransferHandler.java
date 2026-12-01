package com.pulsedesk.server.net.file;

import com.pulsedesk.server.net.handler.ServerDispatcher;
import com.pulsedesk.server.net.model.ChatMessageEntity;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.net.model.GroupConversation;
import com.pulsedesk.server.net.protocol.MessageType;
import com.pulsedesk.server.net.protocol.PulseMessage;
import com.pulsedesk.server.net.storage.PulseChatRepository;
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
 * Mỗi phiên gửi hoặc tải tệp hoạt động trên một kết nối TCP riêng biệt, không làm nghẽn kênh Chat.
 *
 * Đảm bảo 3 nguyên lý cốt lõi:
 * 1. Kiểm soát giới hạn dung lượng (Max File Size) cả trước và trong khi truyền luồng byte.
 * 2. Băm SHA-256 trực tiếp trên luồng chunk (Streaming SHA-256) và đối chiếu toàn vẹn sau khi nhận xong.
 * 3. Tự động thu dọn tệp tạm (.part) nếu ngắt kết nối đột ngột hoặc sai mã băm SHA-256.
 */
public class FileTransferHandler implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(FileTransferHandler.class);

    private final Socket socket;
    private final Path storageDir;
    private final long maxFileSizeBytes;
    private final PulseChatRepository repository;
    private final ServerDispatcher dispatcher;

    public FileTransferHandler(Socket socket,
                               Path storageDir,
                               long maxFileSizeBytes,
                               PulseChatRepository repository,
                               ServerDispatcher dispatcher) {
        this.socket = socket;
        this.storageDir = storageDir;
        this.maxFileSizeBytes = maxFileSizeBytes;
        this.repository = repository;
        this.dispatcher = dispatcher;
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

    /**
     * Xử lý luồng tải tệp lên Server (UPLOAD) kèm kiểm tra dung lượng, băm SHA-256 và dọn tệp dở dang.
     */
    private void handleUpload(DataInputStream in, DataOutputStream out) throws IOException {
        String conversationId = in.readUTF();
        String senderId = in.readUTF();
        String senderName = in.readUTF();
        String recipientId = in.readUTF();
        boolean isGroup = in.readBoolean();
        String originalFileName = in.readUTF();
        String mimeType = in.readUTF();
        long declaredFileSize = in.readLong();
        String expectedSha256 = in.readUTF().trim().toLowerCase();

        String safeFileName = FileTransferProtocol.sanitizeFileName(originalFileName);

        // 1. Kiểm tra dung lượng hợp lệ trước khi nhận luồng byte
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

        // Phản hồi STATUS_READY để Client bắt đầu đẩy các chunk nhị phân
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
            // 2. Đọc từng chunk byte, ghi vào tệp tạm (.part) và cập nhật SHA-256 song song
            try (OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(tempPartFile))) {
                byte[] buffer = new byte[FileTransferProtocol.DEFAULT_CHUNK_SIZE];
                while (totalReceived < declaredFileSize) {
                    int bytesToRead = (int) Math.min(buffer.length, declaredFileSize - totalReceived);
                    int bytesRead = in.read(buffer, 0, bytesToRead);
                    if (bytesRead == -1) {
                        // Client bị đứt kết nối giữa chừng khi chưa gửi đủ số byte đã khai báo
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

            // 3. Đối chiếu mã băm SHA-256 sau khi nhận đủ 100% số byte
            String actualSha256 = FileTransferProtocol.bytesToHex(sha256Digest.digest());
            if (!actualSha256.equalsIgnoreCase(expectedSha256)) {
                log.warn("❌ Sai lệch mã băm SHA-256 cho tệp [{}]! Kỳ vọng: {}, Thực tế: {}",
                        safeFileName, expectedSha256, actualSha256);
                sendErrorResponse(out, FileTransferProtocol.STATUS_ERR_CHECKSUM,
                        String.format("Kiểm tra toàn vẹn SHA-256 thất bại! Expected=%s, Actual=%s",
                                expectedSha256, actualSha256));
                return;
            }

            // 4. Chuyển tệp tạm (.part) sang tệp chính thức (Atomic Move)
            Files.move(tempPartFile, finalStorageFile, StandardCopyOption.REPLACE_EXISTING);
            uploadSuccess = true;

            // 5. Lưu bản ghi Metadata vào attachments và messages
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
            repository.saveAttachment(attachmentRecord);

            ChatMessageEntity fileMessage = new ChatMessageEntity(
                    messageId,
                    conversationId,
                    senderId,
                    senderName,
                    recipientId.isBlank() ? null : recipientId,
                    "[Tệp đính kèm] " + safeFileName,
                    isGroup,
                    attachmentRecord
            );
            repository.saveMessage(fileMessage);

            // 6. Phát thông báo nhẹ (FILE_NOTIFY) qua kênh Chat nếu người nhận đang trực tuyến
            notifyConversationPeers(attachmentRecord, isGroup, recipientId);

            // 7. Gửi kết quả thành công về cho Client gửi tệp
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
            // 8. Dọn dẹp tệp dở dang (.part) nếu quá trình truyền bị ngắt kết nối hoặc sai SHA-256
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

    /**
     * Xử lý luồng tải tệp từ Server về Client (DOWNLOAD) theo từng chunk kèm mã SHA-256 gốc.
     */
    private void handleDownload(DataInputStream in, DataOutputStream out) throws IOException {
        String requestedFileId = in.readUTF().trim();

        Optional<FileAttachmentRecord> recordOpt = repository.findAttachmentById(requestedFileId);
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

        // Gửi Header xác nhận và Metadata tệp
        out.writeInt(FileTransferProtocol.STATUS_OK);
        out.writeUTF("READY_TO_DOWNLOAD");
        out.writeUTF(record.getFileId());
        out.writeUTF(record.getOriginalFileName());
        out.writeUTF(record.getMimeType());
        out.writeLong(actualSize);
        out.writeUTF(record.getSha256Hash());
        out.flush();

        // Truyền luồng byte theo từng chunk 8KB xuống Client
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

    private void notifyConversationPeers(FileAttachmentRecord record, boolean isGroup, String recipientId) {
        if (dispatcher == null) return;
        String payload = String.join("|",
                record.getConversationId(),
                record.getMessageId(),
                record.getFileId(),
                record.getSenderId(),
                record.getSenderName(),
                record.getOriginalFileName(),
                String.valueOf(record.getFileSizeBytes()),
                record.getSha256Hash()
        );
        PulseMessage notifyMsg = new PulseMessage(MessageType.FILE_NOTIFY, payload);

        if (isGroup) {
            repository.findConversationById(record.getConversationId())
                    .map(GroupConversation::getMemberUserIds)
                    .ifPresent(members -> dispatcher.multicastToGroup(members, notifyMsg, record.getSenderId()));
        } else if (recipientId != null && !recipientId.isBlank()) {
            dispatcher.sendToUser(recipientId, notifyMsg);
        }
    }

    private void sendErrorResponse(DataOutputStream out, int statusCode, String message) throws IOException {
        out.writeInt(statusCode);
        out.writeUTF(message);
        out.flush();
    }
}
