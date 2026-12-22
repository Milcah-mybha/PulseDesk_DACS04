package com.pulsedesk.server.udp;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * UDP Socket Server xử lý gói tin Heartbeat & trạng thái Online/Offline thời gian thực (Cổng 8889):
 * - Không duy trì kết nối nặng (Connectionless), giảm thiểu tối đa tải mạng.
 * - Giải mã nhị phân siêu tốc 59 bytes, kiểm tra CRC32 Checksum.
 * - Trả gói ACK nhị phân xác nhận tính hợp lệ tức thời.
 */
@Component
public class PulseUdpPresenceServer {

    private static final Logger log = LoggerFactory.getLogger(PulseUdpPresenceServer.class);

    @Value("${pulsedesk.udp-server.port:8889}")
    private int port;

    private final UserPresenceRegistry presenceRegistry;
    private DatagramSocket udpSocket;
    private volatile boolean isRunning = false;

    private final ExecutorService udpWorkerPool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "pulsedesk-udp-worker");
        t.setDaemon(true);
        return t;
    });

    public PulseUdpPresenceServer(UserPresenceRegistry presenceRegistry) {
        this.presenceRegistry = presenceRegistry;
    }

    @PostConstruct
    public void startUdpServer() {
        Thread serverThread = new Thread(this::listenUdpPackets, "pulsedesk-udp-listener");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    // Mở socket UDP cổng 8889 nhận gói nhịp tim và đẩy sang worker pool để không nghẽn vòng lặp
    private void listenUdpPackets() {
        try {
            udpSocket = new DatagramSocket(port);
            isRunning = true;
            log.info("⚡ PulseDesk Fast UDP Presence Server started on PORT: {}", port);
            log.info("   - Packet Protocol: Binary 91-Bytes (CRC32 + HMAC-SHA256 Token)");
            log.info("   - Defense Feature: Anti-Spoofing, Identity Integrity & Replay Guard");

            byte[] receiveBuffer = new byte[128];

            while (isRunning && !udpSocket.isClosed()) {
                DatagramPacket packet = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                udpSocket.receive(packet);

                byte[] packetData = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), 0, packetData, 0, packet.getLength());

                // Giao việc giải mã và xử lý cho Worker Pool để không nghẽn vòng lặp receive
                udpWorkerPool.submit(() -> handleIncomingPacket(packetData, packet));
            }
        } catch (SocketException e) {
            if (isRunning) {
                log.error("Lỗi UDP Socket: {}", e.getMessage());
            }
        } catch (Exception e) {
            log.error("Lỗi lắng nghe UDP: {}", e.getMessage(), e);
        }
    }

    // Giải mã gói UDP 91 bytes, kiểm tra chống phát lại theo sequenceNumber rồi cập nhật trạng thái Online và gửi ACK
    private void handleIncomingPacket(byte[] data, DatagramPacket rawPacket) {
        try {
            PresencePacket presencePacket = PresencePacket.fromBytes(data, data.length);
            boolean updated = presenceRegistry.updatePresence(presencePacket);

            if (updated) {
                // Trả lời lại gói tin ACK cho client
                PresencePacket ackPacket = new PresencePacket(
                        PresencePacket.TYPE_ACK,
                        presencePacket.sequenceNumber(),
                        System.currentTimeMillis(),
                        presencePacket.userId(),
                        presencePacket.status(),
                        0L
                );
                byte[] ackBytes = ackPacket.toBytes();
                DatagramPacket responsePacket = new DatagramPacket(
                        ackBytes,
                        ackBytes.length,
                        rawPacket.getAddress(),
                        rawPacket.getPort()
                );
                udpSocket.send(responsePacket);
            }
        } catch (SecurityException secEx) {
            log.warn("🛡️ Từ chối gói tin UDP không hợp lệ từ {}:{}: {}", rawPacket.getAddress(), rawPacket.getPort(), secEx.getMessage());
        } catch (Exception ex) {
            log.debug("Lỗi xử lý gói tin UDP: {}", ex.getMessage());
        }
    }

    @PreDestroy
    public void stopUdpServer() {
        isRunning = false;
        if (udpSocket != null && !udpSocket.isClosed()) {
            udpSocket.close();
        }
        udpWorkerPool.shutdown();
        log.info("PulseDesk UDP Presence Server đã dừng an toàn.");
    }
}
