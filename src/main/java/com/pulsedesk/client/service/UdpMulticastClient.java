package com.pulsedesk.client.service;

import org.json.JSONObject;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Client lắng nghe thông báo LAN theo nhóm UDP Multicast (IP lớp D 239.255.10.1-3, cổng mặc định 8892).
 * - CUSTOMER tham gia nhóm ALL (239.255.10.1)
 * - STAFF    tham gia nhóm ALL + STAFF (239.255.10.1, 239.255.10.2)
 * - ADMIN    tham gia tất cả nhóm ALL + STAFF + ADMIN
 * Xác thực gói tin bằng HMAC-SHA256 trước khi hiển thị cảnh báo lên giao diện.
 */
public class UdpMulticastClient {

    public static final String GROUP_ALL = "239.255.10.1";
    public static final String GROUP_STAFF = "239.255.10.2";
    public static final String GROUP_ADMIN = "239.255.10.3";
    public static final int DEFAULT_MULTICAST_PORT = 8892;
    private static final String DEFAULT_SECRET = "PulseDesk-Multicast-Key-2026!";

    public record MulticastAnnouncementItem(
            String id,
            String channel,
            String groupAddress,
            int port,
            String priority,
            String title,
            String message,
            String senderName,
            String senderRole,
            long timestamp
    ) {
    }

    private final List<Consumer<MulticastAnnouncementItem>> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> seenIds = new LinkedHashSet<>();
    private volatile boolean running = false;
    private volatile MulticastSocket socket;
    private Thread worker;

