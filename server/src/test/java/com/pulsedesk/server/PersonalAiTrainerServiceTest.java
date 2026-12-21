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
import java.util.Map;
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

    @Test
    void autoSavesProductListAdditiveUpdateAndSeparateProductDetails() {
        var catRes = ask("Bên mình bán 3 sản phẩm: Mate 80, Mate 90 và Mate 100");
        assertTrue(catRes.memoryChanged(), "Phải tự động lưu danh sách sản phẩm: " + catRes.reply());
        assertEquals("LEARNED", catRes.actionType());
        var mems = orgService.listPersonalMemories(KEYS, "ALL");
        assertEquals(1, mems.size());
        assertEquals("Danh mục sản phẩm", mems.get(0).getCategory());
        assertTrue(mems.get(0).getVerifiedAnswer().contains("Mate 80")
                && mems.get(0).getVerifiedAnswer().contains("Mate 90")
                && mems.get(0).getVerifiedAnswer().contains("Mate 100"));

        var addRes = ask("Thêm Mate 110 vào danh sách sản phẩm");
        assertTrue(addRes.memoryChanged());
        var mergedMems = orgService.listPersonalMemories(KEYS, "ALL");
        assertEquals(1, mergedMems.size());
        assertTrue(mergedMems.get(0).getVerifiedAnswer().contains("Mate 80")
                        && mergedMems.get(0).getVerifiedAnswer().contains("Mate 110"),
                "Thêm sản phẩm phải gộp giữ lại cả danh sách cũ: " + mergedMems.get(0).getVerifiedAnswer());

        var p80 = ask("Giá Mate 80 là 19 triệu");
        var p90 = ask("Giá Mate 90 là 24 triệu");
        assertTrue(p80.memoryChanged() && p90.memoryChanged());
        assertEquals(3, orgService.listPersonalMemories(KEYS, "ALL").size(),
                "Mate 80 và Mate 90 là 2 model khác nhau nên tuyệt đối không được ghi đè nhau");
    }

    @Test
    void saveFromHistoryCommandWithTelexTypoAndTrailingSelfEchoPersistsCatalog() {
        List<Map<String, String>> hist = List.of(
                Map.of("role", "user", "text", "tôi bán Mate 80, Mate 90 và Mate 100"),
                Map.of("role", "model", "text", "Dạ, em ghi nhận danh sách 3 sản phẩm của bên mình rồi ạ: Mate 80, Mate 90 và Mate 100."),
                Map.of("role", "user", "text", "luư vào trí nhớ đi")
        );
        var res = trainer.handleMessage(USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS, "luư vào trí nhớ đi", hist);
        assertTrue(res.memoryChanged(), "Lệnh 'luư vào trí nhớ đi' phải lưu danh sách sản phẩm từ hội thoại: " + res.reply());
        var mems = orgService.listPersonalMemories(KEYS, "ALL");
        assertEquals(1, mems.size());
        assertTrue(mems.get(0).getVerifiedAnswer().contains("Mate 80")
                && mems.get(0).getVerifiedAnswer().contains("Mate 90")
                && mems.get(0).getVerifiedAnswer().contains("Mate 100"));
    }

    @Test
    void appliesGeminiSaveMemoryDirectiveAndStripsHiddenTag() {
        GeminiAiService mockGem = mock(GeminiAiService.class);
        when(mockGem.isConfigured()).thenReturn(true);
        when(mockGem.generateEmbeddingAsync(any())).thenReturn(CompletableFuture.completedFuture(List.of()));
        when(mockGem.generatePersonalTrainerReplyAsync(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        "Dạ em đã lưu 3 dòng máy vào bộ nhớ riêng rồi ạ!\n"
                                + "[[SAVE_MEMORY | category=Danh mục sản phẩm | question=Danh sách sản phẩm đang bán | answer=Mate 80, Mate 90, Mate 100]]"
                ));

        PersonalAiTrainerService onlineTrainer = new PersonalAiTrainerService(orgService, habitService, mockGem);
        var res = onlineTrainer.handleMessage(USER_ID, DISPLAY_NAME, USERNAME, USER_ID, "USER", KEYS, "cập nhật giúp nha", List.of());

        assertTrue(res.memoryChanged(), "Thẻ SAVE_MEMORY của Gemini phải kích hoạt lưu vào SQLite");
        assertEquals("LEARNED", res.actionType());
        assertFalse(res.reply().contains("[[SAVE_MEMORY"), "Thẻ ẩn không được lộ ra giao diện: " + res.reply());
        var saved = orgService.listPersonalMemories(KEYS, "ALL");
        assertEquals(1, saved.size());
        assertEquals("Danh mục sản phẩm", saved.get(0).getCategory());
        assertTrue(saved.get(0).getVerifiedAnswer().contains("Mate 100"));
    }
}
