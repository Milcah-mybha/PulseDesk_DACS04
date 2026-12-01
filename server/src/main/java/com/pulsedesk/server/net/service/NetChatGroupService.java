package com.pulsedesk.server.net.service;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.net.model.ChatMessageEntity;
import com.pulsedesk.server.net.model.GroupConversation;
import com.pulsedesk.server.net.storage.PulseChatRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Dịch vụ nghiệp vụ Chat 1-1, Chat nhóm và Quản lý Lịch sử hội thoại (Chat & Group Service).
 * Kiểm tra quyền hạn và tư cách thành viên (Access Control & Membership Verification) trước khi
 * cho phép đọc/ghi tin nhắn.
 */
@Service
public class NetChatGroupService {

    private static final Logger log = LoggerFactory.getLogger(NetChatGroupService.class);

    private final PulseChatRepository chatRepository;

    public NetChatGroupService(PulseChatRepository chatRepository) {
        this.chatRepository = chatRepository;
    }

    /**
     * Tạo một phòng chat nhóm mới.
     * Sinh mã tham gia nhóm (groupCode) ngẫu nhiên để chia sẻ.
     */
    public GroupConversation createGroup(String creatorId, String groupName) {
        if (groupName == null || groupName.isBlank()) {
            throw new IllegalArgumentException("Tên nhóm không được để trống!");
        }

        String groupId = "grp_" + UUID.randomUUID().toString().substring(0, 8);
        String groupCode = "GRP-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        GroupConversation group = new GroupConversation(groupId, groupCode, groupName.trim(), creatorId, false);
        GroupConversation saved = chatRepository.saveConversation(group);
        log.info("🎉 Tạo thành công Nhóm mới: [{}] - Mã tham gia: [{}] bởi User [{}]", groupName, groupCode, creatorId);
        return saved;
    }

    /**
     * Gia nhập nhóm bằng mã nhóm (Join Group by Code).
     */
    public GroupConversation joinGroupByCode(String userId, String groupCode) {
        if (groupCode == null || groupCode.isBlank()) {
            throw new IllegalArgumentException("Mã nhóm không hợp lệ!");
        }

        Optional<GroupConversation> groupOpt = chatRepository.findConversationByGroupCode(groupCode.trim());
        if (groupOpt.isEmpty()) {
            throw new NoSuchElementException("Không tìm thấy phòng nhóm với mã: " + groupCode);
        }

        GroupConversation group = groupOpt.get();
        if (group.hasMember(userId)) {
            return group; // Đã là thành viên
        }

        group.addMember(userId);
        chatRepository.saveConversation(group);
        log.info("👥 User [{}] đã tham gia Nhóm [{}] ({})", userId, group.getGroupName(), group.getGroupCode());
        return group;
    }

    /**
     * Rời khỏi nhóm.
     */
    public boolean leaveGroup(String userId, String groupId) {
        Optional<GroupConversation> groupOpt = chatRepository.findConversationById(groupId);
        if (groupOpt.isEmpty()) {
            throw new NoSuchElementException("Không tìm thấy nhóm ID: " + groupId);
        }

        GroupConversation group = groupOpt.get();
        boolean removed = group.removeMember(userId);
        if (removed) {
            chatRepository.saveConversation(group);
            log.info("🚪 User [{}] đã rời khỏi Nhóm [{}]", userId, group.getGroupName());
        }
        return removed;
    }

    /**
     * Lấy danh sách thành viên trong nhóm kèm thông tin hiển thị.
     * Kiểm tra quyền: Chỉ thành viên của nhóm mới được xem danh sách thành viên.
     */
    public List<UserDocument> getGroupMembers(String requesterId, String groupId) {
        Optional<GroupConversation> groupOpt = chatRepository.findConversationById(groupId);
        if (groupOpt.isEmpty()) {
            throw new NoSuchElementException("Không tìm thấy nhóm ID: " + groupId);
        }

        GroupConversation group = groupOpt.get();
        if (!group.hasMember(requesterId)) {
            throw new SecurityException("Từ chối truy cập: Bạn không phải thành viên của nhóm này!");
        }

        List<UserDocument> members = new ArrayList<>();
        for (String memberId : group.getMemberUserIds()) {
            chatRepository.findUserByEmailOrStaffId(memberId).ifPresent(members::add);
        }
        return members;
    }

