package com.pulsedesk.server.net.model;

import java.time.Instant;

/**
 * Model tin nhắn hội thoại (Message Entity) cho cả Chat 1-1 và Chat nhóm.
 */
public class ChatMessageEntity {

    private final String id;
    private final String conversationId;
    private final String senderId;
    private final String senderName;
    private final String recipientId; // null nếu là tin nhắn nhóm
    private final String content;
    private final boolean isGroup;
    private final Instant timestamp;
    private final FileAttachmentRecord attachment; // Metadata tệp đính kèm (nếu có)

    public ChatMessageEntity(String id, String conversationId, String senderId, String senderName,
                             String recipientId, String content, boolean isGroup) {
        this(id, conversationId, senderId, senderName, recipientId, content, isGroup, null);
    }

    public ChatMessageEntity(String id, String conversationId, String senderId, String senderName,
                             String recipientId, String content, boolean isGroup,
                             FileAttachmentRecord attachment) {
        this.id = id;
        this.conversationId = conversationId;
        this.senderId = senderId;
        this.senderName = senderName;
        this.recipientId = recipientId;
        this.content = content;
        this.isGroup = isGroup;
        this.timestamp = Instant.now();
        this.attachment = attachment;
    }

    public String getId() { return id; }
    public String getConversationId() { return conversationId; }
    public String getSenderId() { return senderId; }
    public String getSenderName() { return senderName; }
    public String getRecipientId() { return recipientId; }
    public String getContent() { return content; }
    public boolean isGroup() { return isGroup; }
    public Instant getTimestamp() { return timestamp; }
    public FileAttachmentRecord getAttachment() { return attachment; }
}
