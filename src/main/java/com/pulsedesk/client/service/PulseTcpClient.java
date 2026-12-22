package com.pulsedesk.client.service;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.SupportLockDto;
import com.pulsedesk.client.model.UserSession;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * TCP Socket Client thời gian thực (mặc định cổng 8888): xác thực AUTH_TOKEN, tự kết nối lại,
 * gửi/nhận tin nhắn tức thời, đồng bộ nhóm, ca trực, khóa độc quyền hội thoại và cảnh báo Spam/Kiểm duyệt.
 */
public class PulseTcpClient {

    public interface TcpListener {
        default void onConnectionChanged(boolean connected) {}
        default void onChatMessage(ChatMessageItem msg) {}
        default void onMessageUpdated(ChatMessageItem msg) {}
        default void onMessageDeleted(String conversationId, String messageId) {}
        default void onGroupRemoved(String conversationId, String reason) {}
        default void onLockChanged(SupportLockDto lock) {}
        default void onShiftChanged(String userId, String internalName, String role, String shiftStatus, String shiftCode, boolean online) {}
        default void onSpamStatusUpdated(String conversationId, boolean spam, String reason, int score) {}
        default void onGroupSynced(ConversationItem group) {}
        default void onModerationBlocked(String conversationId, String messageId, String message, String politeSuggestion) {}
        default void onSpamBlocked(String conversationId, String messageId, String message) {}
        default void onLockViolation(String conversationId, String messageId, String message, SupportLockDto lock) {}
        default void onSecurityError(String conversationId, String messageId, String message) {}
    }

    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final List<TcpListener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean active = false;
    private volatile boolean connected = false;
    private volatile boolean secureChannelActive = false;
    private volatile boolean authTokenSent = false;
    private volatile byte[] aesSessionKey;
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

