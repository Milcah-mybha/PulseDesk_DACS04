package com.pulsedesk.server;

import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PulseDeskApiControllerSecurityTest {

    private DatabaseService databaseService;
    private SupportShiftAndLockService shiftAndLockService;
    private PulseTcpSocketServer tcpSocketServer;
    private OrgKnowledgeInheritanceService orgKnowledgeService;
    private SecureAiRagEngine secureAiRagEngine;
    private PulseDeskApiController controller;
    private MockMvc mockMvc;

    private String customerToken;
    private String staffToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        databaseService = mock(DatabaseService.class);
        shiftAndLockService = new SupportShiftAndLockService();
        tcpSocketServer = mock(PulseTcpSocketServer.class);
        orgKnowledgeService = mock(OrgKnowledgeInheritanceService.class);
        secureAiRagEngine = mock(SecureAiRagEngine.class);

        controller = new PulseDeskApiController(
                databaseService,
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                mock(KnowledgeBaseRepository.class),
                secureAiRagEngine,
                shiftAndLockService,
                tcpSocketServer
        );
        controller.setOrgKnowledgeService(orgKnowledgeService);

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        customerToken = controller.getApiSessionManager()
                .issueSession("cust_id_1", "cust1@gmail.com", "user_cust1", "Khách Hàng 1", UserRole.CUSTOMER)
                .token();
        staffToken = controller.getApiSessionManager()
                .issueSession("staff_id_1", "staff1@pulsedesk.vn", "staff_staff1", "Nhân Viên 1", UserRole.STAFF)
                .token();
        adminToken = controller.getApiSessionManager()
                .issueSession("admin_id_1", "admin1@pulsedesk.vn", "admin_admin1", "Quản Trị 1", UserRole.ADMIN)
                .token();
    }

    @Test
    void rejectsUnauthenticatedRequestsOnProtectedEndpoints() throws Exception {
        MvcResult usersAsync = mockMvc.perform(get("/api/users"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(usersAsync))
                .andExpect(status().isUnauthorized());

        MvcResult msgsAsync = mockMvc.perform(get("/api/conversations/support_cust1_gmail_com/messages"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(msgsAsync))
                .andExpect(status().isUnauthorized());

        MvcResult roleAsync = mockMvc.perform(post("/api/users/role")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@b.com\",\"role\":\"ADMIN\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(roleAsync))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/support/shift")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shiftStatus\":\"ON_DUTY\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/org-knowledge/capture")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"q\",\"answer\":\"a\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void blocksPrivilegedSelfRegistrationWhenAdminExistsAndDefaultsToCustomer() throws Exception {
        when(databaseService.hasAnyAdminUserAsync()).thenReturn(CompletableFuture.completedFuture(true));
        when(databaseService.registerUserAsync(anyString(), anyString(), any(), anyString(), eq(UserRole.CUSTOMER)))
                .thenReturn(CompletableFuture.completedFuture(
                        new UserDocument("newcust@gmail.com", "user_newcust", "Khách Mới", "hash", UserRole.CUSTOMER)
                ));
        when(databaseService.registerUserAsync(anyString(), anyString(), any(), anyString(), eq(UserRole.STAFF)))
                .thenReturn(CompletableFuture.completedFuture(
                        new UserDocument("newstaff@pulsedesk.vn", "staff_newstaff", "Nhân Viên Mới", "hash", UserRole.STAFF)
                ));

        // 1. Unauthenticated caller cannot register as ADMIN or STAFF
        MvcResult unauthAdmin = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Hacker\",\"email\":\"h@x.com\",\"password\":\"1234\",\"role\":\"ADMIN\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(unauthAdmin))
                .andExpect(status().isForbidden());

        MvcResult unauthStaff = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Hacker\",\"email\":\"h2@x.com\",\"password\":\"1234\",\"role\":\"STAFF\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(unauthStaff))
                .andExpect(status().isForbidden());

        // 2. Unauthenticated caller omitting role defaults strictly to CUSTOMER
        MvcResult defaultCustomer = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Khách Mới\",\"email\":\"newcust@gmail.com\",\"password\":\"1234\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(defaultCustomer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.authToken").isNotEmpty());

        // 3. Authenticated ADMIN can create STAFF account
        MvcResult adminCreatedStaff = mockMvc.perform(post("/api/auth/register")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Nhân Viên Mới\",\"email\":\"newstaff@pulsedesk.vn\",\"password\":\"1234\",\"role\":\"STAFF\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(adminCreatedStaff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("STAFF"));
    }

    @Test
    void enforcesRoleBoundariesForStaffAndCustomer() throws Exception {
        // STAFF cannot change roles or review org knowledge
        // Staff still cannot change user roles -> 403
        MvcResult staffRoleChange = mockMvc.perform(post("/api/users/role")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"cust1@gmail.com\",\"role\":\"ADMIN\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(staffRoleChange))
                .andExpect(status().isForbidden());

        // Equal Zalo knowledge rights: authenticated users can review knowledge & use Copilot
        when(orgKnowledgeService.reviewMemory(eq("mem_1"), eq("APPROVE"), anyString(), any(), any(), any(), any()))
                .thenReturn(java.util.Optional.of(new com.pulsedesk.server.model.ConsultationMemoryDocument()));
        mockMvc.perform(post("/api/org-knowledge/mem_1/review")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"APPROVE\"}"))
                .andExpect(status().isOk());

        // Privacy isolation still enforced: CUSTOMER cannot read another customer's ticket or third-party DM
        MvcResult otherSupport = mockMvc.perform(get("/api/conversations/support_other_gmail_com/messages")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(otherSupport))
                .andExpect(status().isForbidden());

        MvcResult internalDm = mockMvc.perform(get("/api/conversations/dm_staff1_pulsedesk_vn__admin1_pulsedesk_vn/messages")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(internalDm))
                .andExpect(status().isForbidden());

        // Equal Zalo AI rights: authenticated customer CAN use AI Copilot
        var ragResp = new SecureAiRagEngine.RagResponse(
                "Gợi ý trả lời", List.of(), false, "", "sha", "sig", 0.9, "AUTO", false, "", "log1", 1
        );
        when(secureAiRagEngine.processSecureRagQuery(anyString(), eq("STAFF"), anyString(), any(), eq("COPILOT")))
                .thenReturn(ragResp);
        MvcResult customerCopilot = mockMvc.perform(post("/api/ai/copilot-suggest")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerMessage\":\"Xin chào\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(customerCopilot))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.suggestion").value("Gợi ý trả lời"));

        // CUSTOMER CAN access own support channel
        when(databaseService.getConversationMessagesAsync("support_cust1_gmail_com"))
                .thenReturn(CompletableFuture.completedFuture(List.of()));
        MvcResult ownSupport = mockMvc.perform(get("/api/conversations/support_cust1_gmail_com/messages")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(ownSupport))
                .andExpect(status().isOk());
    }

    @Test
    void postMessageEnforcesSessionSenderIdentityAndLockOwnership() throws Exception {
        String convId = "support_cust1_gmail_com";

        MessageDocument savedCustomerMsg = new MessageDocument(
                convId, "cust1@gmail.com", "Khách Hàng 1", SenderType.CUSTOMER, "Xin chào", null
        );
        savedCustomerMsg.setId("msg_saved_1");
        when(databaseService.saveIncomingMessageAsync(
                any(), eq(convId), eq("cust1@gmail.com"), eq("Khách Hàng 1"),
                eq(SenderType.CUSTOMER), eq("Xin chào"), any()))
                .thenReturn(CompletableFuture.completedFuture(savedCustomerMsg));

        // Customer spoofing senderId/senderType is forced to authenticated CUSTOMER identity
        MvcResult custSend = mockMvc.perform(post("/api/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"msg_saved_1\",\"senderId\":\"admin1@pulsedesk.vn\",\"senderType\":\"ADMIN\",\"content\":\"Xin chào\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(custSend))
                .andExpect(status().isOk());

        ArgumentCaptor<SenderType> senderTypeCaptor = ArgumentCaptor.forClass(SenderType.class);
        verify(databaseService).saveIncomingMessageAsync(
                eq("msg_saved_1"), eq(convId), eq("cust1@gmail.com"), eq("Khách Hàng 1"),
                senderTypeCaptor.capture(), eq("Xin chào"), any()
        );
        assertEquals(SenderType.CUSTOMER, senderTypeCaptor.getValue());
        verify(tcpSocketServer).broadcastChatMessageFromHttp(savedCustomerMsg);

        // Staff claims lock -> second staff (adminToken) cannot hijack via HTTP POST /messages
        shiftAndLockService.setShiftStatus("staff1@pulsedesk.vn", "Nhân Viên 1", "STAFF", "CA_SANG", SupportShiftAndLockService.ShiftStatus.ON_DUTY, true);
        shiftAndLockService.setShiftStatus("admin1@pulsedesk.vn", "Quản Trị 1", "ADMIN", "CA_SANG", SupportShiftAndLockService.ShiftStatus.ON_DUTY, true);
        shiftAndLockService.claimConversation(convId, "staff1@pulsedesk.vn", "Nhân Viên 1", "STAFF", "CA_SANG");

        MvcResult lockedOut = mockMvc.perform(post("/api/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Trả lời chèn ngang\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(lockedOut))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONVERSATION_LOCKED_BY_OTHER"));
    }

    @Test
    void allowsAllUsersOnPolishSimulateAndOfficialDocsDelete() throws Exception {
        when(orgKnowledgeService.polishKnowledgeDraft(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new OrgKnowledgeInheritanceService.PolishDraftResult(
                        "Quy trình hoàn tiền?", "Hoàn tiền 24h", "Thanh toán & Hoàn tiền",
                        "Tổ Đối soát & Kế toán", List.of("hoan-tien"), "PUBLIC_CUSTOMER",
                        0, false, "", 0.0, "", ""
                ));
        when(orgKnowledgeService.simulateQuery(anyString(), anyBoolean()))
                .thenReturn(new OrgKnowledgeInheritanceService.SimulationResult(
                        "Hoàn tiền 24h", 0.9, "AUTO", false, false, List.of(), List.of()
                ));
        when(orgKnowledgeService.deleteOfficialDoc("kb_1")).thenReturn(true);

        mockMvc.perform(post("/api/org-knowledge/polish")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"\",\"answer\":\"Hoàn tiền 24h\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.question").value("Quy trình hoàn tiền?"));

        MvcResult custSim = mockMvc.perform(post("/api/org-knowledge/simulate")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Hoàn tiền\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(custSim))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/org-knowledge/docs/kb_1")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedId").value("kb_1"));

        mockMvc.perform(post("/api/org-knowledge/polish")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"\",\"answer\":\"Hoàn tiền 24h\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.question").value("Quy trình hoàn tiền?"));

        mockMvc.perform(delete("/api/org-knowledge/docs/kb_1")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedId").value("kb_1"));
    }

    @Test
    void blocksStaffProfanityInSendMessageAndAllowsRewritePoliteForAllUsers() throws Exception {
        String convId = "support_cust1_gmail_com";

        MvcResult blocked = mockMvc.perform(post("/api/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Khách hỏi ngu thế\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(blocked))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MESSAGE_MODERATION_BLOCKED"))
                .andExpect(jsonPath("$.politeSuggestion").isNotEmpty());

        verify(databaseService, never()).saveIncomingMessageAsync(any(), any(), any(), any(), any(), any());

        MvcResult custRewrite = mockMvc.perform(post("/api/ai/rewrite-polite")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Khách hỏi ngu thế\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(custRewrite))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.rewritten").isNotEmpty());

        MvcResult staffRewrite = mockMvc.perform(post("/api/ai/rewrite-polite")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Khách hỏi ngu thế\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(staffRewrite))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.rewritten").isNotEmpty());
    }

    @Test
    void blocksCustomerPromoSpamMovesToSpamAndScopesSpamFolderToAccessibleConversations() throws Exception {
        String convId = "support_cust1_gmail_com";

        // Customer sends promotional spam -> 429 SPAM_BLOCKED + moved to Spam folder
        MvcResult spamBlocked = mockMvc.perform(post("/api/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Chơi tài xỉu nổ hũ tặng 100k ngay\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(spamBlocked))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("SPAM_BLOCKED"))
                .andExpect(jsonPath("$.movedToSpam").value(true));

        verify(databaseService, never()).saveIncomingMessageAsync(any(), any(), any(), any(), any(), any());

        // Customer sender does NOT see own support chat in Spam folder (and cannot unspam another user's chat)
        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));
        mockMvc.perform(post("/api/conversations/support_other_gmail_com/unspam")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        // Staff sees the conversation inside Spam folder
        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(convId));

        // Staff restores it from Spam
        mockMvc.perform(post("/api/conversations/" + convId + "/unspam")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.record.spam").value(false));

        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));
    }

    @Test
    void blocksAdminDuplicateSpamEquallyViaHttpAndIsolatesSpamPerUser() throws Exception {
        String convId = "dm_admin1_pulsedesk_vn__staff1_pulsedesk_vn";
        MessageDocument saved1 = new MessageDocument(convId, "admin1@pulsedesk.vn", "Quản Trị 1", SenderType.ADMIN, "hehe", null);
        saved1.setId("msg_dup_1");
        MessageDocument saved2 = new MessageDocument(convId, "admin1@pulsedesk.vn", "Quản Trị 1", SenderType.ADMIN, "hehe", null);
        saved2.setId("msg_dup_2");
        when(databaseService.saveIncomingMessageAsync(
                eq("msg_dup_1"), eq(convId), eq("admin1@pulsedesk.vn"), eq("Quản Trị 1"),
                eq(SenderType.ADMIN), eq("hehe"), any()))
                .thenReturn(CompletableFuture.completedFuture(saved1));
        when(databaseService.saveIncomingMessageAsync(
                eq("msg_dup_2"), eq(convId), eq("admin1@pulsedesk.vn"), eq("Quản Trị 1"),
                eq(SenderType.ADMIN), eq("hehe"), any()))
                .thenReturn(CompletableFuture.completedFuture(saved2));

        for (int i = 1; i <= 2; i++) {
            MvcResult okAsync = mockMvc.perform(post("/api/conversations/" + convId + "/messages")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"id\":\"msg_dup_" + i + "\",\"content\":\"hehe\"}"))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            mockMvc.perform(asyncDispatch(okAsync))
                    .andExpect(status().isOk());
        }

        MvcResult blockedAsync = mockMvc.perform(post("/api/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"msg_dup_3\",\"content\":\"hehe\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(blockedAsync))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("SPAM_BLOCKED"))
                .andExpect(jsonPath("$.movedToSpam").value(true));

        verify(databaseService, times(2)).saveIncomingMessageAsync(
                any(), eq(convId), eq("admin1@pulsedesk.vn"), eq("Quản Trị 1"),
                eq(SenderType.ADMIN), eq("hehe"), any());
        verify(databaseService, never()).saveIncomingMessageAsync(
                eq("msg_dup_3"), any(), any(), any(), any(), any(), any());

        // Sender (Admin) must NOT see the recipient DM in Admin's own Spam folder
        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));

        // Recipient (Staff) sees the spammer DM in Staff's own Spam folder
        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(convId));

        // Manual mark by Admin on another DM affects ONLY Admin, NOT Staff
        String otherDm = "dm_admin1_pulsedesk_vn__staff2_pulsedesk_vn";
        mockMvc.perform(post("/api/conversations/" + otherDm + "/spam")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Tự ẩn\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.record.spam").value(true));

        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(otherDm));

        mockMvc.perform(get("/api/spam/conversations")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].conversationId").value(convId));
    }

    @Test
    void enforcesAdminOnlyInvoiceIssueAndAiExtractionWorkflow() throws Exception {
        String convId = "support_cust1_gmail_com";

        // Customer is forbidden from extracting or requesting invoices via staff API
        mockMvc.perform(post("/api/invoices/extract")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Xuất hóa đơn #DH2026\"}"))
                .andExpect(status().isForbidden());

        // Staff uses AI extraction on customer chat text
        mockMvc.perform(post("/api/invoices/extract")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Xuất giúp em hóa đơn VAT 8% đơn #DH2026, Công ty ABC, MST 0101234567, 30 triệu\",\"customerName\":\"Khách Hàng 1\",\"customerEmail\":\"cust1@gmail.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.orderCode").value("#DH2026"))
                .andExpect(jsonPath("$.draft.taxCode").value("0101234567"))
                .andExpect(jsonPath("$.draft.subtotalVnd").value(30000000))
                .andExpect(jsonPath("$.draft.vatPercent").value(8));

        // Staff creates PENDING_ADMIN invoice request
        MvcResult created = mockMvc.perform(post("/api/invoices/requests")
                        .header("Authorization", "Bearer " + staffToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + convId + "\",\"orderCode\":\"#DH2026\",\"buyerName\":\"Công ty ABC\",\"taxCode\":\"0101234567\",\"buyerEmail\":\"cust1@gmail.com\",\"itemSummary\":\"2 Laptop Pro\",\"subtotalVnd\":30000000,\"vatPercent\":8}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.record.status").value("PENDING_ADMIN"))
                .andReturn();

        String reqId = new org.json.JSONObject(created.getResponse().getContentAsString())
                .getJSONObject("record")
                .getString("id");

        // Staff CANNOT approve/issue or reject the invoice -> 403 FORBIDDEN
        mockMvc.perform(post("/api/invoices/" + reqId + "/issue")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/invoices/" + reqId + "/reject")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isForbidden());

        // Admin approves & issues real PDF with SHA-256 and sends into customer chat
        MessageDocument savedPdfMsg = new MessageDocument(convId, "admin_admin1", "Quản Trị 1", SenderType.ADMIN, "PDF", null);
        when(databaseService.saveIncomingMessageAsync(any(), eq(convId), any(), any(), eq(SenderType.ADMIN), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(savedPdfMsg));

        mockMvc.perform(post("/api/invoices/" + reqId + "/issue")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.record.status").value("ISSUED"))
                .andExpect(jsonPath("$.record.pdfFileName").value("HoaDon_DH2026.pdf"))
                .andExpect(jsonPath("$.record.pdfSha256").isNotEmpty());

        verify(databaseService, times(1)).saveIncomingMessageAsync(any(), eq(convId), any(), any(), eq(SenderType.ADMIN), anyString(), any());
        verify(tcpSocketServer, times(1)).broadcastChatMessageFromHttp(savedPdfMsg);
    }

    @Test
    void enforcesStaffAdminRbacOnKnowledgeManagementAndFiltersInternalDocsForCustomer() throws Exception {
        // Customer cannot capture, review, import, delete official docs or view org analytics
        mockMvc.perform(post("/api/org-knowledge/capture")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"q\",\"answer\":\"a\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/org-knowledge/mem_1/review")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"APPROVE\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/org-knowledge/import-doc")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"content\":\"C\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/org-knowledge/docs/kb_1")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/org-knowledge/analytics")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        // Customer searchKnowledgeBase filters out internalOnly=true documents
        com.pulsedesk.server.model.KnowledgeBaseDocument pubDoc =
                new com.pulsedesk.server.model.KnowledgeBaseDocument("Công khai", "Hướng dẫn chung", "PUB", List.of());
        pubDoc.setInternalOnly(false);
        com.pulsedesk.server.model.KnowledgeBaseDocument intDoc =
                new com.pulsedesk.server.model.KnowledgeBaseDocument("Mật nội bộ", "Quy trình riêng", "INT", List.of());
        intDoc.setInternalOnly(true);
        when(databaseService.searchKnowledgeBaseAsync(anyString(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(List.of(pubDoc, intDoc)));

        MvcResult custSearch = mockMvc.perform(get("/api/knowledge-base/search?q=test")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(custSearch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("Công khai"));

        MvcResult staffSearch = mockMvc.perform(get("/api/knowledge-base/search?q=test")
                        .header("Authorization", "Bearer " + staffToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(staffSearch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }
}
