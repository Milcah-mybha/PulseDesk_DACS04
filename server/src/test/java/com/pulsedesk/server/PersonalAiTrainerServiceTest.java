package com.pulsedesk.server;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.PersonalAiTrainerService;
import com.pulsedesk.server.ai.UserHabitLearningService;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.KnowledgeBaseDocument;
import com.pulsedesk.server.model.UserHabitProfileDocument;
import com.pulsedesk.server.repository.ChatbotQueryLogRepository;
import com.pulsedesk.server.repository.ConsultationMemoryRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.UserHabitProfileRepository;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PersonalAiTrainerServiceTest {

    @TempDir
    Path tempDir;

    private ConsultationMemoryRepository memoryRepo;
    private KnowledgeBaseRepository kbRepo;
    private OrgKnowledgeInheritanceService orgService;
    private UserHabitLearningService habitService;
    private PersonalAiTrainerService trainer;

    private static final String USER_ID = "admin.minh@pulsedesk.vn";
    private static final String DISPLAY_NAME = "Trần Minh Quân";
    private static final String USERNAME = "admin_minh";
    private static final Set<String> KEYS = Set.of("admin_minh_pulsedesk_vn", "admin_minh");

    @BeforeEach
    void setUp() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("personal_trainer.db").toString());
        memoryRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository logRepo = new ChatbotQueryLogRepository(db);
        kbRepo = new KnowledgeBaseRepository(db);
        UserHabitProfileRepository habitRepo = new UserHabitProfileRepository(db);

        // Nạp sẵn tài liệu Hóa đơn VAT giống DB thật để kiểm chứng "tôi là ai" không bao giờ bị kéo nhầm sang VAT/CSKH
        kbRepo.save(new KnowledgeBaseDocument(
                "Quy trình xuất hóa đơn điện tử VAT bản mềm (PDF) — Chỉ Admin phê duyệt",
                "Khi khách hàng yêu cầu xuất hóa đơn VAT, CSKH thu thập MST rồi để AI bóc tách gửi Admin duyệt.",
                "Hóa đơn & Chứng từ VAT",
                List.of("hoa-don", "vat")
        ));

        DatabaseService databaseService = mock(DatabaseService.class);
        when(databaseService.findKnowledgeContextAsync(anyString()))
                .thenReturn(CompletableFuture.completedFuture(List.of()));

        GeminiAiService gemini = mock(GeminiAiService.class);
        when(gemini.isConfigured()).thenReturn(false);
        when(gemini.generateEmbeddingAsync(any()))
                .thenReturn(CompletableFuture.completedFuture(List.of()));

        orgService = new OrgKnowledgeInheritanceService(memoryRepo, logRepo, kbRepo, databaseService, gemini);
        habitService = new UserHabitLearningService(habitRepo);
        trainer = new PersonalAiTrainerService(orgService, habitService, gemini);
    }

    private PersonalAiTrainerService.PersonalAiReply ask(String msg) {
        return trainer.handleMessage(USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS, msg, List.of());
    }

    @Test
    void identityQueryReturnsRealUserProfileNeverInvoiceOrCskhDocs() {
        var res = ask("tôi là ai");
        assertEquals("IDENTITY", res.actionType());
        assertTrue(res.reply().contains("Trần Minh Quân"));
        assertTrue(res.reply().contains("@admin_minh"));
        assertFalse(res.reply().toLowerCase().contains("hóa đơn"),
                "Hỏi 'tôi là ai' tuyệt đối không được trả lời bằng tài liệu hóa đơn VAT: " + res.reply());
        assertFalse(res.reply().toLowerCase().contains("cskh"));
    }

    @Test
    void teachPersonalFactAndRecallViaIdentityAndDirectQuestion() {
        var learned = ask("Ghi nhớ: tôi là sinh viên CNTT chuyên làm Java và Spring Boot");
        assertEquals("LEARNED", learned.actionType());
        assertTrue(learned.memoryChanged());
        assertEquals(1, orgService.listPersonalMemories(KEYS, "ALL").size());

        var identity = ask("tôi là ai");
        assertEquals("IDENTITY", identity.actionType());
        assertTrue(identity.reply().contains("Java") && identity.reply().contains("Spring Boot"),
                "Sau khi dạy thông tin bản thân, 'tôi là ai' phải nhắc lại kiến thức vừa học: " + identity.reply());

        var testRecall = ask("tôi chuyên làm ngôn ngữ gì?");
        assertEquals("TEST_ANSWER", testRecall.actionType());
        assertTrue(testRecall.reply().contains("Java"));
    }

    @Test
    void teachConditionalQaReviseInPlaceAndForgetPhysicallyDeletesFromSqlite() {
        var rule = ask("Khi khách hỏi giờ mở cửa thì trả lời Shop mở từ 8h đến 21h mỗi ngày");
        assertEquals("LEARNED", rule.actionType());
        assertTrue(rule.memoryChanged());

        var listRes = ask("Bạn đang nhớ gì?");
        assertEquals("LIST_MEMORIES", listRes.actionType());
        assertTrue(listRes.reply().contains("8h đến 21h"));

        var testRes = ask("Giờ mở cửa mấy giờ?");
        assertEquals("TEST_ANSWER", testRes.actionType());
        assertTrue(testRes.reply().contains("8h đến 21h"));

        var editRes = ask("Sửa mục 1: Shop mở từ 8h30 đến 22h cả chủ nhật");
        assertEquals("UPDATED", editRes.actionType());
        assertTrue(editRes.memoryChanged());
        assertEquals(2, orgService.listPersonalMemories(KEYS, "ALL").get(0).getVersion());
        assertTrue(ask("Giờ mở cửa thế nào?").reply().contains("8h30 đến 22h"));

        var delRes = ask("Quên mục 1");
        assertEquals("FORGOTTEN", delRes.actionType());
        assertTrue(delRes.memoryChanged());
        assertTrue(orgService.listPersonalMemories(KEYS, "ALL").isEmpty(),
                "Xóa qua Trợ lý AI phải xóa khỏi SQLite & cache");
    }

    @Test
    void styleAndAutoLearningCommandsPersistToHabitProfile() {
        var styleRes = ask("Xưng hô là Dạ / Anh-Chị");
        assertEquals("STYLE_UPDATED", styleRes.actionType());
        assertTrue(styleRes.habitChanged());

        UserHabitProfileDocument profile = habitService.getOrCreateDefaultProfile(USER_ID);
        assertEquals("Dạ / Anh-Chị", profile.getPreferredSalutation());

        var offRes = ask("Tắt tự học");
        assertEquals("LEARNING_TOGGLED", offRes.actionType());
        assertTrue(offRes.habitChanged());
        assertFalse(habitService.getOrCreateDefaultProfile(USER_ID).isLearningEnabled());

        var onRes = ask("Bật tự học");
        assertEquals("LEARNING_TOGGLED", onRes.actionType());
        assertTrue(habitService.getOrCreateDefaultProfile(USER_ID).isLearningEnabled());
    }

    @Test
    void unknownQuestionRepliesHonestlyWithoutDumpingVatInvoice() {
        var unknown = ask("Thời tiết sao Hỏa hôm nay thế nào?");
        assertEquals("CHAT", unknown.actionType());
        assertFalse(unknown.reply().toLowerCase().contains("hóa đơn"));
        assertFalse(unknown.reply().toLowerCase().contains("vat"));
        assertTrue(unknown.reply().contains("chưa được bạn dạy") || unknown.reply().contains("Ghi nhớ:"));
    }

    @Test
    void usesFullGeminiForGeneralAndProductQuestionsWhenConfigured() {
        GeminiAiService mockGem = mock(GeminiAiService.class);
        when(mockGem.isConfigured()).thenReturn(true);
        when(mockGem.generateEmbeddingAsync(any())).thenReturn(CompletableFuture.completedFuture(List.of()));
        when(mockGem.generatePersonalTrainerReplyAsync(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture("Huawei Mate 90 dự kiến trang bị chip Kirin 9100, màn OLED 120Hz và sạc nhanh 100W."));

        PersonalAiTrainerService onlineTrainer = new PersonalAiTrainerService(orgService, habitService, mockGem);
        var res = onlineTrainer.handleMessage(USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS, "huawei mate 90", List.of());

        assertEquals("GEMINI_CHAT", res.actionType());
        assertTrue(res.reply().contains("Kirin 9100"), "Khi bật Gemini phải trả lời trực tiếp không đòi train thủ công: " + res.reply());
        assertFalse(res.reply().contains("chưa được bạn dạy"));
    }

    @Test
    void readsLinkedConversationToAnswerAndDraftRepliesOnlineAndOffline() {
        List<String> linkedChat = List.of(
                "[Trần Minh Quân | 22/12/2026 04:05 | #m1]: bên b có mate 90 kh",
                "[BẠN - Nguyễn Thị Lan | 22/12/2026 04:15 | #m2]: còn nha b"
        );

        // Offline: dùng lại GeminiAiService thật ở chế độ nội bộ để đọc đoạn chat & soạn tin
        PersonalAiTrainerService offlineChatTrainer = new PersonalAiTrainerService(orgService, habitService, new GeminiAiService());
        var asked = offlineChatTrainer.handleMessage(
                USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS,
                "khách hỏi gì", List.of(), "dm_quan_lan", "Trần Minh Quân", linkedChat
        );
        assertEquals("CHAT_DRAFT", asked.actionType());
        assertTrue(asked.reply().contains("bên b có mate 90 kh"), "Phải đọc được tin khách hỏi trong đoạn chat: " + asked.reply());

        var draftedOffline = offlineChatTrainer.handleMessage(
                USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS,
                "soạn thông số mate90", List.of(), "dm_quan_lan", "Trần Minh Quân", linkedChat
        );
        assertEquals("CHAT_DRAFT", draftedOffline.actionType());
        assertTrue(draftedOffline.reply().contains("Màn hình:") && draftedOffline.reply().toLowerCase().contains("mate90"),
                "Offline soạn thông số theo chat liên kết: " + draftedOffline.reply());

        // Online: chuyển nguyên lịch sử đoạn chat vào Gemini
        GeminiAiService mockGem = mock(GeminiAiService.class);
        when(mockGem.isConfigured()).thenReturn(true);
        when(mockGem.generateEmbeddingAsync(any())).thenReturn(CompletableFuture.completedFuture(List.of()));
        when(mockGem.generatePersonalTrainerReplyAsync(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture("Dạ mẫu Mate 90 dùng chip Kirin, màn OLED 6.8 inch 120Hz, anh/chị cần giữ máy màu nào ạ?"));

        PersonalAiTrainerService onlineChatTrainer = new PersonalAiTrainerService(orgService, habitService, mockGem);
        var draftedOnline = onlineChatTrainer.handleMessage(
                USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS,
                "đọc chat và soạn thông số mate 90 trả lời khách", List.of(), "dm_quan_lan", "Trần Minh Quân", linkedChat
        );
        assertEquals("CHAT_DRAFT", draftedOnline.actionType());
        assertTrue(draftedOnline.reply().contains("OLED 6.8 inch"), "Online soạn trực tiếp từ Gemini + chat context: " + draftedOnline.reply());
    }
}
