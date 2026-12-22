package com.pulsedesk.server.udp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Dịch vụ phát thông báo nội bộ & khẩn cấp qua UDP Multicast (IP lớp D: 239.255.10.1 - 239.255.10.3, cổng 8892).
 * - ALL   -> 239.255.10.1 (Toàn doanh nghiệp: Khách hàng, CSKH, Quản trị)
 * - STAFF -> 239.255.10.2 (Đội ngũ CSKH & Quản trị)
 * - ADMIN -> 239.255.10.3 (Riêng Quản trị viên)
 * Mỗi gói tin đều ký HMAC-SHA256 chống giả mạo trong mạng LAN.
 */
@Component
public class PulseMulticastAnnouncementService {

    private static final Logger log = LoggerFactory.getLogger(PulseMulticastAnnouncementService.class);

    public static final String GROUP_ALL = "239.255.10.1";
    public static final String GROUP_STAFF = "239.255.10.2";
    public static final String GROUP_ADMIN = "239.255.10.3";
    public static final int MAX_PACKET_BYTES = 1350;
    private static final int MAX_HISTORY = 50;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Deque<MulticastAnnouncement> history = new ArrayDeque<>();

    @Value("${pulsedesk.multicast.enabled:true}")
    private boolean enabled = true;

    @Value("${pulsedesk.multicast.port:8892}")
    private int port = 8892;

    @Value("${pulsedesk.multicast.ttl:2}")
    private int ttl = 2;

    @Value("${pulsedesk.multicast.secret:PulseDesk-Multicast-Key-2026!}")
    private String secret = "PulseDesk-Multicast-Key-2026!";

    @Autowired
    public PulseMulticastAnnouncementService() {
    }

    public PulseMulticastAnnouncementService(boolean enabled, int port, int ttl, String secret) {
        this.enabled = enabled;
        this.port = port;
        this.ttl = ttl;
        this.secret = (secret == null || secret.isBlank()) ? "PulseDesk-Multicast-Key-2026!" : secret;
    }

    public record MulticastAnnouncement(
            String id,
            String channel,
            String groupAddress,
            int port,
            String priority,
            String title,
            String message,
            String senderName,
            String senderRole,
            long timestamp,
            String hmac,
            int packetBytes
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("channel", channel);
            map.put("groupAddress", groupAddress);
            map.put("port", port);
            map.put("priority", priority);
            map.put("title", title);
            map.put("message", message);
            map.put("senderName", senderName);
            map.put("senderRole", senderRole);
            map.put("timestamp", timestamp);
            map.put("hmac", hmac);
            map.put("packetBytes", packetBytes);
            return map;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getPort() {
        return port;
    }

    public Map<String, String> getMulticastGroupsMap() {
        Map<String, String> groups = new LinkedHashMap<>();
        groups.put("ALL", GROUP_ALL);
        groups.put("STAFF", GROUP_STAFF);
        groups.put("ADMIN", GROUP_ADMIN);
        return groups;
    }

    public static String normalizeChannel(String rawChannel) {
        if (rawChannel == null || rawChannel.isBlank()) return "ALL";
        String upper = rawChannel.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "STAFF", "CSKH" -> "STAFF";
            case "ADMIN", "QUAN_TRI" -> "ADMIN";
            default -> "ALL";
        };
    }

    public static String resolveGroupAddress(String channel) {
        return switch (normalizeChannel(channel)) {
            case "STAFF" -> GROUP_STAFF;
            case "ADMIN" -> GROUP_ADMIN;
            default -> GROUP_ALL;
        };
    }

