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

    @Test
    void resolvesRelativeDatesFromMessageTimestampsAndHandlesNaturalFollowUps() throws Exception {
        GeminiAiService ai = new GeminiAiService();
        List<String> transcript = List.of(
                "[BẠN - vux | 15/10/2026 09:00]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?",
                "[Trần Minh Quân | 15/10/2026 09:05]: mai nha"
        );

        // Turn 1: hỏi kết quả dự án -> suy luôn "mai" từ mốc 15/10/2026 thành 16/10/2026
        String turn1 = ai.generateInChatAssistantResponseAsync(
                "bao giờ xong dự án", "Trần Minh Quân", transcript,
                List.of(), List.of(), List.of(), "vux", "DM", "", false
        ).get();
        assertTrue(turn1.contains("Trần Minh Quân") && turn1.contains("mai nha"), "Turn 1: " + turn1);
        assertTrue(turn1.contains("16/10/2026"), "Phải suy ra đúng ngày 16/10/2026 từ timestamp 15/10/2026: " + turn1);

        // Turn 2: hỏi nối tiếp "mai là ngày nào" -> trả lời đúng Thứ Sáu, 16/10/2026 chứ không lặp máy móc
        List<Map<String, String>> histAfterTurn1 = List.of(
                Map.of("role", "user", "text", "bao giờ xong dự án"),
                Map.of("role", "model", "text", turn1)
        );
        String turn2 = ai.generateInChatAssistantResponseAsync(
                "mai là ngày nào", "Trần Minh Quân", transcript,
                histAfterTurn1, List.of(), List.of(), "vux", "DM", "", false
        ).get();
        assertTrue(turn2.contains("16/10/2026"), "Turn 2 phải ra 16/10/2026: " + turn2);
        assertTrue(turn2.contains("Thứ Sáu"), "Turn 2 phải biết 16/10/2026 là Thứ Sáu: " + turn2);
        assertFalse(turn2.equals("Trần Minh Quân đã nhắn: \"mai nha\"."), "Không được lặp lại máy móc: " + turn2);

        // Turn 3: hỏi "nhắn lúc mấy giờ" -> đọc đúng timestamp 09:05 ngày 15/10/2026
        List<Map<String, String>> histAfterTurn2 = List.of(
                Map.of("role", "user", "text", "bao giờ xong dự án"),
                Map.of("role", "model", "text", turn1),
                Map.of("role", "user", "text", "mai là ngày nào"),
                Map.of("role", "model", "text", turn2)
        );
        String turn3 = ai.generateInChatAssistantResponseAsync(
                "nhắn lúc mấy giờ", "Trần Minh Quân", transcript,
                histAfterTurn2, List.of(), List.of(), "vux", "DM", "", false
        ).get();
        assertTrue(turn3.contains("09:05") && turn3.contains("15/10/2026"), "Turn 3 phải trích đúng giờ nhắn: " + turn3);

        // Hỏi ngày tương đối tự do: "3 ngày nữa là ngày nào"
        String expected3Days = java.time.LocalDate.now().plusDays(3)
                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        String relAns = ai.generateInChatAssistantResponseAsync(
                "3 ngày nữa là ngày nào", "Trần Minh Quân", transcript,
                List.of(), List.of(), List.of(), "vux", "DM", "", false
        ).get();
        assertTrue(relAns.contains(expected3Days), "Phải tính đúng 3 ngày nữa (" + expected3Days + "): " + relAns);

        // Tám nhẹ & đùa tự nhiên kiểu Tako
        String greet = ai.generateInChatAssistantResponseAsync(
                "chào bạn", "Trần Minh Quân", transcript,
                List.of(), List.of(), List.of(), "vux", "DM", "", false
        ).get();
        assertFalse(greet.contains("chưa thấy nhắc tới"), "Chào hỏi phải trả lời tự nhiên: " + greet);

        String deadline = ai.generateInChatAssistantResponseAsync(
                "mệt quá deadline dí", "Trần Minh Quân", transcript,
                List.of(), List.of(), List.of(), "vux", "DM", "", false
        ).get();
        assertTrue(deadline.toLowerCase().contains("deadline"), "Phải bắt đúng ngữ cảnh đùa/than deadline: " + deadline);
    }

    @Test
    void returnsClickableChatSourceCitationsAndHandlesTaskQueries() throws Exception {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("source_citations.db").toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository qLogRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        GeminiAiService ai = new GeminiAiService();
        OrgKnowledgeInheritanceService org = new OrgKnowledgeInheritanceService(
                memRepo, qLogRepo, kbRepo, mock(DatabaseService.class), ai
        );
        // Nạp sẵn 1 trí nhớ org dễ trùng từ khóa để kiểm chứng query "còn task nào tôi chuă làm kh" KHÔNG bị lạc sang KB
        org.captureManualKnowledge(
                "Quy trình kiểm tra trên staging",
                "QA cần xác nhận đã pass đủ 4 bước trên staging.",
                "CSKH", "QA", "INTERNAL_ONLY",
                "an@pulsedesk.vn", "Nguyễn Hoàng An", "STAFF", "grp_qa", "msg_qa_99", true, true
        );

        com.pulsedesk.server.ai.SecureAiRagEngine rag = new com.pulsedesk.server.ai.SecureAiRagEngine(
                mock(DatabaseService.class),
                new com.pulsedesk.server.security.RsaKeyManager(),
                ai,
                org
        );

        List<String> transcript = List.of(
                "[BẠN - vux | 22/12/2026 00:30 | #msg_q1]: Dự án của chúng ta sẽ kết thúc vào ngày bao nhiêu?",
                "[Trần Minh Quân | 22/12/2026 00:34 | #msg_a1]: mai nha",
                "[Trần Minh Quân | 22/12/2026 00:40 | #msg_task_1]: Nhớ hoàn thành slide bảo vệ trước sáng mai nha"
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("nguyenvanvuhkht_gmail_com"), "grp_demo", "", "vux", "GROUP", false)) {
            var taskRes = rag.processInChatAssistantQuery(
                    "còn task nào tôi chuă làm kh", "Team Dự án", transcript, "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(taskRes.answer().contains("hoàn thành slide bảo vệ"), "Phải lọc đúng task từ chat: " + taskRes.answer());
            assertFalse(taskRes.answer().contains("QA cần xác nhận"), "Không được kéo trí nhớ QA lạc đề: " + taskRes.answer());
            assertTrue(taskRes.citations().stream().anyMatch(c ->
                    "CHAT_MESSAGE".equals(c.sourceType())
                            && "grp_demo".equals(c.sourceConversationId())
                            && "msg_task_1".equals(c.sourceMessageId())
                            && c.messageSnippet().contains("hoàn thành slide bảo vệ")),
                    "Phải trả về citation trỏ đúng msg_task_1: " + taskRes.citations());

            var dateRes = rag.processInChatAssistantQuery(
                    "bao giờ xong dự án", "Team Dự án", transcript, "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(dateRes.citations().stream().anyMatch(c ->
                    "CHAT_MESSAGE".equals(c.sourceType())
                            && "grp_demo".equals(c.sourceConversationId())
                            && "msg_a1".equals(c.sourceMessageId())),
                    "Câu trả lời phải gắn nguồn trỏ đúng msg_a1: " + dateRes.citations());
        }

        // Memory citation cũng giữ sourceConversationId + sourceMessageId thật
        var memHits = org.searchInheritedMemories("Quy trình kiểm tra trên staging", List.of(), true, 1, Set.of(), "");
        assertFalse(memHits.isEmpty());
        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of(), "", "", "vux", "DM", false)) {
            var kbAns = rag.processSecureRagQuery("Quy trình kiểm tra trên staging", "STAFF", "vux");
            assertTrue(kbAns.citations().stream().anyMatch(c ->
                    "grp_qa".equals(c.sourceConversationId()) && "msg_qa_99".equals(c.sourceMessageId())),
                    "Memory citation phải mang sourceConversationId/sourceMessageId để nhảy tới nguồn: " + kbAns.citations());
        }
    }

    @Test
    void findsExactMeetingMessageWithoutMatchingMetaWordsOrUnrelatedMemories() throws Exception {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("search_regression.db").toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository qLogRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        GeminiAiService ai = new GeminiAiService();
        OrgKnowledgeInheritanceService org = new OrgKnowledgeInheritanceService(
                memRepo, qLogRepo, kbRepo, mock(DatabaseService.class), ai
        );
        org.captureManualKnowledge(
                "Quy trình kiểm tra trên staging",
                "QA cần xác nhận đã pass đủ 4 bước trên staging.",
                "CSKH", "QA", "INTERNAL_ONLY",
                "an@pulsedesk.vn", "Nguyễn Hoàng An", "STAFF", "grp_qa", "msg_qa_staging", true, true
        );

        com.pulsedesk.server.ai.SecureAiRagEngine rag = new com.pulsedesk.server.ai.SecureAiRagEngine(
                mock(DatabaseService.class),
                new com.pulsedesk.server.security.RsaKeyManager(),
                ai,
                org
        );

        List<String> transcript = new java.util.ArrayList<>(List.of(
                "[Trần Minh Quân | 20/12/2026 20:17 | #it_092ddf1df0]: Chào cả team, sáng nay mình họp nhanh để chốt phương án xử lý sự cố #INC-2026-09 trên môi trường staging nhé.",
                "[Phạm Thùy Linh | 20/12/2026 20:17 | #it_dd0297014f]: Báo cáo QA: Khi bắn load test 45 luồng gửi tin đồng thời vào bản build mới thì log xuất hiện lỗi SQLITE_BUSY.",
                "[Lê Quốc Hùng | 20/12/2026 20:18 | #it_c6ded69cc6]: Mình đã bật PRAGMA journal_mode=WAL và busy_timeout=5000ms.",
                "[Nguyễn Hoàng An | 20/12/2026 20:18 | #it_3d5bc542c5]: DevOps đã cấu hình cron snapshot pulsedesk_server.db mỗi 2h sáng.",
                "[BẠN - vux | 20/12/2026 20:18 | #it_vux_5890f97a]: Ở Frontend JavaFX mình đã thêm cơ chế retry backoff 3 lần (500ms, 1s, 2s) khi mạng chập chờn và giữ lại tin nhắn trong composer nếu gửi lỗi để user không bị mất nội dung.",
                "[Võ Ngọc Mai | 20/12/2026 20:19 | #it_8f4967c5c7]: Về UI/UX mình đã bổ sung trạng thái đang nối lại màu vàng.",
                "[BẠN - vux | 20/12/2026 20:19 | #it_vux_10aa9445]: Mình cũng kiểm thử gõ tiếng Việt Telex trên Ubuntu/Fedora rồi.",
                "[Phạm Thùy Linh | 20/12/2026 20:20 | #it_2e12de8c53]: Sau khi re-test 60 luồng song song trên staging thì lỗi SQLITE_BUSY đã giảm về 0%.",
                "[Nguyễn Thị Lan | 20/12/2026 20:21 | #it_b927a4933d]: Vậy quy trình chuẩn xử lý ticket #INC-2026-09 thực hiện theo thứ tự nào?",
                "[Lê Quốc Hùng | 20/12/2026 20:22 | #it_78120c2cfb]: Quy trình chuẩn 4 bước đã cập nhật đầy đủ.",
                "[Nguyễn Hoàng An | 20/12/2026 20:23 | #it_75f1ed616e]: Sau deploy nhớ kiểm tra dịch vụ ML cổng 5001.",
                "[Trần Minh Quân | 20/12/2026 20:24 | #it_b427fc7245]: Tuyệt vời, cả team triển khai đúng 4 bước này tối nay nhé.",
                "[Nguyễn Thị Lan | 20/12/2026 20:25 | #it_60ee0d97e8]: Ok chốt nhé!",
                "[Võ Ngọc Mai | 20/12/2026 20:26 | #it_a1b262b073]: Cảm ơn cả nhà, mình cập nhật tài liệu thiết kế luôn ạ.",
                "[Phạm Thùy Linh | 20/12/2026 20:27 | #it_rep_528baaa0]: QA xác nhận đã pass đủ 4 bước trên staging và tải 60 luồng song song rồi ạ!",
                "[Trần Minh Quân | 20/12/2026 20:28 | #msg_6e5b3208]: Đã rõ, tôi sẽ theo dõi sát tiến trình release tối nay nhé.",
                "[Lê Quốc Hùng | 20/12/2026 20:30 | #msg_extra_17]: Server staging vừa được khởi động lại xong rồi.",
                "[Võ Ngọc Mai | 20/12/2026 20:31 | #msg_extra_18]: Mọi người kiểm tra lại log staging lần cuối giúp mình nha."
        ));

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("nguyenvanvuhkht_gmail_com"), "grp_309856", "", "vux", "GROUP", false)) {
            var res1 = rag.processInChatAssistantQuery(
                    "tìm tin nhắn nói về cuộc họp mới nhất", "Team IT — Dự án PulseDesk", transcript,
                    "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(res1.answer().contains("Trần Minh Quân") && res1.answer().contains("họp nhanh"),
                    "Phải tìm đúng tin nhắn cuộc họp của Trần Minh Quân: " + res1.answer());
            assertFalse(res1.answer().contains("Frontend JavaFX") || res1.answer().contains("retry backoff"),
                    "Không được match nhầm tin chứa chữ 'tin nhắn' của vux: " + res1.answer());
            assertTrue(res1.citations().stream().anyMatch(c ->
                            "CHAT_MESSAGE".equals(c.sourceType())
                                    && "grp_309856".equals(c.sourceConversationId())
                                    && "it_092ddf1df0".equals(c.sourceMessageId())),
                    "Citation phải trỏ đúng it_092ddf1df0: " + res1.citations());
            assertTrue(res1.citations().stream().noneMatch(c -> "INHERITED_MEMORY".equals(c.sourceType())),
                    "Không được kéo Trí nhớ tổ chức lạc đề khi tìm tin nhắn: " + res1.citations());
            assertTrue(res1.citations().stream().noneMatch(c -> "it_vux_5890f97a".equals(c.sourceMessageId())),
                    "Không được đính kèm it_vux_5890f97a: " + res1.citations());

            transcript.add("[Võ Ngọc Mai | 21/12/2026 09:00 | #it_new_meeting]: Sáng nay 9h cả team họp tổng kết bản release nhé.");
            var resNewest = rag.processInChatAssistantQuery(
                    "tìm tin nhắn nói về cuộc họp mới nhất", "Team IT — Dự án PulseDesk", transcript,
                    "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(resNewest.answer().contains("Võ Ngọc Mai") && resNewest.answer().contains("9h cả team họp"),
                    "Khi có tin họp mới hơn phải trả về tin mới nhất: " + resNewest.answer());
            assertTrue(resNewest.citations().stream().anyMatch(c -> "it_new_meeting".equals(c.sourceMessageId())),
                    "Citation mới nhất phải trỏ it_new_meeting: " + resNewest.citations());

            var resOldest = rag.processInChatAssistantQuery(
                    "tìm tin nhắn nói về cuộc họp đầu tiên", "Team IT — Dự án PulseDesk", transcript,
                    "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(resOldest.answer().contains("Trần Minh Quân") && resOldest.answer().contains("họp nhanh"),
                    "Khi hỏi cuộc họp đầu tiên phải trả về tin cũ nhất it_092ddf1df0: " + resOldest.answer());
            assertTrue(resOldest.citations().stream().anyMatch(c -> "it_092ddf1df0".equals(c.sourceMessageId())),
                    "Citation đầu tiên phải trỏ it_092ddf1df0: " + resOldest.citations());

            var resMissing = rag.processInChatAssistantQuery(
                    "tìm tin nhắn về chủ đề không hề tồn tại xyz", "Team IT — Dự án PulseDesk", transcript,
                    "STAFF", "nguyenvanvuhkht@gmail.com", List.of()
            );
            assertTrue(resMissing.answer().toLowerCase().contains("chưa thấy"),
                    "Chủ đề không tồn tại phải báo chưa thấy: " + resMissing.answer());
            assertTrue(resMissing.citations().isEmpty(),
                    "Không được gắn citation giả khi không tìm thấy tin nhắn: " + resMissing.citations());
        }
    }
}
