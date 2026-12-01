package com.pulsedesk.server.net.handler;

import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.net.model.ChatMessageEntity;
import com.pulsedesk.server.net.model.GroupConversation;
import com.pulsedesk.server.net.protocol.MessageType;
import com.pulsedesk.server.net.protocol.PulseMessage;
import com.pulsedesk.server.net.service.NetAuthService;
import com.pulsedesk.server.net.service.NetChatGroupService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.util.List;
import java.util.Set;

/**
 * Xử lý kết nối của từng Client riêng biệt (Worker Thread Runnable):
 * 1. Đọc và phân định gói tin nhị phân TLV từ DataInputStream liên tục trong vòng lặp.
 * 2. Xử lý các nghiệp vụ: Đăng ký, Đăng nhập, Chat 1-1, Chat Nhóm, Tạo/Gia nhập/Rời phòng nhóm.
 * 3. Đồng bộ hóa xuất dữ liệu (Synchronized Writing) qua DataOutputStream chống xung đột luồng mạng.
 * 4. Bắt mọi ngoại lệ mạng (SocketException, IOException, EOFException) và dọn dẹp phiên kết nối
 *    khi ngắt kết nối đột ngột mà không làm gián đoạn Server hoặc các Client khác.
 */
public class ClientHandler implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(ClientHandler.class);

    private final Socket socket;
    private final ServerDispatcher dispatcher;
    private final NetAuthService authService;
    private final NetChatGroupService chatGroupService;
    private final SupportShiftAndLockService shiftAndLockService;

    private DataInputStream in;
    private DataOutputStream out;
    private final Object writeLock = new Object(); // Khóa độc quyền khi ghi Socket

    private volatile boolean isRunning = true;
    private UserDocument authenticatedUser = null;

    public ClientHandler(Socket socket,
                         ServerDispatcher dispatcher,
                         NetAuthService authService,
                         NetChatGroupService chatGroupService) {
        this(socket, dispatcher, authService, chatGroupService, new SupportShiftAndLockService());
    }

    public ClientHandler(Socket socket,
                         ServerDispatcher dispatcher,
                         NetAuthService authService,
                         NetChatGroupService chatGroupService,
                         SupportShiftAndLockService shiftAndLockService) {
        this.socket = socket;
        this.dispatcher = dispatcher;
        this.authService = authService;
        this.chatGroupService = chatGroupService;
        this.shiftAndLockService = shiftAndLockService != null ? shiftAndLockService : new SupportShiftAndLockService();
    }

    public String getUserId() {
        return authenticatedUser != null ? authenticatedUser.getId() : null;
    }

    public UserDocument getAuthenticatedUser() {
        return authenticatedUser;
    }

    public boolean isAlive() {
        return isRunning && socket != null && !socket.isClosed() && socket.isConnected();
    }

    @Override
    public void run() {
        String clientAddress = socket.getRemoteSocketAddress().toString();
        log.info("🔌 Khởi tạo ClientHandler cho kết nối từ: {}", clientAddress);
        dispatcher.registerHandler(this);

        try {
            in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());

            while (isRunning && !socket.isClosed()) {
                PulseMessage message = PulseMessage.readFrom(in);
                if (message == null) {
                    // Client ngắt kết nối (End of Stream)
                    log.info("👋 Client [{}] đã chủ động đóng kết nối (EOF)", clientAddress);
                    break;
                }

                // Xử lý thông điệp dựa trên loại MessageType
                handleMessage(message);
            }
        } catch (SocketException se) {
            log.info("⚡ Kết nối từ [{}] bị gián đoạn/ngắt đột ngột: {}", clientAddress, se.getMessage());
        } catch (IOException ioe) {
            log.warn("⚠️ Lỗi I/O đọc/ghi socket với [{}]: {}", clientAddress, ioe.getMessage());
        } catch (Exception ex) {
            log.error("❌ Lỗi không xác định trong ClientHandler [{}]: {}", clientAddress, ex.getMessage(), ex);
        } finally {
            close();
        }
    }

    /**
     * Bộ điều phối xử lý từng loại thông điệp.
     */
    private void handleMessage(PulseMessage msg) {
        try {
            switch (msg.getType()) {
                case REGISTER -> handleRegister(msg.getPayload());
                case LOGIN -> handleLogin(msg.getPayload());
                case LOGOUT -> handleLogout();
                case ONLINE_LIST -> handleOnlineList();
                case PRIVATE_MSG -> handlePrivateMsg(msg.getPayload());
                case CREATE_GROUP -> handleCreateGroup(msg.getPayload());
                case JOIN_GROUP -> handleJoinGroup(msg.getPayload());
                case LEAVE_GROUP -> handleLeaveGroup(msg.getPayload());
                case GROUP_MEMBERS -> handleGroupMembers(msg.getPayload());
                case GROUP_MSG -> handleGroupMsg(msg.getPayload());
                case HISTORY_REQ -> handleHistoryReq(msg.getPayload());
                case SET_SHIFT_STATUS -> handleSetShiftStatus(msg.getPayload());
                case CLAIM_CONVERSATION -> handleClaimConversation(msg.getPayload());
                case RELEASE_CONVERSATION -> handleReleaseConversation(msg.getPayload());
                case TRANSFER_CONVERSATION -> handleTransferConversation(msg.getPayload());
                case CHAT_SEND -> handleChatSend(msg.getPayload());
                default -> sendError("Loại thông điệp không được hỗ trợ: " + msg.getType());
            }
        } catch (Exception e) {
            log.warn("Xử lý thông điệp [{}] thất bại: {}", msg.getType(), e.getMessage());
            sendError(e.getMessage());
        }
    }

    private void handleRegister(String payload) {
        JSONObject json = new JSONObject(payload);
        String email = json.optString("email");
        String password = json.optString("password");
        String fullName = json.optString("fullName", "User");
        String roleStr = json.optString("role", "STAFF");

        UserRole role = UserRole.STAFF;
        if ("ADMIN".equalsIgnoreCase(roleStr)) {
            role = UserRole.ADMIN;
        }

        UserDocument registered = authService.register(email, password, fullName, role);
        JSONObject resp = new JSONObject()
                .put("status", "SUCCESS")
                .put("message", "Đăng ký tài khoản thành công")
                .put("userId", registered.getId())
                .put("email", registered.getEmail())
                .put("role", registered.getRole().name());

        sendMessage(new PulseMessage(MessageType.ACK, resp.toString()));
    }

    private void handleLogin(String payload) {
        JSONObject json = new JSONObject(payload);
        String identifier = json.optString("identifier", json.optString("email"));
        String password = json.optString("password");
        String nonce = json.optString("nonce", null);
        String expectedRole = json.optString("expectedRole", json.optString("role", "")).trim();

        UserDocument user = authService.authenticate(identifier, password, nonce);
        String roleMismatchError = UserRole.validateExpectedRole(user.getRole(), user.getEmail(), expectedRole);
        if (roleMismatchError != null) {
            authService.logout(user.getId());
            throw new SecurityException(roleMismatchError);
        }
        this.authenticatedUser = user;
        dispatcher.bindUser(user.getId(), this);

        JSONObject resp = new JSONObject()
                .put("status", "SUCCESS")
                .put("message", "Đăng nhập thành công")
                .put("userId", user.getId())
                .put("email", user.getEmail())
                .put("fullName", user.getFullName())
                .put("role", user.getRole().name());

        sendMessage(new PulseMessage(MessageType.ACK, resp.toString()));

        // Thông báo đến các client khác có thành viên mới Online
        broadcastUserStatusChange(user.getId(), user.getFullName(), true);
        if (user.getRole() != UserRole.CUSTOMER) {
            shiftAndLockService.setShiftStatus(
                    getShiftUserKey(),
                    user.getFullName(),
                    user.getRole().name(),
                    "CA_SANG",
                    SupportShiftAndLockService.ShiftStatus.OFF_DUTY,
                    true
            );
        }
    }

    private void handleLogout() {
        if (authenticatedUser != null) {
            String uid = authenticatedUser.getId();
            String shiftKey = getShiftUserKey();
            String name = authenticatedUser.getFullName();
            if (authenticatedUser.getRole() != UserRole.CUSTOMER) {
                shiftAndLockService.markAgentSocketClosed(shiftKey);
            }
            authService.logout(uid);
            dispatcher.unregisterHandler(this);
            authenticatedUser = null;

            sendMessage(new PulseMessage(MessageType.ACK, new JSONObject().put("status", "LOGGED_OUT").toString()));
            broadcastUserStatusChange(uid, name, false);
        }
    }

    private void handleOnlineList() {
        ensureAuthenticated();
        List<String> onlineUserIds = dispatcher.getOnlineUserIds();
        JSONArray arr = new JSONArray(onlineUserIds);
        sendMessage(new PulseMessage(MessageType.ONLINE_LIST, new JSONObject().put("onlineUsers", arr).toString()));
    }

    private void handlePrivateMsg(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String recipientId = json.getString("recipientId");
        String content = json.getString("content");

        ChatMessageEntity savedMsg = chatGroupService.sendPrivateMessage(
                authenticatedUser.getId(),
                authenticatedUser.getFullName(),
                recipientId,
                content
        );

        // Gói tin gửi cho người nhận
        JSONObject outJson = new JSONObject()
                .put("messageId", savedMsg.getId())
                .put("conversationId", savedMsg.getConversationId())
                .put("senderId", savedMsg.getSenderId())
                .put("senderName", savedMsg.getSenderName())
                .put("recipientId", savedMsg.getRecipientId())
                .put("content", savedMsg.getContent())
                .put("timestamp", savedMsg.getTimestamp().toString());

        PulseMessage msgToDeliver = new PulseMessage(MessageType.PRIVATE_MSG, outJson.toString());

        boolean delivered = dispatcher.sendToUser(recipientId, msgToDeliver);
        if (!delivered) {
            log.info("Client [{}] hiện không Online, tin nhắn 1-1 đã được lưu vào lịch sử.", recipientId);
        }

        // Trả lại ACK cho người gửi xác nhận đã lưu
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", "SENT")
                .put("messageId", savedMsg.getId())
                .put("deliveredOnline", delivered)
                .toString()));
    }

    private void handleCreateGroup(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String groupName = json.getString("groupName");

        GroupConversation group = chatGroupService.createGroup(authenticatedUser.getId(), groupName);
        JSONObject resp = new JSONObject()
                .put("groupId", group.getId())
                .put("groupCode", group.getGroupCode())
                .put("groupName", group.getGroupName())
                .put("creatorId", group.getCreatorId());

        sendMessage(new PulseMessage(MessageType.ACK, resp.toString()));
    }

    private void handleJoinGroup(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String groupCode = json.getString("groupCode");

        GroupConversation group = chatGroupService.joinGroupByCode(authenticatedUser.getId(), groupCode);
        JSONObject resp = new JSONObject()
                .put("status", "JOINED")
                .put("groupId", group.getId())
                .put("groupCode", group.getGroupCode())
                .put("groupName", group.getGroupName())
                .put("membersCount", group.getMemberUserIds().size());

        sendMessage(new PulseMessage(MessageType.ACK, resp.toString()));

        // Thông báo cho các thành viên trong nhóm biết có người mới vào (ngoại trừ người vừa gia nhập)
        notifyGroupMembers(group.getId(), authenticatedUser.getFullName() + " đã tham gia phòng nhóm!", authenticatedUser.getId());
    }

    private void handleLeaveGroup(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String groupId = json.getString("groupId");

        chatGroupService.leaveGroup(authenticatedUser.getId(), groupId);
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject().put("status", "LEFT_GROUP").put("groupId", groupId).toString()));

        notifyGroupMembers(groupId, authenticatedUser.getFullName() + " đã rời khỏi phòng nhóm.", authenticatedUser.getId());
    }

    private void handleGroupMembers(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String groupId = json.getString("groupId");

        List<UserDocument> members = chatGroupService.getGroupMembers(authenticatedUser.getId(), groupId);
        JSONArray arr = new JSONArray();
        for (UserDocument u : members) {
            arr.put(new JSONObject()
                    .put("userId", u.getId())
                    .put("fullName", u.getFullName())
                    .put("email", u.getEmail())
                    .put("role", u.getRole().name())
                    .put("isOnline", dispatcher.isUserOnline(u.getId())));
        }

        sendMessage(new PulseMessage(MessageType.GROUP_MEMBERS, new JSONObject()
                .put("groupId", groupId)
                .put("members", arr)
                .toString()));
    }

    private void handleGroupMsg(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String groupId = json.getString("groupId");
        String content = json.getString("content");

        ChatMessageEntity savedMsg = chatGroupService.sendGroupMessage(
                authenticatedUser.getId(),
                authenticatedUser.getFullName(),
                groupId,
                content
        );

        JSONObject outJson = new JSONObject()
                .put("messageId", savedMsg.getId())
                .put("groupId", groupId)
                .put("senderId", savedMsg.getSenderId())
                .put("senderName", savedMsg.getSenderName())
                .put("content", savedMsg.getContent())
                .put("timestamp", savedMsg.getTimestamp().toString());

        PulseMessage msgToGroup = new PulseMessage(MessageType.GROUP_MSG, outJson.toString());

        // Gửi multicast đến tất cả các thành viên trong nhóm đang Online
        Set<String> memberIds = chatGroupService.getGroupMemberIds(groupId);
        dispatcher.multicastToGroup(memberIds, msgToGroup, authenticatedUser.getId());

        // ACK cho người gửi
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", "GROUP_MSG_SENT")
                .put("messageId", savedMsg.getId())
                .toString()));
    }

    private void handleHistoryReq(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String conversationId = json.getString("conversationId");
        int limit = json.optInt("limit", 50);

        List<ChatMessageEntity> history = chatGroupService.getConversationHistory(authenticatedUser.getId(), conversationId, limit);
        JSONArray arr = new JSONArray();
        for (ChatMessageEntity m : history) {
            arr.put(new JSONObject()
                    .put("messageId", m.getId())
                    .put("conversationId", m.getConversationId())
                    .put("senderId", m.getSenderId())
                    .put("senderName", m.getSenderName())
                    .put("recipientId", m.getRecipientId())
                    .put("content", m.getContent())
                    .put("isGroup", m.isGroup())
                    .put("timestamp", m.getTimestamp().toString()));
        }

        sendMessage(new PulseMessage(MessageType.HISTORY_RESP, new JSONObject()
                .put("conversationId", conversationId)
                .put("messages", arr)
                .toString()));
    }

    private String getShiftUserKey() {
        if (authenticatedUser == null) return "";
        String email = authenticatedUser.getEmail();
        return (email != null && !email.isBlank()) ? email : authenticatedUser.getId();
    }

    private void broadcastLockUpdates(List<SupportShiftAndLockService.ConversationLockRecord> locks) {
        if (locks == null || locks.isEmpty()) return;
        for (var lock : locks) {
            JSONObject obj = new JSONObject(shiftAndLockService.toLockMap(lock));
            dispatcher.broadcast(new PulseMessage(MessageType.CONVERSATION_STATE_CHANGED, obj.toString()), null);
        }
    }

    private void handleSetShiftStatus(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        var status = SupportShiftAndLockService.ShiftStatus.fromString(json.optString("shiftStatus", "ON_DUTY"));
        String shiftCode = json.optString("shiftCode", "CA_SANG");
        var res = shiftAndLockService.setShiftStatus(
                getShiftUserKey(),
                authenticatedUser.getFullName(),
                authenticatedUser.getRole().name(),
                shiftCode,
                status,
                true
        );
        broadcastLockUpdates(res.changedLocks());
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", res.code())
                .put("shiftStatus", status.name())
                .put("shiftCode", shiftCode)
                .put("message", res.message())
                .toString()));
    }

    private void handleClaimConversation(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String convId = json.getString("conversationId");
        String shiftCode = json.optString("shiftCode", "CA_SANG");
        var res = shiftAndLockService.claimConversation(
                convId,
                getShiftUserKey(),
                authenticatedUser.getFullName(),
                authenticatedUser.getRole().name(),
                shiftCode
        );
        if (!res.success()) {
            JSONObject err = new JSONObject()
                    .put("code", res.code())
                    .put("conversationId", convId)
                    .put("error", res.message());
            if (res.lockRecord() != null) {
                err.put("lock", new JSONObject(shiftAndLockService.toLockMap(res.lockRecord())));
            }
            sendMessage(new PulseMessage(MessageType.CONVERSATION_LOCKED_BY_OTHER, err.toString()));
            return;
        }
        broadcastLockUpdates(res.changedLocks());
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", res.code())
                .put("conversationId", convId)
                .put("message", res.message())
                .toString()));
    }

    private void handleReleaseConversation(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String convId = json.getString("conversationId");
        var res = shiftAndLockService.releaseConversation(convId, getShiftUserKey());
        if (!res.success()) {
            sendMessage(new PulseMessage(MessageType.CONVERSATION_LOCKED_BY_OTHER, new JSONObject()
                    .put("code", res.code())
                    .put("conversationId", convId)
                    .put("error", res.message())
                    .toString()));
            return;
        }
        broadcastLockUpdates(res.changedLocks());
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", res.code())
                .put("conversationId", convId)
                .toString()));
    }

    private void handleTransferConversation(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String convId = json.getString("conversationId");
        String targetUserId = json.getString("targetUserId");
        var res = shiftAndLockService.transferConversation(convId, getShiftUserKey(), targetUserId);
        if (!res.success()) {
            sendError(res.message());
            return;
        }
        broadcastLockUpdates(res.changedLocks());
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", res.code())
                .put("conversationId", convId)
                .put("message", res.message())
                .toString()));
    }

    private void handleChatSend(String payload) {
        ensureAuthenticated();
        JSONObject json = new JSONObject(payload);
        String convId = json.getString("conversationId");
        String recipientId = json.optString("recipientId", "");
        String content = json.getString("content");
        boolean isCustomer = authenticatedUser.getRole() == UserRole.CUSTOMER;

        var lockCheck = shiftAndLockService.validateAndAcquireForSend(
                convId,
                isCustomer,
                getShiftUserKey(),
                authenticatedUser.getFullName(),
                authenticatedUser.getRole().name(),
                json.optString("shiftCode", "CA_SANG")
        );
        if (!lockCheck.success()) {
            JSONObject lockedJson = new JSONObject()
                    .put("code", lockCheck.code())
                    .put("conversationId", convId)
                    .put("error", lockCheck.message());
            if (lockCheck.lockRecord() != null) {
                lockedJson.put("lock", new JSONObject(shiftAndLockService.toLockMap(lockCheck.lockRecord())));
            }
            sendMessage(new PulseMessage(MessageType.CONVERSATION_LOCKED_BY_OTHER, lockedJson.toString()));
            return;
        }

        broadcastLockUpdates(lockCheck.changedLocks());
        String displaySenderName = !isCustomer && SupportShiftAndLockService.isSupportConversation(convId)
                ? SupportShiftAndLockService.CUSTOMER_FACING_SUPPORT_NAME
                : authenticatedUser.getFullName();

        JSONObject outJson = new JSONObject()
                .put("messageId", "msg_" + System.currentTimeMillis())
                .put("conversationId", convId)
                .put("senderId", getShiftUserKey())
                .put("senderName", authenticatedUser.getFullName())
                .put("customerFacingName", displaySenderName)
                .put("content", content)
                .put("timestamp", java.time.Instant.now().toString());
        PulseMessage deliver = new PulseMessage(MessageType.CHAT_SEND, outJson.toString());

        if (!recipientId.isBlank()) {
            dispatcher.sendToUser(recipientId, deliver);
        } else {
            dispatcher.broadcast(deliver, authenticatedUser.getId());
        }
        sendMessage(new PulseMessage(MessageType.ACK, new JSONObject()
                .put("status", "SENT")
                .put("conversationId", convId)
                .toString()));
    }

    private void notifyGroupMembers(String groupId, String announcement, String excludeUserId) {
        Set<String> memberIds = chatGroupService.getGroupMemberIds(groupId);
        JSONObject notif = new JSONObject()
                .put("groupId", groupId)
                .put("senderId", "SYSTEM")
                .put("senderName", "Hệ thống PulseDesk")
                .put("content", announcement)
                .put("timestamp", java.time.Instant.now().toString());

        dispatcher.multicastToGroup(memberIds, new PulseMessage(MessageType.GROUP_MSG, notif.toString()), excludeUserId);
    }

    private void broadcastUserStatusChange(String userId, String userName, boolean online) {
        JSONObject statusObj = new JSONObject()
                .put("event", online ? "USER_ONLINE" : "USER_OFFLINE")
                .put("userId", userId)
                .put("userName", userName)
                .put("timestamp", java.time.Instant.now().toString());

        dispatcher.broadcast(new PulseMessage(MessageType.ACK, statusObj.toString()), userId);
    }

    private void ensureAuthenticated() {
        if (authenticatedUser == null) {
            throw new SecurityException("Bạn chưa đăng nhập! Vui lòng gửi lệnh LOGIN trước khi thao tác.");
        }
    }

    public void sendError(String errorMsg) {
        sendMessage(new PulseMessage(MessageType.ERROR, new JSONObject().put("error", errorMsg).toString()));
    }

    /**
     * Gửi thông điệp có khóa đồng bộ hóa (Thread-Safe Socket Output Writing).
     */
    public void sendMessage(PulseMessage message) {
        if (!isAlive()) return;

        synchronized (writeLock) {
            try {
                message.writeTo(out);
            } catch (IOException e) {
                log.warn("Không thể gửi thông điệp đến Client [{}]: {}", socket.getRemoteSocketAddress(), e.getMessage());
                close();
            }
        }
    }

    /**
     * Đóng socket và dọn dẹp phiên kết nối an toàn.
     */
    public void close() {
        if (!isRunning) return;
        isRunning = false;

        dispatcher.unregisterHandler(this);

        if (authenticatedUser != null) {
            String uid = authenticatedUser.getId();
            String shiftKey = getShiftUserKey();
            String name = authenticatedUser.getFullName();
            if (authenticatedUser.getRole() != UserRole.CUSTOMER) {
                shiftAndLockService.markAgentSocketClosed(shiftKey);
            }
            authService.logout(uid);
            broadcastUserStatusChange(uid, name, false);
            authenticatedUser = null;
        }

        try {
            if (in != null) in.close();
        } catch (Exception ignored) {}

        try {
            if (out != null) out.close();
        } catch (Exception ignored) {}

        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (Exception ignored) {}

        log.info("🔒 Đã dọn dẹp socket và đóng an toàn ClientHandler.");
    }
}
