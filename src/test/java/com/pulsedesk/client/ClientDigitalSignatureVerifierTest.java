package com.pulsedesk.client;

import com.pulsedesk.client.model.InvoiceRequestDto;
import com.pulsedesk.client.service.ClientDigitalSignatureVerifier;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.UdpMulticastClient;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import com.pulsedesk.server.service.InvoiceWorkflowService;
import com.pulsedesk.server.udp.PulseMulticastAnnouncementService;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClientDigitalSignatureVerifierTest {

    @TempDir
    Path tempDir;

    @Test
    void verifiesValidSignedInvoiceAndDetectsTampering() throws Exception {
        RsaKeyManager rsaKeyManager = new RsaKeyManager();
        String pubKeyBase64 = rsaKeyManager.getPublicKeyBase64();
        String expectedFp = SecurityCryptoUtils.calculateSha256(rsaKeyManager.getPublicKey().getEncoded()).substring(0, 16);

        Path pdfPath = tempDir.resolve("HoaDon_DH888.pdf");
        Files.writeString(pdfPath, "%PDF-1.4\nSample signed invoice\n%%EOF\n", StandardCharsets.UTF_8);
        File pdfFile = pdfPath.toFile();
        String pdfSha = FileTransferClient.computeSha256Hex(pdfFile);

        String payload = InvoiceWorkflowService.buildInvoiceSignaturePayload(
                "HD-2026-888", "#DH888", "Công ty ABC", "0109998888", 2_200_000L, pdfSha
        );
        String sig = rsaKeyManager.signData(payload);

        InvoiceRequestDto validDto = new InvoiceRequestDto(
                "inv_1", "support_kh_1", "#DH888", "Công ty ABC", "0109998888", "abc@demo.vn",
                "Gói CSKH", 2_000_000L, 10, 200_000L, 2_200_000L, "ISSUED",
                "Staff", "Admin", "", "HD-2026-888", "HoaDon_DH888.pdf", "file_1",
                pdfSha, pdfFile.length(), System.currentTimeMillis(), sig, expectedFp
        );

        var ok = ClientDigitalSignatureVerifier.verifyInvoice(validDto, pubKeyBase64, pdfFile);
        assertTrue(ok.valid());
        assertTrue(ok.fileHashChecked());
        assertTrue(ok.fileHashMatched());
        assertEquals(expectedFp, ok.keyFingerprint());

        // Tampered totalVnd must fail RSA verification
        InvoiceRequestDto tamperedAmount = new InvoiceRequestDto(
                "inv_1", "support_kh_1", "#DH888", "Công ty ABC", "0109998888", "abc@demo.vn",
                "Gói CSKH", 2_000_000L, 10, 200_000L, 9_999_999L, "ISSUED",
                "Staff", "Admin", "", "HD-2026-888", "HoaDon_DH888.pdf", "file_1",
                pdfSha, pdfFile.length(), System.currentTimeMillis(), sig, expectedFp
        );
        assertFalse(ClientDigitalSignatureVerifier.verifyInvoice(tamperedAmount, pubKeyBase64, pdfFile).valid());

        // Mismatched fingerprint must fail
        InvoiceRequestDto wrongFp = new InvoiceRequestDto(
                "inv_1", "support_kh_1", "#DH888", "Công ty ABC", "0109998888", "abc@demo.vn",
                "Gói CSKH", 2_000_000L, 10, 200_000L, 2_200_000L, "ISSUED",
                "Staff", "Admin", "", "HD-2026-888", "HoaDon_DH888.pdf", "file_1",
                pdfSha, pdfFile.length(), System.currentTimeMillis(), sig, "deadbeefcafebabe"
        );
        assertFalse(ClientDigitalSignatureVerifier.verifyInvoice(wrongFp, pubKeyBase64, pdfFile).valid());

        // Tampered local PDF file must fail SHA-256 check
        Files.writeString(pdfPath, "%PDF-1.4\nTampered invoice content\n%%EOF\n", StandardCharsets.UTF_8);
        var tamperedPdf = ClientDigitalSignatureVerifier.verifyInvoice(validDto, pubKeyBase64, pdfFile);
        assertFalse(tamperedPdf.valid());
        assertTrue(tamperedPdf.fileHashChecked());
        assertFalse(tamperedPdf.fileHashMatched());
    }

    @Test
    void multicastClientMapsGroupsAndVerifiesHmacPackets() {
        assertEquals(List.of(UdpMulticastClient.GROUP_ALL), UdpMulticastClient.groupsForRole("CUSTOMER"));
        assertEquals(List.of(UdpMulticastClient.GROUP_ALL, UdpMulticastClient.GROUP_STAFF), UdpMulticastClient.groupsForRole("STAFF"));
        assertEquals(List.of(UdpMulticastClient.GROUP_ALL, UdpMulticastClient.GROUP_STAFF, UdpMulticastClient.GROUP_ADMIN),
                UdpMulticastClient.groupsForRole("ADMIN"));

        String secret = "ClientMulticastSecret!";
        PulseMulticastAnnouncementService svc = new PulseMulticastAnnouncementService(false, 8892, 2, secret);
        var sent = svc.sendAnnouncement("STAFF", "WARNING", "Họp nhanh", "Tất cả CSKH chú ý", "Admin", "ADMIN");

        JSONObject packet = new JSONObject(sent.toMap());
        packet.put("type", "PULSEDESK_MULTICAST_V1");

        var parsed = UdpMulticastClient.parseAndVerify(packet.toString(), secret);
        assertNotNull(parsed);
        assertEquals(sent.id(), parsed.id());
        assertEquals("Họp nhanh", parsed.title());
        assertEquals(UdpMulticastClient.GROUP_STAFF, parsed.groupAddress());

        // Wrong secret or tampered body must be rejected
        assertNull(UdpMulticastClient.parseAndVerify(packet.toString(), "WrongSecret"));
        packet.put("message", "Nội dung giả mạo");
        assertNull(UdpMulticastClient.parseAndVerify(packet.toString(), secret));

        // Client-side role filter prevents cross-role multicast leakage
        assertTrue(UdpMulticastClient.isAllowedForRole("ALL", UdpMulticastClient.GROUP_ALL, "CUSTOMER"));
        assertFalse(UdpMulticastClient.isAllowedForRole("STAFF", UdpMulticastClient.GROUP_STAFF, "CUSTOMER"));
        assertFalse(UdpMulticastClient.isAllowedForRole("ADMIN", UdpMulticastClient.GROUP_ADMIN, "CUSTOMER"));
        assertFalse(UdpMulticastClient.isAllowedForRole("STAFF", "", "CUSTOMER"));

        assertTrue(UdpMulticastClient.isAllowedForRole("ALL", UdpMulticastClient.GROUP_ALL, "STAFF"));
        assertTrue(UdpMulticastClient.isAllowedForRole("STAFF", UdpMulticastClient.GROUP_STAFF, "STAFF"));
        assertFalse(UdpMulticastClient.isAllowedForRole("ADMIN", UdpMulticastClient.GROUP_ADMIN, "STAFF"));
        assertFalse(UdpMulticastClient.isAllowedForRole("ADMIN", UdpMulticastClient.GROUP_ALL, "STAFF"));

        assertTrue(UdpMulticastClient.isAllowedForRole("ALL", UdpMulticastClient.GROUP_ALL, "ADMIN"));
        assertTrue(UdpMulticastClient.isAllowedForRole("STAFF", UdpMulticastClient.GROUP_STAFF, "ADMIN"));
        assertTrue(UdpMulticastClient.isAllowedForRole("ADMIN", UdpMulticastClient.GROUP_ADMIN, "ADMIN"));
    }
}
