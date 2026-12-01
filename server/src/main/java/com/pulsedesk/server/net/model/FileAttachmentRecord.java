package com.pulsedesk.server.net.model;

import java.time.Instant;

/**
 * Bản ghi Metadata của tệp đính kèm (Attachment Record) được lưu trữ sau khi
 * truyền qua kết nối TCP riêng và xác thực toàn vẹn SHA-256 thành công.
 */
public class FileAttachmentRecord {

    private final String fileId;
    private final String conversationId;
    private final String messageId;
    private final String senderId;
    private final String senderName;
    private final String originalFileName;
    private final String mimeType;
    private final long fileSizeBytes;
    private final String sha256Hash;
    private final String storagePath;
    private final Instant uploadedAt;

    public FileAttachmentRecord(String fileId,
                                String conversationId,
                                String messageId,
                                String senderId,
                                String senderName,
                                String originalFileName,
                                String mimeType,
                                long fileSizeBytes,
                                String sha256Hash,
                                String storagePath) {
        this.fileId = fileId;
        this.conversationId = conversationId;
        this.messageId = messageId;
        this.senderId = senderId;
        this.senderName = senderName;
        this.originalFileName = originalFileName;
        this.mimeType = mimeType;
        this.fileSizeBytes = fileSizeBytes;
        this.sha256Hash = sha256Hash;
        this.storagePath = storagePath;
        this.uploadedAt = Instant.now();
    }

    public String getFileId() { return fileId; }
    public String getConversationId() { return conversationId; }
    public String getMessageId() { return messageId; }
    public String getSenderId() { return senderId; }
    public String getSenderName() { return senderName; }
    public String getOriginalFileName() { return originalFileName; }
    public String getMimeType() { return mimeType; }
    public long getFileSizeBytes() { return fileSizeBytes; }
    public String getSha256Hash() { return sha256Hash; }
    public String getStoragePath() { return storagePath; }
    public Instant getUploadedAt() { return uploadedAt; }
}
