package com.pulsedesk.server.udp;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class PulseUdpSecurityTest {

    @Test
    void testPresencePacketV2ValidRoundTripAndHmac() {
        UserPresenceRegistry registry = new UserPresenceRegistry();
        PresencePacket heartbeat = new PresencePacket(
                PresencePacket.TYPE_HEARTBEAT,
                1,
                System.currentTimeMillis(),
                "staff_vku_01",
                PresencePacket.STATUS_ONLINE,
                0L
        );

        byte[] bytes = heartbeat.toBytes();
        assertEquals(PresencePacket.PACKET_SIZE_V2, bytes.length);

        PresencePacket parsed = PresencePacket.fromBytes(bytes, bytes.length);
        assertEquals("staff_vku_01", parsed.userId());
        assertEquals(PresencePacket.TYPE_HEARTBEAT, parsed.packetType());
        assertTrue(registry.updatePresence(parsed));
        assertTrue(registry.isUserOnline("staff_vku_01"));
    }

    @Test
    void testPresencePacketRejectsTamperedOrSpoofedData() {
        PresencePacket heartbeat = new PresencePacket(
                PresencePacket.TYPE_HEARTBEAT,
                2,
                System.currentTimeMillis(),
                "staff_vku_02",
                PresencePacket.STATUS_ONLINE,
                0L
        );

        byte[] tampered = heartbeat.toBytes();
        tampered[18] = (byte) (tampered[18] ^ 0x55);
        assertThrows(SecurityException.class, () -> PresencePacket.fromBytes(tampered, tampered.length));

        byte[] garbage = "FAKE_SPOOFED_UDP".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> PresencePacket.fromBytes(garbage, garbage.length));
    }
}
