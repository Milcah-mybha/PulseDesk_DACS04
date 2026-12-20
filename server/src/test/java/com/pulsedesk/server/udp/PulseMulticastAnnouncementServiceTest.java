package com.pulsedesk.server.udp;

import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PulseMulticastAnnouncementServiceTest {

    @Test
    void signsHmacCapsPacketSizeAndFiltersByRoleVisibility() {
        PulseMulticastAnnouncementService svc = new PulseMulticastAnnouncementService(false, 8892, 2, "TestSecretKey!");

        String longMsg = "Thông báo bảo trì hệ thống thanh toán và kiểm tra kết nối mạng LAN. ".repeat(30);
        var mcAll = svc.sendAnnouncement("ALL", "URGENT", "Bảo trì khẩn", longMsg, "Admin Leo", "ADMIN");
        var mcStaff = svc.sendAnnouncement("STAFF", "WARNING", "Đổi ca trực", "Ca chiều bắt đầu lúc 13:30", "Staff A", "STAFF");
        var mcAdmin = svc.sendAnnouncement("ADMIN", "INFO", "Audit nội bộ", "Kiểm tra log bảo mật", "Admin Leo", "ADMIN");

        assertEquals(PulseMulticastAnnouncementService.GROUP_ALL, mcAll.groupAddress());
        assertEquals(PulseMulticastAnnouncementService.GROUP_STAFF, mcStaff.groupAddress());
        assertEquals(PulseMulticastAnnouncementService.GROUP_ADMIN, mcAdmin.groupAddress());
        assertTrue(mcAll.packetBytes() <= PulseMulticastAnnouncementService.MAX_PACKET_BYTES,
                "Packet size must stay below MTU guard: " + mcAll.packetBytes());

        String canonical = PulseMulticastAnnouncementService.buildCanonicalInput(
                mcStaff.id(), mcStaff.channel(), mcStaff.groupAddress(), mcStaff.priority(),
                mcStaff.title(), mcStaff.message(), mcStaff.senderName(), mcStaff.senderRole(), mcStaff.timestamp()
        );
        assertTrue(PulseMulticastAnnouncementService.verifyHmac(canonical, mcStaff.hmac(), "TestSecretKey!"));
        assertFalse(PulseMulticastAnnouncementService.verifyHmac(canonical + "tamper", mcStaff.hmac(), "TestSecretKey!"));
        assertFalse(PulseMulticastAnnouncementService.verifyHmac(canonical, mcStaff.hmac(), "WrongSecret"));

        assertEquals(1, svc.getRecentAnnouncements(UserRole.CUSTOMER, 20).size());
        assertEquals(2, svc.getRecentAnnouncements(UserRole.STAFF, 20).size());
        assertEquals(3, svc.getRecentAnnouncements(UserRole.ADMIN, 20).size());
    }

    @Test
    void enforcesRbacOnMulticastApiEndpoints() throws Exception {
        PulseMulticastAnnouncementService svc = new PulseMulticastAnnouncementService(false, 8892, 2, "ApiSecret!");
        PulseDeskApiController controller = new PulseDeskApiController(
                mock(DatabaseService.class),
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                mock(KnowledgeBaseRepository.class),
                mock(SecureAiRagEngine.class),
                new SupportShiftAndLockService(),
                mock(PulseTcpSocketServer.class)
        );
        controller.setMulticastService(svc);

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        String custToken = controller.getApiSessionManager().issueSession("c1", "c1@gmail.com", "c1", "Khách", UserRole.CUSTOMER).token();
        String staffToken = controller.getApiSessionManager().issueSession("s1", "s1@pulsedesk.vn", "s1", "Nhân viên", UserRole.STAFF).token();
        String adminToken = controller.getApiSessionManager().issueSession("a1", "a1@pulsedesk.vn", "a1", "Quản trị", UserRole.ADMIN).token();

        // Customer cannot announce
        mockMvc.perform(post("/api/multicast/announce")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"ALL\",\"title\":\"Hi\",\"message\":\"Body\"}"))
                .andExpect(status().isForbidden());

        // Staff cannot announce to ALL or ADMIN
        mockMvc.perform(post("/api/multicast/announce")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"ALL\",\"title\":\"Hi\",\"message\":\"Body\"}"))
                .andExpect(status().isForbidden());

        // Staff CAN announce to STAFF channel
        mockMvc.perform(post("/api/multicast/announce")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"STAFF\",\"priority\":\"WARNING\",\"title\":\"Ca trực\",\"message\":\"Cần hỗ trợ ticket #102\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.announcement.groupAddress").value(PulseMulticastAnnouncementService.GROUP_STAFF));

        // Admin can announce to ALL
        mockMvc.perform(post("/api/multicast/announce")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"ALL\",\"priority\":\"URGENT\",\"title\":\"Bảo trì\",\"message\":\"Hệ thống cập nhật lúc 23:00\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.announcement.groupAddress").value(PulseMulticastAnnouncementService.GROUP_ALL));

        // Role-filtered listing
        mockMvc.perform(get("/api/multicast/announcements").header("Authorization", "Bearer " + custToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));

        mockMvc.perform(get("/api/multicast/announcements").header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void sendsAndReceivesUdpMulticastDatagramOverSocket() throws Exception {
        int freePort;
        try (ServerSocket ss = new ServerSocket(0)) {
            freePort = ss.getLocalPort();
        }
        String secret = "LoopbackMulticastKey!";
        PulseMulticastAnnouncementService svc = new PulseMulticastAnnouncementService(true, freePort, 1, secret);

        try (MulticastSocket receiver = new MulticastSocket(null)) {
            receiver.setReuseAddress(true);
            receiver.bind(new InetSocketAddress(freePort));
            receiver.setSoTimeout(3000);

            InetAddress group = InetAddress.getByName(PulseMulticastAnnouncementService.GROUP_ALL);
            boolean joinedAny = false;
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            if (nics != null) {
                for (NetworkInterface ni : Collections.list(nics)) {
                    try {
                        if (ni.isUp() && ni.supportsMulticast() && hasIpv4(ni)) {
                            receiver.joinGroup(new InetSocketAddress(group, freePort), ni);
                            joinedAny = true;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            if (!joinedAny) {
                receiver.joinGroup(group);
            }

            var sent = svc.sendAnnouncement("ALL", "INFO", "Kiểm thử Multicast", "Gói tin lớp D hoạt động", "Admin", "ADMIN");
            byte[] buf = new byte[2048];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            receiver.receive(pkt);
            String json = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);

            assertTrue(json.contains(sent.id()));
            assertTrue(json.contains(PulseMulticastAnnouncementService.GROUP_ALL));
            assertTrue(json.contains("Kiểm thử Multicast"));
        }
    }

    private static boolean hasIpv4(NetworkInterface ni) {
        Enumeration<InetAddress> addrs = ni.getInetAddresses();
        while (addrs.hasMoreElements()) {
            if (addrs.nextElement() instanceof Inet4Address) return true;
        }
        return false;
    }
}
