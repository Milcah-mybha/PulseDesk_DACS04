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
        AttachmentItem attachment,
        String replyToMessageId,
        String replyToSenderName,
        String replyToSnippet,
        boolean forwarded,
        String forwardedFromName,
        boolean edited,
        boolean recalled,
        String recalledBy,
        boolean pinned
) {
    public ChatMessageItem(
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
        this(id, conversationId, senderId, senderName, customerFacingName, senderType,
                content, timestamp, attachment, "", "", "", false, "", false, false, "", false);
    }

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

    public boolean isAiAssistant() {
        return "AI_ASSISTANT".equalsIgnoreCase(senderType);
    }

    public boolean hasReply() {
        return replyToMessageId != null && !replyToMessageId.isBlank();
    }

    public ChatMessageItem withEdited(String newContent) {
        return new ChatMessageItem(id, conversationId, senderId, senderName, customerFacingName, senderType,
                newContent, timestamp, attachment, replyToMessageId, replyToSenderName, replyToSnippet,
                forwarded, forwardedFromName, true, recalled, recalledBy, pinned);
    }

    public ChatMessageItem withRecalled(String actorName) {
        return new ChatMessageItem(id, conversationId, senderId, senderName, customerFacingName, senderType,
                "Tin nhắn đã được thu hồi", timestamp, null, replyToMessageId, replyToSenderName, replyToSnippet,
                forwarded, forwardedFromName, edited, true, actorName == null ? "" : actorName, false);
    }

    public ChatMessageItem withPinned(boolean newPinned) {
        return new ChatMessageItem(id, conversationId, senderId, senderName, customerFacingName, senderType,
                content, timestamp, attachment, replyToMessageId, replyToSenderName, replyToSnippet,
                forwarded, forwardedFromName, edited, recalled, recalledBy, newPinned);
    }
}
