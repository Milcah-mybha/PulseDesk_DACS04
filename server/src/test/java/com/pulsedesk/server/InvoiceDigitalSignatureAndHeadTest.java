package com.pulsedesk.server;

import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.net.file.PulseFileTransferServer;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.repository.AttachmentRepository;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.InvoiceRequestRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.InvoiceWorkflowService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class InvoiceDigitalSignatureAndHeadTest {

    @TempDir
    Path tempDir;

    private SqliteDatabaseManager db;
    private InvoiceRequestRepository invoiceRepo;
    private AttachmentRepository attachmentRepo;
    private InvoiceWorkflowService invoiceService;
    private PulseFileTransferServer fileServer;
    private RsaKeyManager rsaKeyManager;
    private PulseDeskApiController controller;
    private MockMvc mockMvc;

    private String adminToken;
    private String staffToken;
    private String customerAToken;
    private String customerBToken;

    @BeforeEach
    void setUp() {
        db = new SqliteDatabaseManager(tempDir.resolve("inv_sig.db").toString());
        invoiceRepo = new InvoiceRequestRepository(db);
        attachmentRepo = new AttachmentRepository(db);

        invoiceService = new InvoiceWorkflowService();
        invoiceService.setInvoiceRequestRepository(invoiceRepo);

        fileServer = new PulseFileTransferServer(0, 26_214_400L, tempDir.resolve("storage"), attachmentRepo);
        rsaKeyManager = new RsaKeyManager();

        DatabaseService dbService = mock(DatabaseService.class);
        when(dbService.saveIncomingMessageAsync(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        controller = new PulseDeskApiController(
                dbService,
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                mock(KnowledgeBaseRepository.class),
                mock(SecureAiRagEngine.class),
                new SupportShiftAndLockService(),
                mock(PulseTcpSocketServer.class)
        );
        controller.setInvoiceWorkflowService(invoiceService);
        controller.setFileTransferServer(fileServer);
        controller.setAttachmentRepository(attachmentRepo);
        controller.setRsaKeyManager(rsaKeyManager);

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        adminToken = controller.getApiSessionManager()
                .issueSession("adm1", "admin@pulsedesk.vn", "admin_01", "Admin Leo", UserRole.ADMIN).token();
        staffToken = controller.getApiSessionManager()
                .issueSession("stf1", "staff@pulsedesk.vn", "staff_01", "Nhân viên A", UserRole.STAFF).token();
        customerAToken = controller.getApiSessionManager()
                .issueSession("cusA", "khach_a@gmail.com", "user_khach_a", "Khách A", UserRole.CUSTOMER).token();
        customerBToken = controller.getApiSessionManager()
                .issueSession("cusB", "khach_b@gmail.com", "user_khach_b", "Khách B", UserRole.CUSTOMER).token();
    }

    @AfterEach
    void tearDown() {
        if (fileServer != null) {
            fileServer.stopServer();
        }
    }

    @Test
    void publicKeyEndpointAndRsaInvoiceSigningPersistAndVerifyAcrossReload() throws Exception {
        String expectedFp = SecurityCryptoUtils.calculateSha256(rsaKeyManager.getPublicKey().getEncoded()).substring(0, 16);

        mockMvc.perform(get("/api/security/public-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.algorithm").value("RSA-2048"))
                .andExpect(jsonPath("$.signatureAlgorithm").value("SHA256withRSA"))
                .andExpect(jsonPath("$.fingerprint").value(expectedFp))
                .andExpect(jsonPath("$.publicKey").value(rsaKeyManager.getPublicKeyBase64()));

        var created = invoiceService.createRequest(
                "support_khach_a_gmail_com",
                "#DH9001",
                "Công ty TNHH Demo",
                "0312345678",
                "khach_a@gmail.com",
                "Gói hỗ trợ SME 12 tháng",
                5_000_000L,
                10,
                "staff_01",
                "Nhân viên A"
        );

        MvcResult issueResult = mockMvc.perform(post("/api/invoices/" + created.id() + "/issue")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.record.signed").value(true))
                .andExpect(jsonPath("$.record.signatureAlgorithm").value("SHA256withRSA"))
                .andExpect(jsonPath("$.record.signerKeyFingerprint").value(expectedFp))
                .andReturn();

        JSONObject issueJson = new JSONObject(issueResult.getResponse().getContentAsString()).getJSONObject("record");
        String fileId = issueJson.getString("pdfFileId");
        String pdfSha = issueJson.getString("pdfSha256");
        String signature = issueJson.getString("digitalSignature");
        assertFalse(signature.isBlank());
        assertEquals(64, pdfSha.length());

        // PDF content includes RSA-2048 digital signature markers
        byte[] generatedPdf = invoiceService.generateInvoicePdfBytes(created, issueJson.getString("invoiceNumber"), "Admin Leo", expectedFp);
        String pdfText = new String(generatedPdf, StandardCharsets.ISO_8859_1);
        assertTrue(pdfText.contains("SHA256withRSA \\(RSA-2048\\)"));
        assertTrue(pdfText.contains(expectedFp));

        // Authorized customer verifies signature
        mockMvc.perform(post("/api/invoices/" + created.id() + "/verify-signature")
                        .header("Authorization", "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.signerKeyFingerprint").value(expectedFp));

        // Unrelated customer is forbidden
        mockMvc.perform(post("/api/invoices/" + created.id() + "/verify-signature")
                        .header("Authorization", "Bearer " + customerBToken))
                .andExpect(status().isForbidden());

        // Persistence across service restart preserves digital_signature & signer_key_fingerprint
        InvoiceWorkflowService reloadedSvc = new InvoiceWorkflowService();
        reloadedSvc.setInvoiceRequestRepository(new InvoiceRequestRepository(db));
        reloadedSvc.loadPersistedRequests();
        var reloadedRec = reloadedSvc.findById(created.id()).orElseThrow();
        assertEquals(signature, reloadedRec.digitalSignature());
        assertEquals(expectedFp, reloadedRec.signerKeyFingerprint());

        // Tampering payload breaks verification
        String tamperedPayload = InvoiceWorkflowService.buildInvoiceSignaturePayload(
                reloadedRec.invoiceNumber(), reloadedRec.orderCode(), reloadedRec.buyerName(),
                reloadedRec.taxCode(), reloadedRec.totalVnd() + 1000L, reloadedRec.pdfSha256()
        );
        assertFalse(RsaKeyManager.verifySignature(tamperedPayload, signature, rsaKeyManager.getPublicKey()));

        // HTTP HEAD /api/files/{fileId} returns ETag & supports 304 Not Modified
        mockMvc.perform(head("/api/files/" + fileId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(head("/api/files/" + fileId)
                        .header("Authorization", "Bearer " + customerBToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(head("/api/files/" + fileId)
                        .header("Authorization", "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"" + pdfSha + "\""))
                .andExpect(header().string("X-File-Sha256", pdfSha))
                .andExpect(header().string("X-File-Id", fileId))
                .andExpect(header().string("Content-Type", "application/pdf"));

        mockMvc.perform(head("/api/files/" + fileId)
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("If-None-Match", "\"" + pdfSha + "\""))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", "\"" + pdfSha + "\""));

        mockMvc.perform(head("/api/files/non_existent_file_99")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void headEndpointFallsBackToAttachmentRepositoryDirectly() throws Exception {
        String sha = "b".repeat(64);
        attachmentRepo.save(new FileAttachmentRecord(
                "att_head_1", "support_khach_a_gmail_com", "msg_1", "staff_01",
                "Staff", "huong_dan.txt", "text/plain", 512L, sha, "/tmp/huong_dan.txt"
        ));

        mockMvc.perform(head("/api/files/att_head_1")
                        .header("Authorization", "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"" + sha + "\""))
                .andExpect(header().string("X-File-Name", "huong_dan.txt"))
                .andExpect(header().longValue("Content-Length", 512L));

        mockMvc.perform(head("/api/files/att_head_1")
                        .header("Authorization", "Bearer " + customerAToken)
                        .header("If-None-Match", sha))
                .andExpect(status().isNotModified());
    }
}
