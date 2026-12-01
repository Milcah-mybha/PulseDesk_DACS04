package com.pulsedesk.server.net.model;

import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Model quản lý phòng hội thoại / nhóm chat (Conversation / Group Room).
 * Lưu trữ mã nhóm (groupCode), tên nhóm, người tạo, và danh sách thành viên.
 */
public class GroupConversation {

    private final String id;
    private final String groupCode; // Mã nhóm để các client khác dùng lệnh JOIN_GROUP
    private String groupName;
    private final String creatorId;
    private final boolean isDirect; // true: Chat 1-1, false: Chat nhóm
    private final Set<String> memberUserIds = Collections.synchronizedSet(new HashSet<>());
    private final Instant createdAt;

    public GroupConversation(String id, String groupCode, String groupName, String creatorId, boolean isDirect) {
        this.id = id;
        this.groupCode = groupCode;
        this.groupName = groupName;
        this.creatorId = creatorId;
        this.isDirect = isDirect;
        this.createdAt = Instant.now();
        if (creatorId != null && !creatorId.isBlank()) {
            this.memberUserIds.add(creatorId);
        }
    }

    public String getId() {
        return id;
    }

    public String getGroupCode() {
        return groupCode;
    }

    public String getGroupName() {
        return groupName;
    }

    public void setGroupName(String groupName) {
        this.groupName = groupName;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public boolean isDirect() {
        return isDirect;
    }

    public Set<String> getMemberUserIds() {
        return new HashSet<>(memberUserIds);
    }

    public boolean hasMember(String userId) {
        return memberUserIds.contains(userId);
    }

    public boolean addMember(String userId) {
        return memberUserIds.add(userId);
    }

    public boolean removeMember(String userId) {
        return memberUserIds.remove(userId);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
