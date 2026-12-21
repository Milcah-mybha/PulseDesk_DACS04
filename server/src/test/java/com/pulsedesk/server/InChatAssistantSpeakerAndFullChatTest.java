package com.pulsedesk.server;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.KnowledgeBaseDocument;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ChatbotQueryLogRepository;
import com.pulsedesk.server.repository.ConsultationMemoryRepository;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InChatAssistantSpeakerAndFullChatTest {

    @TempDir
    Path tempDir;

    private OrgKnowledgeInheritanceService buildKnowledgeService(Path dbPath) {
        SqliteDatabaseManager db = new SqliteDatabaseManager(dbPath.toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository qLogRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);

        kbRepo.save(new KnowledgeBaseDocument(
                "Quy trình tiếp nhận & xử lý nhanh lỗi phần cứng Laptop (Sọc màn hình, Sạc không vào, Máy nóng)",
                "Khi khách hàng báo Laptop gặp lỗi phần cứng (sọc màn hình, hở sáng nặng, không nhận sạc, sập nguồn đột ngột): 1) CSKH kiểm tra ngày kích hoạt/hóa đơn PDF xem còn trong hạn đổi mới 1-1 trong 15 ngày đầu hay không.",
                "Bảo hành",
                List.of("khach hang", "phan cung", "soc man hinh", "laptop")
        ));
        return new OrgKnowledgeInheritanceService(memRepo, qLogRepo, kbRepo, mock(DatabaseService.class), new GeminiAiService());
    }

    @Test
    void separatesSelfVsOtherMessagesInScreenshotScenarioAndBlocksKbPollution() throws Exception {
        OrgKnowledgeInheritanceService org = buildKnowledgeService(tempDir.resolve("screenshot_repro.db"));
        GeminiAiService ai = new GeminiAiService();
        SecureAiRagEngine rag = new SecureAiRagEngine(
                mock(DatabaseService.class), new RsaKeyManager(), ai, org
        );

        List<String> transcript = List.of(
                "[Trần Minh Quân | 22/12/2026 04:04 | #m_hi1]: hi",
                "[BẠN - Nguyễn Thị Lan | 22/12/2026 04:05 | #m_hi2]: hi b",
                "[Trần Minh Quân | 22/12/2026 04:05 | #m_lead]: mình hỏi chút",
                "[Trần Minh Quân | 22/12/2026 04:05 | #m_ask]: bên b có mate 90 kh",
                "[BẠN - Nguyễn Thị Lan | 22/12/2026 04:15 | #m_rep1]: Dạ để em kiểm tra tồn kho mate 90 rồi báo lại anh/chị ngay ạ.",
                "[BẠN - Nguyễn Thị Lan | 22/12/2026 04:16 | #m_rep2]: còn nha b"
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_admin_minh__lan_cskh", "", "Nguyễn Thị Lan", "DM", false)) {

            // 1. "khách hỏi gì" -> CHỈ trả về câu hỏi của Trần Minh Quân, KHÔNG kéo tài liệu lỗi phần cứng, KHÔNG gắn nhầm tin của Lan
            var qCustomer = rag.processInChatAssistantQuery(
                    "khách hỏi gì", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(qCustomer.answer().contains("bên b có mate 90 kh"), "Phải trích đúng câu khách hỏi: " + qCustomer.answer());
            assertTrue(qCustomer.answer().contains("Trần Minh Quân"), "Phải nêu đúng tên Trần Minh Quân: " + qCustomer.answer());
            assertFalse(qCustomer.answer().toLowerCase().contains("sọc màn hình"), "Cấm kéo KB lỗi phần cứng: " + qCustomer.answer());
            assertFalse(qCustomer.answer().contains("Dạ để em kiểm tra tồn kho"), "Không được gán câu trả lời của Lan làm câu hỏi khách: " + qCustomer.answer());
            assertTrue(qCustomer.citations().stream().anyMatch(c -> "m_ask".equals(c.sourceMessageId())),
                    "Citation phải trỏ m_ask: " + qCustomer.citations());
            assertTrue(qCustomer.citations().stream().noneMatch(c -> "OFFICIAL_KB".equals(c.sourceType()) || "m_rep1".equals(c.sourceMessageId())),
                    "Không được gắn KB hoặc tin trả lời của Lan làm nguồn cho câu hỏi của khách: " + qCustomer.citations());

            // 2. "đọc toàn bộ đoạn chat xem tôi hỏi gì" -> Lan chưa hỏi gì, KHÔNG nhận vơ câu của Trần Minh Quân
            var qMyQuestions = rag.processInChatAssistantQuery(
                    "đọc toàn bộ đoạn chat xem tôi hỏi gì", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(qMyQuestions.answer().toLowerCase().contains("chưa đặt câu hỏi"),
                    "Lan chưa hỏi câu nào nên phải báo rõ: " + qMyQuestions.answer());
            assertFalse(qMyQuestions.answer().contains("bên b có mate 90 kh"),
                    "Tuyệt đối không gán câu của Trần Minh Quân cho tôi: " + qMyQuestions.answer());
            assertTrue(qMyQuestions.answer().contains("Dạ để em kiểm tra tồn kho mate 90") || qMyQuestions.answer().contains("còn nha b"),
                    "Có thể liệt kê lại tin nhắn chính chủ của Lan: " + qMyQuestions.answer());
            assertTrue(qMyQuestions.citations().stream().noneMatch(c -> "m_ask".equals(c.sourceMessageId())),
                    "Không được trích m_ask của khách khi hỏi về tôi: " + qMyQuestions.citations());

            // 3. "tôi đã nhắn gì" / "tôi trả lời gì" -> đọc tin chính chủ (KHÔNG bị ép thành gợi ý soạn tin)
            var qMyMsgs = rag.processInChatAssistantQuery(
                    "tôi đã nhắn gì", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(qMyMsgs.answer().contains("Dạ để em kiểm tra tồn kho mate 90") && qMyMsgs.answer().contains("còn nha b"),
                    "Phải liệt kê tin của Lan: " + qMyMsgs.answer());
            assertFalse(qMyMsgs.answer().contains("bên b có mate 90 kh"),
                    "Không được lẫn tin của khách vào tin tôi nhắn: " + qMyMsgs.answer());

            // 4. "khách nhắn gì" / "người kia nói gì" -> CHỈ tin của Trần Minh Quân (KHÔNG ép thành gợi ý soạn tin)
            var qOtherMsgs = rag.processInChatAssistantQuery(
                    "khách nhắn gì", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(qOtherMsgs.answer().contains("bên b có mate 90 kh"),
                    "Phải liệt kê tin khách nhắn: " + qOtherMsgs.answer());
            assertFalse(qOtherMsgs.answer().contains("Dạ để em kiểm tra tồn kho"),
                    "Không được lẫn tin của Lan vào tin khách nhắn: " + qOtherMsgs.answer());

            // 5. Gọi đích danh tên người trong đoạn chat + tìm kiếm của khách
            var qNamed = rag.processInChatAssistantQuery(
                    "Quân hỏi gì về mate 90", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(qNamed.answer().contains("bên b có mate 90 kh") && qNamed.citations().stream().noneMatch(c -> "OFFICIAL_KB".equals(c.sourceType())),
                    "Hỏi theo tên người trong đoạn chat phải bám đúng transcript: " + qNamed.answer());

            var qSearchOther = rag.processInChatAssistantQuery(
                    "tìm tin nhắn của khách", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(qSearchOther.answer().contains("Trần Minh Quân"),
                    "Tìm tin nhắn của khách phải chỉ ra Trần Minh Quân: " + qSearchOther.answer());
            assertFalse(qSearchOther.answer().contains("còn nha b"),
                    "Không được match tin của Bạn khi tìm tin nhắn của khách: " + qSearchOther.answer());

            // 6. Các lệnh gợi ý soạn câu trả lời vẫn hoạt động đúng mục đích
            assertTrue(GeminiAiService.isDraftReplyRequest("nên trả lời gì bây giờ?"));
            assertTrue(GeminiAiService.isDraftReplyRequest("Gợi ý trả lời"));
            assertFalse(GeminiAiService.isDraftReplyRequest("khách nhắn gì"));
            assertFalse(GeminiAiService.isDraftReplyRequest("tôi đã nhắn gì"));
        }
    }

    @Test
    void scansFullSixtyMessageTranscriptAndDistinguishesWhoAskedEarlierQuestions() throws Exception {
        OrgKnowledgeInheritanceService org = buildKnowledgeService(tempDir.resolve("full_60.db"));
        GeminiAiService ai = new GeminiAiService();
        SecureAiRagEngine rag = new SecureAiRagEngine(
                mock(DatabaseService.class), new RsaKeyManager(), ai, org
        );

        List<String> longTranscript = new ArrayList<>();
        longTranscript.add("[Trần Minh Quân | 22/12/2026 01:00 | #m1]: Chào shop nha");
        longTranscript.add("[BẠN - Nguyễn Thị Lan | 22/12/2026 01:01 | #m2]: Dạ em chào anh Quân ạ!");
        longTranscript.add("[BẠN - Nguyễn Thị Lan | 22/12/2026 01:02 | #m3_my_q]: Bên anh có cần xuất hóa đơn VAT cho đơn hàng dưới 5 triệu không?");
        longTranscript.add("[Trần Minh Quân | 22/12/2026 01:03 | #m4]: Có em, xuất giúp anh nha");
        longTranscript.add("[Trần Minh Quân | 22/12/2026 01:04 | #m5_other_q]: Laptop dòng Gaming bên em có bảo hành tại nhà không?");
        longTranscript.add("[BẠN - Nguyễn Thị Lan | 22/12/2026 01:05 | #m6]: Dạ có gói bảo hành tận nơi tại nội thành anh ạ.");

        for (int i = 7; i <= 60; i++) {
            String ts = String.format("22/12/2026 02:%02d", i % 60);
            if (i % 2 == 0) {
                longTranscript.add("[BẠN - Nguyễn Thị Lan | " + ts + " | #m" + i + "]: Em đã cập nhật thông số cấu hình mẫu " + i + " gửi anh xem qua.");
            } else {
                longTranscript.add("[Trần Minh Quân | " + ts + " | #m" + i + "]: Ok anh đã xem qua mục số " + i + " rồi nha.");
            }
        }

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_60", "", "Nguyễn Thị Lan", "DM", false)) {

            // Hỏi câu của TÔI ở tận tin #3 dù đoạn chat dài 60 tin
            var myQ = rag.processInChatAssistantQuery(
                    "tôi hỏi gì?", "Trần Minh Quân", longTranscript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(myQ.answer().contains("hóa đơn VAT cho đơn hàng dưới 5 triệu"),
                    "Phải quét toàn bộ 60 tin để tìm đúng câu hỏi của Lan ở tin #3: " + myQ.answer());
            assertFalse(myQ.answer().contains("Laptop dòng Gaming"),
                    "Không được lẫn câu hỏi của Trần Minh Quân (#5) vào câu hỏi của Lan: " + myQ.answer());
            assertTrue(myQ.citations().stream().anyMatch(c -> "m3_my_q".equals(c.sourceMessageId())),
                    "Citation phải trỏ m3_my_q: " + myQ.citations());

            // Hỏi câu của KHÁCH ở tận tin #5 dù đoạn chat dài 60 tin
            var otherQ = rag.processInChatAssistantQuery(
                    "người kia hỏi gì?", "Trần Minh Quân", longTranscript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(otherQ.answer().contains("Laptop dòng Gaming bên em có bảo hành tại nhà không"),
                    "Phải quét toàn bộ 60 tin để tìm đúng câu hỏi của khách ở tin #5: " + otherQ.answer());
            assertFalse(otherQ.answer().contains("hóa đơn VAT"),
                    "Không được lẫn câu hỏi của Lan (#3) vào câu hỏi của khách: " + otherQ.answer());
            assertTrue(otherQ.citations().stream().anyMatch(c -> "m5_other_q".equals(c.sourceMessageId())),
                    "Citation phải trỏ m5_other_q: " + otherQ.citations());

            // "ai hỏi về bảo hành tại nhà" -> chỉ rõ Trần Minh Quân
            var whoAsked = rag.processInChatAssistantQuery(
                    "ai hỏi về bảo hành tại nhà", "Trần Minh Quân", longTranscript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(whoAsked.answer().contains("Trần Minh Quân") && whoAsked.answer().contains("Laptop dòng Gaming"),
                    "Phải chỉ rõ Trần Minh Quân là người hỏi: " + whoAsked.answer());

            // Tóm tắt toàn bộ đoạn chat 60 tin phải giữ được ý đầu + giữa + cuối chứ không chỉ 4 tin cuối
            var summary = rag.processInChatAssistantQuery(
                    "Tóm tắt đoạn chat này ngắn gọn theo ý chính.", "Trần Minh Quân", longTranscript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(summary.answer().contains("60 tin") && (summary.answer().contains("VAT") || summary.answer().contains("Gaming")),
                    "Tóm tắt phải quét toàn bộ đoạn chat 60 tin thay vì chỉ 4 tin cuối: " + summary.answer());
        }
    }

    @Test
    void controllerLoadsFullHistoryFiltersAiCommandsAndRespectsSpeakerAttribution() throws Exception {
        OrgKnowledgeInheritanceService org = buildKnowledgeService(tempDir.resolve("ctrl_speaker.db"));
        DatabaseService mockDbSvc = mock(DatabaseService.class);
        ConversationRepository convRepo = mock(ConversationRepository.class);
        KnowledgeBaseRepository kbRepo = mock(KnowledgeBaseRepository.class);
        GeminiAiService ai = new GeminiAiService();
        SecureAiRagEngine rag = new SecureAiRagEngine(mockDbSvc, new RsaKeyManager(), ai, org);

        ConversationDocument dm = new ConversationDocument();
        dm.setId("dm_admin_minh_pulsedesk_vn__lan_cskh_pulsedesk_vn");
        dm.setGroup(false);
        dm.setCustomerName("Trần Minh Quân");
        when(convRepo.findById(dm.getId())).thenReturn(Optional.of(dm));

        List<MessageDocument> dbMsgs = new ArrayList<>();
        MessageDocument m1 = new MessageDocument(dm.getId(), "admin.minh@pulsedesk.vn", "Trần Minh Quân", SenderType.CUSTOMER, "bên b có mate 90 kh", null);
        m1.setId("m_quan_mate90");
        m1.setTimestamp(Instant.parse("2026-12-21T21:05:00Z"));
        dbMsgs.add(m1);

        MessageDocument mAiCmd = new MessageDocument(dm.getId(), "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.CUSTOMER, "@AI khách hỏi gì", null);
        mAiCmd.setId("m_ai_cmd");
        mAiCmd.setTimestamp(Instant.parse("2026-12-21T21:06:00Z"));
        dbMsgs.add(mAiCmd);

        for (int k = 1; k <= 55; k++) {
            MessageDocument mk = new MessageDocument(
                    dm.getId(), "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.CUSTOMER,
                    "Dạ em đã cập nhật thông tin đợt " + k + " gửi anh ạ.", null
            );
            mk.setId("m_lan_" + k);
            mk.setTimestamp(Instant.parse("2026-12-21T21:10:00Z").plusSeconds(k * 10L));
            dbMsgs.add(mk);
        }

        when(mockDbSvc.getConversationMessagesAsync(dm.getId()))
                .thenReturn(CompletableFuture.completedFuture(dbMsgs));

        PulseDeskApiController controller = new PulseDeskApiController(
                mockDbSvc, convRepo, null, kbRepo, rag, null, null
        );
        controller.setOrgKnowledgeService(org);
        String lanToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("usr_lan", "lan.cskh@pulsedesk.vn", "staff_lan", "Nguyễn Thị Lan", UserRole.USER).token();

        Map<String, Object> body = controller.askInChatAssistant(lanToken, Map.of(
                "conversationId", dm.getId(),
                "conversationTitle", "Trần Minh Quân",
                "prompt", "khách hỏi gì"
        )).get().getBody();

        assertNotNull(body);
        String answer = String.valueOf(body.get("answer"));
        assertTrue(answer.contains("bên b có mate 90 kh") && answer.contains("Trần Minh Quân"),
                "Controller phải đọc toàn bộ >55 tin từ DB và trả đúng câu hỏi của Trần Minh Quân: " + body);
        assertFalse(answer.contains("@AI") || answer.toLowerCase().contains("sọc màn hình"),
                "Phải lọc lệnh @AI và không kéo KB lạc đề: " + body);

        Map<String, Object> lanQBody = controller.askInChatAssistant(lanToken, Map.of(
                "conversationId", dm.getId(),
                "conversationTitle", "Trần Minh Quân",
                "prompt", "tôi hỏi gì"
        )).get().getBody();
        String lanAns = String.valueOf(lanQBody.get("answer"));
        assertTrue(lanAns.toLowerCase().contains("chưa đặt câu hỏi"),
                "Lan chưa đặt câu hỏi nào nên không được nhận nhầm câu của khách: " + lanQBody);
        assertFalse(lanAns.contains("bên b có mate 90 kh"),
                "Không được lẫn câu khách vào 'tôi hỏi gì': " + lanQBody);
    }

    @Test
    void composesTopicDirectedDraftsUsesPersonalMemoryAndAvoidsCannedFollowUp() throws Exception {
        OrgKnowledgeInheritanceService org = buildKnowledgeService(tempDir.resolve("custom_drafts.db"));
        GeminiAiService ai = new GeminiAiService();
        SecureAiRagEngine rag = new SecureAiRagEngine(
                mock(DatabaseService.class), new RsaKeyManager(), ai, org
        );

        List<String> transcript = List.of(
                "[Trần Minh Quân | 22/12/2026 04:04 | #m1]: mình hỏi chút",
                "[Trần Minh Quân | 22/12/2026 04:05 | #m2]: bên b có mate 90 kh",
                "[BẠN - Nguyễn Thị Lan | 22/12/2026 04:15 | #m3]: Dạ để em kiểm tra tồn kho mate 90 rồi báo lại anh/chị ngay ạ.",
                "[Trần Minh Quân | 22/12/2026 04:22 | #m4]: Nguyễn Thị Lan xem giúp em tin nhắn trên chưa ạ?",
                "[BẠN - Nguyễn Thị Lan | 22/12/2026 04:24 | #m5]: còn nha b"
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_draft", "Thói quen giao tiếp cá nhân (xưng hô quen thuộc: Tôi / Bạn).", "Nguyễn Thị Lan", "DM", false)) {

            // 1. Khi chưa có thông số Mate90 trong Trí nhớ -> trả khung soạn thông số rõ ràng, TUYỆT ĐỐI KHÔNG lặp "xem giúp tin nhắn trên chưa"
            var specNoKb = rag.processInChatAssistantQuery(
                    "soạn thông số mate90", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(specNoKb.answer().toLowerCase().contains("mate90") && specNoKb.answer().contains("Màn hình:"),
                    "Phải soạn đúng khung thông số cho Mate90: " + specNoKb.answer());
            assertFalse(specNoKb.answer().contains("xem giúp"),
                    "Cấm trả câu dập khuôn 'xem giúp tin nhắn trên chưa': " + specNoKb.answer());
            assertFalse(specNoKb.answer().toLowerCase().contains("sọc màn hình"),
                    "Không được kéo nhầm tài liệu lỗi phần cứng Laptop: " + specNoKb.answer());

            // 2. Báo giá kèm giá & khuyến mãi do người dùng cung cấp
            var quoteRes = rag.processInChatAssistantQuery(
                    "soạn báo giá mate 90 giá 18 triệu tặng ốp lưng", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(quoteRes.answer().contains("18 triệu") && quoteRes.answer().contains("tặng ốp lưng"),
                    "Phải đưa đúng giá và quà tặng vào câu báo giá: " + quoteRes.answer());
            assertFalse(quoteRes.answer().contains("xem giúp"),
                    "Không được trả câu dập khuôn: " + quoteRes.answer());

            // 3. Yêu cầu soạn tự do: báo khách chờ 10 phút kiểm tra kho
            var waitRes = rag.processInChatAssistantQuery(
                    "soạn tin báo khách chờ 10 phút kiểm tra kho", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(waitRes.answer().contains("10 phút kiểm tra kho"),
                    "Phải soạn đúng nội dung chờ 10 phút kiểm tra kho: " + waitRes.answer());
            assertFalse(waitRes.answer().contains("xem giúp"),
                    "Không được trả câu dập khuôn: " + waitRes.answer());

            // 4. Tiếng lóng "khách hỏi j" -> hiểu như "khách hỏi gì"
            var slangRes = rag.processInChatAssistantQuery(
                    "khách hỏi j", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(slangRes.answer().contains("bên b có mate 90 kh"),
                    "Phải hiểu tiếng lóng 'khách hỏi j': " + slangRes.answer());

            // 5. Khi đã dạy thông số thật trong Trí nhớ cá nhân -> tự lấy thông số thật ra soạn không cần [...]
            org.captureManualKnowledge(
                    "Thông số Mate 90",
                    "Chip Kirin 9100, màn OLED 6.8 inch 120Hz, pin 5500mAh sạc nhanh 100W, giá 24.9 triệu.",
                    "Tư vấn Sản phẩm", "CSKH", "PERSONAL",
                    "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "USER", "", "", true, false,
                    "lan_cskh_pulsedesk_vn", null
            );
            var specWithMemory = rag.processInChatAssistantQuery(
                    "soạn thông số mate90", "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(specWithMemory.answer().contains("Kirin 9100") && specWithMemory.answer().contains("5500mAh")
                            && specWithMemory.answer().contains("24.9 triệu"),
                    "Phải tận dụng thông số Mate 90 thật từ Trí nhớ AI cá nhân: " + specWithMemory.answer());
            assertFalse(specWithMemory.answer().contains("[nhập"),
                    "Đã có thông số thật thì không còn placeholder [...]: " + specWithMemory.answer());

            // 6. Nút "Gợi ý trả lời" chung (không ghi chủ đề) sau câu "còn nha b" vẫn phải bám theo mate 90, không dập khuôn
            var genericSuggest = rag.processInChatAssistantQuery(
                    "Gợi ý 1 câu trả lời ngắn gọn, đúng trọng tâm cho đoạn chat này.",
                    "Trần Minh Quân", transcript, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(genericSuggest.answer().toLowerCase().contains("mate 90"),
                    "Gợi ý chung sau 'còn nha b' phải bám ngữ cảnh mate 90: " + genericSuggest.answer());
            assertFalse(genericSuggest.answer().contains("xem giúp"),
                    "Không được lặp câu dập khuôn 'xem giúp tin nhắn trên chưa': " + genericSuggest.answer());

            assertEquals("gemini-3.5-flash-lite", GeminiAiService.resolveEffectiveModelName("gemini-3.5-flash-lite"));
            assertEquals("gemini-3.5-flash-lite", GeminiAiService.resolveEffectiveModelName(""));
            assertEquals("gemini-3.1-flash-lite", GeminiAiService.resolveEffectiveModelName("gemini-3.1-flash-lite"));
        }
    }

    @Test
    void recommendsFromSavedPersonalProductCatalogAcrossGeneralInAndOutOfStockQueries() throws Exception {
        OrgKnowledgeInheritanceService org = buildKnowledgeService(tempDir.resolve("catalog_suggest.db"));
        GeminiAiService ai = new GeminiAiService();
        SecureAiRagEngine rag = new SecureAiRagEngine(
                mock(DatabaseService.class), new RsaKeyManager(), ai, org
        );

        org.saveOrEvolvePersonalMemory(
                "lan_cskh_pulsedesk_vn",
                "lan.cskh@pulsedesk.vn",
                "Nguyễn Thị Lan",
                "USER",
                "Danh sách sản phẩm đang bán",
                "Danh sách sản phẩm hiện có: Mate 80, Mate 90, Mate 100.",
                "Danh mục sản phẩm"
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_catalog", "Thói quen giao tiếp cá nhân (xưng hô quen thuộc: Dạ / Anh-Chị).", "Nguyễn Thị Lan", "DM", false)) {

            // 1. Khách hỏi chung bán điện thoại gì -> gợi ý từ danh sách Mate 80, Mate 90, Mate 100
            List<String> generalChat = List.of(
                    "[Trần Minh Quân | 22/12/2026 05:30 | #m1]: bên b bán những điện thoại nào vậy?"
            );
            var copilotGeneral = rag.generateContextualSuggestions(
                    "dm_catalog", "Trần Minh Quân", "DM", "USER", "Nguyễn Thị Lan", "",
                    "lan.cskh@pulsedesk.vn", generalChat, List.of(), false, "Trần Minh Quân",
                    "bên b bán những điện thoại nào vậy?"
            );
            assertFalse(copilotGeneral.suggestions().isEmpty());
            String primaryGeneral = copilotGeneral.primarySuggestion();
            assertTrue(primaryGeneral.contains("Mate 80") && primaryGeneral.contains("Mate 90") && primaryGeneral.contains("Mate 100"),
                    "Phải gợi ý đủ 3 máy trong danh mục hiện có: " + primaryGeneral);

            var chatAssistGeneral = rag.processInChatAssistantQuery(
                    "Gợi ý 1 câu trả lời ngắn gọn, đúng trọng tâm cho đoạn chat này.",
                    "Trần Minh Quân", generalChat, "STAFF", "lan.cskh@pulsedesk.vn", List.of()
            );
            assertTrue(chatAssistGeneral.answer().contains("Mate 80") && chatAssistGeneral.answer().contains("Mate 90")
                            && chatAssistGeneral.answer().contains("Mate 100"),
                    "Nút Gợi ý trả lời trong Chatbox AI cũng phải lấy đúng danh mục hiện có: " + chatAssistGeneral.answer());

            // 2. Khách hỏi mẫu CÓ trong danh sách -> xác nhận còn + đề xuất so sánh mẫu khác trong danh sách
            List<String> inCatalogChat = List.of(
                    "[Trần Minh Quân | 22/12/2026 05:32 | #m2]: bên b có mate 90 kh"
            );
            var copilotIn = rag.generateContextualSuggestions(
                    "dm_catalog", "Trần Minh Quân", "DM", "USER", "Nguyễn Thị Lan", "",
                    "lan.cskh@pulsedesk.vn", inCatalogChat, List.of(), false, "Trần Minh Quân",
                    "bên b có mate 90 kh"
            );
            String joinedIn = copilotIn.suggestions().stream().map(GeminiAiService.ContextualSuggestionOption::text).reduce("", (a, b) -> a + " | " + b);
            assertTrue(joinedIn.contains("Mate 90") && (joinedIn.contains("Mate 80") || joinedIn.contains("Mate 100")),
                    "Hỏi sản phẩm có trong kho phải xác nhận sẵn hàng và có gợi ý so sánh: " + joinedIn);

            // 3. Khách hỏi mẫu NGOÀI danh sách -> báo chưa kinh doanh mẫu đó và gợi ý Mate 80, Mate 90, Mate 100
            List<String> outCatalogChat = List.of(
                    "[Trần Minh Quân | 22/12/2026 05:34 | #m3]: bên b có iPhone 16 Pro không?"
            );
            var copilotOut = rag.generateContextualSuggestions(
                    "dm_catalog", "Trần Minh Quân", "DM", "USER", "Nguyễn Thị Lan", "",
                    "lan.cskh@pulsedesk.vn", outCatalogChat, List.of(), false, "Trần Minh Quân",
                    "bên b có iPhone 16 Pro không?"
            );
            String primaryOut = copilotOut.primarySuggestion();
            assertTrue(primaryOut.contains("iPhone 16 Pro")
                            && primaryOut.contains("Mate 80")
                            && primaryOut.contains("Mate 90")
                            && primaryOut.contains("Mate 100"),
                    "Hỏi mẫu ngoài danh sách phải báo khéo chưa có và gợi ý danh sách hiện có: " + primaryOut);
        }

        // 4. Cô lập: người dùng khác không bị rò rỉ danh mục cá nhân của Lan
        try (var ignoredOther = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("other_user_vn"), "dm_other", "", "Người Khác", "DM", false)) {
            List<String> otherChat = List.of(
                    "[Khách B | 22/12/2026 05:36 | #m4]: bên b bán những điện thoại nào vậy?"
            );
            var otherSuggest = rag.generateContextualSuggestions(
                    "dm_other", "Khách B", "DM", "USER", "Người Khác", "",
                    "other@pulsedesk.vn", otherChat, List.of(), false, "Khách B",
                    "bên b bán những điện thoại nào vậy?"
            );
            assertFalse(otherSuggest.primarySuggestion().contains("Mate 80"),
                    "Không được rò rỉ danh mục riêng của user này sang user khác: " + otherSuggest.primarySuggestion());
        }
    }
}
