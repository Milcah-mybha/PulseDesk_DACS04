package com.pulsedesk.client.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
        SupportLockDto lockRecord,
        Map<String, String> memberNicknames,
        String ownerId,
        Map<String, String> memberRoles,
        List<String> mutedMemberIds,
        boolean onlyAdminsCanSend,
        boolean onlyAdminsCanEditInfo,
        boolean onlyAdminsCanAddMembers,
        String pinnedMessageId
) {
    public ConversationItem {
        if (memberNicknames == null || memberNicknames.isEmpty()) {
            memberNicknames = Map.of();
        } else {
            memberNicknames = Collections.unmodifiableMap(new LinkedHashMap<>(memberNicknames));
        }
        if (memberRoles == null || memberRoles.isEmpty()) {
            memberRoles = Map.of();
        } else {
            memberRoles = Collections.unmodifiableMap(new LinkedHashMap<>(memberRoles));
        }
        if (mutedMemberIds == null || mutedMemberIds.isEmpty()) {
            mutedMemberIds = List.of();
        } else {
            mutedMemberIds = List.copyOf(mutedMemberIds);
        }
        ownerId = ownerId == null ? "" : ownerId;
        pinnedMessageId = pinnedMessageId == null ? "" : pinnedMessageId;
    }

    public ConversationItem(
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
            SupportLockDto lockRecord,
            Map<String, String> memberNicknames
    ) {
        this(id, title, subtitle, customerId, customerName, isGroup, groupCode, memberIds,
                issueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp,
                lockRecord, memberNicknames, "", Map.of(), List.of(), false, false, false, "");
    }

    public ConversationItem(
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
        this(id, title, subtitle, customerId, customerName, isGroup, groupCode, memberIds,
                issueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp,
                lockRecord, Map.of(), "", Map.of(), List.of(), false, false, false, "");
    }

    public static boolean isSupportConversation(String id) {
        return id != null && id.startsWith("support_");
    }

    public String effectiveOwnerKey() {
        if (ownerId != null && !ownerId.isBlank()) {
            return UserSession.normalizeAccountKey(ownerId);
        }
        if (memberRoles != null) {
            for (Map.Entry<String, String> e : memberRoles.entrySet()) {
                if ("OWNER".equalsIgnoreCase(e.getValue())) {
                    return UserSession.normalizeAccountKey(e.getKey());
                }
            }
        }
        if (isGroup && customerId != null && !customerId.isBlank()) {
            return UserSession.normalizeAccountKey(customerId);
        }
        if (isGroup && memberIds != null && !memberIds.isEmpty()) {
            return UserSession.normalizeAccountKey(memberIds.get(0));
        }
        return "";
    }

    public String roleOf(String... candidateIds) {
        if (!isGroup || candidateIds == null) return "MEMBER";
        String ownerKey = effectiveOwnerKey();
        for (String raw : candidateIds) {
            if (raw == null || raw.isBlank()) continue;
            String norm = UserSession.normalizeAccountKey(raw);
            if (!ownerKey.isBlank() && ownerKey.equalsIgnoreCase(norm)) {
                return "OWNER";
            }
        }
        if (memberRoles != null && !memberRoles.isEmpty()) {
            for (String raw : candidateIds) {
                if (raw == null || raw.isBlank()) continue;
                String norm = UserSession.normalizeAccountKey(raw);
                for (Map.Entry<String, String> e : memberRoles.entrySet()) {
                    if (norm.equalsIgnoreCase(UserSession.normalizeAccountKey(e.getKey()))) {
                        String val = e.getValue() == null ? "" : e.getValue().trim().toUpperCase(Locale.ROOT);
                        if ("OWNER".equals(val) || "ADMIN".equals(val)) {
                            return val;
                        }
                    }
                }
            }
        }
        return "MEMBER";
    }

    public boolean isAdminOrOwner(String... candidateIds) {
        String r = roleOf(candidateIds);
        return "OWNER".equals(r) || "ADMIN".equals(r);
    }

    public boolean isMutedMember(String... candidateIds) {
        if (!isGroup || mutedMemberIds == null || mutedMemberIds.isEmpty() || candidateIds == null) return false;
        if ("OWNER".equals(roleOf(candidateIds))) return false;
        for (String raw : candidateIds) {
            if (raw == null || raw.isBlank()) continue;
            String norm = UserSession.normalizeAccountKey(raw);
            for (String m : mutedMemberIds) {
                if (norm.equalsIgnoreCase(UserSession.normalizeAccountKey(m))) {
                    return true;
                }
            }
        }
        return false;
    }

    public String nicknameFor(String... candidateIds) {
        if (memberNicknames == null || memberNicknames.isEmpty() || candidateIds == null) {
            return "";
        }
        for (String raw : candidateIds) {
            if (raw == null || raw.isBlank()) continue;
            String trimmed = raw.trim();
            String norm = UserSession.normalizeAccountKey(trimmed);
            for (Map.Entry<String, String> e : memberNicknames.entrySet()) {
                String k = e.getKey();
                if (k == null || k.isBlank()) continue;
                String nick = e.getValue() == null ? "" : e.getValue().trim();
                if (nick.isEmpty()) continue;
                if (k.equalsIgnoreCase(trimmed)
                        || k.equalsIgnoreCase(norm)
                        || UserSession.normalizeAccountKey(k).toLowerCase(Locale.ROOT)
                        .equals(norm.toLowerCase(Locale.ROOT))) {
                    return nick;
                }
            }
        }
        return "";
    }

    public ConversationItem withLastMessage(String msg, String ts, int newUnread) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, newUnread, msg, ts, lockRecord,
                memberNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withSpam(boolean isSpam, String reason, int score) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, isSpam, reason, score, unreadCount, lastMessage, lastTimestamp, lockRecord,
                memberNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withLock(SupportLockDto lock) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp, lock,
                memberNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withIssueType(String newIssueType) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, newIssueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp, lockRecord,
                memberNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withUnreadCount(int count) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, count, lastMessage, lastTimestamp, lockRecord,
                memberNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withDisplay(String newTitle, String newSubtitle) {
        return new ConversationItem(id, newTitle, newSubtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp, lockRecord,
                memberNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withMemberNicknames(Map<String, String> newNicknames) {
        return new ConversationItem(id, title, subtitle, customerId, customerName, isGroup, groupCode,
                memberIds, issueType, spam, spamReason, spamScore, unreadCount, lastMessage, lastTimestamp, lockRecord,
                newNicknames, ownerId, memberRoles, mutedMemberIds,
                onlyAdminsCanSend, onlyAdminsCanEditInfo, onlyAdminsCanAddMembers, pinnedMessageId);
    }

    public ConversationItem withAdminMetadataFrom(ConversationItem updated) {
        return new ConversationItem(updated.id, updated.title, updated.subtitle, updated.customerId, updated.customerName,
                updated.isGroup, updated.groupCode, updated.memberIds, updated.issueType,
                updated.spam, updated.spamReason, updated.spamScore, updated.unreadCount,
                updated.lastMessage, updated.lastTimestamp,
                updated.lockRecord != null ? updated.lockRecord : this.lockRecord,
                updated.memberNicknames, updated.ownerId, updated.memberRoles, updated.mutedMemberIds,
                updated.onlyAdminsCanSend, updated.onlyAdminsCanEditInfo, updated.onlyAdminsCanAddMembers,
                updated.pinnedMessageId);
    }
}
