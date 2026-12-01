package com.pulsedesk.server.udp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý trạng thái hiện diện (Presence State) của toàn bộ người dùng trong hệ thống:
 * - Lưu vết thời gian Heartbeat cuối cùng.
 * - Kiểm tra số thứ tự tuần tự (Sequence Number) chống replay UDP packet.
 * - Tự động phát hiện mất kết nối (timeout > 15s) và chuyển trạng thái thành OFFLINE.
 */
@Component
public class UserPresenceRegistry {

    private static final Logger log = LoggerFactory.getLogger(UserPresenceRegistry.class);
    private static final long HEARTBEAT_TIMEOUT_SECONDS = 15;

    public record PresenceInfo(
            String userId,
            byte status,
            int lastSequence,
            Instant lastHeartbeat
    ) {
        public boolean isExpired() {
            return Instant.now().isAfter(lastHeartbeat.plusSeconds(HEARTBEAT_TIMEOUT_SECONDS));
        }

        public String getStatusDescription() {
            return switch (status) {
                case PresencePacket.STATUS_ONLINE -> "ONLINE";
                case PresencePacket.STATUS_AWAY -> "AWAY";
                case PresencePacket.STATUS_BUSY -> "BUSY";
                default -> "OFFLINE";
            };
        }
    }

    private final Map<String, PresenceInfo> presenceMap = new ConcurrentHashMap<>();

    /**
     * Cập nhật gói Heartbeat / Status mới nhận được từ UDP socket.
     */
    public boolean updatePresence(PresencePacket packet) {
        String userId = packet.userId();
        if (userId == null || userId.isBlank()) return false;

        PresenceInfo current = presenceMap.get(userId);

        // Kiểm tra chống Replay Attack gói tin UDP (Sequence Number phải tịnh tiến)
        if (current != null && packet.sequenceNumber() <= current.lastSequence()) {
            log.warn("⚠️ Bỏ qua gói tin UDP cũ hoặc bị lặp (Replay/Out-of-order) từ [{}]: Seq nhận {}, Seq hiện tại {}",
                    userId, packet.sequenceNumber(), current.lastSequence());
            return false;
        }

        PresenceInfo updated = new PresenceInfo(
                userId,
                packet.status(),
                packet.sequenceNumber(),
                Instant.ofEpochMilli(packet.timestamp())
        );
        presenceMap.put(userId, updated);
        log.debug("Cập nhật trạng thái UDP: User [{}] -> {} (Seq: {})", userId, updated.getStatusDescription(), packet.sequenceNumber());
        return true;
    }

    public boolean isUserOnline(String userId) {
        PresenceInfo info = presenceMap.get(userId);
        return info != null && !info.isExpired() && info.status() != PresencePacket.STATUS_OFFLINE;
    }

    public Map<String, PresenceInfo> getAllPresence() {
        return presenceMap;
    }
}