    /**
     * Gửi tin nhắn cá nhân 1-1.
     * Tự động khởi tạo hoặc tìm kiếm cuộc hội thoại 1-1 giữa 2 người.
     */
    public ChatMessageEntity sendPrivateMessage(String senderId, String senderName, String recipientId, String content) {
        if (recipientId == null || recipientId.isBlank() || content == null || content.isBlank()) {
            throw new IllegalArgumentException("Người nhận và nội dung tin nhắn không được để trống!");
        }

        // Tạo định danh conversation cố định cho 2 user
        String[] pair = new String[]{senderId, recipientId};
        Arrays.sort(pair);
        String convId = "dm_" + pair[0] + "_" + pair[1];

        GroupConversation conversation = chatRepository.findConversationById(convId)
                .orElseGet(() -> {
                    GroupConversation directConv = new GroupConversation(convId, null, "Direct Chat", senderId, true);
                    directConv.addMember(recipientId);
                    return chatRepository.saveConversation(directConv);
                });

        ChatMessageEntity message = new ChatMessageEntity(
                "msg_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 4),
                conversation.getId(),
                senderId,
                senderName,
                recipientId,
                content,
                false
        );

        return chatRepository.saveMessage(message);
    }

    /**
     * Gửi tin nhắn vào Nhóm chat.
     * Kiểm tra bắt buộc: Sender PHẢI là thành viên của nhóm.
     */
    public ChatMessageEntity sendGroupMessage(String senderId, String senderName, String groupId, String content) {
        if (groupId == null || content == null || content.isBlank()) {
            throw new IllegalArgumentException("ID nhóm và nội dung tin nhắn không được để trống!");
        }

        Optional<GroupConversation> groupOpt = chatRepository.findConversationById(groupId);
        if (groupOpt.isEmpty()) {
            throw new NoSuchElementException("Không tìm thấy phòng nhóm với ID: " + groupId);
        }

        GroupConversation group = groupOpt.get();
        if (!group.hasMember(senderId)) {
            throw new SecurityException("Từ chối gửi tin nhắn: Bạn không phải thành viên của nhóm [" + group.getGroupName() + "]!");
        }

        ChatMessageEntity message = new ChatMessageEntity(
                "gmsg_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 4),
                groupId,
                senderId,
                senderName,
                null,
                content,
                true
        );

        return chatRepository.saveMessage(message);
    }

    /**
     * Lấy lịch sử tin nhắn của cuộc hội thoại (1-1 hoặc Nhóm).
     * Kiểm tra quyền: Người yêu cầu phải là thành viên của cuộc hội thoại đó.
     */
    public List<ChatMessageEntity> getConversationHistory(String requesterId, String conversationId, int limit) {
        Optional<GroupConversation> groupOpt = chatRepository.findConversationById(conversationId);
        if (groupOpt.isEmpty()) {
            throw new NoSuchElementException("Không tìm thấy cuộc hội thoại ID: " + conversationId);
        }

        GroupConversation conv = groupOpt.get();
        if (!conv.hasMember(requesterId)) {
            throw new SecurityException("Từ chối truy cập: Bạn không có quyền xem lịch sử cuộc hội thoại này!");
        }

        return chatRepository.findMessagesByConversation(conversationId, limit > 0 ? limit : 50);
    }

    /**
     * Lấy danh sách thành viên ID để chuyển tiếp tin nhắn nhóm.
     */
    public Set<String> getGroupMemberIds(String groupId) {
        return chatRepository.findConversationById(groupId)
                .map(GroupConversation::getMemberUserIds)
                .orElse(Collections.emptySet());
    }
}
