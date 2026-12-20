package com.pulsedesk.client.service;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.SupportLockDto;
import com.pulsedesk.client.model.UserSession;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * TCP Socket Client thời gian thực (mặc định cổng 8888): xác thực AUTH_TOKEN, tự kết nối lại,
 * gửi/nhận tin nhắn tức thời, đồng bộ nhóm, ca trực, khóa độc quyền hội thoại và cảnh báo Spam/Kiểm duyệt.
 */
public class PulseTcpClient {

    public interface TcpListener {
        default void onConnectionChanged(boolean connected) {}
        default void onChatMessage(ChatMessageItem msg) {}
        default void onLockChanged(SupportLockDto lock) {}
        default void onShiftChanged(String userId, String shiftStatus, String shiftCode) {}
        default void onSpamStatusUpdated(String conversationId, boolean spam, String reason, int score) {}
        default void onGroupSynced(ConversationItem group) {}
        default void onModerationBlocked(String conversationId, String message, String politeSuggestion) {}
        default void onSpamBlocked(String conversationId, String message) {}
        default void onLockViolation(String conversationId, String message, SupportLockDto lock) {}
    }

    private final List<TcpListener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean active = false;
    private volatile boolean connected = false;
    private volatile UserSession session;
    private volatile Socket socket;
    private volatile BufferedWriter writer;
    private Thread readerThread;

    public void addListener(TcpListener listener) {
        listeners.add(listener);
    }

    public void removeListener(TcpListener listener) {
        listeners.remove(listener);
    }

    public boolean isConnected() {
        return connected;
    }