    public boolean isEncrypted() {
        return connected && secureChannelActive && aesSessionKey != null;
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
                secureChannelActive = false;
                authTokenSent = false;
                aesSessionKey = null;
                notifyConnection(true);

                // Chờ gói SYSTEM chào mừng chứa serverRsaPublicKey để bắt tay RSA-2048 + AES-256-GCM
                // trước khi gửi AUTH_TOKEN.
                String line;
                while (active && (line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        handleLine(line);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                connected = false;
                secureChannelActive = false;
                authTokenSent = false;
                aesSessionKey = null;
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

    void handleLine(String line) {
        handleLine(line, true);
    }

    private void handleLine(String line, boolean allowDecrypt) {
        try {
            JSONObject json = new JSONObject(line);
            String type = json.optString("type", "").toUpperCase();
            if ("SECURE_PAYLOAD".equals(type) && allowDecrypt) {
                byte[] key = this.aesSessionKey;
                String cipherText = json.optString("cipherText", "");
                if (key != null && !cipherText.isBlank()) {
                    String decrypted = decryptAesGcm(cipherText, key);
                    handleLine(decrypted, false);
                }
                return;
            }
            switch (type) {
                case "SYSTEM" -> {
                    String pubKeyB64 = json.optString("serverRsaPublicKey", "").trim();
                    if (!pubKeyB64.isEmpty() && !secureChannelActive && aesSessionKey == null && connected) {
                        initiateSessionKeyExchange(pubKeyB64);
                    } else if (connected && !authTokenSent) {
                        sendPendingAuthTokenIfNeeded();
                    }
                }
                case "SESSION_KEY_ACK" -> {
                    if ("ESTABLISHED".equalsIgnoreCase(json.optString("status", "")) && aesSessionKey != null) {
                        secureChannelActive = true;
                        notifyConnection(true);
                    }
                    sendPendingAuthTokenIfNeeded();
                }
                case "KEY_EXCHANGE_ERROR" -> {
                    aesSessionKey = null;
                    secureChannelActive = false;
                    sendPendingAuthTokenIfNeeded();
                }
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
                            l.onShiftChanged(
                                    ag.optString("userId", ""),
                                    ag.optString("internalName", ""),
                                    ag.optString("role", "STAFF"),
                                    ag.optString("shiftStatus", "OFF_DUTY"),
                                    ag.optString("shiftCode", "CA_SANG"),
                                    ag.optBoolean("online", false)
                            );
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
                    String msgId = json.optString("messageId", "");
                    for (TcpListener l : listeners) {
                        l.onModerationBlocked(
                                json.optString("conversationId", ""),
                                msgId,
                                json.optString("message", "Tin nhắn chứa ngôn từ thiếu chuẩn mực."),
                                json.optString("politeSuggestion", "")
                        );
                    }
                }
                case "SPAM_BLOCKED" -> {
                    String msgId = json.optString("messageId", "");
                    for (TcpListener l : listeners) {
                        l.onSpamBlocked(
                                json.optString("conversationId", ""),
                                msgId,
                                json.optString("message", "Tin nhắn tạm thời bị chặn do nghi ngờ spam.")
                        );
                    }
                }
                case "CONVERSATION_LOCKED_BY_OTHER" -> {
                    String msgId = json.optString("messageId", "");
                    SupportLockDto lock = json.optJSONObject("lock") != null ? SupportLockDto.fromJson(json.optJSONObject("lock")) : null;
                    for (TcpListener l : listeners) {
                        l.onLockViolation(
                                json.optString("conversationId", ""),
                                msgId,
                                json.optString("message", "Hội thoại đang được đồng nghiệp khác tiếp nhận."),
                                lock
                        );
                    }
                }
                case "SECURITY_ERROR" -> {
                    String msgId = json.optString("messageId", "");
                    String errMsg = json.optString("error", json.optString("message", "Thao tác bị từ chối do phân quyền."));
                    for (TcpListener l : listeners) {
                        l.onSecurityError(json.optString("conversationId", ""), msgId, errMsg);
                    }
                }
                case "RATE_LIMIT_EXCEEDED" -> {
                    String msgId = json.optString("messageId", "");
                    String errMsg = json.optString("error", json.optString("message", "Yêu cầu vượt quá ngưỡng lưu lượng an toàn!"));
                    for (TcpListener l : listeners) {
                        l.onSpamBlocked(json.optString("conversationId", ""), msgId, errMsg);
                    }
                }
                case "GROUP_SYNC" -> {
                    List<String> members = new ArrayList<>();
                    JSONArray arr = json.optJSONArray("members");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) members.add(arr.optString(i));
                    }
                    Map<String, String> nicknames = new LinkedHashMap<>();
                    JSONObject nickObj = json.optJSONObject("memberNicknames");
                    if (nickObj != null) {
                        for (String key : nickObj.keySet()) {
                            String val = nickObj.optString(key, "").trim();
                            if (!key.isBlank() && !val.isEmpty()) {
                                nicknames.put(key, val);
                            }
                        }
                    }
                    Map<String, String> roles = new LinkedHashMap<>();
                    JSONObject roleObj = json.optJSONObject("memberRoles");
                    if (roleObj != null) {
                        for (String key : roleObj.keySet()) {
                            String val = roleObj.optString(key, "").trim().toUpperCase();
                            if (!key.isBlank() && !val.isEmpty()) {
                                roles.put(key, val);
                            }
                        }
                    }
                    List<String> muted = new ArrayList<>();
                    JSONArray mutedArr = json.optJSONArray("mutedMemberIds");
                    if (mutedArr != null) {
                        for (int i = 0; i < mutedArr.length(); i++) {
                            String m = mutedArr.optString(i, "").trim();
                            if (!m.isEmpty()) muted.add(m);
                        }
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
                            json.optBoolean("spam", false),
                            json.optString("spamReason", ""),
                            json.optInt("spamScore", 0),
                            0,
                            "Nhóm đồng bộ từ " + json.optString("senderName", "Đồng nghiệp"),
                            nowTime(),
                            null,
                            nicknames,
                            json.optString("ownerId", ""),
                            roles,
                            muted,
                            json.optBoolean("onlyAdminsCanSend", false),
                            json.optBoolean("onlyAdminsCanEditInfo", false),
                            json.optBoolean("onlyAdminsCanAddMembers", false),
                            json.optString("pinnedMessageId", "")
                    );
                    for (TcpListener l : listeners) l.onGroupSynced(group);
                }
                case "GROUP_REMOVED" -> {
                    String convId = json.optString("conversationId", "");
                    String reason = json.optString("reason", "Bạn không còn trong nhóm này.");
                    if (!convId.isBlank()) {
                        for (TcpListener l : listeners) l.onGroupRemoved(convId, reason);
                    }
                }
                case "MESSAGE_DELETED" -> {
                    String convId = json.optString("conversationId", "");
                    String msgId = json.optString("messageId", "");
                    if (!convId.isBlank() && !msgId.isBlank()) {
                        for (TcpListener l : listeners) l.onMessageDeleted(convId, msgId);
                    }
                }
                case "CHAT_MESSAGE", "MESSAGE_UPDATED" -> {
                    ChatMessageItem msg = parseSocketMessage(json);
                    if (!msg.conversationId().isBlank()) {
                        if ("MESSAGE_UPDATED".equals(type)) {
                            for (TcpListener l : listeners) l.onMessageUpdated(msg);
                        } else {
                            for (TcpListener l : listeners) l.onChatMessage(msg);
                        }
                    }
                }
                default -> {
                    // Ignore ACK / handshake control frames
                }
            }
        } catch (Exception ignored) {
        }
    }

