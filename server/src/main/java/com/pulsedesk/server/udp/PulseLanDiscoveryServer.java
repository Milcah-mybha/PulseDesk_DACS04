package com.pulsedesk.server.udp;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Máy chủ UDP phản hồi tự động tìm kiếm PulseDesk Server trong mạng LAN (mặc định cổng 8891).
 * Khi các máy khách gửi broadcast "PULSEDESK_DISCOVER_V1", máy chủ trả về địa chỉ & cổng dịch vụ
 * để máy khách tự kết nối mà không cần cấu hình IP thủ công.
 */
@Component
public class PulseLanDiscoveryServer {

    private static final Logger log = LoggerFactory.getLogger(PulseLanDiscoveryServer.class);

    public static final String DISCOVER_REQUEST = "PULSEDESK_DISCOVER_V1";
    public static final String DISCOVER_RESPONSE_PREFIX = "PULSEDESK_SERVER_V1|";

    @Value("${pulsedesk.discovery.enabled:true}")
    private boolean enabled;

    @Value("${pulsedesk.discovery.port:8891}")
    private int discoveryPort;

    @Value("${pulsedesk.discovery.server-name:PulseDesk-Server}")
    private String serverName;

    @Value("${server.port:8080}")
    private int httpPort;

    @Value("${pulsedesk.tcp-server.port:8888}")
    private int tcpPort;

    @Value("${pulsedesk.udp-server.port:8889}")
    private int udpPort;

    @Value("${pulsedesk.file-server.port:8890}")
    private int filePort;

    @Value("${pulsedesk.rmi.port:1099}")
    private int rmiPort;

    private volatile DatagramSocket socket;
    private volatile boolean running = false;
    private Thread listenerThread;

    public PulseLanDiscoveryServer() {
    }

    // Constructor tiện dụng cho unit test
    public PulseLanDiscoveryServer(
            boolean enabled,
            int discoveryPort,
            String serverName,
            int httpPort,
            int tcpPort,
            int udpPort,
            int filePort
    ) {
        this.enabled = enabled;
        this.discoveryPort = discoveryPort;
        this.serverName = serverName;
        this.httpPort = httpPort;
        this.tcpPort = tcpPort;
        this.udpPort = udpPort;
        this.filePort = filePort;
    }

    @PostConstruct
    public void start() {
        List<String> lanIps = getLocalLanIps();
        log.info("=============================================================");
        log.info("PulseDesk Server Network Info:");
        log.info("  - LAN IPv4      : {}", lanIps.isEmpty() ? "(không tìm thấy IP LAN)" : String.join(", ", lanIps));
        log.info("  - HTTP REST API : {}", httpPort);
        log.info("  - TCP Chat      : {}", tcpPort);
        log.info("  - UDP Presence  : {}", udpPort);
        log.info("  - TCP File      : {}", filePort);
        log.info("  - Java RMI-SSL  : {}", rmiPort);
        log.info("  - LAN Discovery : {} (UDP {})", enabled ? "BẬT" : "TẮT", discoveryPort);
        log.info("=============================================================");

        if (!enabled) {
            log.info("LAN auto-discovery responder đã tắt (chế độ embedded client).");
            return;
        }

        if (running) {
            return;
        }
        running = true;
        listenerThread = new Thread(this::listenLoop, "pulsedesk-lan-discovery");
        listenerThread.setDaemon(true);
        listenerThread.start();
    }

    // Lắng nghe gói UDP broadcast cổng 8891 trong mạng LAN để phản hồi IP và các cổng dịch vụ của Server
    private void listenLoop() {
        try {
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.setBroadcast(true);
            ds.bind(new InetSocketAddress(discoveryPort));
            this.socket = ds;
            log.info("📡 PulseDesk LAN Discovery Server đang lắng nghe UDP broadcast trên cổng {}", discoveryPort);

            byte[] buffer = new byte[512];
            while (running && !ds.isClosed()) {
                DatagramPacket requestPacket = new DatagramPacket(buffer, buffer.length);
                ds.receive(requestPacket);
                String payload = new String(
                        requestPacket.getData(),
                        requestPacket.getOffset(),
                        requestPacket.getLength(),
                        StandardCharsets.UTF_8
                ).trim();

                if (DISCOVER_REQUEST.equals(payload)) {
                    byte[] responseBytes = buildAnnouncePayload().getBytes(StandardCharsets.UTF_8);
                    DatagramPacket responsePacket = new DatagramPacket(
                            responseBytes,
                            responseBytes.length,
                            requestPacket.getAddress(),
                            requestPacket.getPort()
                    );
                    ds.send(responsePacket);
                    log.debug("Đã phản hồi LAN discovery cho {}:{}", requestPacket.getAddress().getHostAddress(), requestPacket.getPort());
                }
            }
        } catch (SocketException se) {
            if (running) {
                log.warn("Không thể bind/lắng nghe UDP LAN Discovery cổng {}: {}", discoveryPort, se.getMessage());
            }
        } catch (Exception e) {
            if (running) {
                log.warn("Lỗi vòng lặp UDP LAN Discovery: {}", e.getMessage());
            }
        }
    }

    public String buildAnnouncePayload() {
        String safeName = (serverName == null || serverName.isBlank())
                ? "PulseDesk-Server"
                : serverName.replace("|", " ").trim();
        return DISCOVER_RESPONSE_PREFIX
                + httpPort + "|"
                + tcpPort + "|"
                + udpPort + "|"
                + filePort + "|"
                + safeName;
    }

    public int getDiscoveryPort() {
        return discoveryPort;
    }

    public static List<String> getLocalLanIps() {
        List<String> ips = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return ips;
            for (NetworkInterface ni : Collections.list(interfaces)) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                for (InetAddress addr : Collections.list(addrs)) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        String host = addr.getHostAddress();
                        if (!ips.contains(host)) {
                            ips.add(host);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ips;
    }

    @PreDestroy
    public void stop() {
        running = false;
        DatagramSocket ds = this.socket;
        this.socket = null;
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
        if (listenerThread != null) {
            listenerThread.interrupt();
            listenerThread = null;
        }
    }
}
