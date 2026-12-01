package com.pulsedesk.server.net.storage;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.net.model.ChatMessageEntity;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.net.model.GroupConversation;

import java.util.List;
import java.util.Optional;

/**
 * Interface trừu tượng hóa tầng lưu trữ (Repository Abstraction Layer).
 * Tách biệt logic mạng và cơ sở dữ liệu: dễ dàng hoán chuyển giữa Memory Repository (cho test/standalone)
 * và MongoDB Atlas Repository (sản phẩm thực tế).
 */
public interface PulseChatRepository {

    // User Operations
    Optional<UserDocument> findUserByEmailOrStaffId(String identifier);
    UserDocument saveUser(UserDocument user);
    void updateUserOnlineStatus(String userId, boolean online);

    // Group / Conversation Operations
    GroupConversation saveConversation(GroupConversation conversation);
    Optional<GroupConversation> findConversationById(String conversationId);
    Optional<GroupConversation> findConversationByGroupCode(String groupCode);
    List<GroupConversation> findConversationsForUser(String userId);

    // Message Operations
    ChatMessageEntity saveMessage(ChatMessageEntity message);
    List<ChatMessageEntity> findMessagesByConversation(String conversationId, int limit);

    // File Attachment Operations
    FileAttachmentRecord saveAttachment(FileAttachmentRecord attachment);
    Optional<FileAttachmentRecord> findAttachmentById(String fileId);
    List<FileAttachmentRecord> findAttachmentsByConversation(String conversationId);
}