    public static String normalizePriority(String rawPriority) {
        if (rawPriority == null || rawPriority.isBlank()) return "INFO";
        String upper = rawPriority.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "WARNING", "WARN" -> "WARNING";
            case "URGENT", "CRITICAL", "HIGH" -> "URGENT";
            default -> "INFO";
        };
    }

    public static String buildCanonicalInput(
            String id,
            String channel,
            String groupAddress,
            String priority,
            String title,
            String message,
            String senderName,
            String senderRole,
            long timestamp
    ) {
        return "v1|" + safe(id)
                + "|" + safe(channel)
                + "|" + safe(groupAddress)
                + "|" + safe(priority)
                + "|" + safe(title)
                + "|" + safe(message)
                + "|" + safe(senderName)
                + "|" + safe(senderRole)
                + "|" + timestamp;
    }

    public static boolean verifyHmac(String canonical, String expectedHmac, String secretKey) {
        if (canonical == null || expectedHmac == null || expectedHmac.isBlank() || secretKey == null) {
            return false;
        }
        String computed = SecurityCryptoUtils.computeHmacSha256(canonical, secretKey);
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.UTF_8),
                expectedHmac.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    // Đẩy thông báo tổ chức tới nhóm UDP Multicast (cổng 8892) kèm chữ ký HMAC và lưu lịch sử trên Server
    public MulticastAnnouncement sendAnnouncement(
            String rawChannel,
            String rawPriority,
            String rawTitle,
            String rawMessage,
            String rawSenderName,
            String rawSenderRole
    ) {
        String channel = normalizeChannel(rawChannel);
        String groupAddress = resolveGroupAddress(channel);
        String priority = normalizePriority(rawPriority);
        String title = truncateChars(safe(rawTitle).replaceAll("\\s+", " ").trim(), 140);
        String message = truncateChars(safe(rawMessage).replaceAll("\\s+", " ").trim(), 600);
        String senderName = truncateChars(safe(rawSenderName).isBlank() ? "Hệ thống" : safe(rawSenderName).trim(), 60);
        String senderRole = safe(rawSenderRole).isBlank() ? "ADMIN" : safe(rawSenderRole).trim().toUpperCase(Locale.ROOT);
        String id = "mc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long timestamp = System.currentTimeMillis();

        byte[] payloadBytes = new byte[0];
        String hmac = "";
        int guard = 0;
        while (guard++ < 10) {
            String canonical = buildCanonicalInput(id, channel, groupAddress, priority, title, message, senderName, senderRole, timestamp);
            hmac = SecurityCryptoUtils.computeHmacSha256(canonical, secret);

            Map<String, Object> packet = new LinkedHashMap<>();
            packet.put("type", "PULSEDESK_MULTICAST_V1");
            packet.put("id", id);
            packet.put("channel", channel);
            packet.put("groupAddress", groupAddress);
            packet.put("port", port);
            packet.put("priority", priority);
            packet.put("title", title);
            packet.put("message", message);
            packet.put("senderName", senderName);
            packet.put("senderRole", senderRole);
            packet.put("timestamp", timestamp);
            packet.put("hmac", hmac);

            payloadBytes = serializeQuietly(packet);
            if (payloadBytes.length <= MAX_PACKET_BYTES || message.length() <= 20) {
                break;
            }
            message = truncateChars(message, Math.max(20, message.length() - 80));
        }

        if (enabled && payloadBytes.length > 0) {
            dispatchMulticastDatagram(groupAddress, payloadBytes);
        }

        MulticastAnnouncement announcement = new MulticastAnnouncement(
                id, channel, groupAddress, port, priority, title, message,
                senderName, senderRole, timestamp, hmac, payloadBytes.length
        );
        synchronized (history) {
            history.addFirst(announcement);
            while (history.size() > MAX_HISTORY) {
                history.removeLast();
            }
        }
        return announcement;
    }

    public List<MulticastAnnouncement> getRecentAnnouncements(UserRole role, int limit) {
        int max = Math.max(1, Math.min(limit, MAX_HISTORY));
        List<MulticastAnnouncement> snapshot;
        synchronized (history) {
            snapshot = new ArrayList<>(history);
        }
        List<MulticastAnnouncement> out = new ArrayList<>();
        for (MulticastAnnouncement item : snapshot) {
            if (isChannelVisibleToRole(item.channel(), role)) {
                out.add(item);
                if (out.size() >= max) break;
            }
        }
        return out;
    }

    public static boolean isChannelVisibleToRole(String channel, UserRole role) {
        String norm = normalizeChannel(channel);
        if (role == null || role == UserRole.CUSTOMER) {
            return "ALL".equals(norm);
        }
        if (role == UserRole.STAFF) {
            return "ALL".equals(norm) || "STAFF".equals(norm);
        }
        return true; // ADMIN sees ALL, STAFF, ADMIN
    }

    private void dispatchMulticastDatagram(String groupAddress, byte[] payloadBytes) {
        try {
            InetAddress group = InetAddress.getByName(groupAddress);
            int safeTtl = Math.max(1, Math.min(ttl, 32));
            try (MulticastSocket socket = new MulticastSocket()) {
                socket.setTimeToLive(safeTtl);
                DatagramPacket packet = new DatagramPacket(payloadBytes, payloadBytes.length, group, port);
                boolean sentAnyNic = false;

                Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
                if (nics != null) {
                    for (NetworkInterface ni : Collections.list(nics)) {
                        try {
                            if (!ni.isUp() || !ni.supportsMulticast()) continue;
                            if (!hasIpv4Address(ni)) continue;
                            socket.setNetworkInterface(ni);
                            socket.send(packet);
                            sentAnyNic = true;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (!sentAnyNic) {
                    socket.send(packet);
                }
                log.info("📢 Đã phát UDP Multicast [{}] ({} bytes) tới {}:{}", groupAddress, payloadBytes.length, groupAddress, port);
            }
        } catch (Exception ex) {
            log.warn("Không thể phát gói tin UDP Multicast tới {}:{}: {}", groupAddress, port, ex.getMessage());
        }
    }

    private static boolean hasIpv4Address(NetworkInterface ni) {
        Enumeration<InetAddress> addrs = ni.getInetAddresses();
        while (addrs.hasMoreElements()) {
            if (addrs.nextElement() instanceof Inet4Address) {
                return true;
            }
        }
        return false;
    }

    private byte[] serializeQuietly(Map<String, Object> packet) {
        try {
            return objectMapper.writeValueAsBytes(packet);
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String truncateChars(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        return text.substring(0, Math.max(0, maxChars - 3)) + "...";
    }
}
