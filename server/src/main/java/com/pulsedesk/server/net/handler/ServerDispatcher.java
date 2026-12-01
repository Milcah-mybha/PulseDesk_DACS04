package com.pulsedesk.server.net.handler;

import com.pulsedesk.server.net.protocol.PulseMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Điều phối viên máy chủ (Server Dispatcher):
 * Quản lý danh sách phiên/kết nối của các Client theo cơ chế Thread-Safe (ConcurrentHashMap).
 * Điều phối định tuyến tin nhắn:
 * - Gửi tin nhắn cá nhân (Unicast 1-1).
 * - Phát tin nhắn nhóm (Multicast to Group Members).
 * - Phát quảng bá toàn hệ thống (Broadcast to all Online Clients).
 * 
 * Kiểm soát đồng bộ hóa ghi socket an toàn (Synchronized Socket Writing) tránh tình trạng
 * hai luồng ghi dữ liệu đồng thời làm hỏng luồng TCP Stream.
 */
@Component
public class ServerDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ServerDispatcher.class);

    // Bảng định tuyến: userId -> ClientHandler
    private final Map<String, ClientHandler> onlineClientsByUserId = new ConcurrentHashMap<>();

    // Danh sách tất cả active handlers (kể cả client mới kết nối chưa đăng nhập)
    private final Set<ClientHandler> activeHandlers = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public void registerHandler(ClientHandler handler) {
        activeHandlers.add(handler);
    }

    public void unregisterHandler(ClientHandler handler) {
        activeHandlers.remove(handler);
        if (handler.getUserId() != null) {
            onlineClientsByUserId.remove(handler.getUserId(), handler);
            log.info("📡 Dispatcher: Đã gỡ kết nối User [{}]", handler.getUserId());
        }
    }

    /**
     * Gắn User ID vào ClientHandler khi đăng nhập thành công.
     * Tự động đóng phiên cũ nếu tài khoản đăng nhập từ nơi khác.
     */
    public void bindUser(String userId, ClientHandler handler) {
        ClientHandler oldHandler = onlineClientsByUserId.put(userId, handler);
        if (oldHandler != null && oldHandler != handler) {
            log.warn("⚠️ Phát hiện đăng nhập trùng lặp cho User [{}]. Đang ngắt phiên kết nối cũ...", userId);
            oldHandler.sendError("Tài khoản của bạn đã được đăng nhập từ một thiết bị hoặc phiên làm việc khác!");
            oldHandler.close();
        }
        log.info("🔑 Dispatcher: Đã liên kết phiên mạng với User ID: [{}]", userId);
    }

    public ClientHandler getClient(String userId) {
        return onlineClientsByUserId.get(userId);
    }

    public boolean isUserOnline(String userId) {
        return onlineClientsByUserId.containsKey(userId);
    }

    public List<String> getOnlineUserIds() {
        return new ArrayList<>(onlineClientsByUserId.keySet());
    }

    /**
     * Gửi tin nhắn đơn hướng (Unicast) đến một Client cụ thể.
     * @return true nếu gửi thành công, false nếu client không online.
     */
    public boolean sendToUser(String targetUserId, PulseMessage message) {
        ClientHandler handler = onlineClientsByUserId.get(targetUserId);
        if (handler != null && handler.isAlive()) {
            handler.sendMessage(message);
            return true;
        }
        return false;
    }

    /**
     * Gửi tin nhắn nhóm (Multicast) đến danh sách thành viên đang Online.
     */
    public void multicastToGroup(Set<String> memberUserIds, PulseMessage message, String senderUserId) {
        for (String memberId : memberUserIds) {
            // Không gửi lại cho chính người gửi nếu không cần thiết
            if (memberId.equals(senderUserId)) continue;

            ClientHandler handler = onlineClientsByUserId.get(memberId);
            if (handler != null && handler.isAlive()) {
                handler.sendMessage(message);
            }
        }
    }

    /**
     * Phát quảng bá (Broadcast) đến tất cả các Client đang trực tuyến, ngoại trừ người gửi.
     */
    public void broadcast(PulseMessage message, String excludeUserId) {
        for (Map.Entry<String, ClientHandler> entry : onlineClientsByUserId.entrySet()) {
            if (excludeUserId != null && entry.getKey().equals(excludeUserId)) {
                continue;
            }
            ClientHandler handler = entry.getValue();
            if (handler != null && handler.isAlive()) {
                handler.sendMessage(message);
            }
        }
    }
}