    public void addListener(Consumer<MulticastAnnouncementItem> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(Consumer<MulticastAnnouncementItem> listener) {
        listeners.remove(listener);
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start(String role) {
        stop();
        running = true;
        String effectiveRole = role == null ? "CUSTOMER" : role.trim().toUpperCase(Locale.ROOT);
        worker = new Thread(() -> listenLoop(effectiveRole, resolvePort(), resolveSecret()), "pulsedesk-udp-multicast");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        running = false;
        MulticastSocket s = this.socket;
        this.socket = null;
        if (s != null && !s.isClosed()) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    public static List<String> groupsForRole(String role) {
        String r = role == null ? "CUSTOMER" : role.trim().toUpperCase(Locale.ROOT);
        if ("ADMIN".equals(r)) {
            return List.of(GROUP_ALL, GROUP_STAFF, GROUP_ADMIN);
        }
        if ("STAFF".equals(r)) {
            return List.of(GROUP_ALL, GROUP_STAFF);
        }
        return List.of(GROUP_ALL);
    }

    public static boolean isAllowedForRole(String channel, String groupAddress, String role) {
        if (groupAddress != null && !groupAddress.isBlank()) {
            List<String> allowedGroups = groupsForRole(role);
            if (!allowedGroups.contains(groupAddress.trim())) {
                return false;
            }
        }
        String r = role == null ? "CUSTOMER" : role.trim().toUpperCase(Locale.ROOT);
        String ch = channel == null ? "" : channel.trim().toUpperCase(Locale.ROOT);
        if ("ADMIN".equals(r)) {
            return true;
        }
        if ("STAFF".equals(r)) {
            return "ALL".equals(ch) || "STAFF".equals(ch);
        }
        return "ALL".equals(ch);
    }

    public static int resolvePort() {
        String raw = System.getProperty("pulsedesk.multicast.port");
        if (raw == null || raw.isBlank()) {
            raw = System.getenv("PULSEDESK_MULTICAST_PORT");
        }
        if (raw != null && !raw.isBlank()) {
            try {
                int p = Integer.parseInt(raw.trim());
                if (p >= 1 && p <= 65535) return p;
            } catch (NumberFormatException ignored) {
            }
        }
        return DEFAULT_MULTICAST_PORT;
    }

    public static String resolveSecret() {
        String raw = System.getProperty("pulsedesk.multicast.secret");
        if (raw == null || raw.isBlank()) {
            raw = System.getenv("PULSEDESK_MULTICAST_SECRET");
        }
        return (raw == null || raw.isBlank()) ? DEFAULT_SECRET : raw.trim();
    }

    private void listenLoop(String role, int port, String secret) {
        List<String> groups = groupsForRole(role);
        try (MulticastSocket ms = new MulticastSocket(null)) {
            ms.setReuseAddress(true);
            ms.bind(new InetSocketAddress(port));
            ms.setSoTimeout(1500);
            this.socket = ms;

            joinGroups(ms, groups, port);

            byte[] buf = new byte[2048];
            while (running && !Thread.currentThread().isInterrupted() && !ms.isClosed()) {
                try {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    ms.receive(packet);
                    String jsonText = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8).trim();
                    MulticastAnnouncementItem item = parseAndVerify(jsonText, secret);
                    if (item != null && isAllowedForRole(item.channel(), item.groupAddress(), role) && markSeen(item.id())) {
                        for (Consumer<MulticastAnnouncementItem> listener : listeners) {
                            try {
                                listener.accept(item);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                } catch (SocketTimeoutException ignored) {
                } catch (Exception e) {
                    if (!running || ms.isClosed()) break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            this.socket = null;
            running = false;
        }
    }

    private static void joinGroups(MulticastSocket ms, List<String> groups, int port) {
        List<NetworkInterface> ipv4Nics = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            if (nics != null) {
                for (NetworkInterface ni : Collections.list(nics)) {
                    try {
                        if (ni.isUp() && ni.supportsMulticast() && hasIpv4(ni)) {
                            ipv4Nics.add(ni);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        for (String groupIp : groups) {
            boolean joinedAny = false;
            try {
                InetAddress addr = InetAddress.getByName(groupIp);
                for (NetworkInterface ni : ipv4Nics) {
                    try {
                        ms.joinGroup(new InetSocketAddress(addr, port), ni);
                        joinedAny = true;
                    } catch (Exception ignored) {
                    }
                }
                if (!joinedAny) {
                    ms.joinGroup(addr);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean hasIpv4(NetworkInterface ni) {
        Enumeration<InetAddress> addrs = ni.getInetAddresses();
        while (addrs.hasMoreElements()) {
            if (addrs.nextElement() instanceof Inet4Address) return true;
        }
        return false;
    }

    public static MulticastAnnouncementItem parseAndVerify(String rawJson, String secret) {
        if (rawJson == null || rawJson.isBlank()) return null;
        try {
            JSONObject obj = new JSONObject(rawJson);
            if (!"PULSEDESK_MULTICAST_V1".equals(obj.optString("type", ""))) {
                return null;
            }
            String id = obj.optString("id", "");
            String channel = obj.optString("channel", "");
            String groupAddress = obj.optString("groupAddress", "");
            int port = obj.optInt("port", DEFAULT_MULTICAST_PORT);
            String priority = obj.optString("priority", "INFO");
            String title = obj.optString("title", "");
            String message = obj.optString("message", "");
            String senderName = obj.optString("senderName", "");
            String senderRole = obj.optString("senderRole", "");
            long timestamp = obj.optLong("timestamp", 0L);
            String hmac = obj.optString("hmac", "");

            if (id.isBlank() || title.isBlank() || hmac.isBlank()) {
                return null;
            }
            String canonical = "v1|" + id + "|" + channel + "|" + groupAddress + "|" + priority
                    + "|" + title + "|" + message + "|" + senderName + "|" + senderRole + "|" + timestamp;
            String computed = computeHmacSha256(canonical, secret);
            if (!MessageDigest.isEqual(computed.getBytes(StandardCharsets.UTF_8), hmac.getBytes(StandardCharsets.UTF_8))) {
                return null;
            }
            return new MulticastAnnouncementItem(id, channel, groupAddress, port, priority, title, message, senderName, senderRole, timestamp);
        } catch (Exception e) {
            return null;
        }
    }

    private static String computeHmacSha256(String data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private synchronized boolean markSeen(String id) {
        if (id == null || id.isBlank()) return false;
        if (seenIds.contains(id)) return false;
        seenIds.add(id);
        if (seenIds.size() > 128) {
            Iterator<String> it = seenIds.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        return true;
    }
}
