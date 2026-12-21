package com.pulsedesk.server;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.PiiRedactor;
import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.ConsultationMemoryDocument;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ChatbotQueryLogRepository;
import com.pulsedesk.server.repository.ConsultationMemoryRepository;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OrgKnowledgeInheritanceTest {

    private ConsultationMemoryRepository memoryRepo;
    private ChatbotQueryLogRepository queryLogRepo;
    private KnowledgeBaseRepository kbRepo;
    private DatabaseService databaseService;
    private GeminiAiService geminiAiService;
    private RsaKeyManager rsaKeyManager;
    private OrgKnowledgeInheritanceService orgService;
    private SecureAiRagEngine ragEngine;

    @BeforeEach
    void setUp() throws Exception {
        memoryRepo = mock(ConsultationMemoryRepository.class);
        queryLogRepo = mock(ChatbotQueryLogRepository.class);
        kbRepo = mock(KnowledgeBaseRepository.class);
        databaseService = mock(DatabaseService.class);
        geminiAiService = mock(GeminiAiService.class);
        rsaKeyManager = new RsaKeyManager();

        when(memoryRepo.save(any(ConsultationMemoryDocument.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(queryLogRepo.save(any()))
                .thenAnswer(inv -> inv.getArgument(0));
        when(kbRepo.save(any()))
                .thenAnswer(inv -> inv.getArgument(0));
        when(memoryRepo.findAllByOrderByUpdatedAtDesc()).thenReturn(List.of());
        when(queryLogRepo.findAllByOrderByCreatedAtDesc()).thenReturn(List.of());
        when(kbRepo.findAll()).thenReturn(List.of());
        when(databaseService.findKnowledgeContextAsync(any())).thenReturn(CompletableFuture.completedFuture(List.of()));

        when(geminiAiService.isConfigured()).thenReturn(false);
        when(geminiAiService.generateEmbeddingAsync(any())).thenReturn(CompletableFuture.completedFuture(List.of()));
        when(geminiAiService.generateContextualReplySuggestionsAsync(
                any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any(), any(), any()
        )).thenCallRealMethod();
        when(geminiAiService.generateHybridRagResponseAsync(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    List<OrgKnowledgeInheritanceService.ScoredMemory> mems = inv.getArgument(3);
                    if (mems != null && !mems.isEmpty()) {
                        var m = mems.get(0).memory();
                        return CompletableFuture.completedFuture(
                                "Theo kinh nghiệm từ " + m.getDepartment() + ": " + m.getVerifiedAnswer()
                        );
                    }
                    return CompletableFuture.completedFuture("Đã tiếp nhận câu hỏi.");
                });

        orgService = new OrgKnowledgeInheritanceService(
                memoryRepo, queryLogRepo, kbRepo, databaseService, geminiAiService
        );
        ragEngine = new SecureAiRagEngine(databaseService, rsaKeyManager, geminiAiService, orgService);
    }

    @Test
    void piiRedactionMasksPhoneEmailOrderBankAndCustomerName() {
        String raw = "Anh Bui Hai Anh gọi số 0912345678 hoặc email haianh@gmail.com cho đơn #INV9902 và số tài khoản 19034567890123 nhé.";
        PiiRedactor.RedactionResult res = PiiRedactor.redact(raw, "Bui Hai Anh");

        assertFalse(res.redactedText().contains("0912345678"));
        assertFalse(res.redactedText().contains("haianh@gmail.com"));
        assertFalse(res.redactedText().contains("#INV9902"));
        assertFalse(res.redactedText().contains("19034567890123"));
        assertFalse(res.redactedText().contains("Bui Hai Anh"));
        assertTrue(res.redactedText().contains("<SĐT>"));
        assertTrue(res.redactedText().contains("<EMAIL>"));
        assertTrue(res.redactedText().contains("<MÃ_ĐƠN>"));
        assertTrue(res.redactedText().contains("<SỐ_TÀI_KHOẢN>"));
        assertTrue(res.redactedText().contains("<KHÁCH_HÀNG>"));
        assertEquals(5, res.redactedCount());
    }

    @Test
    void hybridSemanticRetrievalInheritsParaphrasedConsultationFromColleague() throws Exception {
        MessageDocument qMsg = new MessageDocument(
                "support_khach_a", "user_khach_a", "Nguyen Minh Tuan",
                SenderType.CUSTOMER,
                "Laptop của tôi mới mua bị sọc màn hình #INV8821, sđt 0987654321 thì đổi trả bảo hành thế nào?",
                null
        );
        MessageDocument aMsg = new MessageDocument(
                "support_khach_a", "vuhk06@gmail.com", "Van Vu Nguyen",
                SenderType.STAFF,
                "Sản phẩm laptop phát sinh lỗi màn hình từ nhà sản xuất trong 15 ngày đầu được đổi mới 1-1 miễn phí kèm hóa đơn bảo hành.",
                null
        );
        when(databaseService.getConversationMessagesAsync("support_khach_a"))
                .thenReturn(CompletableFuture.completedFuture(List.of(qMsg, aMsg)));

        var distilledOpt = orgService.distillFromConversationAsync(
                "support_khach_a", "vuhk06@gmail.com", "Van Vu Nguyen", "STAFF"
        ).get();
        assertTrue(distilledOpt.isPresent());
        ConsultationMemoryDocument distilled = distilledOpt.get();
        assertEquals("PENDING_REVIEW", distilled.getApprovalStatus());
        assertFalse(distilled.getCanonicalQuestion().contains("0987654321"));
        assertFalse(distilled.getCanonicalQuestion().contains("#INV8821"));

        var approved = orgService.reviewMemory(distilled.getId(), "APPROVE", "Leo Bui", null, null, null, null);
        assertTrue(approved.isPresent());
        assertEquals("APPROVED", approved.get().getApprovalStatus());

        // Khách hàng B hỏi bằng cách diễn đạt hoàn toàn khác nhưng cùng ngữ nghĩa
        String paraphrasedQuery = "Máy tính xách tay vừa nhận bị lỗi sọc màn hình có được đổi mới 1 đổi 1 bảo hành không?";
        SecureAiRagEngine.RagResponse response = ragEngine.processSecureRagQuery(
                paraphrasedQuery, "CUSTOMER", "user_khach_b", List.of(), "CHATBOT"
        );

        assertFalse(response.isSecurityBlocked());
        assertTrue(response.inheritedSourceCount() >= 1, "Phải kế thừa kinh nghiệm từ Van Vu Nguyen");
        assertTrue(response.confidenceScore() >= 0.55, "Confidence phải đủ cao cho câu hỏi cùng ngữ nghĩa: " + response.confidenceScore());
        assertTrue(response.answer().contains("đổi mới 1-1"), "Câu trả lời phải kế thừa hướng xử lý chuẩn");
        assertFalse(response.citations().isEmpty());
        assertEquals("INHERITED_MEMORY", response.citations().get(0).sourceType());
        // Với CUSTOMER không lộ tên nhân viên cá nhân, chỉ hiện tên bộ phận
        assertFalse(response.citations().get(0).contributorName().contains("Van Vu Nguyen"));
    }

    @Test
    void rbacIsolationBlocksInternalMemoriesFromCustomers() {
        ConsultationMemoryDocument internalMem = orgService.captureManualKnowledge(
                "Quy trình xử lý lỗi cổng nội bộ admin Redis khi mất đồng bộ ca trực",
                "Quản trị viên mở Monitor Port 8887 và khởi chạy lại bộ đồng bộ trạng thái ca trực trong nội bộ.",
                "Vận hành Nội bộ",
                "Kỹ thuật Hệ thống",
                "INTERNAL_ONLY",
                "admin_leobui12",
                "Leo Bui",
                "ADMIN",
                "dm_admin_staff",
                "m1",
                true
        );
        assertEquals("APPROVED", internalMem.getApprovalStatus());
        assertEquals("INTERNAL_ONLY", internalMem.getScope());

        String query = "Quy trình xử lý lỗi cổng nội bộ admin mất đồng bộ ca trực";
        var customerRes = ragEngine.processSecureRagQuery(query, "CUSTOMER", "cust_01", List.of(), "CHATBOT");
        assertEquals(0, customerRes.inheritedSourceCount(), "Khách hàng không được truy cập tri thức INTERNAL_ONLY");

        var staffRes = ragEngine.processSecureRagQuery(query, "STAFF", "staff_vuhk06", List.of(), "CHATBOT");
        assertTrue(staffRes.inheritedSourceCount() >= 1, "Nhân viên nội bộ phải tra cứu được tri thức INTERNAL_ONLY");
    }

    @Test
    void conflictDetectionAndVersionSupersedeFlow() {
        ConsultationMemoryDocument v1 = orgService.captureManualKnowledge(
                "Thời hạn đổi mới 1-1 laptop khi lỗi phần cứng là bao lâu?",
                "Áp dụng đổi mới 1-1 trong vòng 7 ngày đầu kể từ ngày mua.",
                "Bảo hành & Đổi trả",
                "Tổ Kỹ thuật & Bảo hành",
                "PUBLIC_CUSTOMER",
                "leobui12@gmail.com",
                "Leo Bui",
                "ADMIN",
                "c1",
                "m1",
                true
        );
        assertEquals("APPROVED", v1.getApprovalStatus());

        ConsultationMemoryDocument v2Pending = orgService.captureManualKnowledge(
                "Thời hạn đổi mới 1-1 laptop khi lỗi phần cứng từ nhà sản xuất là bao nhiêu ngày?",
                "Chính sách mới 2026 nâng thời hạn đổi mới 1-1 laptop lên 15 ngày đầu miễn phí.",
                "Bảo hành & Đổi trả",
                "Tổ Kỹ thuật & Bảo hành",
                "PUBLIC_CUSTOMER",
                "buihamy2006@gmail.com",
                "Milcah Bui",
                "STAFF",
                "c2",
                "m2",
                true
        );
        assertEquals(v1.getId(), v2Pending.getConflictWithMemoryId(), "Phải tự động phát hiện xung đột với v1");
        assertTrue(v2Pending.getConflictSimilarity() >= 0.86);

        var replaced = orgService.reviewMemory(
                v2Pending.getId(), "APPROVE_REPLACE_CONFLICT", "Leo Bui", null, null, null, null
        );
        assertTrue(replaced.isPresent());
        assertEquals("APPROVED", replaced.get().getApprovalStatus());
        assertEquals(2, replaced.get().getVersion());
        assertEquals(v1.getId(), replaced.get().getSupersedesMemoryId());
        assertEquals("SUPERSEDED", orgService.findMemoryById(v1.getId()).orElseThrow().getApprovalStatus());
    }

    @Test
    void unhelpfulFeedbackAutoDemotesMemoryToNeedsReview() {
        ConsultationMemoryDocument mem = orgService.captureManualKnowledge(
                "Chính sách xuất hóa đơn VAT điện tử cho đơn hàng doanh nghiệp",
                "Khách cung cấp mã số thuế để kế toán xuất hóa đơn VAT trong 24 giờ.",
                "Hóa đơn & Chứng từ VAT",
                "Tổ Đối soát & Kế toán",
                "PUBLIC_CUSTOMER",
                "leobui12@gmail.com",
                "Leo Bui",
                "ADMIN",
                "c3",
                "m3",
                true
        );
        assertEquals("APPROVED", mem.getApprovalStatus());

        String log1 = orgService.recordQueryLogAndIncrementReuse(
                "u1", "CUSTOMER", "Xuất hóa đơn VAT thế nào?", mem.getVerifiedAnswer(),
                0.88, "AUTO_ANSWERED", List.of(new OrgKnowledgeInheritanceService.ScoredMemory(mem, 0.88)), List.of()
        );
        String log2 = orgService.recordQueryLogAndIncrementReuse(
                "u2", "CUSTOMER", "Tôi cần hóa đơn VAT công ty", mem.getVerifiedAnswer(),
                0.85, "AUTO_ANSWERED", List.of(new OrgKnowledgeInheritanceService.ScoredMemory(mem, 0.85)), List.of()
        );

        orgService.recordFeedback(log1, false);
        assertEquals("APPROVED", orgService.findMemoryById(mem.getId()).orElseThrow().getApprovalStatus());

        orgService.recordFeedback(log2, false);
        ConsultationMemoryDocument demoted = orgService.findMemoryById(mem.getId()).orElseThrow();
        assertEquals("NEEDS_REVIEW", demoted.getApprovalStatus());
        assertEquals(2, demoted.getUnhelpfulCount());
    }

    @Test
    void lowConfidenceEscalatesToHumanAndLogsKnowledgeGapInAnalytics() {
        String weirdQuestion = "Công ty có hỗ trợ cho thuê máy chủ lượng tử tại sao Hỏa không?";
        var res = ragEngine.processSecureRagQuery(weirdQuestion, "CUSTOMER", "cust_99", List.of(), "CHATBOT");

        assertEquals("ESCALATED_TO_HUMAN", res.routingDecision());
        assertTrue(res.shouldHandoffToHuman());
        assertTrue(res.confidenceScore() < 0.38);
        assertFalse(res.handoffSummary().isBlank());

        var analytics = orgService.getAnalyticsSnapshot();
        assertEquals(1, analytics.escalatedCount());
        assertFalse(analytics.knowledgeGaps().isEmpty());
        assertTrue(analytics.knowledgeGaps().get(0).question().contains("lượng tử"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void controllerEndpointsEndToEndWithoutPortBinding() throws Exception {
        PulseDeskApiController controller = new PulseDeskApiController(
                databaseService,
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                kbRepo,
                ragEngine,
                new SupportShiftAndLockService(),
                mock(PulseTcpSocketServer.class)
        );
        controller.setOrgKnowledgeService(orgService);

        String staffToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("u_staff", "vuhk06@gmail.com", "staff_vuhk06", "Van Vu Nguyen", UserRole.STAFF)
                .token();
        String staff2Token = "Bearer " + controller.getApiSessionManager()
                .issueSession("u_staff2", "buihamy2006@gmail.com", "staff_buihamy", "Ha My", UserRole.STAFF)
                .token();
        String adminToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("u_admin", "leobui12@gmail.com", "admin_leobui12", "Leo Bui", UserRole.ADMIN)
                .token();
        String custToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("cust_1", "khach1@gmail.com", "user_khach1", "Khách Hàng 1", UserRole.CUSTOMER)
                .token();

        ResponseEntity<Map<String, Object>> captureRes = controller.captureOrgKnowledge(staffToken, Map.of(
                "question", "Phí giao hàng hỏa tốc nội thành áp dụng ra sao?",
                "answer", "Đơn hàng trên 2 triệu được miễn phí giao hàng hỏa tốc trong 2 giờ nội thành.",
                "category", "Giao nhận & Vận chuyển",
                "scope", "PUBLIC_CUSTOMER"
        ));
        assertEquals(HttpStatus.OK, captureRes.getStatusCode());
        Map<String, Object> item = (Map<String, Object>) captureRes.getBody().get("item");
        String memId = String.valueOf(item.get("id"));
        assertEquals("PENDING_REVIEW", item.get("approvalStatus"));

        // Mọi người dùng đã đăng nhập đều có quyền ngang nhau để duyệt tri thức dùng chung
        ResponseEntity<Map<String, Object>> staffReview = controller.reviewOrgKnowledge(staffToken, memId, Map.of(
                "action", "APPROVE"
        ));
        assertEquals(HttpStatus.OK, staffReview.getStatusCode());

        // ADMIN cũng duyệt thành công
        ResponseEntity<Map<String, Object>> adminReview = controller.reviewOrgKnowledge(adminToken, memId, Map.of(
                "action", "APPROVE"
        ));
        assertEquals(HttpStatus.OK, adminReview.getStatusCode());

        // Chatbot Copilot & Query sử dụng ngay tri thức vừa duyệt (dùng đúng chủ hội thoại vì đã bỏ phân quyền bypass)
        ResponseEntity<Map<String, Object>> copilotRes = controller.suggestCopilotReply(custToken, Map.of(
                "conversationId", "support_khach1_gmail_com",
                "customerMessage", "Cho mình hỏi phí ship hỏa tốc nội thành nhé?"
        )).get();
        assertEquals(HttpStatus.OK, copilotRes.getStatusCode());
        assertTrue(String.valueOf(copilotRes.getBody().get("suggestion")).contains("2 giờ"));

        ResponseEntity<Map<String, Object>> queryRes = controller.askAiAssistant(custToken, Map.of(
                "question", "Phí giao hàng hỏa tốc nội thành tính thế nào?"
        )).get();
        assertEquals(HttpStatus.OK, queryRes.getStatusCode());
        String queryLogId = String.valueOf(queryRes.getBody().get("queryLogId"));
        assertFalse(queryLogId.isBlank());

        ResponseEntity<Map<String, Object>> fbRes = controller.submitAiFeedback(custToken, Map.of(
                "queryLogId", queryLogId,
                "helpful", true
        ));
        assertEquals(HttpStatus.OK, fbRes.getStatusCode());

        ResponseEntity<Map<String, Object>> analyticsRes = controller.getOrgKnowledgeAnalytics(staffToken);
        assertEquals(HttpStatus.OK, analyticsRes.getStatusCode());
        assertEquals(1, ((Number) analyticsRes.getBody().get("approvedMemories")).intValue());
        assertEquals(1, ((Number) analyticsRes.getBody().get("helpfulFeedbackCount")).intValue());
    }

    @Test
    void autoSynthesizesMeaningfulQuestionAndReadableTagsFromGenericChatTitle() {
        ConsultationMemoryDocument captured = orgService.captureManualKnowledge(
                "Khách hàng · Hỗ trợ CSKH",
                "Dạ chào anh/chị, em đã tiếp nhận yêu cầu xuất hóa đơn VAT cho đơn hàng #DH8821 và sẽ gửi tệp PDF hóa đơn điện tử có chữ ký số.",
                "",
                "",
                "PUBLIC_CUSTOMER",
                "leobui12@gmail.com",
                "Leo Bui",
                "ADMIN",
                "support_kh1",
                "m_vat",
                true
        );

        assertFalse(OrgKnowledgeInheritanceService.isGenericPlaceholderQuestion(captured.getCanonicalQuestion()));
        assertTrue(captured.getCanonicalQuestion().toLowerCase().contains("vat"));
        assertTrue(captured.getVerifiedAnswer().contains("<MÃ_ĐƠN>"));
        assertFalse(captured.getVerifiedAnswer().contains("#DH8821"));
        assertEquals("Hóa đơn & Chứng từ VAT", captured.getCategory());
        assertTrue(captured.getTags().contains("hoa-don-vat"));
        assertTrue(captured.getTags().stream().noneMatch(t -> t.startsWith("c_")));
    }

    @Test
    void polishAndSimulateRespectScopeAndDoNotPolluteLogsOrReuse() {
        ConsultationMemoryDocument internalDoc = orgService.captureManualKnowledge(
                "Quy trình mở lại kết nối nội bộ cổng 8887 cho kỹ thuật viên",
                "Nhân viên dùng công cụ Monitor Port 8887 nội bộ để kiểm tra phiên 0912345678.",
                "Tài khoản & Bảo mật",
                "",
                "INTERNAL_ONLY",
                "leobui12@gmail.com",
                "Leo Bui",
                "ADMIN",
                "dm_ops",
                "m_ops",
                true
        );

        var polishSelf = orgService.polishKnowledgeDraft(
                "Khách hàng · Hỗ trợ CSKH",
                "Quy trình mở lại kết nối nội bộ cổng 8887 cho kỹ thuật viên gọi 0912345678.",
                "",
                internalDoc.getId()
        );
        assertEquals("", polishSelf.conflictId());
        assertTrue(polishSelf.piiRedactedCount() >= 1);
        assertEquals("INTERNAL_ONLY", polishSelf.suggestedScope());

        var polishDuplicate = orgService.polishKnowledgeDraft(
                "Quy trình mở lại kết nối nội bộ cổng 8887 cho kỹ thuật viên",
                "Dùng công cụ Monitor Port 8887 để mở lại kết nối.",
                "",
                ""
        );
        assertEquals(internalDoc.getId(), polishDuplicate.conflictId());
        assertTrue(polishDuplicate.conflictSimilarity() >= 0.86);

        var simCustomer = orgService.simulateQuery("Quy trình mở lại kết nối nội bộ cổng 8887", false);
        assertTrue(simCustomer.matchedMemories().isEmpty(), "CUSTOMER không được thấy nguồn INTERNAL_ONLY");

        var simStaff = orgService.simulateQuery("Quy trình mở lại kết nối nội bộ cổng 8887", true);
        assertFalse(simStaff.matchedMemories().isEmpty());

        assertEquals(0, orgService.findMemoryById(internalDoc.getId()).orElseThrow().getReuseCount());
        assertEquals(0, orgService.getAnalyticsSnapshot().totalQueries());
    }

    @Test
    void analyticsHidesKnowledgeGapAfterApprovedMemoryCoversIt() {
        orgService.recordQueryLogAndIncrementReuse(
                "cust_gap",
                "CUSTOMER",
                "Quy trình xuất hóa đơn VAT điện tử cho doanh nghiệp thế nào?",
                "Chưa có thông tin",
                0.20,
                "ESCALATED_TO_HUMAN",
                List.of(),
                List.of()
        );
        assertEquals(1, orgService.getAnalyticsSnapshot().knowledgeGaps().size());

        orgService.captureManualKnowledge(
                "Quy trình xuất hóa đơn VAT điện tử cho doanh nghiệp",
                "Khách cung cấp mã số thuế để kế toán xuất hóa đơn VAT điện tử trong 24h.",
                "Hóa đơn & Chứng từ VAT",
                "",
                "PUBLIC_CUSTOMER",
                "leobui12@gmail.com",
                "Leo Bui",
                "ADMIN",
                "c_gap",
                "m_gap",
                true
        );

        assertTrue(orgService.getAnalyticsSnapshot().knowledgeGaps().isEmpty(),
                "Lỗ hổng tri thức phải tự ẩn sau khi đã có bài hướng dẫn được duyệt bao phủ.");
    }

    @Test
    void officialDocsListAndDeleteFlow() {
        var pubChunks = orgService.ingestOfficialDocument(
                "Quy chế bảo hành 2026",
                "Bảo hành",
                "Đổi mới trong 15 ngày.",
                List.of("bao-hanh"),
                false,
                "Leo Bui"
        );
        var privChunks = orgService.ingestOfficialDocument(
                "Sổ tay nội bộ ca trực",
                "Vận hành",
                "Hướng dẫn chuyển ca nội bộ.",
                List.of("noi-bo"),
                true,
                "Leo Bui"
        );

        assertEquals(1, orgService.listOfficialDocs(false).size());
        assertEquals(2, orgService.listOfficialDocs(true).size());

        String idToDelete = privChunks.get(0).getId();
        when(kbRepo.existsById(idToDelete)).thenReturn(true);
        assertTrue(orgService.deleteOfficialDoc(idToDelete));
        verify(kbRepo).deleteById(idToDelete);
        assertEquals(1, orgService.listOfficialDocs(true).size());
    }

    @Test
    void distillsMultiTurnGroupChatTechnicalQaAndRedactsPii() throws Exception {
        List<MessageDocument> groupChat = List.of(
                new MessageDocument("grp_999111", "admin.minh@pulsedesk.vn", "Trần Minh Quân",
                        SenderType.ADMIN, "Chào cả nhà, sáng nay họp nhanh về lỗi SQLITE_BUSY trên staging nhé.", null),
                new MessageDocument("grp_999111", "linh.tv@pulsedesk.vn", "Phạm Thùy Linh",
                        SenderType.STAFF, "QA tái hiện được lỗi khi 40 luồng cùng ghi vào DB lúc 9h sáng.", null),
                new MessageDocument("grp_999111", "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan",
                        SenderType.STAFF, "Vậy quy trình xử lý lỗi SQLITE_BUSY và backup trước khi deploy bản mới cho ticket #INC-2026-09 thực hiện thế nào? Nếu lỗi liên hệ 0905123456 hay ops.alert@pulsedesk.vn nhé.", null),
                new MessageDocument("grp_999111", "hung.kt@pulsedesk.vn", "Lê Quốc Hùng",
                        SenderType.STAFF, "Các bước chuẩn: 1) Bật PRAGMA journal_mode=WAL và busy_timeout=5000ms. 2) Bọc luồng ghi trong synchronized writeLock. 3) Chạy backup file .db trước khi restart service.", null),
                new MessageDocument("grp_999111", "khach.an@gmail.com", "Nguyễn Hoàng An",
                        SenderType.CUSTOMER, "DevOps đã bật script snapshot SQLite mỗi 2h sáng và kiểm tra checksum SHA-256 đầy đủ.", null),
                new MessageDocument("grp_999111", "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan",
                        SenderType.STAFF, "Ok chốt nhé!", null),
                new MessageDocument("grp_999111", "khach.mai@gmail.com", "Võ Ngọc Mai",
                        SenderType.CUSTOMER, "Cảm ơn cả nhà nhiều ạ.", null)
        );
        when(databaseService.getConversationMessagesAsync("grp_999111"))
                .thenReturn(CompletableFuture.completedFuture(groupChat));

        var distilledOpt = orgService.distillFromConversationAsync(
                "grp_999111", "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF"
        ).get();

        assertTrue(distilledOpt.isPresent());
        ConsultationMemoryDocument mem = distilledOpt.get();
        assertEquals("APPROVED", mem.getApprovalStatus());
        assertEquals("GROUP", mem.getScope());
        assertEquals("grp_999111", mem.getTargetConversationId());
        assertTrue(orgService.listGroupMemories("grp_999111", "ALL").stream().anyMatch(m -> mem.getId().equals(m.getId())));
        assertTrue(mem.getCanonicalQuestion().contains("SQLITE_BUSY"), "Phải chọn đúng câu hỏi kỹ thuật thay vì 'Ok chốt nhé!'");
        assertTrue(mem.getVerifiedAnswer().contains("WAL"), "Phải trích xuất câu trả lời kỹ thuật");
        assertFalse(mem.getCanonicalQuestion().contains("0905123456"), "Phải ẩn danh SĐT");
        assertFalse(mem.getCanonicalQuestion().contains("ops.alert@pulsedesk.vn"), "Phải ẩn danh email");
        assertTrue(mem.getCanonicalQuestion().contains("<SĐT>"));
        assertTrue(mem.getCanonicalQuestion().contains("<EMAIL>"));
    }

    @Test
    void autoLearnFromConversationApprovesTwoPartyExchangeAndDeduplicates() throws Exception {
        // Hội thoại chỉ có 1 người gửi -> không tự lưu
        List<MessageDocument> monologue = List.of(
                new MessageDocument("dm_solo", "an@gmail.com", "An", SenderType.CUSTOMER,
                        "Tin nhắn đầu tiên từ một phía", null),
                new MessageDocument("dm_solo", "an@gmail.com", "An", SenderType.CUSTOMER,
                        "Tin nhắn thứ hai vẫn từ cùng một người", null)
        );
        when(databaseService.getConversationMessagesAsync("dm_solo"))
                .thenReturn(CompletableFuture.completedFuture(monologue));
        assertTrue(orgService.autoLearnFromConversationAsync("dm_solo", "an@gmail.com", "An", "CUSTOMER").get().isEmpty());

        // Hội thoại 2 chiều trong DM -> tự duyệt APPROVED, ẩn danh PII và lưu riêng PERSONAL cho người tư vấn (mai_pulsedesk_vn)
        List<MessageDocument> twoParty = List.of(
                new MessageDocument("dm_an_mai", "an@gmail.com", "An", SenderType.CUSTOMER,
                        "Làm sao đổi mật khẩu tài khoản? Liên hệ 0912345678 nhé", null),
                new MessageDocument("dm_an_mai", "mai@pulsedesk.vn", "Mai", SenderType.STAFF,
                        "Vào mục Cài đặt rồi chọn Tài khoản & Bảo mật để đổi mật khẩu ngay ạ.", null)
        );
        when(databaseService.getConversationMessagesAsync("dm_an_mai"))
                .thenReturn(CompletableFuture.completedFuture(twoParty));

        var first = orgService.autoLearnFromConversationAsync("dm_an_mai", "mai@pulsedesk.vn", "Mai", "STAFF").get();
        assertTrue(first.isPresent());
        ConsultationMemoryDocument m1 = first.get();
        assertEquals("APPROVED", m1.getApprovalStatus());
        assertEquals("Tự động học từ hội thoại", m1.getReviewedBy());
        assertEquals("PERSONAL", m1.getScope());
        assertEquals("mai_pulsedesk_vn", m1.getOwnerUserId());
        assertFalse(m1.getCanonicalQuestion().contains("0912345678"));
        assertTrue(m1.getCanonicalQuestion().contains("<SĐT>"));

        int countAfterFirst = orgService.listPersonalMemories(Set.of("mai_pulsedesk_vn"), "ALL").size();
        assertEquals(1, countAfterFirst);

        // Gọi lại lần 2 với cùng tin nhắn -> không tạo bản trùng
        var second = orgService.autoLearnFromConversationAsync("dm_an_mai", "mai@pulsedesk.vn", "Mai", "STAFF").get();
        assertTrue(second.isPresent());
        assertEquals(m1.getId(), second.get().getId());
        assertEquals(countAfterFirst, orgService.listPersonalMemories(Set.of("mai_pulsedesk_vn"), "ALL").size());
    }

    @Test
    void contextualSuggestionsRespectMemberRoleHabitsAndConversationState() {
        // Nạp tài liệu hoàn tiền không liên quan để đảm bảo bộ lọc >= 0.52 loại bỏ trích dẫn lạc đề
        orgService.ingestOfficialDocument(
                "Quy trình đối soát hoàn tiền & xử lý lỗi thanh toán trùng",
                "Thanh toán",
                "Hoàn tiền giao dịch trùng qua cổng thanh toán trong 3-5 ngày làm việc.",
                List.of("hoan-tien", "thanh-toan"),
                false,
                "Admin"
        );

        var groupResult = ragEngine.generateContextualSuggestions(
                "grp_design_01",
                "Nhóm Thiết Kế Sản Phẩm",
                "GROUP",
                "CUSTOMER",
                "An Nguyễn",
                "An • UI",
                "an@gmail.com",
                List.of(
                        "[Mai • PM]: Mọi người cập nhật tài liệu thiết kế trang chủ xong chưa?",
                        "[BẠN - An • UI]: Mình đang hoàn thiện phần wireframe rồi nhé."
                ),
                List.of(
                        "Ok mình nắm rồi nhé.",
                        "Để mình cập nhật lại rồi gửi nhóm xem nhé."
                ),
                false,
                "Mai • PM",
                "Mọi người cập nhật tài liệu thiết kế trang chủ xong chưa?"
        );

        assertNotNull(groupResult);
        assertTrue(groupResult.suggestions().size() >= 2, "Phải có ít nhất 2 gợi ý đa dạng");
        assertTrue(groupResult.citations().isEmpty(), "Không được trích dẫn tài liệu hoàn tiền lạc đề");
        for (var opt : groupResult.suggestions()) {
            assertFalse(opt.text().contains("Dạ em đã tiếp nhận thông tin của anh/chị"),
                    "Thành viên nhóm không được dùng giọng CSKH cứng nhắc: " + opt.text());
            assertFalse(opt.sourceLabel().toLowerCase(java.util.Locale.ROOT).contains("hoàn tiền"),
                    "Nguồn gợi ý không được lạc đề: " + opt.sourceLabel());
        }

        // Khách hàng trong kênh CSKH cũng không được giả giọng nhân viên CSKH
        var customerSupportResult = ragEngine.generateContextualSuggestions(
                "support_an_gmail_com",
                "Hỗ trợ CSKH",
                "SUPPORT",
                "CUSTOMER",
                "An Nguyễn",
                "",
                "an@gmail.com",
                List.of("[Nhân viên CSKH]: Bên mình đang kiểm tra đơn hàng giúp anh/chị rồi ạ."),
                List.of("Cho mình hỏi tiến độ đơn hàng với nhé."),
                false,
                "Nhân viên CSKH",
                "Bên mình đang kiểm tra đơn hàng giúp anh/chị rồi ạ."
        );
        assertFalse(customerSupportResult.suggestions().isEmpty());
        for (var opt : customerSupportResult.suggestions()) {
            assertFalse(opt.text().contains("Dạ em đã tiếp nhận thông tin của anh/chị"),
                    "Khách hàng không được đóng vai nhân viên CSKH: " + opt.text());
        }
    }
}
