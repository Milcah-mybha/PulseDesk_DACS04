package com.pulsedesk.server;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.UserHabitLearningService;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.ConsultationMemoryDocument;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ChatbotQueryLogRepository;
import com.pulsedesk.server.repository.ConsultationMemoryRepository;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.UserHabitProfileRepository;
import com.pulsedesk.server.security.ApiSessionManager;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScopedKnowledgeAndHabitTest {

    @TempDir
    Path tempDir;

    @Test
    void enforcesPersonalAndGroupIsolationAndRetrievalPriority() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("scoped_kb.db").toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository qLogRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        GeminiAiService gemini = mock(GeminiAiService.class);
        when(gemini.isConfigured()).thenReturn(false);

        OrgKnowledgeInheritanceService org = new OrgKnowledgeInheritanceService(
                memRepo, qLogRepo, kbRepo, mock(DatabaseService.class), gemini
        );

        String aliceKey = ApiSessionManager.normalizeAccountKey("alice@pulsedesk.vn");
        String bobKey = ApiSessionManager.normalizeAccountKey("bob@pulsedesk.vn");

        // Shared public baseline
        ConsultationMemoryDocument publicDoc = org.captureManualKnowledge(
                "Chính sách giao hàng hỏa tốc nội thành",
                "Giao hàng tiêu chuẩn trong 2 ngày làm việc.",
                "Giao nhận & Vận chuyển", "CSKH", "PUBLIC_CUSTOMER",
                "staff@pulsedesk.vn", "Staff", "ADMIN", "", "", true, true
        );
        // Alice personal override
        ConsultationMemoryDocument alicePersonal = org.captureManualKnowledge(
                "Chính sách giao hàng hỏa tốc nội thành",
                "Ghi chú riêng của Alice: luôn ưu tiên gọi xác nhận trước 30 phút.",
                "Giao nhận & Vận chuyển", "CSKH", "PERSONAL",
                "alice@pulsedesk.vn", "Alice", "USER", "", "", true, false,
                aliceKey, null
        );
        // Group alpha exclusive
        ConsultationMemoryDocument grpAlphaDoc = org.captureManualKnowledge(
                "Quy trình chốt đơn nhóm Alpha",
                "Nhóm Alpha gửi bảng kê lúc 17h hàng ngày.",
                "Kinh nghiệm Tư vấn CSKH", "CSKH", "GROUP",
                "alice@pulsedesk.vn", "Alice", "USER", "grp_alpha", "", true, false,
                null, "grp_alpha"
        );

        assertEquals("APPROVED", alicePersonal.getApprovalStatus());
        assertEquals("APPROVED", grpAlphaDoc.getApprovalStatus());

        // Org-wide listing & analytics MUST exclude PERSONAL and GROUP
        assertEquals(1, org.listMemories("ALL", true).size());
        assertEquals(publicDoc.getId(), org.listMemories("ALL", true).get(0).getId());
        assertEquals(1, org.getAnalyticsSnapshot().totalMemories());

        // Alice sees her own personal memory; Bob sees none
        assertEquals(1, org.listPersonalMemories(Set.of(aliceKey), "ALL").size());
        assertTrue(org.listPersonalMemories(Set.of(bobKey), "ALL").isEmpty());

        // Group alpha sees alpha doc; beta sees none
        assertEquals(1, org.listGroupMemories("grp_alpha", "ALL").size());
        assertTrue(org.listGroupMemories("grp_beta", "ALL").isEmpty());

        // Retrieval priority: Alice gets her PERSONAL boosted above PUBLIC
        var aliceHits = org.searchInheritedMemories(
                "Chính sách giao hàng hỏa tốc nội thành", List.of(), true, 3, Set.of(aliceKey), "");
        assertFalse(aliceHits.isEmpty());
        assertEquals(alicePersonal.getId(), aliceHits.get(0).memory().getId());

        // Bob MUST NOT receive Alice's PERSONAL memory
        var bobHits = org.searchInheritedMemories(
                "Chính sách giao hàng hỏa tốc nội thành", List.of(), true, 3, Set.of(bobKey), "");
        assertTrue(bobHits.stream().noneMatch(h -> alicePersonal.getId().equals(h.memory().getId())));

        // Group alpha query retrieves grpAlphaDoc; group beta MUST NOT
        var alphaHits = org.searchInheritedMemories(
                "Quy trình chốt đơn nhóm Alpha", List.of(), true, 3, Set.of(bobKey), "grp_alpha");
        assertTrue(alphaHits.stream().anyMatch(h -> grpAlphaDoc.getId().equals(h.memory().getId())));
        var betaHits = org.searchInheritedMemories(
                "Quy trình chốt đơn nhóm Alpha", List.of(), true, 3, Set.of(bobKey), "grp_beta");
        assertTrue(betaHits.stream().noneMatch(h -> grpAlphaDoc.getId().equals(h.memory().getId())));
    }

    @Test
    void controllerBlocksCrossUserPersonalAndNonMemberGroupAccess() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("rbac_kb.db").toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository qLogRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        GeminiAiService gemini = mock(GeminiAiService.class);
        when(gemini.isConfigured()).thenReturn(false);

        OrgKnowledgeInheritanceService org = new OrgKnowledgeInheritanceService(
                memRepo, qLogRepo, kbRepo, mock(DatabaseService.class), gemini
        );

        ConversationDocument grpAlpha = new ConversationDocument();
        grpAlpha.setId("grp_alpha");
        grpAlpha.setGroup(true);
        grpAlpha.setMemberIds(List.of("alice@pulsedesk.vn"));

        ConversationRepository convRepo = mock(ConversationRepository.class);
        when(convRepo.findById("grp_alpha")).thenReturn(Optional.of(grpAlpha));

        PulseDeskApiController controller = new PulseDeskApiController(
                mock(DatabaseService.class), convRepo, null, kbRepo, null, null, null
        );
        controller.setOrgKnowledgeService(org);

        String aliceToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("u_alice", "alice@pulsedesk.vn", "alice", "Alice", UserRole.USER).token();
        String bobToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("u_bob", "bob@pulsedesk.vn", "bob", "Bob", UserRole.USER).token();

        var savePersonal = controller.captureOrgKnowledge(aliceToken, Map.of(
                "question", "Ghi chú cá nhân Alice",
                "answer", "Cách phản hồi riêng của Alice",
                "scope", "PERSONAL"
        ));
        assertEquals(HttpStatus.OK, savePersonal.getStatusCode());
        @SuppressWarnings("unchecked")
        String personalId = String.valueOf(((Map<String, Object>) savePersonal.getBody().get("item")).get("id"));

        // Bob cannot delete Alice's personal memory
        var bobDelete = controller.reviewOrgKnowledge(bobToken, personalId, Map.of("action", "DELETE"));
        assertEquals(HttpStatus.FORBIDDEN, bobDelete.getStatusCode());

        // Alice can save to grp_alpha; Bob (outside group) is blocked from listing/capturing
        assertEquals(HttpStatus.OK, controller.captureOrgKnowledge(aliceToken, Map.of(
                "question", "Lịch họp nhóm Alpha",
                "answer", "Họp thứ 2 lúc 9h",
                "scope", "GROUP",
                "targetConversationId", "grp_alpha"
        )).getStatusCode());

        assertEquals(HttpStatus.FORBIDDEN, controller.listOrgKnowledge(bobToken, "ALL", "USER", "GROUP", "grp_alpha").getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.captureOrgKnowledge(bobToken, Map.of(
                "question", "Lẻn vào nhóm Alpha",
                "answer", "Nội dung trái phép",
                "scope", "GROUP",
                "targetConversationId", "grp_alpha"
        )).getStatusCode());
        assertEquals(HttpStatus.OK, controller.listOrgKnowledge(aliceToken, "ALL", "USER", "GROUP", "grp_alpha").getStatusCode());
    }

    @Test
    void habitLearningRedactsPiiRespectsToggleAndDeletesItems() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("habits.db").toString());
        UserHabitProfileRepository repo = new UserHabitProfileRepository(db);
        UserHabitLearningService svc = new UserHabitLearningService(repo);

        svc.recordMessage("alice@pulsedesk.vn", "Dạ anh chị cần xuất hóa đơn VAT gọi số 0912345678 ạ");
        svc.recordMessage("alice@pulsedesk.vn", "Dạ anh chị cần xuất hóa đơn VAT gọi số 0987654321 ạ");

        var p = svc.getOrCreateDefaultProfile("alice@pulsedesk.vn");
        assertEquals(2, p.getMessageCount());
        assertEquals("Dạ / Anh-Chị", p.getPreferredSalutation());
        assertTrue(p.getTopicCounts().containsKey("Hóa đơn & Chứng từ VAT"));
        assertTrue(p.getPhraseCounts().keySet().stream().allMatch(k -> !k.contains("0912345678") && k.contains("<SĐT>")));
        assertTrue(svc.buildPersonalizationHint("alice@pulsedesk.vn").contains("Dạ / Anh-Chị"));

        // Opt-out stops learning
        svc.setLearningEnabled("alice@pulsedesk.vn", false);
        svc.recordMessage("alice@pulsedesk.vn", "Câu này không được học thêm khi đã tắt");
        assertEquals(2, svc.getOrCreateDefaultProfile("alice@pulsedesk.vn").getMessageCount());
        assertEquals("", svc.buildPersonalizationHint("alice@pulsedesk.vn"));

        // Remove single topic & reset all
        svc.removeHabitItem("alice@pulsedesk.vn", "topic", "Hóa đơn & Chứng từ VAT");
        assertFalse(svc.getOrCreateDefaultProfile("alice@pulsedesk.vn").getTopicCounts().containsKey("Hóa đơn & Chứng từ VAT"));

        svc.removeHabitItem("alice@pulsedesk.vn", "all", "");
        var cleared = svc.getOrCreateDefaultProfile("alice@pulsedesk.vn");
        assertEquals(0, cleared.getMessageCount());
        assertEquals("", cleared.getPreferredSalutation());
        assertTrue(cleared.getPhraseCounts().isEmpty());

        // Separate user remains completely empty
        assertEquals(0, svc.getOrCreateDefaultProfile("bob@pulsedesk.vn").getMessageCount());
    }

    @Test
    void answersTranscriptQuestionDirectlyAndIgnoresPoisonedAiBoilerplate() throws Exception {
        com.pulsedesk.server.ai.GeminiAiService ai = new com.pulsedesk.server.ai.GeminiAiService();
        assertTrue(com.pulsedesk.server.ai.OrgKnowledgeInheritanceService.isAiBoilerplateText(
                "Các đầu việc gợi ý từ đoạn chat:• Theo dõi / phản hồi: [vux]: Dự án kết thúc?• Xác nhận lại kết quả xử lý với người trao đổi để lưu Trí nhớ AI chuẩn."));
        assertFalse(com.pulsedesk.server.ai.OrgKnowledgeInheritanceService.isAiBoilerplateText("mai nha"));

        com.pulsedesk.server.model.ConsultationMemoryDocument poisoned = new com.pulsedesk.server.model.ConsultationMemoryDocument();
        poisoned.setCanonicalQuestion("Hướng dẫn xử lý: Các đầu việc gợi ý từ đoạn chat");
        poisoned.setVerifiedAnswer("Các đầu việc gợi ý từ đoạn chat:• Theo dõi / phản hồi: [vux]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?");
        poisoned.setContributorName("vux");
        var poisonedScored = new com.pulsedesk.server.ai.OrgKnowledgeInheritanceService.ScoredMemory(poisoned, 0.84);

        com.pulsedesk.server.model.KnowledgeBaseDocument refundDoc = new com.pulsedesk.server.model.KnowledgeBaseDocument(
                "Quy trình đối soát hoàn tiền & xử lý lỗi thanh toán trùng",
                "Hoàn tiền trong 3-5 ngày làm việc.",
                "Thanh toán",
                List.of("hoan-tien")
        );
        var refundScored = new com.pulsedesk.server.ai.OrgKnowledgeInheritanceService.ScoredOfficialDoc(refundDoc, 0.45);

        List<String> transcript = List.of(
                "[Trần Minh Quân]: cờ",
                "[vux]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?",
                "[Trần Minh Quân]: mai nha",
                "[vux]: Các đầu việc gợi ý từ đoạn chat:• Theo dõi / phản hồi: [vux]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?• Xác nhận lại kết quả xử lý với người trao đổi để lưu Trí nhớ AI chuẩn."
        );

        String ans = ai.generateInChatAssistantResponseAsync(
                "đoạn chat đã nói bao giờ kết thúc dự án",
                "Trần Minh Quân",
                transcript,
                List.of(),
                List.of(refundScored),
                List.of(poisonedScored)
        ).get();

        assertTrue(ans.contains("mai nha"), "Phải trả lời đúng 'mai nha' từ đoạn chat, nhận được: " + ans);
        assertTrue(ans.contains("Trần Minh Quân"), "Phải ghi rõ người trả lời: " + ans);
        assertFalse(ans.contains("Các đầu việc gợi ý"), "Không được lặp lại mẫu AI tự ô nhiễm: " + ans);
        assertFalse(ans.toLowerCase().contains("hoàn tiền"), "Không được kéo tài liệu hoàn tiền không liên quan: " + ans);
    }

    @Test
    void inChatAssistantAndSuggestionsKeepCleanPromptAndCorrectSubjectWithHabitHint() throws Exception {
        assertTrue(OrgKnowledgeInheritanceService.isAiBoilerplateText(
                "Dạ em cảm ơn anh/chị đã trao đổi. Về nội dung \"Kinh nghiệm Tư vấn CSKH).]\", em xin phép kiểm tra kỹ và phản hồi anh/chị ngay trong ít phút tới ạ."));
        assertTrue(OrgKnowledgeInheritanceService.isAiBoilerplateText(
                "Giao hàng trong 2 ngày\n(Nguồn: Trí nhớ AI - vux, khớp 70%)"));

        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("inchat_subject.db").toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository qLogRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        GeminiAiService ai = new GeminiAiService();
        OrgKnowledgeInheritanceService org = new OrgKnowledgeInheritanceService(
                memRepo, qLogRepo, kbRepo, mock(DatabaseService.class), ai
        );
        com.pulsedesk.server.ai.SecureAiRagEngine rag = new com.pulsedesk.server.ai.SecureAiRagEngine(
                mock(DatabaseService.class),
                new com.pulsedesk.server.security.RsaKeyManager(),
                ai,
                org
        );

        String habitHint = "Thói quen giao tiếp cá nhân của chính người hỏi (xưng hô quen thuộc: Dạ / Anh-Chị; chủ đề thường quan tâm: Kinh nghiệm Tư vấn CSKH).";
        List<String> transcript = List.of(
                "[Trần Minh Quân]: cờ",
                "[BẠN - vux]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?",
                "[Trần Minh Quân]: mai nha",
                "[BẠN - vux]: Dạ em cảm ơn anh/chị đã trao đổi. Về nội dung \"Kinh nghiệm Tư vấn CSKH).]\", em xin phép kiểm tra kỹ và phản hồi anh/chị ngay trong ít phút tới ạ."
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("nguyenvanvuhkht_gmail_com"), "dm_quan_vux", habitHint, "vux", "DM", false)) {
            var qRes = rag.processInChatAssistantQuery(
                    "bao giờ dự án sẽ kết thúc", "Trần Minh Quân", transcript, "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(qRes.answer().contains("mai nha"), "Phải trả lời trúng 'mai nha', nhận: " + qRes.answer());
            assertTrue(qRes.answer().contains("Trần Minh Quân"), "Phải chỉ rõ chủ thể Trần Minh Quân, nhận: " + qRes.answer());
            assertTrue(qRes.answer().length() < 120, "Câu trả lời phải ngắn gọn: " + qRes.answer());
            assertFalse(qRes.answer().contains("Kinh nghiệm Tư vấn CSKH"), "Không được rò habitHint: " + qRes.answer());

            var draftRes = rag.processInChatAssistantQuery(
                    "Gợi ý 1 câu trả lời lịch sự, đúng trọng tâm dựa trên Trí nhớ AI.", "Trần Minh Quân", transcript, "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertFalse(draftRes.answer().contains("Kinh nghiệm Tư vấn CSKH"), "Nút gợi ý không được cắt habitHint làm nội dung viết lại: " + draftRes.answer());
            assertFalse(draftRes.answer().contains("Dạ em cảm ơn anh/chị đã trao đổi"), "Không lặp mẫu boilerplate: " + draftRes.answer());
        }

        // Kiểm tra chủ thể ở gợi ý ngữ cảnh khi người gửi cuối chính là mình trong chat 1-1
        var dmSuggestions = ai.generateContextualReplySuggestionsAsync(
                "DM",
                "vux",
                "USER",
                "Trần Minh Quân",
                "",
                "Xưng hô: mình | Giọng điệu: thân thiện (nhé/nha) | Độ dài thường dùng: ngắn gọn",
                List.of("mai nha"),
                List.of("[vux]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?", "[BẠN - Trần Minh Quân]: mai nha"),
                true,
                "Trần Minh Quân",
                "mai nha",
                List.of(),
                List.of()
        ).get();
        assertFalse(dmSuggestions.isEmpty());
        for (var opt : dmSuggestions) {
            assertFalse(opt.text().startsWith("Trần Minh Quân"), "Không được tự gọi tên chính mình làm người nhận: " + opt.text());
        }
        assertTrue(dmSuggestions.stream().anyMatch(o -> o.text().contains("vux")),
                "Ít nhất 1 gợi ý phải gọi đúng người đối thoại 'vux': " + dmSuggestions);
    }
}
