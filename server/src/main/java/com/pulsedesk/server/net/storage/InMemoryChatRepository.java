package com.pulsedesk.server.net.storage;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.net.model.ChatMessageEntity;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.net.model.GroupConversation;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import org.springframework.stereotype.Repository;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * Triển khai Thread-Safe In-Memory Repository phục vụ lập trình mạng Socket đa luồng.
 * Tương thích hoàn toàn với cấu trúc UserDocument của MongoDB Atlas, sẵn sàng cho cả môi trường
 * độc lập (Standalone) lẫn kết nối Database.
 */
@Repository("memoryChatRepository")
public class InMemoryChatRepository implements PulseChatRepository {

    private final Map<String, UserDocument> usersById = new ConcurrentHashMap<>();
    private final Map<String, GroupConversation> conversationsById = new ConcurrentHashMap<>();
    private final Map<String, GroupConversation> conversationsByCode = new ConcurrentHashMap<>();
    private final Map<String, List<ChatMessageEntity>> messagesByConversation = new ConcurrentHashMap<>();
    private final Map<String, FileAttachmentRecord> attachmentsById = new ConcurrentHashMap<>();
    private final Map<String, List<FileAttachmentRecord>> attachmentsByConversation = new ConcurrentHashMap<>();

    public InMemoryChatRepository() {
        seedInitialAccounts();
    }

    private void seedInitialAccounts() {
        // Tài khoản Admin mẫu (Khớp với Atlas)
        UserDocument admin = new UserDocument(
                "leobui12@gmail.com",
                "admin_leobui12",
                "Leo Bui",
                SecurityCryptoUtils.hashPassword("12345678"),
                UserRole.ADMIN
        );
        admin.setId("user_admin_01");
        saveUser(admin);

        // Tài khoản Nhân viên CSKH mẫu
        UserDocument staff1 = new UserDocument(
                "vu.nguyen@pulsedesk.vn",
                "staff_vu",
                "Nguyễn Văn Vũ",
                SecurityCryptoUtils.hashPassword("12345678"),
                UserRole.STAFF
        );
        staff1.setId("user_staff_01");
        saveUser(staff1);

        // Tạo nhóm chat chung mặc định (tương thích kiểm thử & đồng bộ UI Client)
        GroupConversation generalGroup = new GroupConversation(
                "conv_group_general",
                "PULSE-GENERAL",
                "Phòng CSKH & Hỗ trợ nội bộ SME",
                "user_admin_01",
                false
        );
        generalGroup.addMember("user_staff_01");
        saveConversation(generalGroup);

        GroupConversation smeGroup = new GroupConversation(
                "grp_1",
                "PULSE-SME-01",
                "Phòng CSKH & Bảo hành Thiết bị SME",
                "user_admin_01",
                false
        );
        smeGroup.addMember("user_staff_01");
        saveConversation(smeGroup);

        GroupConversation techGroup = new GroupConversation(
                "grp_2",
                "TECH-HW-502",
                "Tổ Kỹ thuật Phần cứng & Đối soát",
                "user_admin_01",
                false
        );
        techGroup.addMember("user_staff_01");
        saveConversation(techGroup);
    }

    @Override
    public Optional<UserDocument> findUserByEmailOrStaffId(String identifier) {
        if (identifier == null) return Optional.empty();
        String clean = identifier.trim().toLowerCase();
        return usersById.values().stream()
                .filter(u -> (u.getEmail() != null && u.getEmail().equalsIgnoreCase(clean)) ||
                             (u.getStaffId() != null && u.getStaffId().equalsIgnoreCase(clean)))
                .findFirst();
    }

    @Override
    public UserDocument saveUser(UserDocument user) {
        if (user.getId() == null || user.getId().isBlank()) {
            user.setId("usr_" + UUID.randomUUID().toString().substring(0, 8));
        }
        usersById.put(user.getId(), user);
        return user;
    }

    @Override
    public void updateUserOnlineStatus(String userId, boolean online) {
        UserDocument user = usersById.get(userId);
        if (user != null) {
            user.setActive(online);
        }
    }

    @Override
    public GroupConversation saveConversation(GroupConversation conversation) {
        conversationsById.put(conversation.getId(), conversation);
        if (conversation.getGroupCode() != null && !conversation.getGroupCode().isBlank()) {
            conversationsByCode.put(conversation.getGroupCode().toUpperCase(), conversation);
        }
        return conversation;
    }

    @Override
    public Optional<GroupConversation> findConversationById(String conversationId) {
        return Optional.ofNullable(conversationsById.get(conversationId));
    }

    @Override
    public Optional<GroupConversation> findConversationByGroupCode(String groupCode) {
        if (groupCode == null) return Optional.empty();
        return Optional.ofNullable(conversationsByCode.get(groupCode.trim().toUpperCase()));
    }

    @Override
    public List<GroupConversation> findConversationsForUser(String userId) {
        return conversationsById.values().stream()
                .filter(c -> c.hasMember(userId))
                .collect(Collectors.toList());
    }

    @Override
    public ChatMessageEntity saveMessage(ChatMessageEntity message) {
        messagesByConversation.computeIfAbsent(message.getConversationId(), k -> new CopyOnWriteArrayList<>())
                .add(message);
        return message;
    }

    @Override
    public List<ChatMessageEntity> findMessagesByConversation(String conversationId, int limit) {
        List<ChatMessageEntity> list = messagesByConversation.getOrDefault(conversationId, Collections.emptyList());
        if (list.size() <= limit) {
            return new ArrayList<>(list);
        }
        return new ArrayList<>(list.subList(list.size() - limit, list.size()));
    }

    @Override
    public FileAttachmentRecord saveAttachment(FileAttachmentRecord attachment) {
        attachmentsById.put(attachment.getFileId(), attachment);
        attachmentsByConversation
                .computeIfAbsent(attachment.getConversationId(), k -> new CopyOnWriteArrayList<>())
                .add(attachment);
        return attachment;
    }

    @Override
    public Optional<FileAttachmentRecord> findAttachmentById(String fileId) {
        if (fileId == null) return Optional.empty();
        return Optional.ofNullable(attachmentsById.get(fileId));
    }

    @Override
    public List<FileAttachmentRecord> findAttachmentsByConversation(String conversationId) {
        return new ArrayList<>(attachmentsByConversation.getOrDefault(conversationId, Collections.emptyList()));
    }
}
