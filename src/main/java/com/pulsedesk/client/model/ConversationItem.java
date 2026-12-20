package com.pulsedesk.client.model;

import java.util.List;

public record ConversationItem(
        String id,
        String title,
        String subtitle,
        String customerId,
        String customerName,
        boolean isGroup,
        String groupCode,
        List<String> memberIds,
        String issueType,
        boolean spam,
        String spamReason,
        int spamScore,
        int unreadCount,
        String lastMessage,
        String lastTimestamp,
        SupportLockDto lockRecord
) {
    public static boolean isSupportConversation(String id) {
        return id != null && id.startsWith("support_");
    }

    public ConversationItem withLastMessage(String msg, String ts, int newUnread) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, newUnread, msg, ts, lockRecord);
    }

    public ConversationItem withSpam(boolean isSpam, String reason, int score) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, isSpam, reason, score, unreadCount, lastMessage, lastTimestamp, lockRecord);
    }

    public ConversationItem withLock(SupportLockDto lock) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp, lock);
    }

    public ConversationItem withIssueType(String newIssueType) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, newIssueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp, lockRecord);
    }

    public ConversationItem withUnreadCount(int count) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, count, lastMessage, lastTimestamp, lockRecord);
    }
}
