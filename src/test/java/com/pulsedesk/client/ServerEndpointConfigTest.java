package com.pulsedesk.client;

import com.pulsedesk.client.model.EndpointSource;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.service.ServerEndpointConfig;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ServerEndpointConfigTest {

    @Test
    void normalizesHostsAndUrlsCorrectly() {
        var url = ServerEndpointConfig.normalizeHost("http://192.168.1.50:9090/api/health");
        assertEquals("192.168.1.50", url.host());
        assertEquals(9090, url.port());

        var bare = ServerEndpointConfig.normalizeHost("10.0.0.8");
        assertEquals("10.0.0.8", bare.host());
        assertNull(bare.port());

        var ipv6 = ServerEndpointConfig.normalizeHost("[::1]:8081");
        assertEquals("::1", ipv6.host());
        assertEquals(8081, ipv6.port());
    }

    @Test
    void parsesValidDiscoveryResponseAndRejectsMalformed() {
        ServerEndpoint ep = ServerEndpointConfig.parseDiscoveryResponse(
                "PULSEDESK_SERVER_V1|8080|8888|8889|8890|PulseDesk-Lab",
                "192.168.2.100"
        );
        assertNotNull(ep);
        assertEquals("192.168.2.100", ep.host());
        assertEquals(8080, ep.httpPort());
        assertEquals(8888, ep.tcpPort());
        assertEquals(8889, ep.udpPort());
        assertEquals(8890, ep.filePort());
        assertEquals("PulseDesk-Lab", ep.serverName());
        assertEquals(EndpointSource.LAN_DISCOVERY, ep.source());

        assertNull(ServerEndpointConfig.parseDiscoveryResponse("INVALID|1|2", "192.168.2.100"));
        assertNull(ServerEndpointConfig.parseDiscoveryResponse("PULSEDESK_SERVER_V1|abc|8888|8889|8890", "192.168.2.100"));
    }

    @Test
    void discoversLoopbackUdpResponder() throws Exception {
        AtomicBoolean running = new AtomicBoolean(true);
        try (DatagramSocket responder = new DatagramSocket(0)) {
            responder.setSoTimeout(250);
            int port = responder.getLocalPort();
            Thread t = new Thread(() -> {
                byte[] buf = new byte[256];
                while (running.get()) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        responder.receive(pkt);
                        String req = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8).trim();
                        if (ServerEndpointConfig.DISCOVER_REQUEST.equals(req)) {
                            byte[] resp = "PULSEDESK_SERVER_V1|18080|18888|18889|18890|Loopback-Server"
                                    .getBytes(StandardCharsets.UTF_8);
                            responder.send(new DatagramPacket(resp, resp.length, pkt.getAddress(), pkt.getPort()));
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();

            ServerEndpoint found = ServerEndpointConfig.discoverLanServer(port, 1200L, false);
            assertNotNull(found);
            assertEquals("127.0.0.1", found.host());
            assertEquals(18080, found.httpPort());
            assertEquals("Loopback-Server", found.serverName());
        } finally {
            running.set(false);
        }
    }
}
