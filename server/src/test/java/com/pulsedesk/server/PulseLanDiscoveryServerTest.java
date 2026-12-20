package com.pulsedesk.server;

import com.pulsedesk.server.udp.PulseLanDiscoveryServer;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PulseLanDiscoveryServerTest {

    @Test
    void buildAnnouncePayloadIncludesAllServicePorts() {
        PulseLanDiscoveryServer server = new PulseLanDiscoveryServer(
                true, 18891, "PulseDesk|Main", 8080, 8888, 8889, 8890
        );
        assertEquals(
                "PULSEDESK_SERVER_V1|8080|8888|8889|8890|PulseDesk Main",
                server.buildAnnouncePayload()
        );
    }

    @Test
    void respondsToDiscoveryRequestOverUdp() throws Exception {
        int testPort = 18892;
        PulseLanDiscoveryServer server = new PulseLanDiscoveryServer(
                true, testPort, "PulseDesk-Test", 18080, 18888, 18889, 18890
        );
        server.start();
        // Đợi ngắn cho socket bind xong trên daemon thread
        Thread.sleep(200);

        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(2000);
            byte[] req = PulseLanDiscoveryServer.DISCOVER_REQUEST.getBytes(StandardCharsets.UTF_8);
            client.send(new DatagramPacket(req, req.length, InetAddress.getByName("127.0.0.1"), testPort));

            byte[] buf = new byte[512];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            client.receive(resp);

            String text = new String(resp.getData(), resp.getOffset(), resp.getLength(), StandardCharsets.UTF_8);
            assertTrue(text.startsWith(PulseLanDiscoveryServer.DISCOVER_RESPONSE_PREFIX));
            assertEquals("PULSEDESK_SERVER_V1|18080|18888|18889|18890|PulseDesk-Test", text);
        } finally {
            server.stop();
        }
    }
}
