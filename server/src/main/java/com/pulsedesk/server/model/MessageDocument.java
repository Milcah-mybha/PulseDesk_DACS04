package com.pulsedesk.server.model;

import java.time.Instant;

/**
 * Model lưu trữ nội dung tin nhắn thời gian thực trong bảng SQLite 'messages'.
 */
public class MessageDocument {

    private String id;

    private String conversationId;

    private String senderId;

    private String senderName;

    private SenderType senderType;

    private String content;

    private FileAttachmentInfo attachment; // null nếu là tin nhắn văn bản thông thường

    private String replyToMessageId;

    private String replyToSenderName;

    private String replyToSnippet;

    private boolean forwarded = false;

    private String forwardedFromName;

    private boolean edited = false;

    private Instant editedAt;

    private boolean recalled = false;

    private String recalledBy;

    private boolean pinned = false;

    private Instant timestamp = Instant.now();

    public MessageDocument() {
    }

    public MessageDocument(String conversationId, String senderId, String senderName,
                           SenderType senderType, String content, FileAttachmentInfo attachment) {
        this.conversationId = conversationId;
        this.senderId = senderId;
        this.senderName = senderName;
        this.senderType = senderType;
        this.content = content;
        this.attachment = attachment;
        this.timestamp = Instant.now();
    }

    // Getters and Setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }

    public String getSenderId() { return senderId; }
    public void setSenderId(String senderId) { this.senderId = senderId; }

    public String getSenderName() { return senderName; }
    public void setSenderName(String senderName) { this.senderName = senderName; }

    public SenderType getSenderType() { return senderType; }
    public void setSenderType(SenderType senderType) { this.senderType = senderType; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public FileAttachmentInfo getAttachment() { return attachment; }
    public void setAttachment(FileAttachmentInfo attachment) { this.attachment = attachment; }

    public String getReplyToMessageId() { return replyToMessageId; }
    public void setReplyToMessageId(String replyToMessageId) { this.replyToMessageId = replyToMessageId; }

    public String getReplyToSenderName() { return replyToSenderName; }
    public void setReplyToSenderName(String replyToSenderName) { this.replyToSenderName = replyToSenderName; }

    public String getReplyToSnippet() { return replyToSnippet; }
    public void setReplyToSnippet(String replyToSnippet) { this.replyToSnippet = replyToSnippet; }

    public boolean isForwarded() { return forwarded; }
    public void setForwarded(boolean forwarded) { this.forwarded = forwarded; }

    public String getForwardedFromName() { return forwardedFromName; }
    public void setForwardedFromName(String forwardedFromName) { this.forwardedFromName = forwardedFromName; }

    public boolean isEdited() { return edited; }
    public void setEdited(boolean edited) { this.edited = edited; }

    public Instant getEditedAt() { return editedAt; }
    public void setEditedAt(Instant editedAt) { this.editedAt = editedAt; }

    public boolean isRecalled() { return recalled; }
    public void setRecalled(boolean recalled) { this.recalled = recalled; }

    public String getRecalledBy() { return recalledBy; }
    public void setRecalledBy(String recalledBy) { this.recalledBy = recalledBy; }

    public boolean isPinned() { return pinned; }
    public void setPinned(boolean pinned) { this.pinned = pinned; }

    public Instant getTimestamp() { return timestamp; }
    public void setTimestamp(Instant timestamp) { this.timestamp = timestamp; }
}
