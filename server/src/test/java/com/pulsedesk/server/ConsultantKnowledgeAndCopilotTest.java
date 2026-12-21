package com.pulsedesk.server;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.ai.UserHabitLearningService;
import com.pulsedesk.server.ai.VietnameseSemanticScorer;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.ConsultationMemoryDocument;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.repository.ChatbotQueryLogRepository;
import com.pulsedesk.server.repository.ConsultationMemoryRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.UserHabitProfileRepository;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.service.DatabaseService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConsultantKnowledgeAndCopilotTest {

    @TempDir
    Path tempDir;

    private record TestStack(
            SqliteDatabaseManager dbManager,
            ConsultationMemoryRepository memoryRepo,
            ChatbotQueryLogRepository queryLogRepo,
            KnowledgeBaseRepository kbRepo,
            UserHabitProfileRepository habitRepo,
            DatabaseService databaseService,
            GeminiAiService geminiAiService,
            OrgKnowledgeInheritanceService orgService,
            UserHabitLearningService habitService,
            SecureAiRagEngine ragEngine
    ) {}

    private TestStack buildStack(Path dbPath) throws Exception {
        SqliteDatabaseManager db = new SqliteDatabaseManager(dbPath.toString());
        ConsultationMemoryRepository memRepo = new ConsultationMemoryRepository(db);
        ChatbotQueryLogRepository logRepo = new ChatbotQueryLogRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        UserHabitProfileRepository habitRepo = new UserHabitProfileRepository(db);

        DatabaseService databaseService = mock(DatabaseService.class);
        when(databaseService.findKnowledgeContextAsync(anyString()))
                .thenReturn(CompletableFuture.completedFuture(List.of()));

        GeminiAiService gemini = mock(GeminiAiService.class);
        when(gemini.isConfigured()).thenReturn(false);
        when(gemini.generateEmbeddingAsync(any()))
                .thenReturn(CompletableFuture.completedFuture(List.of()));
        when(gemini.generateContextualReplySuggestionsAsync(
                any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any(), any(), any()
        )).thenCallRealMethod();
        when(gemini.generateHybridRagResponseAsync(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    List<OrgKnowledgeInheritanceService.ScoredMemory> mems = inv.getArgument(3);
                    if (mems != null && !mems.isEmpty()) {
                        return CompletableFuture.completedFuture(mems.get(0).memory().getVerifiedAnswer());
                    }
                    List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> docs = inv.getArgument(2);
                    if (docs != null && !docs.isEmpty()) {
                        return CompletableFuture.completedFuture(docs.get(0).doc().getContent());
                    }
                    return CompletableFuture.completedFuture("Hiện em chưa có dữ liệu khớp.");
                });

        OrgKnowledgeInheritanceService orgService = new OrgKnowledgeInheritanceService(
                memRepo, logRepo, kbRepo, databaseService, gemini
        );
        UserHabitLearningService habitService = new UserHabitLearningService(habitRepo);
        SecureAiRagEngine ragEngine = new SecureAiRagEngine(
                databaseService, new RsaKeyManager(), gemini, orgService
        );
        return new TestStack(db, memRepo, logRepo, kbRepo, habitRepo, databaseService, gemini, orgService, habitService, ragEngine);
    }

    private static MessageDocument msg(String id, String convId, String senderId, String senderName,
                                       SenderType type, String content, long epochSec) {
        MessageDocument m = new MessageDocument(convId, senderId, senderName, type, content, null);
        m.setId(id);
        m.setTimestamp(Instant.ofEpochSecond(epochSec));
        return m;
    }

    private static void seedLaptopPublicDataset(OrgKnowledgeInheritanceService org) {
        org.captureManualKnowledge(
                "Sản phẩm laptop đang hỏi hiện có còn hàng sẵn không và giữ hàng trong bao lâu?",
                "Dạ hiện mẫu máy bên em vẫn còn hàng mới 100% nguyên seal tại kho ạ. Anh/chị đặt hôm nay bên em giữ máy miễn phí 24 giờ và hỗ trợ kiểm tra ngoại quan, check serial hãng trước khi thanh toán ạ.",
                "Tồn kho & Đặt hàng", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s1", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Sinh viên CNTT tầm giá 18 đến 22 triệu nên chọn mẫu laptop nào chạy mượt code và Docker?",
                "Dạ tầm 18–22 triệu cho sinh viên CNTT chạy mượt code & Docker, bên em gợi ý Lenovo ThinkPad E14 Gen 5 (Ryzen 7 / 16GB / 512GB) hoặc MacBook Air M2 16GB pin 12+ tiếng, kèm giảm giá sinh viên 500.000đ ạ.",
                "Tư vấn Sản phẩm", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s2", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Tầm 14 đến 15 triệu mua laptop văn phòng nào mỏng nhẹ, bền và gõ phím êm?",
                "Dạ tầm 14–15 triệu cho nhu cầu văn phòng bền bỉ anh/chị chọn ASUS Vivobook 14 OLED, Dell Inspiron 15 3530 hoặc Lenovo IdeaPad Slim 5 (16GB/512GB, vỏ kim loại nhẹ, pin 8–9 tiếng ạ).",
                "Tư vấn Sản phẩm", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s3", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Thủ tục và giấy tờ cần chuẩn bị để mua trả góp 0% laptop tại shop gồm những gì?",
                "Dạ mua trả góp 0% lãi suất anh/chị chỉ cần CCCD gắn chip (hoặc thẻ tín dụng Visa/MasterCard/JCB), trả trước từ 10–30%, duyệt hồ sơ online trong 15 phút và nhận máy ngay trong ngày ạ.",
                "Thanh toán & Ưu đãi", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s4", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Laptop mới mua nhận bị sọc màn hình hoặc hở sáng có được đổi mới 1-1 không?",
                "Dạ trường hợp laptop mới mua bị sọc màn hình, điểm chết hoặc lỗi phần cứng trong 15 ngày đầu được đổi mới 1-1 ngay lập tức (hoặc hoàn tiền 100%) miễn phí tại showroom hoặc thu hồi tận nhà ạ.",
                "Bảo hành & Kỹ thuật", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s5", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Khách hàng nâng cấp thêm RAM hoặc ổ cứng SSD có bị mất bảo hành hãng không?",
                "Dạ không mất bảo hành đâu ạ! Việc nâng cấp RAM hoặc SSD tại trung tâm kỹ thuật của shop được giữ nguyên bảo hành chính hãng thân máy, có tem niêm phong bổ sung miễn phí ạ.",
                "Kỹ thuật & Bảo trì", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s6", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Shop có giao hàng hỏa tốc, ship COD toàn quốc và cho kiểm tra máy trước khi thanh toán không?",
                "Dạ có ạ! Nội thành giao hỏa tốc miễn phí trong 2 giờ, các tỉnh ship COD miễn phí 1–3 ngày. Anh/chị được mở hộp đồng kiểm ngoại quan và cấu hình trước khi thanh toán ạ.",
                "Giao nhận & Thanh toán", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s7", true, true, "", ""
        );
        org.captureManualKnowledge(
                "Tầm 25 triệu mua laptop gaming hoặc đồ họa 3D card RTX nào tản nhiệt mát?",
                "Dạ phân khúc 24–26 triệu chơi game và đồ họa 3D mượt anh/chị chọn Lenovo LOQ 15 hoặc ASUS TUF Gaming F15 bản RTX 4050/4060 8GB VRAM, 16GB RAM DDR5, màn 144Hz 100% sRGB ạ.",
                "Tư vấn Sản phẩm", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s8", true, true, "", ""
        );
    }

    private static void assertEightLaptopQueries(SecureAiRagEngine ragEngine, Set<String> callerKeys,
                                                 String convId, String habitHint) {
        record QueryExpectation(String query, List<String> anyExpectedTokens) {}
        List<QueryExpectation> cases = List.of(
                new QueryExpectation("Sản phẩm này còn không?", List.of("con hang", "nguyen seal", "24 gio")),
                new QueryExpectation("Sinh viên CNTT 20 triệu nên mua laptop nào?", List.of("thinkpad", "macbook", "16gb")),
                new QueryExpectation("Tầm 14 triệu mua laptop văn phòng nào bền?", List.of("vivobook", "inspiron", "ideapad")),
                new QueryExpectation("Mua trả góp 0% cần giấy tờ gì?", List.of("cccd", "0%")),
                new QueryExpectation("Laptop mới mua bị sọc màn hình đổi 1-1 không?", List.of("1-1", "15 ngay")),
                new QueryExpectation("Nâng cấp RAM có mất bảo hành không?", List.of("khong mat bao hanh", "khong mat quyen loi bao hanh", "giu nguyen bao hanh")),
                new QueryExpectation("Có giao hỏa tốc và cho kiểm tra máy trước khi thanh toán không?", List.of("2 gio", "cod", "kiem tra")),
                new QueryExpectation("Tầm 25 triệu mua laptop gaming card RTX nào?", List.of("loq", "tuf", "rtx"))
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(callerKeys, convId, habitHint)) {
            for (QueryExpectation q : cases) {
                SecureAiRagEngine.ContextualSuggestionResult res = ragEngine.generateContextualSuggestions(
                        convId,
                        "Nguyễn Hoàng An",
                        "DM",
                        "STAFF",
                        "Nguyễn Thị Lan",
                        "Lan CSKH",
                        "lan.cskh@pulsedesk.vn",
                        List.of("Nguyễn Hoàng An: " + q.query()),
                        List.of(),
                        false,
                        "Nguyễn Hoàng An",
                        q.query()
                );
                assertNotNull(res, "Result null for query: " + q.query());
                assertFalse(res.suggestions().isEmpty(), "Suggestions empty for query: " + q.query());
                assertTrue(res.confidenceScore() >= 0.45,
                        "Expected confidence >= 0.45 for [" + q.query() + "] but was " + res.confidenceScore()
                                + " (primary=" + res.primarySuggestion() + ")");

                String normPrimary = VietnameseSemanticScorer.normalizeVietnamese(res.primarySuggestion());
                boolean matched = q.anyExpectedTokens().stream().anyMatch(normPrimary::contains);
                assertTrue(matched, "Primary suggestion for [" + q.query() + "] did not match any expected token "
                        + q.anyExpectedTokens() + "; actual=[" + res.primarySuggestion() + "]");

                String allText = normPrimary + " " + VietnameseSemanticScorer.normalizeVietnamese(
                        res.citations().stream().map(c -> c.title() + " " + c.category()).reduce("", (a, b) -> a + " " + b)
                );
                assertFalse(allText.contains("sqlite"), "Internal SQLite IT note leaked for [" + q.query() + "]");
                assertFalse(allText.contains("busy_timeout"), "Internal busy_timeout note leaked for [" + q.query() + "]");
                assertFalse(allText.contains("staging"), "Internal staging IT note leaked for [" + q.query() + "]");
            }
        }
    }

    @Test
    void eightCustomerLaptopQueriesRetrieveAccurateCopilotSuggestions() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("laptop_copilot.db"));
        seedLaptopPublicDataset(stack.orgService());

        assertEightLaptopQueries(
                stack.ragEngine(),
                Set.of("lan_cskh_pulsedesk_vn", "lan.cskh@pulsedesk.vn"),
                "dm_khach_an__lan_cskh_pulsedesk_vn",
                "Ưu tiên xưng hô lịch sự: Dạ / Anh-Chị."
        );
    }

    @Test
    void continuousDmSelfLearningEvolvesInPlaceToVersionTwo() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("self_learning_dm.db"));
        String convId = "dm_khach_01__lan_cskh_pulsedesk_vn";

        List<MessageDocument> turn1Messages = new ArrayList<>(List.of(
                msg("m1", convId, "khach_01", "Anh Minh", SenderType.CUSTOMER,
                        "Laptop Lenovo LOQ có sạc qua cổng Type-C 100W được không shop?", 1000L),
                msg("m2", convId, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.STAFF,
                        "Dạ Lenovo LOQ 2024 hỗ trợ sạc qua cổng USB Type-C Power Delivery chuẩn 100W trở lên ạ.", 1020L)
        ));
        when(stack.databaseService().getConversationMessagesAsync(convId))
                .thenAnswer(inv -> CompletableFuture.completedFuture(turn1Messages));

        Optional<ConsultationMemoryDocument> first = stack.orgService()
                .autoLearnFromConversationAsync(convId, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF")
                .join();

        assertTrue(first.isPresent());
        assertEquals(OrgKnowledgeInheritanceService.SCOPE_PERSONAL, first.get().getScope());
        assertEquals("APPROVED", first.get().getApprovalStatus());
        assertEquals("lan_cskh_pulsedesk_vn", first.get().getOwnerUserId());
        assertEquals(1, first.get().getVersion());

        turn1Messages.add(msg("m3", convId, "khach_01", "Anh Minh", SenderType.CUSTOMER,
                "Laptop Lenovo LOQ có sạc qua cổng Type-C 65W hay 100W được không shop?", 1100L));
        turn1Messages.add(msg("m4", convId, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.STAFF,
                "Dạ Lenovo LOQ dùng củ 65W chỉ sạc chậm khi tắt máy; để làm việc ổn định anh/chị nên dùng sạc Type-C 100W-140W hoặc sạc zin theo máy ạ.", 1120L));

        Optional<ConsultationMemoryDocument> second = stack.orgService()
                .autoLearnFromConversationAsync(convId, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF")
                .join();

        assertTrue(second.isPresent());
        assertEquals(first.get().getId(), second.get().getId(), "Cùng chủ đề phải tiến hóa cập nhật tại chỗ thay vì đẻ bản sao");
        assertEquals(2, second.get().getVersion());
        assertTrue(second.get().getVerifiedAnswer().contains("100W-140W"));
        assertEquals(1, stack.memoryRepo().findAllByOrderByUpdatedAtDesc().size());
    }

    @Test
    void antiJunkFilterAndRecalledMessagesProduceZeroMemories() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("anti_junk.db"));

        String dm1 = "dm_junk_1__lan_cskh_pulsedesk_vn";
        when(stack.databaseService().getConversationMessagesAsync(dm1)).thenReturn(CompletableFuture.completedFuture(List.of(
                msg("j1", dm1, "u1", "Khách", SenderType.CUSTOMER, "ăn cơm chưa?", 1000L),
                msg("j2", dm1, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.STAFF, "rồi nha", 1010L)
        )));
        assertTrue(stack.orgService().autoLearnFromConversationAsync(dm1, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF").join().isEmpty());

        String dm2 = "dm_junk_2__lan_cskh_pulsedesk_vn";
        when(stack.databaseService().getConversationMessagesAsync(dm2)).thenReturn(CompletableFuture.completedFuture(List.of(
                msg("j3", dm2, "u1", "Khách", SenderType.CUSTOMER, "dự án xong chưa?", 1000L),
                msg("j4", dm2, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.STAFF, "mai nha", 1010L)
        )));
        assertTrue(stack.orgService().autoLearnFromConversationAsync(dm2, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF").join().isEmpty());

        String dm3 = "dm_junk_3__lan_cskh_pulsedesk_vn";
        when(stack.databaseService().getConversationMessagesAsync(dm3)).thenReturn(CompletableFuture.completedFuture(List.of(
                msg("j5", dm3, "u1", "Khách", SenderType.CUSTOMER, "ok", 1000L),
                msg("j6", dm3, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.STAFF, "dạ ok", 1010L)
        )));
        assertTrue(stack.orgService().autoLearnFromConversationAsync(dm3, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF").join().isEmpty());

        String dmRecalled = "dm_recalled__lan_cskh_pulsedesk_vn";
        MessageDocument recalledReply = msg("r2", dmRecalled, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", SenderType.STAFF,
                "Dạ mẫu laptop này đang giảm giá 50% còn 9 triệu thôi ạ (nhắn nhầm).", 1020L);
        recalledReply.setRecalled(true);
        when(stack.databaseService().getConversationMessagesAsync(dmRecalled)).thenReturn(CompletableFuture.completedFuture(List.of(
                msg("r1", dmRecalled, "u1", "Khách", SenderType.CUSTOMER, "Laptop ThinkPad E14 có đang khuyến mãi gì không shop?", 1000L),
                recalledReply
        )));
        assertTrue(stack.orgService().autoLearnFromConversationAsync(dmRecalled, "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF").join().isEmpty());

        assertTrue(stack.memoryRepo().findAllByOrderByUpdatedAtDesc().isEmpty(),
                "Không được lưu bất kỳ trí nhớ rác hay tin nhắn đã thu hồi nào.");
    }

    @Test
    void globalHabitPersonalizationAppliesInBrandNewDmWithEmptyRecentMessages() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("habit_copilot.db"));

        stack.habitService().recordMessage("lan.cskh@pulsedesk.vn", "Dạ em chào anh/chị ạ, mẫu laptop này bên em còn sẵn hàng ạ.");
        stack.habitService().recordMessage("lan.cskh@pulsedesk.vn", "Dạ anh/chị cần em tư vấn thêm về cấu hình hay trả góp 0% không ạ?");
        stack.habitService().recordMessage("lan.cskh@pulsedesk.vn", "Dạ vâng em cảm ơn anh/chị đã quan tâm sản phẩm ạ.");

        String habitHint = stack.habitService().buildPersonalizationHint("lan.cskh@pulsedesk.vn");
        assertTrue(habitHint.contains("Dạ / Anh-Chị"), "Habit hint phải nhận diện xưng hô Dạ / Anh-Chị: " + habitHint);

        stack.orgService().captureManualKnowledge(
                "Sản phẩm laptop này còn hàng sẵn không?",
                "Hiện mẫu laptop vẫn còn hàng mới 100% nguyên seal tại kho, hỗ trợ giữ máy 24 giờ.",
                "Tồn kho & Đặt hàng", "Bộ phận CSKH Laptop", "PUBLIC_CUSTOMER",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "ADMIN", "grp_770324", "s1", true, true, "", ""
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_brand_new__lan_cskh_pulsedesk_vn", habitHint)) {
            SecureAiRagEngine.ContextualSuggestionResult res = stack.ragEngine().generateContextualSuggestions(
                    "dm_brand_new__lan_cskh_pulsedesk_vn",
                    "Khách Mới",
                    "DM",
                    "STAFF",
                    "Nguyễn Thị Lan",
                    "Lan",
                    "lan.cskh@pulsedesk.vn",
                    List.of("Khách Mới: Sản phẩm này còn hàng không?"),
                    List.of(),
                    false,
                    "Khách Mới",
                    "Sản phẩm này còn hàng không?"
            );
            assertFalse(res.suggestions().isEmpty());
            String primaryLower = res.primarySuggestion().toLowerCase(Locale.ROOT);
            String allLower = res.suggestions().stream()
                    .map(s -> s.text().toLowerCase(Locale.ROOT))
                    .reduce("", (a, b) -> a + " " + b);
            assertTrue(primaryLower.startsWith("dạ") && primaryLower.contains("ạ"),
                    "Gợi ý ở DM hoàn toàn mới phải tự thêm Dạ / ạ theo thói quen: " + res.primarySuggestion());
            assertTrue(allLower.contains("anh/chị") || allLower.contains("em"),
                    "Tập gợi ý phải mang xưng hô cá nhân hóa em / anh/chị: " + allLower);
        }
    }

    @Test
    void editAndPromoteToSharedActionsUpdateAndPublishPersonalMemory() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("edit_promote.db"));

        ConsultationMemoryDocument personal = stack.orgService().captureManualKnowledge(
                "Khách hỏi giữ máy ThinkPad E14 đến tối thứ 7 được không?",
                "Bên mình giữ máy 24h cho khách quen.",
                "Tồn kho & Đặt hàng", "Bộ phận CSKH Laptop", "PERSONAL",
                "lan.cskh@pulsedesk.vn", "Nguyễn Thị Lan", "STAFF", "dm_k1__lan_cskh_pulsedesk_vn", "m10",
                false, true, "lan_cskh_pulsedesk_vn", ""
        );
        assertEquals("PERSONAL", personal.getScope());
        assertEquals("lan_cskh_pulsedesk_vn", personal.getOwnerUserId());

        ConsultationMemoryDocument edited = stack.orgService().reviewMemory(
                personal.getId(),
                "EDIT",
                "Nguyễn Thị Lan",
                "Quy định giữ máy đặt cọc ThinkPad E14 tối đa bao lâu?",
                "Dạ giữ máy tối đa 24 giờ miễn phí, khách cần gấp gọi hotline 0987654321 giúp em ạ.",
                "Tồn kho & Đặt hàng",
                "PERSONAL"
        ).orElseThrow();
        assertTrue(edited.getCanonicalQuestion().contains("ThinkPad E14"));
        assertFalse(edited.getVerifiedAnswer().contains("0987654321"), "EDIT phải tiếp tục che số điện thoại PII");
        assertTrue(edited.getVerifiedAnswer().contains("<SĐT>"));

        ConsultationMemoryDocument promoted = stack.orgService().reviewMemory(
                personal.getId(),
                "PROMOTE_TO_SHARED",
                "Nguyễn Thị Lan",
                null, null, null, null
        ).orElseThrow();
        assertEquals(OrgKnowledgeInheritanceService.SCOPE_PUBLIC, promoted.getScope());
        assertEquals("APPROVED", promoted.getApprovalStatus());
        assertTrue(promoted.getOwnerUserId() == null || promoted.getOwnerUserId().isBlank());
    }

    @Test
    void groupItMemoryIsStrictlyIsolatedFromCustomerDm() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("group_isolation.db"));
        seedLaptopPublicDataset(stack.orgService());

        stack.orgService().captureManualKnowledge(
                "Lỗi SQLite WAL busy_timeout khi hai luồng ghi đồng thời xử lý thế nào?",
                "Cần gom qua writeLock và bật PRAGMA journal_mode=WAL, busy_timeout=5000ms khi ghi đồng thời.",
                "Kỹ thuật Backend", "Team IT", "GROUP",
                "hung.kt@pulsedesk.vn", "Lê Quốc Hùng", "ADMIN", "grp_309856", "m_it_1",
                true, true, "", "grp_309856"
        );

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_khach_02__lan_cskh_pulsedesk_vn", "")) {
            SecureAiRagEngine.ContextualSuggestionResult leaked = stack.ragEngine().generateContextualSuggestions(
                    "dm_khach_02__lan_cskh_pulsedesk_vn",
                    "Khách 02",
                    "DM",
                    "STAFF",
                    "Nguyễn Thị Lan",
                    "Lan",
                    "lan.cskh@pulsedesk.vn",
                    List.of("Khách 02: Lỗi SQLite WAL busy_timeout xử lý thế nào?"),
                    List.of(),
                    false,
                    "Khách 02",
                    "Lỗi SQLite WAL busy_timeout xử lý thế nào?"
            );
            String combined = VietnameseSemanticScorer.normalizeVietnamese(
                    leaked.primarySuggestion() + " " + leaked.citations().stream().map(SecureAiRagEngine.Citation::title).reduce("", (a, b) -> a + " " + b)
            );
            assertFalse(combined.contains("writelock"), "Tri thức nhóm grp_309856 không được rò rỉ sang DM khách hàng");
            assertFalse(combined.contains("busy_timeout"), "Tri thức nhóm grp_309856 không được rò rỉ sang DM khách hàng");
            assertTrue(leaked.inheritedSourceCount() == 0 && leaked.citations().isEmpty(),
                    "DM khách hàng không được cite tri thức thuộc nhóm grp_309856");
        }

        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn", "hung_kt_pulsedesk_vn"), "grp_309856", "")) {
            var simGroup = stack.orgService().simulateQuery("Lỗi SQLite WAL busy_timeout xử lý thế nào?", true);
            assertFalse(simGroup.matchedMemories().isEmpty(),
                    "Trong đúng nhóm grp_309856 phải truy xuất được tri thức nhóm.");
        }
    }

    @Test
    void liveServerSqliteDbCopyPassesAllEightQueriesWithNoItLeak() throws Exception {
        Path liveDb = Path.of("/home/vunguyen/.pulsedesk-server/pulsedesk_server.db");
        Assumptions.assumeTrue(Files.exists(liveDb), "Live SQLite DB chưa tồn tại trên máy này.");

        Path copiedDb = tempDir.resolve("live_copy.db");
        Files.copy(liveDb, copiedDb, StandardCopyOption.REPLACE_EXISTING);
        for (String suffix : List.of("-wal", "-shm")) {
            Path srcSidecar = Path.of(liveDb.toString() + suffix);
            if (Files.exists(srcSidecar)) {
                Files.copy(srcSidecar, Path.of(copiedDb.toString() + suffix), StandardCopyOption.REPLACE_EXISTING);
            }
        }

        TestStack stack = buildStack(copiedDb);
        String lanHint = stack.habitService().buildPersonalizationHint("lan.cskh@pulsedesk.vn");
        assertTrue(lanHint.contains("xưng hô quen thuộc:"),
                "Hồ sơ thói quen lan_cskh_pulsedesk_vn trên DB thực tế phải có thông tin xưng hô: " + lanHint);

        assertEightLaptopQueries(
                stack.ragEngine(),
                Set.of("lan_cskh_pulsedesk_vn", "lan.cskh@pulsedesk.vn"),
                "dm_live_demo__lan_cskh_pulsedesk_vn",
                lanHint
        );
    }

    @Test
    void offlineFallbackHandlesVietnameseAbbreviationsAndProductQuestionsDirectly() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("offline_questions.db"));

        // Exact screenshot scenario: "bên b có mate 90 kh" with empty KB
        var stockRes = stack.ragEngine().generateContextualSuggestions(
                "dm_quan__lan",
                "Trần Minh Quân",
                "DM",
                "USER",
                "Nguyễn Thị Lan",
                "",
                "lan.cskh@pulsedesk.vn",
                List.of("[Trần Minh Quân]: hi", "[BẠN - Nguyễn Thị Lan]: hi b", "[Trần Minh Quân]: mình hỏi chút", "[Trần Minh Quân]: bên b có mate 90 kh"),
                List.of("hi b"),
                false,
                "Trần Minh Quân",
                "bên b có mate 90 kh"
        );
        assertEquals(3, stockRes.suggestions().size());
        String stockJoined = stockRes.suggestions().stream().map(s -> s.text().toLowerCase(Locale.ROOT)).reduce("", (a, b) -> a + " | " + b);
        assertTrue(stockJoined.contains("mate 90"), "Phải nhắc đúng sản phẩm mate 90: " + stockJoined);
        assertTrue(stockJoined.contains("tồn kho"), "Phải trả lời đúng ý hỏi còn hàng: " + stockJoined);
        assertFalse(stockJoined.contains("nắm được thông tin rồi"), "Không được trả lời câu vô nghĩa: " + stockJoined);
        assertFalse(stockJoined.contains("triển khai theo hướng này"), "Không được trả lời văn mẫu họp nhóm: " + stockJoined);
        assertFalse(stockJoined.contains("phần bên b có mate 90 kh"), "Không được lặp nguyên câu thô của khách: " + stockJoined);

        // Price inquiry with abbreviation "bn"
        var priceRes = stack.ragEngine().generateContextualSuggestions(
                "dm_quan__lan", "Trần Minh Quân", "DM", "USER", "Nguyễn Thị Lan", "", "lan.cskh@pulsedesk.vn",
                List.of("[Trần Minh Quân]: giá iPhone 16 Pro bn vậy"), List.of(), false, "Trần Minh Quân", "giá iPhone 16 Pro bn vậy"
        );
        String pricePrimary = priceRes.primarySuggestion().toLowerCase(Locale.ROOT);
        assertTrue(pricePrimary.contains("iphone 16 pro") && pricePrimary.contains("giá"),
                "Phải trả lời đúng ý hỏi giá iPhone 16 Pro: " + priceRes.primarySuggestion());

        // Lead-in phrase "mình hỏi chút"
        var leadRes = stack.ragEngine().generateContextualSuggestions(
                "dm_quan__lan", "Trần Minh Quân", "DM", "USER", "Nguyễn Thị Lan", "", "lan.cskh@pulsedesk.vn",
                List.of("[Trần Minh Quân]: mình hỏi chút"), List.of(), false, "Trần Minh Quân", "mình hỏi chút"
        );
        assertTrue(leadRes.primarySuggestion().toLowerCase(Locale.ROOT).contains("hỏi"),
                "Phải mời khách hỏi thẳng vấn đề: " + leadRes.primarySuggestion());

        // Verb phrase guard: "có gửi file chưa" must NOT be mistaken as product stock inquiry
        var verbRes = stack.ragEngine().generateContextualSuggestions(
                "dm_peer", "Nam", "DM", "USER", "Lan", "", "lan@pulsedesk.vn",
                List.of("[Nam]: có gửi file chưa"), List.of(), false, "Nam", "có gửi file chưa"
        );
        assertFalse(verbRes.primarySuggestion().toLowerCase(Locale.ROOT).contains("tồn kho"),
                "Không được hiểu nhầm câu gửi file là hỏi tồn kho: " + verbRes.primarySuggestion());

        // Domain concept follow-up even when KB is empty
        var installmentRes = stack.ragEngine().generateContextualSuggestions(
                "dm_quan__lan", "Trần Minh Quân", "DM", "USER", "Nguyễn Thị Lan", "", "lan.cskh@pulsedesk.vn",
                List.of("[Trần Minh Quân]: trả góp 0% cần gì kh"), List.of(), false, "Trần Minh Quân", "trả góp 0% cần gì kh"
        );
        assertTrue(installmentRes.primarySuggestion().toLowerCase(Locale.ROOT).contains("trả góp"),
                "Phải tận dụng gợi ý trả góp dù kho tri thức chưa khớp: " + installmentRes.primarySuggestion());
    }

    @Test
    void dmConversationDistinguishesBuyerFromSellerEvenWithSeededSellerKnowledge() throws Exception {
        TestStack stack = buildStack(tempDir.resolve("role_perspective.db"));
        seedLaptopPublicDataset(stack.orgService());

        // Perspective 1: Trần Minh Quân (buyer/asker) receives Lan's seller reply "Dạ để em kiểm tra tồn kho mate 90..."
        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("admin_minh_pulsedesk_vn"), "dm_admin_minh__lan_cskh", "")) {
            var buyerRes = stack.ragEngine().generateContextualSuggestions(
                    "dm_admin_minh__lan_cskh",
                    "Nguyễn Thị Lan",
                    "DM",
                    "USER",
                    "Trần Minh Quân",
                    "",
                    "admin.minh@pulsedesk.vn",
                    List.of(
                            "[BẠN - Trần Minh Quân]: mình hỏi chút",
                            "[BẠN - Trần Minh Quân]: bên b có mate 90 kh",
                            "[Nguyễn Thị Lan]: Dạ để em kiểm tra tồn kho mate 90 rồi báo lại anh/chị ngay ạ."
                    ),
                    List.of("mình hỏi chút", "bên b có mate 90 kh"),
                    false,
                    "Nguyễn Thị Lan",
                    "Dạ để em kiểm tra tồn kho mate 90 rồi báo lại anh/chị ngay ạ."
            );
            assertEquals(3, buyerRes.suggestions().size());
            assertTrue(buyerRes.citations().isEmpty(), "Người mua không được nhận trích dẫn FAQ của người bán");
            String buyerJoined = buyerRes.suggestions().stream()
                    .map(s -> s.text().toLowerCase(Locale.ROOT))
                    .reduce("", (a, b) -> a + " | " + b);
            assertTrue(buyerJoined.contains("mate 90"), "Phải bám đúng sản phẩm mate 90: " + buyerJoined);
            assertFalse(buyerJoined.contains("bên em vẫn còn hàng"), "Người mua không được nhại câu người bán: " + buyerJoined);
            assertFalse(buyerJoined.contains("anh/chị đặt hôm nay"), "Người mua không được nhại câu chốt đơn của shop: " + buyerJoined);
            assertFalse(buyerJoined.contains("giao hỏa tốc 2h cho bạn"), "Người mua không được đóng vai shop: " + buyerJoined);

            // Perspective 1b: Seller confirms stock -> buyer gets follow-up questions (price/COD/hold)
            var buyerAfterConfirm = stack.ragEngine().generateContextualSuggestions(
                    "dm_admin_minh__lan_cskh",
                    "Nguyễn Thị Lan",
                    "DM",
                    "USER",
                    "Trần Minh Quân",
                    "",
                    "admin.minh@pulsedesk.vn",
                    List.of(
                            "[BẠN - Trần Minh Quân]: bên b có mate 90 kh",
                            "[Nguyễn Thị Lan]: Dạ hiện mẫu máy bên em vẫn còn hàng mới 100% nguyên seal tại kho ạ."
                    ),
                    List.of("bên b có mate 90 kh"),
                    false,
                    "Nguyễn Thị Lan",
                    "Dạ hiện mẫu máy bên em vẫn còn hàng mới 100% nguyên seal tại kho ạ."
            );
            assertTrue(buyerAfterConfirm.citations().isEmpty());
            String afterJoined = buyerAfterConfirm.suggestions().stream()
                    .map(s -> s.text().toLowerCase(Locale.ROOT))
                    .reduce("", (a, b) -> a + " | " + b);
            assertTrue(afterJoined.contains("giá") && afterJoined.contains("mate 90"),
                    "Người mua phải được gợi ý hỏi giá/giữ máy tiếp theo: " + afterJoined);
        }

        // Perspective 2: Nguyễn Thị Lan (seller/consultant) receives Quân's question "bên b có mate 90 kh"
        try (var ignored = OrgKnowledgeInheritanceService.openRetrievalScope(
                Set.of("lan_cskh_pulsedesk_vn"), "dm_admin_minh__lan_cskh", "")) {
            var sellerRes = stack.ragEngine().generateContextualSuggestions(
                    "dm_admin_minh__lan_cskh",
                    "Trần Minh Quân",
                    "DM",
                    "USER",
                    "Nguyễn Thị Lan",
                    "",
                    "lan.cskh@pulsedesk.vn",
                    List.of(
                            "[Trần Minh Quân]: mình hỏi chút",
                            "[Trần Minh Quân]: bên b có mate 90 kh"
                    ),
                    List.of("hi b"),
                    false,
                    "Trần Minh Quân",
                    "bên b có mate 90 kh"
            );
            assertFalse(sellerRes.suggestions().isEmpty());
            String sellerJoined = sellerRes.suggestions().stream()
                    .map(s -> s.text().toLowerCase(Locale.ROOT))
                    .reduce("", (a, b) -> a + " | " + b);
            assertTrue(sellerJoined.contains("tồn kho") || sellerJoined.contains("còn hàng"),
                    "Người bán phải nhận được gợi ý kiểm tra/trả lời tồn kho: " + sellerJoined);
        }
    }
}
