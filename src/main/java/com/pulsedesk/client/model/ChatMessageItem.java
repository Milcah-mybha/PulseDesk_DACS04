package com.pulsedesk.client.model;

public record ChatMessageItem(
        String id,
        String conversationId,
        String senderId,
        String senderName,
        String customerFacingName,
        String senderType,
        String content,
        String timestamp,
        AttachmentItem attachment
) {
    public record AttachmentItem(
            String fileId,
            String fileName,
            String fileSize,
            long fileSizeBytes,
            String sha256,
            boolean verified,
            String localPath
    ) {}

    public boolean isSystem() {
        return "SYSTEM".equalsIgnoreCase(senderType);
    }

    public boolean isCustomer() {
        return "CUSTOMER".equalsIgnoreCase(senderType);
    }
}
