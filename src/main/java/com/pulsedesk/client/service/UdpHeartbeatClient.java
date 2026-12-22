package com.pulsedesk.client.service;

import com.pulsedesk.client.model.ServerEndpoint;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/**
 * UDP Heartbeat Client gửi gói tin hiện diện nhị phân 91 bytes (CRC32 + HMAC-SHA256) mỗi 5 giây tới cổng 8889.
 */
public class UdpHeartbeatClient {

    private static final int PACKET_SIZE_V2 = 91;
    private static final byte[] MAGIC = {'P', 'D', 'S', 'K'};
    private static final byte VERSION_V2 = 0x02;
    private static final byte TYPE_HEARTBEAT = 0x01;
    private static final byte STATUS_ONLINE = 0x01;
    private static final byte[] UDP_SECRET = "PulseDesk-Secure-UDP-Key-2026!".getBytes(StandardCharsets.UTF_8);

    private final AtomicInteger sequence = new AtomicInteger(1);
    private volatile boolean running = false;
    private Thread worker;

    public synchronized void start(String userId) {
        if (running) return;
        running = true;
        worker = new Thread(() -> runLoop(userId == null ? "anon" : userId), "pulsedesk-udp-heartbeat");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    private void runLoop(String userId) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(2500);
            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    ServerEndpoint ep = ServerEndpointConfig.getCurrent();
                    InetAddress addr = InetAddress.getByName(ep.host());
                    byte[] payload = buildPacket(TYPE_HEARTBEAT, sequence.getAndIncrement(), userId, STATUS_ONLINE);
                    socket.send(new DatagramPacket(payload, payload.length, addr, ep.udpPort()));

                    byte[] recvBuf = new byte[128];
                    DatagramPacket ack = new DatagramPacket(recvBuf, recvBuf.length);
                    socket.receive(ack);
                    verifyAck(ack.getData(), ack.getLength());
                } catch (Exception ignored) {
                }
                try {
                    Thread.sleep(5000L);
                } catch (InterruptedException e) {
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            running = false;
        }
    }

    // Đóng gói bản tin nhịp tim UDP 91 bytes gồm header, CRC32 kiểm lỗi và chữ ký HMAC-SHA256
    private byte[] buildPacket(byte type, int seq, String userId, byte status) throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(PACKET_SIZE_V2);
        buf.put(MAGIC);
        buf.put(VERSION_V2);
        buf.put(type);
        buf.putInt(seq);
        buf.putLong(System.currentTimeMillis());

        byte[] userBytes = userId.getBytes(StandardCharsets.UTF_8);
        byte[] padded = new byte[32];
        System.arraycopy(userBytes, 0, padded, 0, Math.min(userBytes.length, 32));
        buf.put(padded);
        buf.put(status);

        CRC32 crc = new CRC32();
        crc.update(buf.array(), 0, 51);
        buf.putLong(crc.getValue());

        byte[] hmac = computeHmac(buf.array(), 0, 59);
        buf.put(hmac);
        return buf.array();
    }

    // Xác thực gói ACK trả về từ Server bằng cách kiểm tra lại magic bytes, CRC32 và chữ ký HMAC-SHA256
    private boolean verifyAck(byte[] data, int length) {
        try {
            if (length < PACKET_SIZE_V2) return false;
            ByteBuffer buf = ByteBuffer.wrap(data, 0, length);
            byte[] magic = new byte[4];
            buf.get(magic);
            if (!Arrays.equals(magic, MAGIC)) return false;
            if (buf.get() != VERSION_V2) return false;

            CRC32 crc = new CRC32();
            crc.update(data, 0, 51);
            buf.position(51);
            if (buf.getLong() != crc.getValue()) return false;

            byte[] recvHmac = new byte[32];
            buf.get(recvHmac);
            return MessageDigest.isEqual(recvHmac, computeHmac(data, 0, 59));
        } catch (Exception ignored) {
            return false;
        }
    }

    private byte[] computeHmac(byte[] data, int offset, int length) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(UDP_SECRET, "HmacSHA256"));
        mac.update(data, offset, length);
        return mac.doFinal();
    }
}