    private ChatMessageItem parseSocketMessage(JSONObject json) {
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
            case "AI_ASSISTANT" -> "AI_ASSISTANT";
            case "AGENT", "STAFF", "ADMIN" -> "STAFF";
            default -> "CUSTOMER";
        };
        return new ChatMessageItem(
                json.optString("id", "sock_" + System.currentTimeMillis()),
                json.optString("conversationId", ""),
                json.optString("senderId", ""),
                json.optString("senderName", ""),
                json.optString("customerFacingName", json.optString("senderName", "")),
                senderType,
                json.optString("message", json.optString("content", "")),
                nowTime(),
                att,
                json.optString("replyToMessageId", ""),
                json.optString("replyToSenderName", ""),
                json.optString("replyToSnippet", ""),
                json.optBoolean("forwarded", false),
                json.optString("forwardedFromName", ""),
                json.optBoolean("edited", false),
                json.optBoolean("recalled", false),
                json.optString("recalledBy", ""),
                json.optBoolean("pinned", false)
        );
    }

    public boolean sendChatMessage(String messageId, String conversationId, UserSession sender, String text, ChatMessageItem.AttachmentItem attachment) {
        return sendChatMessage(messageId, conversationId, sender, text, attachment, null, null, null);
    }

    public boolean sendChatMessage(
            String messageId,
            String conversationId,
            UserSession sender,
            String text,
            ChatMessageItem.AttachmentItem attachment,
            String replyToMessageId,
            String replyToSenderName,
            String replyToSnippet
    ) {
        try {
            boolean isSupport = ConversationItem.isSupportConversation(conversationId);
            JSONObject obj = new JSONObject()
                    .put("action", isSupport ? "CHAT_SEND" : "MESSAGE")
                    .put("id", messageId)
                    .put("conversationId", conversationId)
                    .put("senderId", sender.serverUserId())
                    .put("senderName", sender.bestDisplayName())
                    .put("sender", "USER")
                    .put("shiftCode", sender.shiftCode() == null ? "CA_SANG" : sender.shiftCode())
                    .put("message", text == null ? "" : text);
            if (replyToMessageId != null && !replyToMessageId.isBlank()) {
                obj.put("replyToMessageId", replyToMessageId.trim());
                obj.put("replyToSenderName", replyToSenderName == null ? "" : replyToSenderName.trim());
                obj.put("replyToSnippet", replyToSnippet == null ? "" : replyToSnippet.trim());
            }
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
                .put("userId", sender.serverUserId())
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

    // Bắt tay RSA-2048: sinh khóa phiên AES-256 ngẫu nhiên rồi mã hóa bằng Public Key Server để gửi lên
    private void initiateSessionKeyExchange(String serverRsaPublicKeyB64) {
        try {
            byte[] keyBytes = new byte[32];
            SECURE_RANDOM.nextBytes(keyBytes);

            byte[] decodedKey = Base64.getDecoder().decode(serverRsaPublicKeyB64);
            PublicKey serverPub = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decodedKey));

            Cipher rsaCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsaCipher.init(Cipher.ENCRYPT_MODE, serverPub);
            String encryptedAesB64 = Base64.getEncoder().encodeToString(rsaCipher.doFinal(keyBytes));

            this.aesSessionKey = keyBytes;
            this.secureChannelActive = false;
            sendRawLine(new JSONObject()
                    .put("action", "EXCHANGE_SESSION_KEY")
                    .put("encryptedAesKey", encryptedAesB64)
                    .toString());
        } catch (Exception ex) {
            this.aesSessionKey = null;
            this.secureChannelActive = false;
            sendPendingAuthTokenIfNeeded();
        }
    }

    private void sendPendingAuthTokenIfNeeded() {
        if (authTokenSent || !connected) return;
        UserSession cur = this.session;
        if (cur != null && cur.token() != null && !cur.token().isBlank()) {
            authTokenSent = true;
            sendJson(new JSONObject()
                    .put("action", "AUTH_TOKEN")
                    .put("token", cur.token()));
        }
    }

    // Tự động bọc mọi gói tin gửi đi vào SECURE_PAYLOAD (AES-256-GCM) khi phiên mã hóa đã kích hoạt
    private synchronized boolean sendJson(JSONObject obj) {
        if (!connected || writer == null || obj == null) return false;
        String action = obj.optString("action", "").toUpperCase();
        boolean bypassEncryption = "EXCHANGE_SESSION_KEY".equals(action) || "GET_PUBLIC_KEY".equals(action);
        try {
            byte[] key = this.aesSessionKey;
            if (!bypassEncryption && secureChannelActive && key != null) {
                String cipherText = encryptAesGcm(obj.toString(), key);
                String envelope = new JSONObject()
                        .put("action", "SECURE_PAYLOAD")
                        .put("cipherText", cipherText)
                        .toString();
                return sendRawLine(envelope);
            }
            return sendRawLine(obj.toString());
        } catch (Exception ignored) {
            return false;
        }
    }

    private synchronized boolean sendRawLine(String rawJson) {
        BufferedWriter w = this.writer;
        if (!connected || w == null) return false;
        try {
            w.write(rawJson);
            w.newLine();
            w.flush();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    // Mã hóa gói tin bằng AES-256-GCM kèm IV 12 bytes ngẫu nhiên và Auth Tag 128-bit
    static String encryptAesGcm(String plainText, byte[] secretKey256) {
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secretKey256, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception ex) {
            throw new IllegalStateException("Lỗi mã hóa AES-256-GCM phía Client", ex);
        }
    }

    // Tách 12 bytes IV đầu và giải mã bản mã AES-256-GCM trả về JSON gốc
    static String decryptAesGcm(String base64CipherText, byte[] secretKey256) {
        try {
            byte[] combined = Base64.getDecoder().decode(base64CipherText);
            if (combined.length < GCM_IV_LENGTH) {
                throw new IllegalArgumentException("Dữ liệu bản mã AES-GCM không hợp lệ");
            }
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] cipherText = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherText.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secretKey256, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Lỗi giải mã AES-256-GCM phía Client", ex);
        }
    }

    private void closeSocketQuietly() {
        secureChannelActive = false;
        authTokenSent = false;
        aesSessionKey = null;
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