    public synchronized void connect(UserSession userSession) {
        this.session = userSession;
        disconnect();
        active = true;
        readerThread = new Thread(this::connectionLoop, "pulsedesk-tcp-client");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    public synchronized void disconnect() {
        active = false;
        connected = false;
        closeSocketQuietly();
        if (readerThread != null) {
            readerThread.interrupt();
            readerThread = null;
        }
        notifyConnection(false);
    }

    private void connectionLoop() {
        while (active && !Thread.currentThread().isInterrupted()) {
            try {
                ServerEndpoint ep = ServerEndpointConfig.getCurrent();
                Socket s = new Socket();
                s.connect(new InetSocketAddress(ep.host(), ep.tcpPort()), 4000);
                this.socket = s;
                this.writer = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));

                connected = true;
                notifyConnection(true);

                UserSession cur = this.session;
                if (cur != null && cur.token() != null && !cur.token().isBlank()) {
                    sendJson(new JSONObject()
                            .put("action", "AUTH_TOKEN")
                            .put("token", cur.token()));
                }

                String line;
                while (active && (line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        handleLine(line);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                connected = false;
                notifyConnection(false);
                closeSocketQuietly();
            }

            if (active) {
                try {
                    Thread.sleep(2500L);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    private void handleLine(String line) {
        try {
            JSONObject json = new JSONObject(line);
            String type = json.optString("type", "").toUpperCase();
            switch (type) {
                case "CONVERSATION_STATE_CHANGED" -> {
                    SupportLockDto lock = SupportLockDto.fromJson(json.optJSONObject("lock") != null ? json.optJSONObject("lock") : json);
                    if (!lock.conversationId().isBlank()) {
                        for (TcpListener l : listeners) l.onLockChanged(lock);
                    }
                }
                case "SHIFT_STATE_CHANGED" -> {
                    JSONObject ag = json.optJSONObject("agent");
                    if (ag != null) {
                        for (TcpListener l : listeners) {
                            l.onShiftChanged(ag.optString("userId", ""), ag.optString("shiftStatus", "OFF_DUTY"), ag.optString("shiftCode", "CA_SANG"));
                        }
                    }
                }
                case "SPAM_STATUS_UPDATE" -> {
                    String convId = json.optString("conversationId", "");
                    if (!convId.isBlank()) {
                        for (TcpListener l : listeners) {
                            l.onSpamStatusUpdated(convId, json.optBoolean("spam", false),
                                    json.optString("reason", ""), json.optInt("spamScore", 0));
                        }
                    }
                }
                case "MESSAGE_MODERATION_BLOCKED" -> {
                    for (TcpListener l : listeners) {
                        l.onModerationBlocked(json.optString("conversationId", ""),
                                json.optString("message", "Tin nhắn chứa ngôn từ thiếu chuẩn mực."),
                                json.optString("politeSuggestion", ""));
                    }
                }
                case "SPAM_BLOCKED" -> {
                    for (TcpListener l : listeners) {
                        l.onSpamBlocked(json.optString("conversationId", ""),
                                json.optString("message", "Tin nhắn tạm thời bị chặn do nghi ngờ spam."));
                    }
                }
                case "CONVERSATION_LOCKED_BY_OTHER" -> {
                    SupportLockDto lock = json.optJSONObject("lock") != null ? SupportLockDto.fromJson(json.optJSONObject("lock")) : null;
                    for (TcpListener l : listeners) {
                        l.onLockViolation(json.optString("conversationId", ""),
                                json.optString("message", "Hội thoại đang được đồng nghiệp khác tiếp nhận."), lock);
                    }
                }
                case "GROUP_SYNC" -> {
                    List<String> members = new ArrayList<>();
                    JSONArray arr = json.optJSONArray("members");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) members.add(arr.optString(i));
                    }
                    ConversationItem group = new ConversationItem(
                            json.optString("id", "grp_" + System.currentTimeMillis()),
                            json.optString("customerName", "Nhóm nội bộ"),
                            json.optString("topic", "Trao đổi nội bộ"),
                            "",
                            json.optString("customerName", "Nhóm nội bộ"),
                            true,
                            json.optString("groupCode", ""),
                            members,
                            json.optString("topic", "Nhóm nội bộ"),
                            false,
                            "",
                            0,
                            0,
                            "Nhóm đồng bộ từ " + json.optString("senderName", "Đồng nghiệp"),
                            nowTime(),
                            null
                    );
                    for (TcpListener l : listeners) l.onGroupSynced(group);
                }
                case "CHAT_MESSAGE" -> {
                    ChatMessageItem.AttachmentItem att = null;
                    JSONObject attObj = json.optJSONObject("attachment");
                    if (attObj != null) {
                        att = new ChatMessageItem.AttachmentItem(
                                attObj.optString("fileId", ""),
                                attObj.optString("fileName", "file.bin"),
                                attObj.optString("fileSize", FileTransferClient.formatFileSize(attObj.optLong("fileSizeBytes", 0L))),
                                attObj.optLong("fileSizeBytes", 0L),
                                attObj.optString("verificationHash", ""),
                                attObj.optBoolean("isVerified", true),
                                attObj.optString("localPath", "")
                        );
                    }
                    String rawSender = json.optString("sender", "CUSTOMER").toUpperCase();
                    String senderType = switch (rawSender) {
                        case "SYSTEM" -> "SYSTEM";
                        case "AGENT", "STAFF", "ADMIN" -> "STAFF";
                        default -> "CUSTOMER";
                    };
                    ChatMessageItem msg = new ChatMessageItem(
                            json.optString("id", "sock_" + System.currentTimeMillis()),
                            json.optString("conversationId", ""),
                            json.optString("senderId", ""),
                            json.optString("senderName", ""),
                            json.optString("customerFacingName", json.optString("senderName", "")),
                            senderType,
                            json.optString("message", ""),
                            nowTime(),
                            att
                    );
                    if (!msg.conversationId().isBlank()) {
                        for (TcpListener l : listeners) l.onChatMessage(msg);
                    }
                }
                default -> {
                    // Ignore ACK / handshake control frames
                }
            }
        } catch (Exception ignored) {
        }
    }

    public boolean sendChatMessage(String messageId, String conversationId, UserSession sender, String text, ChatMessageItem.AttachmentItem attachment) {
        try {
            boolean isSupport = ConversationItem.isSupportConversation(conversationId);
            JSONObject obj = new JSONObject()
                    .put("action", isSupport ? "CHAT_SEND" : "MESSAGE")
                    .put("id", messageId)
                    .put("conversationId", conversationId)
                    .put("senderId", sender.canonicalKey())
                    .put("senderName", sender.bestDisplayName())
                    .put("sender", sender.isCustomer() ? "CUSTOMER" : (sender.isAdmin() ? "ADMIN" : "AGENT"))
                    .put("shiftCode", sender.shiftCode() == null ? "CA_SANG" : sender.shiftCode())
                    .put("message", text == null ? "" : text);
            if (attachment != null) {
                obj.put("attachment", new JSONObject()
                        .put("fileId", attachment.fileId())
                        .put("fileName", attachment.fileName())
                        .put("fileSize", attachment.fileSize())
                        .put("fileSizeBytes", attachment.fileSizeBytes())
                        .put("verificationHash", attachment.sha256())
                        .put("isVerified", attachment.verified()));
            }
            return sendJson(obj);
        } catch (Exception ignored) {
            return false;
        }
    }

    public boolean sendShiftStatus(UserSession sender, String shiftStatus, String shiftCode) {
        return sendJson(new JSONObject()
                .put("action", "SET_SHIFT_STATUS")
                .put("userId", sender.canonicalKey())
                .put("internalName", sender.bestDisplayName())
                .put("role", sender.role())
                .put("shiftStatus", shiftStatus)
                .put("shiftCode", shiftCode));
    }

    public boolean sendGroupSync(ConversationItem group, UserSession sender) {
        return sendJson(new JSONObject()
                .put("action", "GROUP_SYNC")
                .put("id", group.id())
                .put("customerName", group.title())
                .put("groupCode", group.groupCode())
                .put("topic", group.issueType())
                .put("members", new JSONArray(group.memberIds()))
                .put("memberCount", Math.max(1, group.memberIds().size()))
                .put("senderName", sender.bestDisplayName()));
    }

    private synchronized boolean sendJson(JSONObject obj) {
        BufferedWriter w = this.writer;
        if (!connected || w == null) return false;
        try {
            w.write(obj.toString());
            w.newLine();
            w.flush();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void closeSocketQuietly() {
        Socket s = this.socket;
        this.socket = null;
        this.writer = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void notifyConnection(boolean isUp) {
        for (TcpListener l : listeners) {
            try {
                l.onConnectionChanged(isUp);
            } catch (Exception ignored) {
            }
        }
    }

    private static String nowTime() {
        return new SimpleDateFormat("HH:mm").format(new Date());
    }
}
