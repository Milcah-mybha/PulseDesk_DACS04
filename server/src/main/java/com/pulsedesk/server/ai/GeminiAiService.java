package com.pulsedesk.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.model.KnowledgeBaseDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Service tích hợp trực tiếp Google Gemini 1.5/2.0 Flash & text-embedding-004:
 * 1. Gọi REST API sinh nội dung (Content Generation) có tiếp nạp ngữ cảnh RAG (Retrieval-Augmented Generation).
 * 2. Vector hóa nội dung văn bản (Text Embedding) để lưu vào SQLite phía Server.
 * 3. Tự động fallback mượt mà về động cơ nội bộ nếu chưa nhập API Key hoặc khi mất mạng.
 */
@Service
public class GeminiAiService {

    private static final Logger log = LoggerFactory.getLogger(GeminiAiService.class);

    private static final String GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final String DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite";
    private static final double CONTEXTUAL_RELEVANCE_THRESHOLD = 0.40;

    @Value("${pulsedesk.ai.gemini.api-key:}")
    private volatile String apiKey;

    @Value("${pulsedesk.ai.gemini.model:gemini-3.5-flash-lite}")
    private volatile String modelName = DEFAULT_GEMINI_MODEL;

    @Value("${pulsedesk.ai.gemini.embedding-model:gemini-embedding-001}")
    private String embeddingModelName = "gemini-embedding-001";

    @Value("${pulsedesk.ai.gemini.temperature:0.2}")
    private double temperature = 0.2;

    private volatile long googleSearchDisabledUntilMs = 0L;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public record DistilledQa(String question, String answer, String category, List<String> tags) {}
    public record ContextualSuggestionOption(String text, String sourceLabel, double confidence) {}
    public record ExtractedMemoryDraft(String category, String question, String answer) {}

    public static String resolveEffectiveModelName(String configuredModel) {
        if (configuredModel == null || configuredModel.isBlank()) {
            return DEFAULT_GEMINI_MODEL;
        }
        return configuredModel.trim();
    }

    private static boolean isRunningUnderTest() {
        return System.getProperty("org.gradle.internal.worker.tmpdir") != null;
    }

    private static Path localOverrideFilePath() {
        return Path.of(System.getProperty("user.home"), ".pulsedesk-server", "gemini.properties");
    }

    @PostConstruct
    void loadLocalOverrideIfNeeded() {
        modelName = resolveEffectiveModelName(modelName);
        if (isConfigured() || isRunningUnderTest()) {
            return;
        }
        Path p = localOverrideFilePath();
        if (!Files.exists(p)) {
            return;
        }
        try {
            java.util.Properties props = new java.util.Properties();
            try (var in = Files.newInputStream(p)) {
                props.load(in);
            }
            String savedKey = props.getProperty("apiKey", "").trim();
            String savedModel = props.getProperty("model", "").trim();
            if (!savedKey.isBlank()) {
                this.apiKey = savedKey;
            }
            if (!savedModel.isBlank()) {
                this.modelName = resolveEffectiveModelName(savedModel);
            }
            if (isConfigured()) {
                log.info("Đã nạp cấu hình Gemini API Key từ '{}' (Model: {})", p, this.modelName);
            }
        } catch (Exception ex) {
            log.warn("Không thể đọc cấu hình Gemini cục bộ: {}", ex.getMessage());
        }
    }

    // Cập nhật nóng Gemini API Key và tên model lúc Server đang chạy, lưu cấu hình không cần restart
    public synchronized void updateRuntimeConfig(String newApiKey, String newModel) {
        this.apiKey = newApiKey == null ? "" : newApiKey.trim();
        this.googleSearchDisabledUntilMs = 0L;
        if (newModel != null && !newModel.isBlank()) {
            this.modelName = resolveEffectiveModelName(newModel);
        } else {
            this.modelName = resolveEffectiveModelName(this.modelName);
        }
        if (isRunningUnderTest()) {
            return;
        }
        try {
            Path p = localOverrideFilePath();
            Files.createDirectories(p.getParent());
            java.util.Properties props = new java.util.Properties();
            props.setProperty("apiKey", this.apiKey);
            props.setProperty("model", this.modelName);
            try (var out = Files.newOutputStream(p)) {
                props.store(out, "PulseDesk Gemini runtime config");
            }
        } catch (Exception ex) {
            log.warn("Không thể lưu cấu hình Gemini xuống đĩa: {}", ex.getMessage());
        }
    }

    public String getActiveModelName() {
        return resolveEffectiveModelName(modelName);
    }

    public String getMaskedApiKey() {
        if (!isConfigured()) {
            return "";
        }
        String clean = apiKey.trim();
        if (clean.length() <= 8) {
            return "••••";
        }
        return clean.substring(0, 4) + "••••" + clean.substring(clean.length() - 4);
    }

    public boolean isConfigured() {
        if (apiKey == null) {
            return false;
        }
        String trimmed = apiKey.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return !lower.contains("your_api_key")
                && !lower.contains("your-gemini-api-key")
                && !(trimmed.startsWith("<") && trimmed.endsWith(">"));
    }

    /**
     * Sinh câu trả lời RAG qua Google Gemini dựa trên ngữ cảnh tri thức đã xác thực từ SQLite.
     */
    public CompletableFuture<String> generateRagResponseAsync(String userQuestion, List<KnowledgeBaseDocument> contextDocs) {
        if (!isConfigured()) {
            log.info("Gemini API Key chưa cấu hình. Sử dụng bộ tổng hợp RAG chuẩn nội bộ.");
            return CompletableFuture.completedFuture(fallbackSynthesis(userQuestion, contextDocs));
        }

        return CompletableFuture.supplyAsync(() -> {
            StringBuilder contextBuilder = new StringBuilder();
            if (contextDocs != null && !contextDocs.isEmpty()) {
                contextBuilder.append("=== NGUỒN TRI THỨC THAM CHIẾU TỪ PULSEDESK (GROUNDING DATA) ===\n");
                for (int i = 0; i < contextDocs.size(); i++) {
                    KnowledgeBaseDocument doc = contextDocs.get(i);
                    contextBuilder.append("[").append(i + 1).append("] Tiêu đề: ").append(doc.getTitle()).append("\n");
                    contextBuilder.append("Phân loại: ").append(doc.getCategory()).append("\n");
                    contextBuilder.append("Nội dung: ").append(doc.getContent()).append("\n\n");
                }
            } else {
                contextBuilder.append("(Không tìm thấy tài liệu phù hợp trong kho tri thức)\n");
            }

            String prompt = String.format(
                    "%s\n=== CÂU HỎI CỦA NGƯỜI DÙNG ===\n%s\n\n" +
                    "Yêu cầu:\n" +
                    "- Trả lời bằng tiếng Việt lịch sự, chuyên nghiệp của nhân viên CSKH PulseDesk.\n" +
                    "- Bám sát thông tin trong nguồn tri thức tham chiếu ở trên. Không bịa đặt thông tin ngoài tài liệu.\n" +
                    "- Nêu rõ trích dẫn tên chính sách/quy định ở phần cuối câu trả lời.",
                    contextBuilder, userQuestion
            );

            String systemInstruction = "Bạn là Trợ lý AI CSKH & Tư vấn nội bộ PulseDesk (Doanh nghiệp SME). " +
                    "Nhiệm vụ của bạn là giải đáp chính xác, bảo mật, trung thực dựa trên tài liệu được cung cấp.";

            List<Map<String, Object>> contents = List.of(
                    Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))
            );
            String answer = callGeminiText(systemInstruction, contents, temperature, 1024, 15);
            return answer != null && !answer.isBlank()
                    ? answer
                    : fallbackSynthesis(userQuestion, contextDocs);
        });
    }

    /**
     * Sinh câu trả lời Hybrid RAG tổng hợp cả Tài liệu Chính thức + Kinh nghiệm Kế thừa từ toàn đội ngũ tư vấn viên,
     * hỗ trợ lịch sử hội thoại nhiều lượt (Multi-turn) và chế độ Copilot soạn câu trả lời nhanh.
     */
    public CompletableFuture<String> generateHybridRagResponseAsync(
            String userQuestion,
            List<Map<String, String>> chatHistory,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories,
            String userRole,
            String mode
    ) {
        boolean isCopilotMode = "COPILOT".equalsIgnoreCase(mode);
        boolean isStaffOrAdmin = userRole != null &&
                (userRole.toUpperCase(Locale.ROOT).contains("ADMIN") || userRole.toUpperCase(Locale.ROOT).contains("STAFF"));

        if (!isConfigured()) {
            return CompletableFuture.completedFuture(
                    fallbackHybridSynthesis(userQuestion, officialDocs, inheritedMemories, isStaffOrAdmin, isCopilotMode)
            );
        }

        return CompletableFuture.supplyAsync(() -> {
            StringBuilder grounding = new StringBuilder();
            if (officialDocs != null && !officialDocs.isEmpty()) {
                grounding.append("=== TẦNG 1: TÀI LIỆU & QUY ĐỊNH CHÍNH THỨC CÔNG TY ===\n");
                for (int i = 0; i < officialDocs.size(); i++) {
                    var item = officialDocs.get(i);
                    KnowledgeBaseDocument doc = item.doc();
                    grounding.append("[KB-").append(i + 1).append("] (Khớp ")
                            .append(Math.round(item.score() * 100)).append("%) ")
                            .append(doc.getTitle()).append(" [").append(doc.getCategory()).append("]\n")
                            .append(doc.getContent()).append("\n\n");
                }
            }

            if (inheritedMemories != null && !inheritedMemories.isEmpty()) {
                grounding.append("=== TẦNG 2: KINH NGHIỆM TƯ VẤN KẾ THỪA TỪ ĐỘI NGŨ PULSEDESK ===\n");
                for (int i = 0; i < inheritedMemories.size(); i++) {
                    var item = inheritedMemories.get(i);
                    var mem = item.memory();
                    String sourceLabel = isStaffOrAdmin
                            ? mem.getContributorName() + " • " + mem.getDepartment()
                            : mem.getDepartment();
                    grounding.append("[ORG-").append(i + 1).append("] (Khớp ")
                            .append(Math.round(item.score() * 100)).append("% | Nguồn: ")
                            .append(sourceLabel).append(")\n")
                            .append("Tình huống: ").append(mem.getCanonicalQuestion()).append("\n")
                            .append("Hướng xử lý chuẩn: ").append(mem.getVerifiedAnswer()).append("\n\n");
                }
            }

            if (grounding.isEmpty()) {
                grounding.append("(Chưa tìm thấy tài liệu hoặc kinh nghiệm phù hợp trong kho tri thức)\n");
            }

            String systemInstruction = isCopilotMode
                    ? "Bạn là AI Copilot hỗ trợ tư vấn viên CSKH PulseDesk. Dựa vào nguồn tri thức chuẩn và kinh nghiệm xử lý của đồng nghiệp, hãy soạn ĐÚNG 1 câu phản hồi ngắn gọn (1-2 câu), lịch sự, chuyên nghiệp bằng tiếng Việt để nhân viên gửi ngay cho khách. Không kèm tiêu đề hay ngoặc kép."
                    : "Bạn là Chatbot CSKH & Tư vấn nội bộ thông minh của doanh nghiệp PulseDesk, được kế thừa tri thức từ toàn bộ tư vấn viên trong công ty. Hãy trả lời chính xác, rõ ràng bằng tiếng Việt dựa trên 2 tầng nguồn được cung cấp; ưu tiên quy chuẩn chính thức nếu có xung đột và ghi chú rõ nguồn tham khảo ngắn gọn ở cuối.";

            List<Map<String, Object>> contents = new ArrayList<>();
            if (chatHistory != null && !chatHistory.isEmpty()) {
                int start = Math.max(0, chatHistory.size() - 6);
                for (int i = start; i < chatHistory.size(); i++) {
                    Map<String, String> turn = chatHistory.get(i);
                    String text = turn.getOrDefault("text", "").trim();
                    if (text.isEmpty()) continue;
                    String role = "model".equalsIgnoreCase(turn.get("role")) ? "model" : "user";
                    contents.add(Map.of("role", role, "parts", List.of(Map.of("text", text))));
                }
            }

            String userPrompt = grounding + "\n=== CÂU HỎI HIỆN TẠI ===\n" + userQuestion;
            contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt))));

            String answer = callGeminiText(systemInstruction, contents, isCopilotMode ? 0.3 : temperature, isCopilotMode ? 240 : 1024, 15);
            if (answer != null && !answer.isBlank()) {
                return isCopilotMode ? answer.trim().replaceAll("^\"|\"$", "") : answer;
            }
            return fallbackHybridSynthesis(userQuestion, officialDocs, inheritedMemories, isStaffOrAdmin, isCopilotMode);
        });
    }

    /**
     * Trợ lý AI tích hợp ngay trong từng đoạn chat:
     * đọc ngữ cảnh gần nhất của cuộc hội thoại + Trí nhớ Tổ chức + Tài liệu Chính thức
     * để tóm tắt, trích xuất đầu việc, soạn câu trả lời mẫu, viết lại lịch sự hoặc giải đáp câu hỏi.
     */
    public CompletableFuture<String> generateInChatAssistantResponseAsync(
            String userInstruction,
            String conversationTitle,
            List<String> recentConversationLines,
            List<Map<String, String>> assistantHistory,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories
    ) {
        return generateInChatAssistantResponseAsync(
                userInstruction, conversationTitle, recentConversationLines, assistantHistory,
                officialDocs, inheritedMemories, "", "", "", false
        );
    }

    /**
     * Trợ lý AI tích hợp ngay trong từng đoạn chat:
     * đọc ngữ cảnh gần nhất của cuộc hội thoại (phân biệt rõ [BẠN - ...] và người đối thoại),
     * áp dụng đúng chủ thể hỏi, tài liệu chính thức & Trí nhớ AI liên quan trực tiếp.
     */
    public CompletableFuture<String> generateInChatAssistantResponseAsync(
            String userInstruction,
            String conversationTitle,
            List<String> recentConversationLines,
            List<Map<String, String>> assistantHistory,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories,
            String callerDisplayName,
            String conversationType,
            String habitHint,
            boolean isPublicMention
    ) {
        List<String> cleanedTranscript = filterCleanConversationLines(recentConversationLines);
        if (!isConfigured()) {
            return CompletableFuture.completedFuture(
                    fallbackInChatAssistant(
                            userInstruction, conversationTitle, cleanedTranscript,
                            assistantHistory, officialDocs, inheritedMemories,
                            callerDisplayName, conversationType, habitHint, isPublicMention
                    )
            );
        }

        return CompletableFuture.supplyAsync(() -> {
            String safeTitle = (conversationTitle != null && !conversationTitle.isBlank()) ? conversationTitle.trim() : "Đoạn chat";
            String safeCaller = (callerDisplayName != null && !callerDisplayName.isBlank()) ? callerDisplayName.trim() : "Người dùng";
            String convType = (conversationType != null && !conversationType.isBlank()) ? conversationType.trim().toUpperCase(Locale.ROOT) : "DM";
            LocalDateTime now = LocalDateTime.now();

            StringBuilder context = new StringBuilder();
            context.append("=== THÔNG TIN PHIÊN CHAT ===\n")
                    .append("- Thời điểm hiện tại: ").append(formatVietnameseDate(now.toLocalDate()))
                    .append(" lúc ").append(now.format(DateTimeFormatter.ofPattern("HH:mm"))).append("\n")
                    .append("- Cuộc trò chuyện: ").append(safeTitle).append(" (Loại: ").append(convType).append(")\n")
                    .append("- Người đang hỏi AI: ").append(safeCaller)
                    .append(isPublicMention ? " (gọi @AI công khai trong phòng chat)\n\n" : " (hỏi riêng trong Chatbox AI)\n\n");

            String historyHeader = (!cleanedTranscript.isEmpty() && cleanedTranscript.size() <= 80)
                    ? "=== TOÀN BỘ LỊCH SỬ ĐOẠN CHAT (" + cleanedTranscript.size() + " tin nhắn) ===\n"
                    : "=== LỊCH SỬ ĐOẠN CHAT (hiển thị trọng tâm trên tổng " + cleanedTranscript.size() + " tin nhắn) ===\n";
            context.append(historyHeader);
            if (!cleanedTranscript.isEmpty()) {
                List<Integer> promptIndices = selectPromptLineIndices(userInstruction, cleanedTranscript, safeCaller, 80);
                for (int idx : promptIndices) {
                    context.append(formatLineForGeminiPrompt(cleanedTranscript.get(idx))).append("\n");
                }
            } else {
                context.append("(Chưa có tin nhắn nào trong đoạn chat)\n");
            }
            context.append("\n");

            if (habitHint != null && !habitHint.isBlank()) {
                context.append("=== PHONG CÁCH NGƯỜI HỎI (CHỈ THAM KHẢO KHI SOẠN TIN) ===\n")
                        .append(habitHint.trim()).append("\n\n");
            }

            if (officialDocs != null && !officialDocs.isEmpty()) {
                context.append("=== TẦNG 1: TÀI LIỆU CHÍNH THỨC PULSEDESK ===\n");
                for (int i = 0; i < officialDocs.size(); i++) {
                    var item = officialDocs.get(i);
                    KnowledgeBaseDocument doc = item.doc();
                    context.append("[KB-").append(i + 1).append("] (Khớp ")
                            .append(Math.round(item.score() * 100)).append("%) ")
                            .append(doc.getTitle()).append(": ").append(doc.getContent()).append("\n\n");
                }
            }

            boolean hasPersonalCatalog = false;
            if (inheritedMemories != null && !inheritedMemories.isEmpty()) {
                List<OrgKnowledgeInheritanceService.ScoredMemory> catalogMemories = new ArrayList<>();
                List<OrgKnowledgeInheritanceService.ScoredMemory> otherMemories = new ArrayList<>();
                for (var item : inheritedMemories) {
                    if (item != null && OrgKnowledgeInheritanceService.isProductCatalogMemory(item.memory())) {
                        catalogMemories.add(item);
                    } else if (item != null) {
                        otherMemories.add(item);
                    }
                }
                if (!catalogMemories.isEmpty()) {
                    hasPersonalCatalog = true;
                    context.append("=== TẦNG 2A: DANH MỤC SẢN PHẨM / KHO HÀNG HIỆN CÓ CỦA BẠN ===\n");
                    for (int i = 0; i < catalogMemories.size(); i++) {
                        var mem = catalogMemories.get(i).memory();
                        context.append("[SP-").append(i + 1).append("] ")
                                .append(mem.getCanonicalQuestion()).append(": ")
                                .append(mem.getVerifiedAnswer()).append("\n");
                    }
                    context.append("\n");
                }
                if (!otherMemories.isEmpty()) {
                    context.append("=== TẦNG 2: TRÍ NHỚ AI LIÊN QUAN ===\n");
                    for (int i = 0; i < otherMemories.size(); i++) {
                        var item = otherMemories.get(i);
                        var mem = item.memory();
                        context.append("[MEM-").append(i + 1).append("] (Khớp ")
                                .append(Math.round(item.score() * 100)).append("% | Nguồn: ")
                                .append(mem.getContributorName()).append(")\n")
                                .append("Hỏi: ").append(mem.getCanonicalQuestion()).append("\n")
                                .append("Đáp: ").append(mem.getVerifiedAnswer()).append("\n\n");
                    }
                }
            }

            String subjectRule = isPublicMention
                    ? "Bạn đang trả lời công khai cho @" + safeCaller + " trước các thành viên trong \"" + safeTitle + "\". "
                    : "Người đang hỏi riêng bạn là \"" + safeCaller + "\". Trong lịch sử chat, dòng [BẠN - ...] là lời của chính \"" + safeCaller + "\", còn [<Tên khác>] là của người đối thoại/thành viên khác. ";

            String toneRule = "SUPPORT".equals(convType)
                    ? "Giữ giọng lịch sự, tinh tế, thân thiện vừa phải. "
                    : "Hãy trò chuyện tự nhiên, duyên dáng, nhanh trí và có thể đùa nhẹ vui vẻ kiểu TikTok Tako (tùy tình huống, không sến hay thô); nếu user hỏi đùa hoặc tâm sự thì đáp hóm hỉnh, gần gũi. ";

            String catalogRule = hasPersonalCatalog
                    ? " ƯU TIÊN DANH MỤC SẢN PHẨM CỦA BẠN: Khi khách hỏi bên mình bán gì, có máy nào, nhờ tư vấn/gợi ý sản phẩm hoặc hỏi mẫu ngoài danh sách, BẮT BUỘC ưu tiên giới thiệu/gợi ý các sản phẩm cụ thể có trong DANH MỤC SẢN PHẨM HIỆN CÓ CỦA BẠN (nếu mẫu khách hỏi chưa có thì báo khéo chưa có và gợi ý các mẫu đang có)."
                    : "";

            String draftDirective = isDraftReplyRequest(userInstruction) ? extractDraftDirective(userInstruction) : "";
            String draftDirectiveRule = !draftDirective.isBlank()
                    ? " ĐẶC BIỆT: Người dùng đang yêu cầu SOẠN NỘI DUNG CỤ THỂ (\"" + draftDirective
                    + "\"). Hãy trả về trực tiếp tin nhắn hoàn chỉnh sẵn sàng gửi vào chat theo đúng yêu cầu đó, đúng giọng điệu \"" + safeCaller
                    + "\", KHÔNG trả lời câu hỏi chung chung kiểu 'xem giúp tin nhắn trên chưa'."
                    : "";

            String systemInstruction = "Bạn là Trợ lý AI thông minh (chạy trên Google Gemini) tích hợp trong khung chat PulseDesk. "
                    + subjectRule
                    + toneRule
                    + catalogRule
                    + "Trả lời tự nhiên, đi thẳng trọng tâm; với câu hỏi nhanh thì súc tích 1-3 câu, còn khi người dùng hỏi thông tin sản phẩm, so sánh hoặc nhờ soạn thông số/chi tiết thì trình bày đủ ý, rõ ràng theo gạch đầu dòng. "
                    + "Khi tìm kiếm tin nhắn theo chủ đề, hãy trích đúng nguyên văn câu phù hợp nhất trong ngoặc kép \"...\" kèm tên người gửi và giờ nhắn thay vì ghép nhầm sang tin khác chứa từ 'tin nhắn'. "
                    + "SUY LUẬN THỜI GIAN CHÍNH XÁC: dựa vào mốc thời gian hiện tại và timestamp [Tên | dd/MM/yyyy HH:mm] trên từng tin nhắn để quy đổi các từ như 'hôm nay', 'mai', 'mốt', 'tuần sau', 'thứ mấy' ra đúng ngày lịch thực tế (ví dụ ai đó nhắn 'mai nha' vào 22/12/2026 thì 'mai' là Thứ Tư, 23/12/2026). "
                    + "Nhớ ngữ cảnh các lượt hỏi trước trong Chatbox AI để hiểu câu hỏi nối tiếp ngắn như 'mai là ngày nào', 'nhắn lúc mấy giờ'. "
                    + "BẮT BUỘC phân biệt rạch ròi chủ thể: mọi dòng [BẠN - ...] là tin nhắn CỦA CHÍNH \"" + safeCaller + "\" (nếu được hỏi 'tôi hỏi gì / tôi nhắn gì', CHỈ xét các dòng [BẠN - ...]); mọi dòng [<Tên khác>] là của người đối thoại/khách hàng (nếu được hỏi 'khách hỏi gì / người kia hỏi gì / <Tên> hỏi gì', CHỈ xét các dòng của người đó). Đọc toàn bộ lịch sử chat được cung cấp, KHÔNG bịa thêm và KHÔNG kéo tài liệu quy trình CSKH nếu người dùng đang hỏi nội dung trong đoạn chat. "
                    + "Khi được nhờ soạn hoặc viết lại tin nhắn, nhập vai ĐÚNG \"" + safeCaller + "\" với xưng hô tự nhiên phù hợp chat " + convType + ", KHÔNG dùng mẫu câu CSKH cứng nhắc trừ khi là kênh SUPPORT."
                    + draftDirectiveRule;

            List<Map<String, Object>> contents = new ArrayList<>();
            if (assistantHistory != null && !assistantHistory.isEmpty()) {
                int start = Math.max(0, assistantHistory.size() - 6);
                for (int i = start; i < assistantHistory.size(); i++) {
                    Map<String, String> turn = assistantHistory.get(i);
                    String text = turn.getOrDefault("text", "").trim();
                    if (text.isEmpty()) continue;
                    String role = "model".equalsIgnoreCase(turn.get("role")) ? "model" : "user";
                    contents.add(Map.of("role", role, "parts", List.of(Map.of("text", text))));
                }
            }

            String userPrompt = context + "=== YÊU CẦU HIỆN TẠI ===\n" + userInstruction;
            contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt))));

            String normInstrForSearch = normalizeIntentVietnamese(userInstruction);
            boolean needExternalProductSearch = !isTranscriptQuestion(userInstruction, cleanedTranscript)
                    && (officialDocs == null || officialDocs.isEmpty())
                    && (inheritedMemories == null || inheritedMemories.isEmpty())
                    && (!draftDirective.isBlank()
                    || normInstrForSearch.contains("thong so")
                    || normInstrForSearch.contains("cau hinh")
                    || normInstrForSearch.contains("spec")
                    || normInstrForSearch.contains("gia tham khao")
                    || normInstrForSearch.contains("la gi")
                    || normInstrForSearch.contains("review")
                    || normInstrForSearch.contains("so sanh"));

            String answer = callGeminiText(systemInstruction, contents, 0.55, 900, 18, needExternalProductSearch);
            if (answer != null && !answer.isBlank()) {
                return answer.trim();
            }
            return fallbackInChatAssistant(
                    userInstruction, conversationTitle, cleanedTranscript,
                    assistantHistory, officialDocs, inheritedMemories,
                    callerDisplayName, conversationType, habitHint, isPublicMention
            );
        });
    }

    /**
     * Dùng Gemini tóm tắt/chuẩn hóa cặp Hỏi-Đáp từ ca tư vấn (đã ẩn danh PII) thành tri thức tái sử dụng.
     */
    public CompletableFuture<Optional<DistilledQa>> distillConsultationQaAsync(String customerTurns, String agentTurns) {
        if (!isConfigured() || customerTurns == null || customerTurns.isBlank() || agentTurns == null || agentTurns.isBlank()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        return CompletableFuture.supplyAsync(() -> {
            String systemInstruction = "Bạn là hệ thống trích xuất tri thức doanh nghiệp. Hãy chuẩn hóa đoạn hội thoại CSKH đã che thông tin cá nhân thành 1 mục Hỏi-Đáp ngắn gọn, khái quát để toàn công ty tái sử dụng. Chỉ trả về JSON hợp lệ dạng: {\"question\":\"...\",\"answer\":\"...\",\"category\":\"...\",\"tags\":[\"tag1\",\"tag2\"]}.";
            String userPrompt = "Khách hàng hỏi:\n" + customerTurns + "\n\nTư vấn viên xử lý:\n" + agentTurns;
            List<Map<String, Object>> contents = List.of(
                    Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt)))
            );
            String raw = callGeminiText(systemInstruction, contents, 0.1, 400, 8);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            try {
                String jsonStr = raw.trim();
                int firstBrace = jsonStr.indexOf('{');
                int lastBrace = jsonStr.lastIndexOf('}');
                if (firstBrace == -1 || lastBrace <= firstBrace) {
                    return Optional.empty();
                }
                JsonNode node = objectMapper.readTree(jsonStr.substring(firstBrace, lastBrace + 1));
                String q = node.path("question").asText("").trim();
                String a = node.path("answer").asText("").trim();
                String cat = node.path("category").asText("").trim();
                List<String> tags = new ArrayList<>();
                if (node.path("tags").isArray()) {
                    for (JsonNode t : node.path("tags")) {
                        String tag = t.asText("").trim();
                        if (!tag.isEmpty()) tags.add(tag);
                    }
                }
                if (q.isBlank() || a.isBlank()) {
                    return Optional.empty();
                }
                return Optional.of(new DistilledQa(q, a, cat, tags));
            } catch (Exception ex) {
                log.debug("Không parse được JSON chưng cất Gemini: {}", ex.getMessage());
                return Optional.empty();
            }
        });
    }

    /**
     * Dùng Gemini viết lại câu trả lời có lời lẽ nóng nảy/thiếu chuẩn mực thành câu CSKH lịch sự, giữ nguyên ý.
     */
    public CompletableFuture<String> rewritePoliteResponseAsync(String rawText) {
        if (!isConfigured() || rawText == null || rawText.isBlank()) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.supplyAsync(() -> {
            String systemInstruction = "Bạn là chuyên gia đào tạo giao tiếp CSKH PulseDesk. Hãy viết lại tin nhắn nháp của nhân viên thành 1-2 câu tiếng Việt thật lịch sự, điềm tĩnh, chuyên nghiệp, tôn trọng khách hàng và giữ đúng ý định xử lý công việc (loại bỏ hoàn toàn từ ngữ thô tục/công kích). Chỉ trả về nội dung câu viết lại, không thêm giải thích hay ngoặc kép.";
            List<Map<String, Object>> contents = List.of(
                    Map.of("role", "user", "parts", List.of(Map.of("text", "Tin nhắn nháp cần viết lại:\n" + rawText)))
            );
            String rewritten = callGeminiText(systemInstruction, contents, 0.3, 180, 6);
            if (rewritten == null || rewritten.isBlank()) {
                return null;
            }
            return rewritten.trim().replaceAll("^\"|\"$", "");
        });
    }

    private String callGeminiText(
            String systemInstruction,
            List<Map<String, Object>> contents,
            double temp,
            int maxTokens,
            int timeoutSeconds
    ) {
        return callGeminiText(systemInstruction, contents, temp, maxTokens, timeoutSeconds, false);
    }

    private String callGeminiText(
            String systemInstruction,
            List<Map<String, Object>> contents,
            double temp,
            int maxTokens,
            int timeoutSeconds,
            boolean enableGoogleSearch
    ) {
        if (!isConfigured()) {
            return null;
        }
        java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
        candidates.add(resolveEffectiveModelName(modelName));
        candidates.add("gemini-3.5-flash-lite");
        candidates.add("gemini-3.1-flash-lite");
        candidates.add("gemini-flash-lite-latest");

        for (String candidateModel : candidates) {
            boolean useSearch = enableGoogleSearch && System.currentTimeMillis() >= googleSearchDisabledUntilMs;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    String endpoint = GEMINI_API_BASE + candidateModel + ":generateContent?key=" + apiKey.trim();
                    java.util.Map<String, Object> requestBody = new java.util.LinkedHashMap<>();
                    requestBody.put("systemInstruction", Map.of("parts", List.of(Map.of("text", systemInstruction))));
                    requestBody.put("contents", contents);
                    requestBody.put("generationConfig", Map.of("temperature", temp, "maxOutputTokens", maxTokens));
                    if (useSearch) {
                        requestBody.put("tools", List.of(Map.of("google_search", Map.of())));
                    }
                    String jsonPayload = objectMapper.writeValueAsString(requestBody);
                    HttpRequest request = HttpRequest.newBuilder()
                            .uri(URI.create(endpoint))
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(timeoutSeconds))
                            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                            .build();

                    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() == 200) {
                        JsonNode root = objectMapper.readTree(response.body());
                        JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
                        if (parts.isArray() && !parts.isEmpty()) {
                            StringBuilder sb = new StringBuilder();
                            for (JsonNode part : parts) {
                                if (part.path("thought").asBoolean(false)) {
                                    continue;
                                }
                                String t = part.path("text").asText("");
                                if (!t.isBlank()) {
                                    if (!sb.isEmpty()) sb.append("\n");
                                    sb.append(t.trim());
                                }
                            }
                            if (!sb.isEmpty()) {
                                log.info("Google Gemini (Model: {}) đã sinh câu trả lời thành công.", candidateModel);
                                return sb.toString();
                            }
                        }
                        break;
                    }
                    if (useSearch && (response.statusCode() == 400 || response.statusCode() == 403 || response.statusCode() == 429)) {
                        if (response.statusCode() == 403 || response.statusCode() == 429) {
                            googleSearchDisabledUntilMs = System.currentTimeMillis() + 30L * 60_000L;
                        }
                        log.info("Model {} trả về {} với google_search, thử gọi lại không kèm search.", candidateModel, response.statusCode());
                        useSearch = false;
                        continue;
                    }
                    log.warn("Lỗi phản hồi từ Gemini API (Model {}, Status {}): {}", candidateModel, response.statusCode(), response.body());
                    if (response.statusCode() == 404 || response.statusCode() == 429 || response.statusCode() >= 500) {
                        break;
                    }
                    return null;
                } catch (Exception e) {
                    log.warn("Gemini API fallback triggered (Model {}): {}", candidateModel, e.getMessage());
                    break;
                }
            }
        }
        return null;
    }

    /**
     * Sinh Vector nhúng 768 chiều từ Gemini text-embedding-004.
     */
    public CompletableFuture<List<Double>> generateEmbeddingAsync(String text) {
        if (!isConfigured() || text == null || text.isBlank()) {
            return CompletableFuture.completedFuture(List.of());
        }

        return CompletableFuture.supplyAsync(() -> {
            try {
                String endpoint = GEMINI_API_BASE + embeddingModelName + ":embedContent?key=" + apiKey.trim();

                Map<String, Object> body = Map.of(
                        "model", "models/" + embeddingModelName,
                        "content", Map.of(
                                "parts", List.of(Map.of("text", text))
                        )
                );

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(endpoint))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    JsonNode values = objectMapper.readTree(response.body())
                            .path("embedding")
                            .path("values");

                    if (values.isArray()) {
                        List<Double> vector = new ArrayList<>();
                        for (JsonNode v : values) {
                            vector.add(v.asDouble());
                        }
                        log.debug("Đã sinh Vector Embedding (kích thước: {}) cho text", vector.size());
                        return vector;
                    }
                }
            } catch (Exception e) {
                log.warn("Lỗi sinh Embedding qua Gemini: {}", e.getMessage());
            }
            return List.of();
        });
    }

    /**
     * Phương án dự phòng khi chưa cấu hình API key hoặc mất mạng.
     */
    private String fallbackSynthesis(String userQuestion, List<KnowledgeBaseDocument> contextDocs) {
        if (contextDocs == null || contextDocs.isEmpty()) {
            return "Xin lỗi, hiện tại tôi chưa tìm thấy tài liệu quy chuẩn hoặc chính sách phù hợp với câu hỏi của bạn trong Kho tri thức PulseDesk. Vui lòng liên hệ trực tiếp chuyên viên CSKH.";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Dựa trên tài liệu quy chuẩn PulseDesk, tôi xin giải đáp thắc mắc của bạn:\n\n");
        for (KnowledgeBaseDocument doc : contextDocs) {
            sb.append("• **").append(doc.getTitle()).append("**:\n  ");
            sb.append(doc.getContent()).append("\n\n");
        }
        sb.append("*(Thông tin tổng hợp chuẩn xác từ Kho tri thức chính thống PulseDesk)*");
        return sb.toString();
    }

    private String fallbackHybridSynthesis(
            String userQuestion,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories,
            boolean isStaffOrAdmin,
            boolean isCopilotMode
    ) {
        boolean hasOfficial = officialDocs != null && !officialDocs.isEmpty();
        boolean hasInherited = inheritedMemories != null && !inheritedMemories.isEmpty();

        if (!hasOfficial && !hasInherited) {
            return isCopilotMode
                    ? "Dạ em đã tiếp nhận thông tin của anh/chị và đang kiểm tra chi tiết để phản hồi ngay ạ."
                    : "Hiện chưa có dữ liệu chính thức hoặc kinh nghiệm tư vấn phù hợp trong Trí nhớ Tổ chức cho câu hỏi này. Bạn có thể chuyển tiếp ngay tới tư vấn viên đang trực ca.";
        }

        if (isCopilotMode) {
            if (hasInherited && (!hasOfficial || inheritedMemories.get(0).score() >= officialDocs.get(0).score())) {
                return inheritedMemories.get(0).memory().getVerifiedAnswer().trim();
            }
            return officialDocs.get(0).doc().getContent().trim();
        }

        StringBuilder sb = new StringBuilder();
        if (hasInherited) {
            var topMem = inheritedMemories.get(0);
            var mem = topMem.memory();
            String sourceLabel = isStaffOrAdmin
                    ? mem.getContributorName() + " (" + mem.getDepartment() + ")"
                    : mem.getDepartment();
            sb.append("Dựa trên kinh nghiệm tư vấn kế thừa từ ").append(sourceLabel)
                    .append(" (độ khớp ").append(Math.round(topMem.score() * 100)).append("%):\n\n")
                    .append(mem.getVerifiedAnswer().trim()).append("\n\n");
        }

        if (hasOfficial) {
            sb.append(hasInherited ? "Tài liệu quy chuẩn liên quan:\n" : "Theo tài liệu quy chuẩn PulseDesk:\n\n");
            for (var item : officialDocs) {
                sb.append("• ").append(item.doc().getTitle()).append(": ")
                        .append(item.doc().getContent().trim()).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private static final java.util.Set<String> TRANSCRIPT_STOP_WORDS = java.util.Set.of(
            "doan", "chat", "trong", "cuoc", "tro", "chuyen", "hoi", "thoai",
            "da", "vua", "dang", "se", "la", "gi", "cua", "chung", "ta", "minh", "toi",
            "em", "anh", "chi", "ban", "co", "khong", "duoc", "nhu", "the", "nao", "voi",
            "ve", "nay", "kia", "thi", "cho", "xem", "giup", "gium", "noi", "gio", "khi",
            "may", "ngay", "nhieu", "chua", "roi", "ai", "dau", "sao", "nha", "nhe", "a",
            "tim", "kiem", "tin", "nhan", "nhat", "gan", "nhac", "den", "nhung",
            "cac", "hay", "lai", "cuoi", "tien", "som", "kh", "ko", "con"
    );

    private static String stripStopPhrases(String norm) {
        if (norm == null || norm.isBlank()) return "";
        return norm.replaceAll(
                "\\b(?:bao gio|bao nhieu|moi nhat|cuoi cung|cau nao|thong tin|noi dung|tin nhan|doan chat|cuoc tro chuyen|hoi thoai|lien quan den|lien quan toi|nhac den|nhac toi|noi ve)\\b",
                " "
        ).replaceAll("\\s+", " ").trim();
    }

    public static boolean isMessageSearchQuery(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String n = VietnameseSemanticScorer.normalizeVietnamese(text);
        String padded = " " + n + " ";
        if (n.contains("tim tin nhan")
                || n.contains("tim kiem")
                || n.contains("tim giup")
                || n.contains("tim gium")
                || n.contains("tim ho")
                || n.contains("tim lai")
                || n.contains("tim thong tin")
                || n.contains("tim noi dung")
                || n.contains("tim lich")
                || n.contains("tim cuoc hop")
                || n.contains("tim file")
                || n.contains("tim tep")
                || n.contains("tim anh")
                || n.contains("tim link")
                || n.contains("tim sdt")
                || n.contains("tim so dien thoai")
                || n.contains("tim email")
                || n.contains("tim ma")
                || n.contains("tim loi")
                || n.contains("tim cau")
                || n.contains("tim doan")
                || n.contains("tim cho")
                || n.contains("kiem tin")
                || n.contains("kiem giup")
                || n.contains("kiem gium")
                || n.contains("kiem lai")
                || n.contains("kiem thong tin")
                || n.contains("tra lai tin nhan")
                || n.contains("loc tin")
                || n.contains("loc cac tin")
                || n.contains("xem lai tin")
                || n.contains("xem lai doan")
                || n.contains("truy lai")
                || n.contains("tin nhan nao")
                || n.contains("tin nao")
                || n.contains("doan nao")
                || n.contains("cho nao")
                || n.contains("cau nao")
                || n.contains("co tin nhan nao")
                || n.contains("co tin nao")
                || n.contains("co doan nao")
                || n.contains("liet ke tin")
                || n.contains("tat ca tin")
                || n.contains("nhung tin nhan")
                || n.contains("cac tin nhan")
                || n.contains("ai gui file")
                || n.contains("ai gui tep")
                || n.contains("ai gui anh")
                || n.contains("ai gui link")
                || n.contains("ai gui sdt")
                || n.contains("ai gui so dien thoai")
                || n.contains("ai gui email")
                || n.contains("so dien thoai la gi")
                || n.contains("sdt la gi")
                || n.contains("email la gi")
                || n.contains("file o dau")
                || n.contains("tep o dau")
                || n.contains("link o dau")
                || n.contains("thong tin hop")
                || n.contains("lich hop")) {
            return true;
        }
        String afterLead = n.replaceFirst(
                "^(?:hay|vui long|ban|ai|nho|giup minh|giup toi|ho minh|cho minh|cho toi|minh muon|toi muon|giup|ho)\\s+",
                ""
        ).trim();
        if ((afterLead.matches("^tim\\b.*") && !afterLead.startsWith("tim hieu"))
                || afterLead.matches("^kiem\\b(?!\\s*tra\\b).*")
                || afterLead.matches("^loc\\b.*")
                || afterLead.matches("^tra\\s+lai\\b.*")
                || afterLead.matches("^truy\\s+lai\\b.*")
                || afterLead.matches("^xem\\s+lai\\b.*")) {
            return true;
        }
        return padded.contains(" tim ")
                && !n.contains("tim hieu")
                && (padded.contains(" ve ")
                || n.contains("noi ve")
                || n.contains("nhac")
                || padded.contains(" chua ")
                || padded.contains(" cua "));
    }

    private static String normalizeIntentVietnamese(String text) {
        if (text == null || text.isBlank()) return "";
        String norm = VietnameseSemanticScorer.normalizeVietnamese(text);
        return (" " + norm + " ").replaceAll(" j ", " gi ").trim();
    }

    public static boolean isDraftReplyRequest(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String n = normalizeIntentVietnamese(text);
        if (n.contains("viet lai") || n.contains("chuan hoa") || n.contains("rewrite")) {
            return false;
        }
        if (n.contains("goi y")
                || n.contains("tra loi sao")
                || n.contains("tra loi the nao")
                || n.contains("tra loi nhu the nao")
                || n.contains("tra loi nhu nao")
                || n.contains("rep sao")
                || n.contains("rep the nao")
                || n.contains("cach tra loi")
                || n.contains("nen nhan gi")
                || n.contains("nhan gi gio")
                || n.contains("nhan gi bay gio")
                || n.contains("nhan gi tiep")
                || n.contains("nhan lai gi")
                || n.contains("phai nhan gi")
                || n.contains("can nhan gi")
                || n.contains("nen tra loi gi")
                || n.contains("tra loi gi gio")
                || n.contains("tra loi gi bay gio")
                || n.contains("tra loi lai gi")
                || n.contains("phai tra loi gi")
                || n.contains("can tra loi gi")
                || n.contains("nen rep gi")
                || n.contains("rep gi gio")
                || n.contains("nen noi gi")
                || n.contains("noi gi gio")
                || n.contains("noi gi bay gio")
                || n.contains("viet gi gio")
                || n.contains("viet gi bay gio")) {
            return true;
        }
        if (n.contains("soan") && !n.matches("^(?:toi|minh|em|khach|ai|nguoi kia|ban kia)\\s+(?:da|vua|dang)?\\s*soan\\b.*")) {
            return true;
        }
        String afterPolite = n.replaceFirst("^(?:hay|vui long|giup minh|giup toi|giup em|giup|ho minh|ho toi|ho|cho minh|cho toi|cho em)\\s+", "").trim();
        if (afterPolite.matches("^(?:soan|viet tin|viet cau|viet thong|viet bao|viet loi|viet mo ta|viet cau hinh|viet giup|viet ho|tao tin nhan|len noi dung|draft)\\b.*")) {
            return true;
        }
        return !n.contains("da ") && !n.contains("vua ") && !n.contains("khach tra loi")
                && n.matches(".*\\b(?:tra loi|rep)\\b\\s+(?:\\S+\\s+){0,2}(?:sao|the nao|nhu the nao|nhu nao)\\b.*");
    }

    public static String extractDraftDirective(String cleanInstr) {
        if (cleanInstr == null || cleanInstr.isBlank()) {
            return "";
        }
        String stripped = cleanInstr.trim();
        for (int pass = 0; pass < 4; pass++) {
            String prev = stripped;
            stripped = stripped.replaceFirst(
                    "(?iu)^(?:hãy|vui\\s+lòng|nhờ|giúp\\s+mình|giúp\\s+tôi|giúp\\s+em|giúp|hộ\\s+mình|hộ\\s+tôi|hộ|cho\\s+mình|cho\\s+tôi|cho\\s+em)\\s+",
                    ""
            ).trim();
            stripped = stripped.replaceFirst(
                    "(?iu)^(?:soạn\\s+giúp|soạn\\s+hộ|soạn\\s+cho\\s+mình|soạn\\s+cho\\s+tôi|soạn\\s+tin\\s+nhắn|soạn\\s+tin|soạn\\s+câu\\s+trả\\s+lời|soạn\\s+câu\\s+nói|soạn\\s+câu|soạn\\s+nội\\s+dung|soạn|viết\\s+giúp|viết\\s+hộ|viết\\s+tin\\s+nhắn|viết\\s+tin|viết\\s+câu\\s+trả\\s+lời|viết\\s+câu|viết|gợi\\s+ý\\s+(?:\\d+\\s+)?câu\\s+trả\\s+lời|gợi\\s+ý\\s+trả\\s+lời|gợi\\s+ý|tạo\\s+tin\\s+nhắn|lên\\s+nội\\s+dung|draft)\\b\\s*(?:giúp|hộ|cho\\s+mình|cho\\s+tôi|cho\\s+em|mình|tôi|em)?\\s*",
                    ""
            ).trim();
            if (stripped.equals(prev)) break;
        }
        stripped = stripped.replaceAll("[?.!,;:]+$", "").trim();
        String normRem = normalizeIntentVietnamese(stripped);
        if (normRem.isBlank()) {
            return "";
        }
        String checkGeneric = normRem.replaceAll(
                "\\b(?:tra loi|rep|sao|the nao|nhu the nao|nhu nao|ngan gon|lich su|dung trong tam|cho doan chat nay|dua tren tri nho ai|cua khach|cho khach|cho nguoi kia|gio|bay gio|tiep|di|nhe|nha|a|giup|gium|gi|cua|voi|hay|nhat)\\b",
                " "
        ).replaceAll("\\s+", " ").trim();
        if (checkGeneric.isBlank() || checkGeneric.matches("^(?:cau|tin|tin nhan|phan hoi|noi dung)$")) {
            return "";
        }
        if (normRem.matches("^(?:nen|phai|can)?\\s*(?:nhan|tra loi|rep|noi|viet)\\s+(?:gi|sao|the nao|nhu the nao)(?:\\s+(?:gio|bay gio|tiep|lai))?$")) {
            return "";
        }
        return stripped;
    }

    public static boolean isTranscriptQuestion(String text) {
        return isTranscriptQuestion(text, List.of());
    }

    public static boolean isTranscriptQuestion(String text, List<String> cleanTranscript) {
        if (text == null || text.isBlank() || isDraftReplyRequest(text)) {
            return false;
        }
        if (isMessageSearchQuery(text)) {
            return true;
        }
        String n = normalizeIntentVietnamese(text);
        if (n.contains("doan chat")
                || n.contains("trong chat")
                || n.contains("cuoc tro chuyen")
                || n.contains("hoi thoai")
                || n.contains("vua noi")
                || n.contains("da noi")
                || n.contains("noi gi")
                || n.contains("noi sao")
                || n.contains("bao sao")
                || n.contains("ai noi")
                || n.contains("ai bao")
                || n.contains("ai gui")
                || n.contains("ai hoi")
                || n.contains("ai nhan")
                || n.contains("bao gio")
                || n.contains("khi nao")
                || n.contains("ngay nao")
                || n.contains("ngay may")
                || n.contains("may ngay")
                || n.contains("ngay bao nhieu")
                || n.contains("may gio")
                || n.contains("hop luc")
                || n.contains("hop khi")
                || n.contains("da chot")
                || n.contains("chot chua")
                || n.contains("chot sao")
                || n.contains("thong nhat")
                || n.contains("ket thuc")
                || n.contains("deadline")
                || n.contains("da tra loi")
                || n.contains("tra loi gi")
                || n.contains("phan hoi gi")
                || n.contains("da phan hoi")
                || n.contains("da gui")
                || n.contains("gui chua")
                || n.contains("gui gi")
                || n.contains("vua gui")
                || n.contains("vua nhan")
                || n.contains("da nhan")
                || n.contains("nhan gi")
                || n.contains("hoi gi")
                || n.contains("da hoi")
                || n.contains("vua hoi")
                || n.contains("hoi ve")
                || n.contains("can gi")
                || n.contains("muon gi")
                || n.contains("yeu cau gi")
                || n.contains("thac mac gi")
                || n.contains("cau hoi")
                || n.contains("khach hoi")
                || n.contains("khach nhan")
                || n.contains("khach noi")
                || n.contains("khach gui")
                || n.contains("khach bao")
                || n.contains("khach can")
                || n.contains("khach muon")
                || n.contains("khach yeu cau")
                || n.contains("khach tra loi")
                || n.contains("khach phan hoi")
                || n.contains("khach hang")
                || n.contains("toi hoi")
                || n.contains("toi nhan")
                || n.contains("toi noi")
                || n.contains("toi gui")
                || n.contains("toi bao")
                || n.contains("toi tra loi")
                || n.contains("toi phan hoi")
                || n.contains("toi da hoi")
                || n.contains("toi vua hoi")
                || n.contains("toi da nhan")
                || n.contains("toi da noi")
                || n.contains("toi da gui")
                || n.contains("minh hoi")
                || n.contains("minh nhan")
                || n.contains("minh noi")
                || n.contains("minh gui")
                || n.contains("minh tra loi")
                || n.contains("minh da hoi")
                || n.contains("minh da nhan")
                || n.contains("em hoi")
                || n.contains("em nhan")
                || n.contains("em noi")
                || n.contains("em tra loi")
                || n.contains("ho hoi")
                || n.contains("ho nhan")
                || n.contains("ho noi")
                || n.contains("ho can")
                || n.contains("ho muon")
                || n.contains("ben kia")
                || n.contains("nguoi kia")
                || n.contains("nguoi khac")
                || n.contains("doi phuong")
                || n.contains("ban kia")
                || n.contains("ban ay")
                || n.contains("anh ay")
                || n.contains("chi ay")
                || n.contains("nguoi do")
                || n.contains("co nhac")
                || n.contains("nhac den")
                || n.contains("nhac toi")) {
            return true;
        }
        if (cleanTranscript != null && !cleanTranscript.isEmpty()) {
            boolean hasExplicitSelf = transcriptHasExplicitSelfTag(cleanTranscript);
            String named = detectNamedSpeakerInQuery(text, cleanTranscript, "", hasExplicitSelf);
            if (!named.isBlank() && hasChatActivityVerb(n)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> filterCleanConversationLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String l : lines) {
            if (l == null || l.isBlank()) continue;
            String body = parseLineBody(l);
            if (body.isBlank() || OrgKnowledgeInheritanceService.isAiBoilerplateText(body)) continue;
            out.add(l.trim());
        }
        return out;
    }

    private static final DateTimeFormatter CHAT_TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter DATE_VN_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Pattern EXPLICIT_DATE_PATTERN =
            Pattern.compile("(?<!\\d)(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?(?!\\d)");
    private static final Pattern DAYS_AFTER_PATTERN =
            Pattern.compile("\\b(\\d{1,3})\\s*(?:ngay|hom)\\s*(?:nua|toi|sau)\\b");
    private static final Pattern DAYS_BEFORE_PATTERN =
            Pattern.compile("\\b(\\d{1,3})\\s*(?:ngay|hom)\\s*(?:truoc|qua)\\b");
    private static final Pattern MAI_WORD_PATTERN =
            Pattern.compile("(?iu)(?:^|[\\s\"'(\\[,])(ngày\\s+mai|ngay\\s+mai|sáng\\s+mai|sang\\s+mai|chiều\\s+mai|chieu\\s+mai|tối\\s+mai|toi\\s+mai|mai)(?=$|[\\s.,!?;:\"'\\])])");
    private static final Pattern MOT_WORD_PATTERN =
            Pattern.compile("(?iu)(?:^|[\\s\"'(\\[,])(ngày\\s+mốt|ngay\\s+mot|ngày\\s+kia|ngay\\s+kia|mốt)(?=$|[\\s.,!?;:\"'\\])])");
    private static final Pattern WEEKDAY_PATTERN =
            Pattern.compile("\\b(?:thu\\s+(2|3|4|5|6|7|hai|ba|tu|nam|sau|bay)|chu\\s+nhat)\\b");

    private record ResolvedDate(LocalDate date, String expressionLabel) {}

    private static String parseLineHeader(String line) {
        if (line == null) return "";
        String trimmed = line.trim();
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf("]:");
            if (close > 1) return trimmed.substring(1, close).trim();
        }
        return "";
    }

    private static String parseLineSender(String line) {
        String header = parseLineHeader(line);
        if (header.isEmpty()) return "";
        int pipe = header.indexOf('|');
        return (pipe >= 0 ? header.substring(0, pipe) : header).trim();
    }

    private static LocalDateTime parseLineDateTime(String line) {
        String header = parseLineHeader(line);
        if (header.isEmpty() || !header.contains("|")) return null;
        for (String seg : header.split("\\|")) {
            String s = seg.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            try {
                return LocalDateTime.parse(s, CHAT_TIMESTAMP_FORMAT);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static String parseLineMessageId(String line) {
        String header = parseLineHeader(line);
        if (header.isEmpty() || !header.contains("|")) return "";
        for (String seg : header.split("\\|")) {
            String s = seg.trim();
            if (s.startsWith("#") && s.length() > 1) {
                return s.substring(1).trim();
            }
        }
        return "";
    }

    private static String formatLineForGeminiPrompt(String line) {
        String header = parseLineHeader(line);
        String body = parseLineBody(line);
        if (header.isEmpty()) return body;
        String sender = parseLineSender(line);
        LocalDateTime dt = parseLineDateTime(line);
        String tsPart = dt != null ? " | " + dt.format(CHAT_TIMESTAMP_FORMAT) : "";
        return "[" + sender + tsPart + "]: " + body;
    }

    public static List<SecureAiRagEngine.Citation> extractReferencedChatCitations(
            String conversationId,
            String question,
            String answer,
            List<String> cleanLines,
            String callerDisplayName,
            boolean isPublicMention
    ) {
        if (cleanLines == null || cleanLines.isEmpty()) {
            return List.of();
        }
        String safeConvId = conversationId != null ? conversationId.trim() : "";
        String safeAnswer = answer != null ? answer.trim() : "";
        String safeQuestion = question != null ? question.trim() : "";
        if (isDraftReplyRequest(safeQuestion)) {
            return List.of();
        }

        // Trích mọi đoạn nằm trong ngoặc kép "..." từ câu trả lời AI để ưu tiên khớp chính xác nguồn
        List<String> quotedPieces = new ArrayList<>();
        Matcher qm = Pattern.compile("\"([^\"]{2,140})\"").matcher(safeAnswer);
        while (qm.find()) {
            String q = qm.group(1).trim();
            if (!q.isEmpty()) quotedPieces.add(VietnameseSemanticScorer.normalizeVietnamese(q));
        }

        String normAnswer = VietnameseSemanticScorer.normalizeVietnamese(safeAnswer);
        if (normAnswer.contains("chua thay tin nhan nao")
                || normAnswer.contains("chua co tin nhan nao")
                || normAnswer.contains("hien chua co tin nhan nao")
                || normAnswer.contains("hien chua thay tin nhan nao")
                || normAnswer.contains("khong co tin nhan nao")
                || normAnswer.startsWith("minh da tim trong toan bo doan chat nhung chua thay")
                || normAnswer.startsWith("minh luot doan chat ma chua thay")) {
            return List.of();
        }
        boolean hasExplicitSelf = transcriptHasExplicitSelfTag(cleanLines);
        SpeakerActivityIntent activityIntent = parseSpeakerActivityIntent(safeQuestion, cleanLines, callerDisplayName, hasExplicitSelf);
        String questionTopic = isMessageSearchQuery(safeQuestion)
                ? parseSearchIntent(safeQuestion).normalizedTopic()
                : safeQuestion;
        java.util.Set<String> refTokens = extractContentTokens(safeAnswer + " " + questionTopic);

        record ScoredLine(int orderIdx, double score, SecureAiRagEngine.Citation citation) {}
        List<ScoredLine> candidates = new ArrayList<>();

        for (int i = cleanLines.size() - 1; i >= 0; i--) {
            String line = cleanLines.get(i);
            String body = parseLineBody(line);
            if (body.isBlank() || OrgKnowledgeInheritanceService.isAiBoilerplateText(body)) continue;

            if (activityIntent != null && quotedPieces.isEmpty()) {
                boolean lineSelf = isSelfLine(line, callerDisplayName, hasExplicitSelf);
                if (activityIntent.target() == SpeakerTarget.SELF && !lineSelf) continue;
                if (activityIntent.target() == SpeakerTarget.OTHER && lineSelf) continue;
                if (activityIntent.target() == SpeakerTarget.NAMED
                        && (lineSelf || !matchesSenderFilter(line, activityIntent.namedSpeaker()))) {
                    continue;
                }
            }

            String normBody = VietnameseSemanticScorer.normalizeVietnamese(body);
            double matchScore = 0.0;

            for (String qp : quotedPieces) {
                if (!qp.isBlank() && (normBody.equals(qp)
                        || (qp.length() >= 6 && normBody.contains(qp))
                        || (normBody.length() >= 8 && normBody.length() * 10 >= qp.length() * 6 && qp.contains(normBody)))) {
                    matchScore = 0.99;
                    break;
                }
            }
            if (matchScore == 0.0 && normBody.length() >= 4 && normAnswer.contains(normBody)) {
                matchScore = 0.96;
            }
            if (matchScore == 0.0 && normBody.length() >= 12) {
                String prefix = normBody.substring(0, Math.min(28, normBody.length())).trim();
                if (prefix.length() >= 10 && normAnswer.contains(prefix)) {
                    matchScore = 0.93;
                }
            }
            if (matchScore == 0.0 && !refTokens.isEmpty()) {
                java.util.Set<String> lineTokens = extractContentTokens(body);
                int hits = 0;
                for (String t : lineTokens) {
                    if (refTokens.contains(t)) hits++;
                }
                if (hits >= 2 || (hits == 1 && lineTokens.size() <= 2 && !lineTokens.isEmpty())) {
                    matchScore = 0.72 + Math.min(0.18, hits * 0.04);
                }
            }
            if (matchScore <= 0.0) continue;

            String msgId = parseLineMessageId(line);
            String speaker = formatSpeakerForDisplay(parseLineSender(line), callerDisplayName, isPublicMention);
            LocalDateTime dt = parseLineDateTime(line);
            String timeLabel = dt != null ? dt.format(DateTimeFormatter.ofPattern("HH:mm dd/MM")) : "";
            String compactBody = body.replaceAll("\\s+", " ").trim();
            String snippet = compactBody.length() > 90 ? compactBody.substring(0, 87) + "..." : compactBody;
            String shortTitle = compactBody.length() > 42 ? compactBody.substring(0, 39) + "..." : compactBody;
            String title = speaker + (timeLabel.isEmpty() ? "" : " (" + timeLabel + ")") + ": " + shortTitle;

            var cit = new SecureAiRagEngine.Citation(
                    title,
                    "Tin nhắn nguồn",
                    "pulsedesk://chat/" + safeConvId + "/" + msgId,
                    Math.round(matchScore * 1000.0) / 1000.0,
                    "CHAT_MESSAGE",
                    speaker,
                    "",
                    safeConvId,
                    msgId,
                    snippet
            );
            candidates.add(new ScoredLine(i, matchScore, cit));
        }

        candidates.sort((a, b) -> {
            int cmp = Double.compare(b.score(), a.score());
            return cmp != 0 ? cmp : Integer.compare(b.orderIdx(), a.orderIdx());
        });

        boolean isMultiBulletAnswer = safeAnswer.contains("\n• ") || safeAnswer.contains("\n- ");
        boolean hasStrongQuoteMatch = !quotedPieces.isEmpty() && !candidates.isEmpty() && candidates.get(0).score() >= 0.93;
        if (!candidates.isEmpty() && (hasStrongQuoteMatch || !isMultiBulletAnswer) && candidates.get(0).score() >= 0.93) {
            candidates.removeIf(c -> c.score() < 0.93);
        }

        List<SecureAiRagEngine.Citation> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int maxCitations = isMultiBulletAnswer ? 5 : 3;
        for (ScoredLine c : candidates) {
            if (out.size() >= maxCitations) break;
            String dedupKey = c.citation().sourceMessageId().isBlank()
                    ? VietnameseSemanticScorer.normalizeVietnamese(c.citation().messageSnippet())
                    : c.citation().sourceMessageId();
            if (seen.add(dedupKey)) {
                out.add(c.citation());
            }
        }
        return out;
    }

    private static String formatVietnameseWeekday(DayOfWeek dow) {
        return switch (dow) {
            case MONDAY -> "Thứ Hai";
            case TUESDAY -> "Thứ Ba";
            case WEDNESDAY -> "Thứ Tư";
            case THURSDAY -> "Thứ Năm";
            case FRIDAY -> "Thứ Sáu";
            case SATURDAY -> "Thứ Bảy";
            case SUNDAY -> "Chủ Nhật";
        };
    }

    private static String formatVietnameseDate(LocalDate date) {
        if (date == null) return "";
        return formatVietnameseWeekday(date.getDayOfWeek()) + ", " + date.format(DATE_VN_FORMAT);
    }

    private static ResolvedDate resolveRelativeDateFromText(String rawText, LocalDate baseDate) {
        if (rawText == null || rawText.isBlank()) return null;
        LocalDate anchor = baseDate != null ? baseDate : LocalDate.now();
        String trimmed = rawText.trim();
        String norm = VietnameseSemanticScorer.normalizeVietnamese(trimmed);

        Matcher explicit = EXPLICIT_DATE_PATTERN.matcher(trimmed);
        if (explicit.find()) {
            try {
                int day = Integer.parseInt(explicit.group(1));
                int month = Integer.parseInt(explicit.group(2));
                String yRaw = explicit.group(3);
                int year = anchor.getYear();
                if (yRaw != null && !yRaw.isBlank()) {
                    year = Integer.parseInt(yRaw);
                    if (year < 100) year += 2000;
                }
                LocalDate parsed = LocalDate.of(year, month, day);
                return new ResolvedDate(parsed, explicit.group(0));
            } catch (Exception ignored) {
            }
        }

        Matcher daysAfter = DAYS_AFTER_PATTERN.matcher(norm);
        if (daysAfter.find()) {
            int n = Math.min(365, Integer.parseInt(daysAfter.group(1)));
            return new ResolvedDate(anchor.plusDays(n), n + " ngày nữa");
        }

        Matcher daysBefore = DAYS_BEFORE_PATTERN.matcher(norm);
        if (daysBefore.find()) {
            int n = Math.min(365, Integer.parseInt(daysBefore.group(1)));
            return new ResolvedDate(anchor.minusDays(n), n + " ngày trước");
        }

        boolean nextWeekMod = norm.contains("tuan sau") || norm.contains("tuan toi");
        Matcher wd = WEEKDAY_PATTERN.matcher(norm);
        if (wd.find()) {
            DayOfWeek targetDow = parseDayOfWeekToken(wd.group(1));
            if (targetDow != null) {
                LocalDate targetDate = nextWeekMod
                        ? anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                        .plusWeeks(1).plusDays(targetDow.getValue() - 1L)
                        : anchor.with(TemporalAdjusters.nextOrSame(targetDow));
                String lbl = formatVietnameseWeekday(targetDow) + (nextWeekMod ? " tuần sau" : "");
                return new ResolvedDate(targetDate, lbl);
            }
        }

        if (norm.contains("hom nay") || norm.contains("bua nay")
                || norm.contains("sang nay") || norm.contains("chieu nay") || norm.contains("toi nay")) {
            return new ResolvedDate(anchor, "hôm nay");
        }
        if (norm.contains("hom kia")) {
            return new ResolvedDate(anchor.minusDays(2), "hôm kia");
        }
        if (norm.contains("hom qua") || norm.contains("sang qua")
                || norm.contains("chieu qua") || norm.contains("toi qua")) {
            return new ResolvedDate(anchor.minusDays(1), "hôm qua");
        }
        if (MOT_WORD_PATTERN.matcher(trimmed).find()) {
            return new ResolvedDate(anchor.plusDays(2), "mốt");
        }
        if (MAI_WORD_PATTERN.matcher(trimmed).find()) {
            return new ResolvedDate(anchor.plusDays(1), "mai");
        }
        if (norm.contains("cuoi tuan")) {
            return new ResolvedDate(anchor.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)), "cuối tuần");
        }
        if (nextWeekMod) {
            return new ResolvedDate(anchor.plusWeeks(1), "tuần sau");
        }
        return null;
    }

    private static DayOfWeek parseDayOfWeekToken(String token) {
        if (token == null) return DayOfWeek.SUNDAY;
        return switch (token.trim()) {
            case "2", "hai" -> DayOfWeek.MONDAY;
            case "3", "ba" -> DayOfWeek.TUESDAY;
            case "4", "tu" -> DayOfWeek.WEDNESDAY;
            case "5", "nam" -> DayOfWeek.THURSDAY;
            case "6", "sau" -> DayOfWeek.FRIDAY;
            case "7", "bay" -> DayOfWeek.SATURDAY;
            default -> DayOfWeek.SUNDAY;
        };
    }

    private static String lastAssistantAnswer(List<Map<String, String>> assistantHistory) {
        if (assistantHistory == null || assistantHistory.isEmpty()) return "";
        for (int i = assistantHistory.size() - 1; i >= 0; i--) {
            Map<String, String> turn = assistantHistory.get(i);
            if ("model".equalsIgnoreCase(turn.get("role"))) {
                String t = turn.getOrDefault("text", "").trim();
                if (!t.isEmpty()) return t;
            }
        }
        return "";
    }

    private static String extractFirstQuotedText(String text) {
        if (text == null) return "";
        int q1 = text.indexOf('"');
        if (q1 < 0) return "";
        int q2 = text.indexOf('"', q1 + 1);
        return (q2 > q1 + 1) ? text.substring(q1 + 1, q2).trim() : "";
    }

    private static boolean containsAnyWord(String norm, String... words) {
        String padded = " " + norm + " ";
        for (String w : words) {
            if (padded.contains(" " + w + " ")) return true;
        }
        return false;
    }

    private static boolean isTaggedAsSelf(String rawSender) {
        if (rawSender == null) return false;
        String up = rawSender.trim().toUpperCase(Locale.ROOT);
        return up.equals("BẠN") || up.startsWith("BẠN -");
    }

    private static String stripSelfPrefix(String rawSender) {
        if (rawSender == null) return "";
        String trimmed = rawSender.trim();
        if (trimmed.toUpperCase(Locale.ROOT).startsWith("BẠN -")) {
            return trimmed.substring(5).trim();
        }
        if (trimmed.equalsIgnoreCase("BẠN")) {
            return "Bạn";
        }
        return trimmed;
    }

    private static String formatSpeakerForDisplay(String rawSender, String callerDisplayName, boolean isPublicMention) {
        if (isTaggedAsSelf(rawSender)) {
            if (isPublicMention) {
                String own = stripSelfPrefix(rawSender);
                return (!own.isBlank() && !"Bạn".equals(own)) ? own : (callerDisplayName != null && !callerDisplayName.isBlank() ? callerDisplayName.trim() : "Bạn");
            }
            return "Bạn";
        }
        String clean = stripSelfPrefix(rawSender);
        if (!isPublicMention && callerDisplayName != null && !callerDisplayName.isBlank()
                && clean.equalsIgnoreCase(callerDisplayName.trim())) {
            return "Bạn";
        }
        return clean.isBlank() ? "Thành viên" : clean;
    }

    private static String parseLineBody(String line) {
        if (line == null) return "";
        return line.trim().replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
    }

    private record TokenPair(String norm, String accented, boolean allCapsAcronym) {}

    private static final java.util.Set<String> STOP_PHRASE_SET = java.util.Set.of(
            "bao gio", "bao nhieu", "moi nhat", "cuoi cung", "cau nao",
            "thong tin", "noi dung", "tin nhan", "doan chat", "cuoc tro chuyen",
            "hoi thoai", "lien quan den", "lien quan toi", "nhac den", "nhac toi", "noi ve"
    );

    private static final Pattern PHONE_ENTITY_PATTERN = Pattern.compile("(?<!\\d)(?:0|\\+84)\\d{8,10}(?!\\d)");
    private static final Pattern EMAIL_ENTITY_PATTERN = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern URL_ENTITY_PATTERN = Pattern.compile("https?://\\S+");
    private static final Pattern FILE_ENTITY_PATTERN = Pattern.compile("(?i)\\[Tệp đính kèm:|(?<!\\w)[\\w.-]+\\.(?:pdf|docx?|xlsx?|pptx?|png|jpe?g|zip|rar|sql|db|jar|csv|txt)\\b");
    private static final Pattern MEETING_ENTITY_PATTERN = Pattern.compile("(?iu)(?:^|[^\\p{L}])(họp|meeting)(?=$|[^\\p{L}])");

    private static final List<List<String>> SEARCH_SYNONYM_GROUPS = List.of(
            List.of("backup", "sao luu", "snapshot", "khoi phuc", "rollback"),
            List.of("database", "db", "sqlite", "csdl", "co so du lieu"),
            List.of("deploy", "release", "trien khai", "phat hanh", "len ban"),
            List.of("test", "kiem thu", "load test", "re test", "qa", "kiem tra"),
            List.of("loi", "bug", "su co", "timeout", "crash", "exception"),
            List.of("hop", "meeting", "cuoc hop", "hop nhanh"),
            List.of("file", "tep", "dinh kem", "tai lieu"),
            List.of("sdt", "so dien thoai", "hotline", "dien thoai"),
            List.of("cong", "port")
    );

    private static String normalizeAccentedKeepMarks(String input) {
        if (input == null || input.isBlank()) return "";
        String nfc = java.text.Normalizer.normalize(input, java.text.Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT);
        return nfc.replaceAll("[^\\p{L}\\p{Nd}]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static List<TokenPair> extractOrderedTokenPairs(String text, boolean filterStopWords) {
        if (text == null || text.isBlank()) return List.of();
        String rawTrim = text.trim();
        String nfcPunctSpaced = java.text.Normalizer.normalize(rawTrim, java.text.Normalizer.Form.NFC)
                .replaceAll("[^\\p{L}\\p{Nd}]+", " ").replaceAll("\\s+", " ").trim();
        if (nfcPunctSpaced.isEmpty()) return List.of();

        String[] rawWords = nfcPunctSpaced.split("\\s+");
        String[] normWords = new String[rawWords.length];
        String[] lowerAccentedWords = new String[rawWords.length];
        boolean[] skip = new boolean[rawWords.length];
        for (int i = 0; i < rawWords.length; i++) {
            lowerAccentedWords[i] = rawWords[i].toLowerCase(Locale.ROOT);
            normWords[i] = VietnameseSemanticScorer.normalizeVietnamese(lowerAccentedWords[i]);
        }
        if (filterStopWords) {
            for (int i = 0; i < rawWords.length; i++) {
                if (skip[i]) continue;
                if (i + 2 < rawWords.length) {
                    String tri = normWords[i] + " " + normWords[i + 1] + " " + normWords[i + 2];
                    if (STOP_PHRASE_SET.contains(tri)) {
                        skip[i] = skip[i + 1] = skip[i + 2] = true;
                        continue;
                    }
                }
                if (i + 1 < rawWords.length) {
                    String bi = normWords[i] + " " + normWords[i + 1];
                    if (STOP_PHRASE_SET.contains(bi)) {
                        skip[i] = skip[i + 1] = true;
                    }
                }
            }
        }
        List<TokenPair> out = new ArrayList<>();
        for (int i = 0; i < rawWords.length; i++) {
            if (skip[i]) continue;
            String nt = normWords[i];
            if (nt.length() < 2) continue;
            if (filterStopWords && TRANSCRIPT_STOP_WORDS.contains(nt)) continue;
            boolean upper = rawWords[i].length() >= 2
                    && rawWords[i].equals(rawWords[i].toUpperCase(Locale.ROOT))
                    && !rawWords[i].equals(rawWords[i].toLowerCase(Locale.ROOT));
            out.add(new TokenPair(nt, lowerAccentedWords[i], upper));
        }
        return out;
    }

    private static java.util.Map<String, java.util.Set<String>> buildAccentedTokenMap(List<TokenPair> pairs) {
        java.util.Map<String, java.util.Set<String>> map = new java.util.HashMap<>();
        for (TokenPair p : pairs) {
            map.computeIfAbsent(p.norm(), k -> new java.util.HashSet<>()).add(p.accented());
        }
        return map;
    }

    private static int tokensMatchVietnamese(String queryAccented, String queryNorm, java.util.Set<String> docAccentedSet) {
        if (docAccentedSet == null || docAccentedSet.isEmpty()) {
            return 0;
        }
        boolean queryHasMarks = !queryAccented.equals(queryNorm);
        if (queryHasMarks) {
            if (docAccentedSet.contains(queryAccented)) {
                return 2;
            }
            for (String v : docAccentedSet) {
                if (v.equals(queryNorm)) {
                    return 1;
                }
            }
            return 0;
        }
        return docAccentedSet.contains(queryNorm) ? 2 : 1;
    }

    private static java.util.Set<String> extractContentTokens(String text) {
        String norm = stripStopPhrases(VietnameseSemanticScorer.normalizeVietnamese(text == null ? "" : text));
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String tok : norm.split("[^a-z0-9]+")) {
            if (tok.length() >= 2 && !TRANSCRIPT_STOP_WORDS.contains(tok)) {
                out.add(tok);
            }
        }
        return out;
    }

    private record SearchIntent(
            String normalizedTopic,
            String accentedTopic,
            String displayTopic,
            String senderFilter,
            boolean onlySelfSender,
            boolean onlyOtherSender,
            String entityFilter,
            String orderMode
    ) {
        boolean preferOldest() {
            return "OLDEST".equals(orderMode);
        }

        boolean wantsAll() {
            return "ALL".equals(orderMode);
        }

        boolean hasExplicitOrder() {
            return "OLDEST".equals(orderMode) || "NEWEST".equals(orderMode);
        }
    }

    private static SearchIntent parseSearchIntent(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return new SearchIntent("", "", "", "", false, false, "", "AUTO");
        }
        String clean = rawQuery.trim();
        String norm = VietnameseSemanticScorer.normalizeVietnamese(clean);
        String padded = " " + norm + " ";
        String accNorm = " " + normalizeAccentedKeepMarks(clean) + " ";

        String orderMode = "AUTO";
        if (padded.contains(" dau tien ")
                || padded.contains(" cu nhat ")
                || padded.contains(" som nhat ")
                || padded.contains(" ban dau ")
                || padded.contains(" tu dau ")) {
            orderMode = "OLDEST";
        } else if (padded.contains(" moi nhat ")
                || padded.contains(" gan day nhat ")
                || padded.contains(" gan nhat ")
                || padded.contains(" cuoi cung ")
                || padded.contains(" vua roi ")) {
            orderMode = "NEWEST";
        } else if (padded.contains(" tat ca ")
                || padded.contains(" liet ke ")
                || padded.contains(" toan bo ")
                || padded.contains(" nhung tin nhan ")
                || padded.contains(" cac tin nhan ")
                || padded.contains(" nhung tin ")
                || padded.contains(" cac tin ")
                || padded.contains(" bao nhieu tin ")
                || padded.contains(" co may tin ")) {
            orderMode = "ALL";
        }

        String entityFilter = "";
        if (padded.contains(" sdt ") || norm.contains("so dien thoai") || norm.contains("dien thoai")
                || padded.contains(" hotline ") || norm.contains("so lien he")) {
            entityFilter = "PHONE";
        } else if (padded.contains(" email ") || padded.contains(" gmail ")
                || norm.contains("dia chi mail") || padded.contains(" mail ")) {
            entityFilter = "EMAIL";
        } else if (padded.contains(" link ") || padded.contains(" url ")
                || norm.contains("duong dan") || padded.contains(" website ") || norm.contains("trang web")) {
            entityFilter = "URL";
        } else if (padded.contains(" file ") || padded.contains(" tep ") || norm.contains("dinh kem")
                || padded.contains(" pdf ") || padded.contains(" docx ") || padded.contains(" xlsx ")
                || padded.contains(" pptx ") || norm.contains("hinh anh") || norm.contains("gui anh")) {
            entityFilter = "FILE";
        } else {
            boolean hasAccentedMeeting = accNorm.contains(" họp ") || accNorm.contains(" meeting ");
            boolean hasExplicitMeetingPhrase = padded.contains(" cuoc hop ") || padded.contains(" lich hop ")
                    || padded.contains(" thong tin hop ") || padded.contains(" tim hop ") || padded.contains(" meeting ");
            boolean notCompoundHop = !norm.contains("hop dong") && !norm.contains("tong hop")
                    && !norm.contains("phu hop") && !norm.contains("truong hop") && !norm.contains("ket hop");
            if (hasAccentedMeeting || (hasExplicitMeetingPhrase && notCompoundHop)) {
                entityFilter = "MEETING";
            }
        }

        boolean onlySelfSender = padded.contains(" cua toi ")
                || padded.contains(" cua minh ")
                || norm.contains("minh gui")
                || norm.contains("minh nhan")
                || norm.contains("toi gui")
                || norm.contains("toi nhan")
                || norm.contains("ban than gui");
        boolean onlyOtherSender = !onlySelfSender && (padded.contains(" cua khach ")
                || padded.contains(" cua khach hang ")
                || padded.contains(" cua nguoi kia ")
                || padded.contains(" cua ben kia ")
                || padded.contains(" cua doi phuong ")
                || padded.contains(" cua nguoi khac ")
                || norm.contains("khach gui")
                || norm.contains("khach nhan")
                || norm.contains("nguoi kia gui")
                || norm.contains("ben kia gui")
                || norm.contains("doi phuong gui"));

        boolean isSearchOrLead = isMessageSearchQuery(norm)
                || norm.matches("^(?:hay\\s+|vui long\\s+|ban\\s+|ai\\s+|nho\\s+|giup\\s+|ho\\s+|cho\\s+)?(?:tim\\b|kiem\\b|tra\\s+cuu\\b|tra\\s+lai\\b|loc\\b|xem\\s+lai\\b|truy\\s+lai\\b|liet\\s+ke\\b|tin\\s+nhan\\b|co\\s+tin\\s+nhan\\b).*");
        if (!isSearchOrLead) {
            return new SearchIntent(norm, normalizeAccentedKeepMarks(clean), clean, "", onlySelfSender, onlyOtherSender, entityFilter, orderMode);
        }

        String topic = norm.replaceAll(
                "\\b(?:moi nhat|gan day nhat|gan nhat|gan day|cuoi cung|vua roi|dau tien|cu nhat|som nhat|ban dau|tu dau|tat ca|liet ke|toan bo|bao nhieu tin|co may tin)\\b",
                " "
        ).replaceAll("\\s+", " ").trim();

        String beforeLead = topic;
        topic = topic.replaceFirst(
                "^(?:hay|vui long|ban|ai|nho|giup minh|giup toi|ho minh|cho minh|cho toi|minh muon|toi muon)\\s+",
                ""
        ).trim();
        boolean strippedLead = !topic.equals(beforeLead);
        boolean strippedSearchMarker = false;

        for (int pass = 0; pass < 4; pass++) {
            String prev = topic;
            topic = topic.replaceFirst(
                    "^(?:co\\s+|con\\s+)?(?:tim kiem|tim lai|tim giup|tim gium|tim ho|tim|kiem lai|kiem giup|kiem gium|kiem ho|kiem|tra cuu|tra lai|tra|loc|xem lai|xem|truy lai|lay)(?:\\s+(?:lai|giup|gium|ho|minh|toi|them))*\\b\\s*",
                    ""
            ).trim();
            if (!topic.equals(prev)) {
                strippedSearchMarker = true;
            }
            String afterVerb = topic;
            topic = topic.replaceFirst(
                    "^(?:(?:co|con)\\s+)?(?:(?:cac|nhung|mot|1|doan|dong|vai)\\s+)?(?:tin nhan|tin|thong tin|noi dung|chi tiet|du lieu|cau|doan|cho|dong)(?:\\s+(?:nao|co|da|dang|tung))*\\b\\s*",
                    ""
            ).trim();
            if (!topic.equals(afterVerb)) {
                strippedSearchMarker = true;
            }
            String afterNoun = topic;
            // Giữ lại 'cua ...' tạm thời để bóc senderFilter trước khi dọn các từ nối
            topic = topic.replaceFirst(
                    "^(?:(?:ai|ban|minh|toi)\\s+(?:da\\s+|vua\\s+)?)?(?:gui\\b\\s*)?(?:nao|co|da|dang)?\\s*(?:noi ve|nhac den|nhac toi|nhac ve|lien quan den|lien quan toi|lien quan|chu de|van de|chua tu khoa|chua tu|chua|ve)\\b\\s*",
                    ""
            ).trim();
            if (!topic.equals(afterNoun)) {
                strippedSearchMarker = true;
            }
            if (strippedSearchMarker || strippedLead) {
                topic = topic.replaceFirst("^(?:chu de|tu khoa|van de|noi dung|thong tin)\\b\\s*", "").trim();
            }
            if (topic.equals(prev)) {
                break;
            }
        }

        if (strippedSearchMarker) {
            topic = topic.replaceFirst("\\s+(?:khong|ko|kh|nhe|nha|a|ha|vay|o dau|la gi|giup minh|giup|gium|voi)$", "").trim();
        }

        String senderFilter = "";
        Matcher senderWithTopic = Pattern.compile(
                "^cua\\s+(?:ban|anh|chi|em|thanh vien\\s+)?(.+?)\\s+(?:noi ve|nhac den|nhac toi|nhac ve|lien quan den|lien quan toi|lien quan|ve|chua)\\s+(.+)$"
        ).matcher(topic);
        if (senderWithTopic.matches()) {
            String rawSender = senderWithTopic.group(1).replaceFirst("\\s+(?:da|vua|tung)\\s+(?:gui|nhan|noi|hoi)$", "")
                    .replaceFirst("\\s+(?:gui|nhan|hoi)$", "").trim();
            String restTopic = senderWithTopic.group(2).trim();
            if (isSelfTokenPhrase(rawSender)) {
                onlySelfSender = true;
            } else if (isOtherTokenPhrase(rawSender)) {
                onlyOtherSender = true;
            } else if (!extractOrderedTokenPairs(rawSender, false).isEmpty() && !isStopOnlySender(rawSender)) {
                senderFilter = extractDisplayTopic(clean, rawSender);
            }
            topic = restTopic;
        } else {
            Matcher senderOnly = Pattern.compile("^cua\\s+(?:ban|anh|chi|em|thanh vien\\s+)?(.+)$").matcher(topic);
            if (senderOnly.matches()) {
                String rawSender = senderOnly.group(1).replaceFirst("\\s+(?:da|vua|tung)?\\s*(?:gui|nhan|hoi)$", "").trim();
                if (isSelfTokenPhrase(rawSender)) {
                    onlySelfSender = true;
                    topic = "";
                } else if (isOtherTokenPhrase(rawSender)) {
                    onlyOtherSender = true;
                    topic = "";
                } else if (!extractOrderedTokenPairs(rawSender, false).isEmpty() && !isStopOnlySender(rawSender)) {
                    senderFilter = extractDisplayTopic(clean, rawSender);
                    topic = "";
                } else {
                    topic = rawSender;
                }
            }
        }

        if (onlySelfSender && topic.isBlank()) {
            topic = "";
        } else if (onlySelfSender) {
            topic = topic.replaceFirst("^(?:minh|toi)\\s+(?:da\\s+|vua\\s+)?(?:gui|nhan)\\s*(?:ve\\s+)?", "").trim();
            topic = topic.replaceFirst("^cua\\s+(?:minh|toi)\\s*(?:ve\\s+)?", "").trim();
        }
        if (onlyOtherSender && !topic.isBlank()) {
            topic = topic.replaceFirst("^(?:khach hang|khach|nguoi kia|ben kia|doi phuong)\\s+(?:da\\s+|vua\\s+)?(?:gui|nhan|hoi)\\s*(?:ve\\s+)?", "").trim();
            topic = topic.replaceFirst("^cua\\s+(?:khach hang|khach|nguoi kia|ben kia|doi phuong)\\s*(?:ve\\s+)?", "").trim();
        }
        topic = topic.replaceFirst("^(?:thong tin|noi dung|tu khoa|chu de)\\s+", "").trim();
        if (strippedSearchMarker) {
            topic = topic.replaceFirst("\\s+(?:khong|ko|kh|nhe|nha|a|ha|vay|o dau|la gi|giup minh|giup|gium|voi)$", "").trim();
        }

        String displayTopic = extractDisplayTopic(clean, topic);
        String accentedTopic = normalizeAccentedKeepMarks(displayTopic);
        return new SearchIntent(topic, accentedTopic, displayTopic, senderFilter, onlySelfSender, onlyOtherSender, entityFilter, orderMode);
    }

    private static boolean isSelfTokenPhrase(String normSender) {
        if (normSender == null || normSender.isBlank()) return false;
        String s = normSender.trim();
        return s.equals("toi") || s.equals("minh") || s.equals("ban than")
                || s.equals("toi gui") || s.equals("minh gui")
                || s.equals("toi nhan") || s.equals("minh nhan");
    }

    private static boolean isOtherTokenPhrase(String normSender) {
        if (normSender == null || normSender.isBlank()) return false;
        String s = normSender.trim();
        return s.equals("khach") || s.equals("khach hang") || s.equals("nguoi kia")
                || s.equals("ben kia") || s.equals("doi phuong") || s.equals("nguoi khac")
                || s.equals("ban kia") || s.equals("ho");
    }

    private static boolean isStopOnlySender(String normSender) {
        if (normSender == null || normSender.isBlank()) return true;
        String s = normSender.trim();
        return s.equals("ai") || s.equals("nguoi nao") || s.equals("ai do") || s.equals("nhom") || s.equals("team");
    }

    private static boolean matchesSenderFilter(String line, String senderFilter) {
        if (senderFilter == null || senderFilter.isBlank()) return true;
        String senderClean = stripSelfPrefix(parseLineSender(line));
        if (senderClean.isBlank()) return false;
        List<TokenPair> filterPairs = extractOrderedTokenPairs(senderFilter, false);
        if (filterPairs.isEmpty()) return false;
        java.util.Map<String, java.util.Set<String>> senderMap = buildAccentedTokenMap(extractOrderedTokenPairs(senderClean, false));
        for (TokenPair fp : filterPairs) {
            if (tokensMatchVietnamese(fp.accented(), fp.norm(), senderMap.get(fp.norm())) == 0) {
                return false;
            }
        }
        return true;
    }

    private static String extractDisplayTopic(String cleanInstr, String normalizedTopic) {
        if (normalizedTopic == null || normalizedTopic.isBlank()) {
            return "";
        }
        String[] words = cleanInstr != null ? cleanInstr.trim().split("\\s+") : new String[0];
        String target = normalizedTopic.trim();
        for (int start = 0; start < words.length; start++) {
            StringBuilder joinedNorm = new StringBuilder();
            for (int end = start; end < words.length; end++) {
                String wNorm = VietnameseSemanticScorer.normalizeVietnamese(words[end]);
                if (!wNorm.isEmpty()) {
                    if (!joinedNorm.isEmpty()) joinedNorm.append(' ');
                    joinedNorm.append(wNorm);
                }
                String cur = joinedNorm.toString();
                if (cur.equals(target)) {
                    StringBuilder slice = new StringBuilder();
                    for (int k = start; k <= end; k++) {
                        if (!slice.isEmpty()) slice.append(' ');
                        slice.append(words[k]);
                    }
                    return slice.toString().replaceAll("[?.!,;:]+$", "").trim();
                }
                if (cur.length() > target.length()) {
                    break;
                }
            }
        }
        return target;
    }

    private enum SpeakerTarget { SELF, OTHER, NAMED, WHO_ASKED }
    private enum ActivityKind { QUESTIONS, MESSAGES, REPLIES }
    private record SpeakerActivityIntent(
            SpeakerTarget target,
            ActivityKind kind,
            String namedSpeaker,
            String topicDisplay,
            String topicNorm,
            boolean preferOldest,
            boolean preferNewest
    ) {}

    private static final java.util.Set<String> AMBIGUOUS_VIETNAMESE_GIVEN_NAMES = java.util.Set.of(
            "an", "co", "em", "anh", "chi", "ban", "ai", "nam", "hai", "ba", "tu",
            "sau", "bay", "la", "do", "di", "ve", "ra", "vo", "gi", "nao", "sao",
            "may", "toi", "minh", "ho", "nguoi", "khach", "tin", "nhan", "hoi", "noi"
    );

    private static boolean transcriptHasExplicitSelfTag(List<String> lines) {
        if (lines == null) return false;
        for (String line : lines) {
            if (isTaggedAsSelf(parseLineSender(line))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSelfLine(String line, String callerDisplayName, boolean hasExplicitSelfTag) {
        String rawSender = parseLineSender(line);
        if (isTaggedAsSelf(rawSender)) {
            return true;
        }
        if (hasExplicitSelfTag) {
            return false;
        }
        String cleanSender = stripSelfPrefix(rawSender);
        return callerDisplayName != null && !callerDisplayName.isBlank()
                && cleanSender.equalsIgnoreCase(callerDisplayName.trim());
    }

    private static boolean hasChatActivityVerb(String norm) {
        if (norm == null || norm.isBlank()) return false;
        String padded = " " + norm + " ";
        return padded.contains(" hoi ") || padded.contains(" nhan ") || padded.contains(" noi ")
                || padded.contains(" gui ") || padded.contains(" bao ") || padded.contains(" viet ")
                || padded.contains(" can ") || padded.contains(" muon ") || padded.contains(" chot ")
                || padded.contains(" nhac ") || padded.contains(" rep ")
                || norm.contains("tra loi") || norm.contains("phan hoi")
                || norm.contains("de cap") || norm.contains("yeu cau") || norm.contains("thac mac");
    }

    private static String extractGivenNameBeforeSeparator(String fullSpeakerName) {
        if (fullSpeakerName == null || fullSpeakerName.isBlank()) return "";
        String core = fullSpeakerName.split("\\s*[•\\-|(]\\s*")[0].trim();
        String[] parts = core.split("\\s+");
        if (parts.length == 0) return "";
        String last = parts[parts.length - 1].replaceAll("[^\\p{L}\\p{Nd}]", "").trim();
        return last;
    }

    private static String detectNamedSpeakerInQuery(
            String queryText,
            List<String> cleanLines,
            String safeCaller,
            boolean hasExplicitSelfTag
    ) {
        if (queryText == null || queryText.isBlank() || cleanLines == null || cleanLines.isEmpty()) {
            return "";
        }
        String normQuery = " " + VietnameseSemanticScorer.normalizeVietnamese(queryText) + " ";
        String accQuery = " " + normalizeAccentedKeepMarks(queryText) + " ";
        java.util.LinkedHashMap<String, String> uniqueSpeakers = new java.util.LinkedHashMap<>();
        for (String line : cleanLines) {
            if (isSelfLine(line, safeCaller, hasExplicitSelfTag)) continue;
            String clean = stripSelfPrefix(parseLineSender(line));
            if (!clean.isBlank() && !"Thành viên".equals(clean)) {
                uniqueSpeakers.putIfAbsent(clean.toLowerCase(Locale.ROOT), clean);
            }
        }
        if (uniqueSpeakers.isEmpty()) {
            return "";
        }

        // 1. Khớp tên đầy đủ trước (vd: "Trần Minh Quân")
        String bestSpeaker = "";
        int bestLen = 0;
        for (String spk : uniqueSpeakers.values()) {
            String spkCore = spk.split("\\s*[•\\-|(]\\s*")[0].trim();
            String normCore = VietnameseSemanticScorer.normalizeVietnamese(spkCore);
            if (normCore.length() >= 3 && normQuery.contains(" " + normCore + " ") && normCore.length() > bestLen) {
                bestSpeaker = spk;
                bestLen = normCore.length();
            }
        }
        if (!bestSpeaker.isBlank()) {
            return bestSpeaker;
        }

        // 2. Khớp tên gọi (vd: "Quân", "Mai", "Hùng")
        for (String spk : uniqueSpeakers.values()) {
            String given = extractGivenNameBeforeSeparator(spk);
            String normGiven = VietnameseSemanticScorer.normalizeVietnamese(given);
            String accGiven = normalizeAccentedKeepMarks(given);
            if (normGiven.length() < 2) continue;
            if (AMBIGUOUS_VIETNAMESE_GIVEN_NAMES.contains(normGiven)) {
                boolean exactAccentedSubject = !accGiven.equals(normGiven)
                        && accQuery.matches(".*\\s" + Pattern.quote(accGiven)
                        + "\\s+(?:hỏi|nhắn|nói|gửi|trả\\s+lời|phản\\s+hồi|cần|muốn|bảo)\\b.*");
                if (!exactAccentedSubject) continue;
            }
            if (normQuery.contains(" " + normGiven + " ")) {
                return spk;
            }
        }
        return "";
    }

    private List<Integer> selectPromptLineIndices(
            String userInstruction,
            List<String> cleanedTranscript,
            String safeCaller,
            int recentCap
    ) {
        int n = cleanedTranscript.size();
        if (n <= recentCap) {
            List<Integer> all = new ArrayList<>(n);
            for (int i = 0; i < n; i++) all.add(i);
            return all;
        }
        java.util.TreeSet<Integer> indices = new java.util.TreeSet<>();
        int headCount = Math.min(4, n);
        for (int i = 0; i < headCount; i++) {
            indices.add(i);
        }
        int tailWindow = Math.max(12, recentCap - 24);
        for (int i = Math.max(0, n - tailWindow); i < n; i++) {
            indices.add(i);
        }

        boolean hasExplicitSelf = transcriptHasExplicitSelfTag(cleanedTranscript);
        SpeakerActivityIntent activity = parseSpeakerActivityIntent(userInstruction, cleanedTranscript, safeCaller, hasExplicitSelf);
        if (activity != null) {
            List<Integer> priority = new ArrayList<>();
            List<Integer> secondary = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String line = cleanedTranscript.get(i);
                boolean self = isSelfLine(line, safeCaller, hasExplicitSelf);
                boolean matchSpeaker = switch (activity.target()) {
                    case SELF -> self;
                    case OTHER -> !self;
                    case NAMED -> !self && matchesSenderFilter(line, activity.namedSpeaker());
                    case WHO_ASKED -> true;
                };
                if (!matchSpeaker) continue;
                String body = parseLineBody(line);
                if (activity.kind() == ActivityKind.QUESTIONS && isConcreteQuestionOrRequest(body)) {
                    priority.add(i);
                } else if (!isTrivialGreetingOrAck(body)) {
                    secondary.add(i);
                }
            }
            int added = 0;
            for (int idx : priority) {
                if (indices.size() >= recentCap || added >= 16) break;
                if (indices.add(idx)) added++;
            }
            for (int idx : secondary) {
                if (indices.size() >= recentCap || added >= 20) break;
                if (indices.add(idx)) added++;
            }
        }

        if (isMessageSearchQuery(userInstruction) || isTranscriptQuestion(userInstruction, cleanedTranscript)) {
            SearchIntent intent = parseSearchIntent(userInstruction);
            for (ScoredTranscriptMatch m : findRankedTranscriptMatches(
                    userInstruction, cleanedTranscript, intent.preferOldest(), intent.hasExplicitOrder(), 6, safeCaller)) {
                if (indices.size() >= recentCap) break;
                indices.add(m.index());
            }
        }
        return new ArrayList<>(indices);
    }

    private record ScoredTranscriptMatch(
            int index,
            double score,
            int bodyHits,
            int senderHits,
            boolean entityHit,
            int queryTokenCount
    ) {}
    private record TranscriptMatch(int index, int hits, int queryTokenCount) {}

    private static boolean matchesEntityType(String entityFilter, String body) {
        if (entityFilter == null || entityFilter.isBlank() || body == null || body.isBlank()) {
            return false;
        }
        return switch (entityFilter) {
            case "PHONE" -> PHONE_ENTITY_PATTERN.matcher(body).find();
            case "EMAIL" -> EMAIL_ENTITY_PATTERN.matcher(body).find();
            case "URL" -> URL_ENTITY_PATTERN.matcher(body).find();
            case "FILE" -> FILE_ENTITY_PATTERN.matcher(body).find();
            case "MEETING" -> MEETING_ENTITY_PATTERN.matcher(body).find();
            default -> false;
        };
    }

    private static boolean queryMatchesSynonymTerm(String term, String normTopic, java.util.Map<String, java.util.Set<String>> qMap) {
        if (!(" " + normTopic + " ").contains(" " + term + " ")) {
            return false;
        }
        if ("hop".equals(term)) {
            java.util.Set<String> acc = qMap.get("hop");
            return acc == null || acc.contains("họp") || acc.contains("hop");
        }
        if ("loi".equals(term)) {
            java.util.Set<String> acc = qMap.get("loi");
            return acc == null || acc.contains("lỗi") || acc.contains("loi");
        }
        if ("cong".equals(term)) {
            java.util.Set<String> acc = qMap.get("cong");
            return acc == null || acc.contains("cổng") || acc.contains("cong");
        }
        return true;
    }

    private static boolean docMatchesSynonymTerm(String term, String normBody, java.util.Map<String, java.util.Set<String>> docMap) {
        if (!(" " + normBody + " ").contains(" " + term + " ")) {
            return false;
        }
        if ("hop".equals(term)) {
            java.util.Set<String> acc = docMap.get("hop");
            return acc != null && (acc.contains("họp") || acc.contains("hop"));
        }
        if ("loi".equals(term)) {
            java.util.Set<String> acc = docMap.get("loi");
            return acc != null && (acc.contains("lỗi") || acc.contains("loi"));
        }
        if ("cong".equals(term)) {
            java.util.Set<String> acc = docMap.get("cong");
            return acc != null && (acc.contains("cổng") || acc.contains("cong"));
        }
        return true;
    }

    private List<ScoredTranscriptMatch> findRankedTranscriptMatches(
            String userInstruction,
            List<String> cleanLines,
            boolean preferOldest,
            boolean hasExplicitOrder,
            int limit
    ) {
        return findRankedTranscriptMatches(userInstruction, cleanLines, preferOldest, hasExplicitOrder, limit, "");
    }

    private List<ScoredTranscriptMatch> findRankedTranscriptMatches(
            String userInstruction,
            List<String> cleanLines,
            boolean preferOldest,
            boolean hasExplicitOrder,
            int limit,
            String callerDisplayName
    ) {
        if (cleanLines == null || cleanLines.isEmpty()) {
            return List.of();
        }
        SearchIntent intent = parseSearchIntent(userInstruction);
        boolean isSearch = isMessageSearchQuery(userInstruction);

        // Self-Adapting Fallback: nếu người dùng viết "của <X>" nhưng không có người gửi nào khớp <X>, gộp <X> lại thành chủ đề
        String effectiveSenderFilter = intent.senderFilter();
        String topicNormForSearch = isSearch ? intent.normalizedTopic() : VietnameseSemanticScorer.normalizeVietnamese(userInstruction);
        String topicDisplayForSearch = isSearch ? intent.displayTopic() : userInstruction;
        if (!effectiveSenderFilter.isBlank()) {
            boolean anySenderMatches = false;
            for (String l : cleanLines) {
                if (matchesSenderFilter(l, effectiveSenderFilter)) {
                    anySenderMatches = true;
                    break;
                }
            }
            if (!anySenderMatches) {
                String foldedAccented = effectiveSenderFilter
                        + (!topicDisplayForSearch.isBlank() ? " " + topicDisplayForSearch : "");
                topicDisplayForSearch = foldedAccented.trim();
                topicNormForSearch = VietnameseSemanticScorer.normalizeVietnamese(topicDisplayForSearch);
                effectiveSenderFilter = "";
            }
        }

        List<TokenPair> qTokenPairs = extractOrderedTokenPairs(topicDisplayForSearch, true);
        boolean anySenderConstraint = !effectiveSenderFilter.isBlank() || intent.onlySelfSender() || intent.onlyOtherSender();
        if (qTokenPairs.isEmpty() && !topicNormForSearch.isBlank() && intent.entityFilter().isBlank() && !anySenderConstraint) {
            qTokenPairs = extractOrderedTokenPairs(topicNormForSearch, false);
        }
        java.util.Map<String, java.util.Set<String>> qAccentedMap = buildAccentedTokenMap(qTokenPairs);
        String accTopicClean = normalizeAccentedKeepMarks(topicDisplayForSearch);
        boolean hasEntityOrSender = !intent.entityFilter().isBlank() || anySenderConstraint;
        if (qTokenPairs.isEmpty() && topicNormForSearch.length() < 2 && !hasEntityOrSender) {
            return List.of();
        }

        int n = cleanLines.size();
        boolean hasExplicitSelf = transcriptHasExplicitSelfTag(cleanLines);
        java.util.Map<String, Integer> docFreq = new java.util.HashMap<>();
        List<String> lineBodies = new ArrayList<>(n);
        List<String> lineNormBodies = new ArrayList<>(n);
        List<String> lineAccBodies = new ArrayList<>(n);
        List<java.util.Map<String, java.util.Set<String>>> lineBodyMaps = new ArrayList<>(n);
        List<Boolean> lineSelfFlags = new ArrayList<>(n);

        for (String line : cleanLines) {
            String body = parseLineBody(line);
            lineBodies.add(body);
            lineNormBodies.add(VietnameseSemanticScorer.normalizeVietnamese(body));
            lineAccBodies.add(normalizeAccentedKeepMarks(body));
            List<TokenPair> bPairs = extractOrderedTokenPairs(body, false);
            java.util.Map<String, java.util.Set<String>> bMap = buildAccentedTokenMap(bPairs);
            lineBodyMaps.add(bMap);
            for (String tok : bMap.keySet()) {
                docFreq.merge(tok, 1, Integer::sum);
            }
            lineSelfFlags.add(isSelfLine(line, callerDisplayName, hasExplicitSelf));
        }

        List<List<String>> activeSynonymGroups = new ArrayList<>();
        if (!topicNormForSearch.isBlank()) {
            for (List<String> group : SEARCH_SYNONYM_GROUPS) {
                for (String term : group) {
                    if (queryMatchesSynonymTerm(term, topicNormForSearch, qAccentedMap)) {
                        activeSynonymGroups.add(group);
                        break;
                    }
                }
            }
        }

        List<ScoredTranscriptMatch> bodyMatches = new ArrayList<>();
        List<ScoredTranscriptMatch> senderFallbackMatches = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            String line = cleanLines.get(i);
            String body = lineBodies.get(i);
            if (body.length() < 2) continue;

            boolean isSelf = Boolean.TRUE.equals(lineSelfFlags.get(i));
            if (intent.onlySelfSender() && !isSelf) {
                continue;
            }
            if (intent.onlyOtherSender() && isSelf) {
                continue;
            }
            if (!effectiveSenderFilter.isBlank() && !matchesSenderFilter(line, effectiveSenderFilter)) {
                continue;
            }

            String normBody = lineNormBodies.get(i);
            String accBody = lineAccBodies.get(i);
            java.util.Map<String, java.util.Set<String>> bodyMap = lineBodyMaps.get(i);

            String senderClean = stripSelfPrefix(parseLineSender(line));
            java.util.Map<String, java.util.Set<String>> senderMap = buildAccentedTokenMap(extractOrderedTokenPairs(senderClean, false));

            boolean entityHit = matchesEntityType(intent.entityFilter(), body);

            int bodyHits = 0;
            int exactAccentHits = 0;
            double weightedTokenScore = 0.0;
            int maxMatchedLen = 0;
            int minMatchedDf = Integer.MAX_VALUE;
            boolean hasAcronymHit = false;
            boolean[] tokenMatchedArr = new boolean[qTokenPairs.size()];

            for (int k = 0; k < qTokenPairs.size(); k++) {
                TokenPair qp = qTokenPairs.get(k);
                int mq = tokensMatchVietnamese(qp.accented(), qp.norm(), bodyMap.get(qp.norm()));
                // Nếu đang tìm họp (MEETING) mà line chỉ chứa 'hợp'/'hợp đồng'/'tổng hợp' (không có 'họp'/'meeting'), không tính token 'hop'
                if (mq > 0 && "MEETING".equals(intent.entityFilter()) && "hop".equals(qp.norm()) && !entityHit) {
                    java.util.Set<String> variants = bodyMap.get("hop");
                    if (variants == null || (!variants.contains("họp") && !variants.contains("hop"))) {
                        mq = 0;
                    }
                }
                if (mq > 0) {
                    tokenMatchedArr[k] = true;
                    bodyHits++;
                    if (mq == 2) exactAccentHits++;
                    int df = docFreq.getOrDefault(qp.norm(), 0);
                    double idf = 1.0 + Math.log((n + 1.0) / (df + 1.0));
                    weightedTokenScore += (mq == 2 ? 2.2 : 1.7) * idf;
                    if (qp.norm().length() > maxMatchedLen) maxMatchedLen = qp.norm().length();
                    if (df < minMatchedDf) minMatchedDf = df;
                    if (qp.allCapsAcronym() && df <= Math.max(2, n / 5)) {
                        hasAcronymHit = true;
                    }
                }
            }

            int senderHits = 0;
            for (TokenPair qp : qTokenPairs) {
                if (tokensMatchVietnamese(qp.accented(), qp.norm(), senderMap.get(qp.norm())) > 0) {
                    senderHits++;
                }
            }

            boolean accentedPhraseHit = qTokenPairs.size() >= 2 && accTopicClean.length() >= 3
                    && (" " + accBody + " ").contains(" " + accTopicClean + " ");
            boolean normPhraseHit = !accentedPhraseHit && qTokenPairs.size() >= 2 && topicNormForSearch.length() >= 3
                    && bodyHits == qTokenPairs.size()
                    && (" " + normBody + " ").contains(" " + topicNormForSearch + " ");

            int bigramHits = 0;
            for (int k = 0; k + 1 < qTokenPairs.size(); k++) {
                if (tokenMatchedArr[k] && tokenMatchedArr[k + 1]) {
                    String bi = qTokenPairs.get(k).norm() + " " + qTokenPairs.get(k + 1).norm();
                    if ((" " + normBody + " ").contains(" " + bi + " ")) {
                        bigramHits++;
                    }
                }
            }

            int synonymGroupHits = 0;
            for (List<String> group : activeSynonymGroups) {
                boolean matchedTermInQuery = false;
                boolean matchedOtherInDoc = false;
                String matchedQueryTerm = "";
                for (String term : group) {
                    if (queryMatchesSynonymTerm(term, topicNormForSearch, qAccentedMap)) {
                        matchedTermInQuery = true;
                        matchedQueryTerm = term;
                        break;
                    }
                }
                if (matchedTermInQuery) {
                    for (String term : group) {
                        if (!term.equals(matchedQueryTerm) && docMatchesSynonymTerm(term, normBody, bodyMap)) {
                            matchedOtherInDoc = true;
                            break;
                        }
                    }
                }
                if (matchedOtherInDoc) {
                    synonymGroupHits++;
                }
            }

            boolean senderScopedOnly = qTokenPairs.isEmpty() && (!effectiveSenderFilter.isBlank() || intent.onlySelfSender() || intent.onlyOtherSender());
            boolean strongSingleToken = bodyHits == 1
                    && (maxMatchedLen >= 5 || hasAcronymHit)
                    && minMatchedDf <= Math.max(2, n / 4);
            boolean sufficientBodyMatch = (!intent.entityFilter().isBlank() && entityHit)
                    || senderScopedOnly
                    || accentedPhraseHit
                    || normPhraseHit
                    || synonymGroupHits >= 2
                    || (synonymGroupHits == 1 && (bodyHits >= 1 || qTokenPairs.size() <= 2))
                    || (qTokenPairs.size() <= 2 && bodyHits >= 1 && (!"MEETING".equals(intent.entityFilter()) || entityHit))
                    || (qTokenPairs.size() >= 3 && (bodyHits >= 2 || strongSingleToken));

            if (!isSearch && bodyHits > 0) {
                sufficientBodyMatch = true;
            }

            if (sufficientBodyMatch) {
                double coverage = qTokenPairs.isEmpty() ? 0.0 : (1.5 * bodyHits / qTokenPairs.size());
                double score = (accentedPhraseHit ? 5.5 : (normPhraseHit ? 4.0 : 0.0))
                        + bigramHits * 1.5
                        + weightedTokenScore
                        + coverage
                        + synonymGroupHits * 1.4
                        + (entityHit ? 4.5 : 0.0)
                        + (senderHits * 0.8);
                if (senderScopedOnly && score < 1.0) {
                    score = 1.0;
                }
                bodyMatches.add(new ScoredTranscriptMatch(i, score, bodyHits, senderHits, entityHit, Math.max(1, qTokenPairs.size())));
            } else if (effectiveSenderFilter.isBlank() && !intent.onlySelfSender() && !intent.onlyOtherSender()
                    && (senderHits >= (isSearch && qTokenPairs.size() >= 3 ? 2 : 1) && senderHits > 0)) {
                double score = senderHits * 1.0;
                senderFallbackMatches.add(new ScoredTranscriptMatch(i, score, 0, senderHits, false, Math.max(1, qTokenPairs.size())));
            }
        }

        List<ScoredTranscriptMatch> pool = !bodyMatches.isEmpty() ? bodyMatches : senderFallbackMatches;
        if (pool.isEmpty()) {
            return List.of();
        }

        // Nếu có kết quả thực thể thật (PHONE/EMAIL/URL/FILE) khi user hỏi theo thực thể thì ưu tiên nhóm có entityHit
        boolean isStrictEntity = "PHONE".equals(intent.entityFilter())
                || "EMAIL".equals(intent.entityFilter())
                || "URL".equals(intent.entityFilter())
                || "FILE".equals(intent.entityFilter());
        if (isStrictEntity && pool.stream().anyMatch(ScoredTranscriptMatch::entityHit)) {
            pool.removeIf(m -> !m.entityHit());
        }

        // Với query >= 2 từ, nếu đã có tin khớp >= 2 từ (hoặc entity/synonym), loại bớt tin chỉ khớp yếu 1 từ đơn
        if (qTokenPairs.size() >= 2 && pool.stream().anyMatch(m -> m.bodyHits() >= 2)) {
            pool.removeIf(m -> m.bodyHits() == 1 && !m.entityHit());
        }

        boolean chronologicalFirst = hasExplicitOrder && !bodyMatches.isEmpty() && (qTokenPairs.size() <= 2 || !intent.entityFilter().isBlank());
        if (chronologicalFirst) {
            double bestScore = pool.stream().mapToDouble(ScoredTranscriptMatch::score).max().orElse(0.0);
            int bestHits = pool.stream().mapToInt(ScoredTranscriptMatch::bodyHits).max().orElse(0);
            List<ScoredTranscriptMatch> tier = new ArrayList<>();
            for (ScoredTranscriptMatch m : pool) {
                if (m.bodyHits() == bestHits || m.score() >= bestScore * 0.72) {
                    tier.add(m);
                }
            }
            if (!tier.isEmpty()) {
                pool = tier;
            }
            pool.sort((a, b) -> {
                int hitCmp = Integer.compare(b.bodyHits(), a.bodyHits());
                if (hitCmp != 0) return hitCmp;
                return preferOldest ? Integer.compare(a.index(), b.index()) : Integer.compare(b.index(), a.index());
            });
        } else {
            double bestScore = pool.stream().mapToDouble(ScoredTranscriptMatch::score).max().orElse(0.0);
            if (!senderScopedFilterEmpty(intent, effectiveSenderFilter, qTokenPairs) && bestScore > 0.0) {
                double threshold = bestScore * 0.55;
                pool.removeIf(m -> m.score() < threshold);
            }
            pool.sort((a, b) -> {
                int scoreCmp = Double.compare(b.score(), a.score());
                if (scoreCmp != 0) return scoreCmp;
                return preferOldest ? Integer.compare(a.index(), b.index()) : Integer.compare(b.index(), a.index());
            });
        }

        int cap = Math.max(1, limit);
        return pool.size() > cap ? new ArrayList<>(pool.subList(0, cap)) : pool;
    }

    private static boolean senderScopedFilterEmpty(SearchIntent intent, String effectiveSenderFilter, List<TokenPair> qTokenPairs) {
        return qTokenPairs.isEmpty() && (!effectiveSenderFilter.isBlank() || intent.onlySelfSender() || intent.onlyOtherSender());
    }

    private TranscriptMatch findBestTranscriptMatch(String userInstruction, List<String> cleanLines) {
        return findBestTranscriptMatch(userInstruction, cleanLines, "");
    }

    private TranscriptMatch findBestTranscriptMatch(String userInstruction, List<String> cleanLines, String safeCaller) {
        if (cleanLines == null || cleanLines.isEmpty()) {
            return new TranscriptMatch(-1, 0, 0);
        }
        SearchIntent intent = parseSearchIntent(userInstruction);
        List<ScoredTranscriptMatch> ranked = findRankedTranscriptMatches(
                userInstruction, cleanLines, intent.preferOldest(), intent.hasExplicitOrder(), 1, safeCaller
        );
        if (ranked.isEmpty()) {
            String topicSource = isMessageSearchQuery(userInstruction) && !intent.normalizedTopic().isBlank()
                    ? intent.normalizedTopic()
                    : userInstruction;
            return new TranscriptMatch(-1, 0, extractContentTokens(topicSource).size());
        }
        ScoredTranscriptMatch top = ranked.get(0);
        int hits = Math.max(top.bodyHits(), top.senderHits());
        return new TranscriptMatch(top.index(), hits, top.queryTokenCount());
    }

    private String formatSingleSearchResult(String line, String safeCaller, boolean isPublicMention) {
        String spk = formatSpeakerForDisplay(parseLineSender(line), safeCaller, isPublicMention);
        String body = parseLineBody(line);
        LocalDateTime dt = parseLineDateTime(line);
        String timeStr = dt != null
                ? " (lúc " + dt.format(DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")) + ")"
                : "";
        ResolvedDate rel = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : LocalDate.now());
        String relStr = rel != null ? " — tức " + formatVietnameseDate(rel.date()) : "";
        return spk + timeStr + " đã nhắn: \"" + body + "\"" + relStr
                + ".\n(Bấm thẻ nguồn bên dưới để nhảy thẳng tới tin gốc)";
    }

    private String answerMessageSearch(
            String cleanInstr,
            List<String> cleanLines,
            String safeCaller,
            boolean isPublicMention
    ) {
        if (cleanLines == null || cleanLines.isEmpty()) {
            return "Đoạn chat chưa có tin nhắn nào để tìm đâu bạn ơi 😅";
        }
        SearchIntent intent = parseSearchIntent(cleanInstr);
        java.util.Set<String> topicTokens = extractContentTokens(intent.normalizedTopic());
        boolean hasSenderOrEntity = !intent.senderFilter().isBlank() || intent.onlySelfSender() || intent.onlyOtherSender() || !intent.entityFilter().isBlank();

        if (!hasSenderOrEntity && (intent.normalizedTopic().isBlank() || (topicTokens.isEmpty() && intent.normalizedTopic().length() < 2))) {
            if (intent.wantsAll()) {
                int cap = Math.min(5, cleanLines.size());
                StringBuilder sb = new StringBuilder(intent.preferOldest()
                        ? "Những tin nhắn đầu tiên trong đoạn chat:\n"
                        : "Những tin nhắn gần nhất trong đoạn chat:\n");
                for (int k = 0; k < cap; k++) {
                    int idx = intent.preferOldest() ? k : (cleanLines.size() - 1 - k);
                    String l = cleanLines.get(idx);
                    String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
                    LocalDateTime dt = parseLineDateTime(l);
                    String ts = dt != null ? " (" + dt.format(DateTimeFormatter.ofPattern("HH:mm dd/MM")) + ")" : "";
                    String body = parseLineBody(l);
                    String snippet = body.length() > 150 ? body.substring(0, 150) : body;
                    sb.append("• ").append(spk).append(ts).append(": \"").append(snippet).append("\"\n");
                }
                return sb.toString().trim();
            }
            int idx = intent.preferOldest() ? 0 : (cleanLines.size() - 1);
            return formatSingleSearchResult(cleanLines.get(idx), safeCaller, isPublicMention);
        }

        int fetchLimit = "ALL".equals(intent.orderMode()) ? 5
                : (intent.hasExplicitOrder() ? 1 : 3);
        List<ScoredTranscriptMatch> matches = findRankedTranscriptMatches(
                cleanInstr, cleanLines, intent.preferOldest(), intent.hasExplicitOrder(), fetchLimit, safeCaller
        );
        String label = !intent.displayTopic().isBlank()
                ? intent.displayTopic()
                : (!intent.senderFilter().isBlank() ? intent.senderFilter()
                : (intent.onlySelfSender() ? "bạn"
                : (intent.onlyOtherSender() ? "người đối thoại" : cleanInstr.trim())));
        if (matches.isEmpty()) {
            return "Mình đã tìm trong toàn bộ đoạn chat nhưng chưa thấy tin nhắn nào khớp với \"" + label + "\" á bạn 🤔";
        }

        if (intent.hasExplicitOrder() || matches.size() == 1) {
            return formatSingleSearchResult(cleanLines.get(matches.get(0).index()), safeCaller, isPublicMention);
        }

        double bestScore = matches.get(0).score();
        List<ScoredTranscriptMatch> strongMatches = new ArrayList<>();
        strongMatches.add(matches.get(0));
        double multiThreshold = "ALL".equals(intent.orderMode()) ? 0.55 : 0.65;
        for (int k = 1; k < matches.size(); k++) {
            if (matches.get(k).score() >= bestScore * multiThreshold) {
                strongMatches.add(matches.get(k));
            }
        }

        if (strongMatches.size() == 1) {
            return formatSingleSearchResult(cleanLines.get(strongMatches.get(0).index()), safeCaller, isPublicMention);
        }

        StringBuilder sb = new StringBuilder("Mình tìm thấy " + strongMatches.size()
                + " tin nhắn liên quan nhất (bấm thẻ nguồn bên dưới để nhảy tới tin gốc):\n");
        for (ScoredTranscriptMatch m : strongMatches) {
            String l = cleanLines.get(m.index());
            String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
            LocalDateTime dt = parseLineDateTime(l);
            String ts = dt != null ? " (" + dt.format(DateTimeFormatter.ofPattern("HH:mm dd/MM")) + ")" : "";
            String body = parseLineBody(l);
            String snippet = body.length() > 150 ? body.substring(0, 150) : body;
            sb.append("• ").append(spk).append(ts).append(": \"").append(snippet).append("\"\n");
        }
        return sb.toString().trim();
    }

    private String formatTranscriptAnswer(
            List<String> cleanLines,
            int bestIdx,
            String callerDisplayName,
            boolean isPublicMention
    ) {
        String matchedLine = cleanLines.get(bestIdx);
        String rawMatchedSender = parseLineSender(matchedLine);
        String matchedSpeaker = formatSpeakerForDisplay(rawMatchedSender, callerDisplayName, isPublicMention);
        boolean matchedIsMe = "Bạn".equals(matchedSpeaker);
        String matchedBody = parseLineBody(matchedLine);
        String matchedNorm = VietnameseSemanticScorer.normalizeVietnamese(matchedBody);
        boolean matchedIsQuestion = matchedBody.contains("?")
                || matchedNorm.contains("bao nhieu")
                || matchedNorm.contains("bao gio")
                || matchedNorm.contains("khi nao")
                || matchedNorm.contains("ngay nao")
                || matchedNorm.contains("ngay may")
                || matchedNorm.contains("may gio");

        if (matchedIsQuestion) {
            for (int j = bestIdx + 1; j < cleanLines.size(); j++) {
                String nextLine = cleanLines.get(j);
                String rawNextSender = parseLineSender(nextLine);
                String nextSpeaker = formatSpeakerForDisplay(rawNextSender, callerDisplayName, isPublicMention);
                boolean nextIsMe = "Bạn".equals(nextSpeaker);
                String nextBody = parseLineBody(nextLine);
                if (nextBody.isBlank()) continue;
                boolean differentSender = rawMatchedSender.isBlank() || rawNextSender.isBlank()
                        || !stripSelfPrefix(rawMatchedSender).equalsIgnoreCase(stripSelfPrefix(rawNextSender));
                if (differentSender) {
                    LocalDateTime nextDt = parseLineDateTime(nextLine);
                    ResolvedDate resolved = resolveRelativeDateFromText(
                            nextBody, nextDt != null ? nextDt.toLocalDate() : LocalDate.now()
                    );
                    String dateSuffix = resolved != null
                            ? " (tức " + formatVietnameseDate(resolved.date()) + (resolved.date().equals(LocalDate.now().plusDays(1)) ? " đó 😉" : "") + ")"
                            : "";
                    if (!isPublicMention && matchedIsMe && !nextIsMe) {
                        return nextSpeaker + " trả lời bạn: \"" + nextBody + "\"" + dateSuffix + ".";
                    }
                    if (!isPublicMention && !matchedIsMe && nextIsMe) {
                        return "Bạn đã trả lời " + matchedSpeaker + ": \"" + nextBody + "\"" + dateSuffix + ".";
                    }
                    return nextSpeaker + " trả lời " + matchedSpeaker + ": \"" + nextBody + "\"" + dateSuffix + ".";
                }
            }
        }

        LocalDateTime matchedDt = parseLineDateTime(matchedLine);
        ResolvedDate resolved = resolveRelativeDateFromText(
                matchedBody, matchedDt != null ? matchedDt.toLocalDate() : LocalDate.now()
        );
        String dateSuffix = resolved != null ? " (tức " + formatVietnameseDate(resolved.date()) + ")" : "";
        if (!isPublicMention && matchedIsMe) {
            return "Bạn đã nhắn: \"" + matchedBody + "\"" + dateSuffix + ".";
        }
        return matchedSpeaker + " đã nhắn: \"" + matchedBody + "\"" + dateSuffix + ".";
    }

    private String answerFromTranscript(
            String userInstruction,
            List<String> cleanLines,
            String callerDisplayName,
            boolean isPublicMention
    ) {
        if (cleanLines == null || cleanLines.isEmpty()) {
            return "Đoạn chat chưa có tin nào luôn bạn ơi, nhắn thử vài câu rồi gọi mình nha 😄";
        }
        TranscriptMatch match = findBestTranscriptMatch(userInstruction, cleanLines);
        if (match.index() < 0 || match.hits() == 0) {
            return "Mình lướt đoạn chat mà chưa thấy nhắc tới \"" + userInstruction.trim() + "\" á bạn 🤔";
        }
        return formatTranscriptAnswer(cleanLines, match.index(), callerDisplayName, isPublicMention);
    }

    private String tryAnswerDateOrTimeQuestion(
            String cleanInstr,
            String norm,
            List<String> lines,
            List<Map<String, String>> assistantHistory,
            String safeCaller,
            String convType,
            boolean isPublicMention
    ) {
        LocalDateTime now = LocalDateTime.now();
        boolean isSupport = "SUPPORT".equals(convType);

        // 1. Hỏi ngày giờ hiện tại
        boolean askingCurrentClock = (norm.contains("hom nay") && (norm.contains("ngay may") || norm.contains("ngay bao nhieu") || norm.contains("thu may")))
                || norm.contains("bay gio may gio")
                || norm.equals("may gio roi")
                || norm.equals("may gio");
        if (askingCurrentClock) {
            return isSupport
                    ? "Hiện tại là " + now.format(DateTimeFormatter.ofPattern("HH:mm")) + ", " + formatVietnameseDate(now.toLocalDate()) + " ạ."
                    : "Bây giờ là " + now.format(DateTimeFormatter.ofPattern("HH:mm")) + " — " + formatVietnameseDate(now.toLocalDate()) + " nha bạn ✨";
        }

        // 2. Hỏi thời điểm hoặc tác giả của tin nhắn vừa nhắc tới ("nhắn lúc mấy giờ", "gửi khi nào", "ai nói vậy")
        boolean askingWhenOrWhoSent = norm.contains("luc may gio") || norm.contains("may gio nhan") || norm.contains("may gio gui")
                || norm.contains("nhan luc nao") || norm.contains("gui luc nao") || norm.contains("noi luc nao")
                || norm.contains("nhan khi nao") || norm.contains("gui khi nao")
                || norm.contains("ai noi vay") || norm.contains("ai nhan vay") || norm.contains("ai nhan cau");
        if (askingWhenOrWhoSent && !lines.isEmpty()) {
            String prevAnswer = lastAssistantAnswer(assistantHistory);
            String quoted = extractFirstQuotedText(prevAnswer);
            String targetLine = "";
            if (!quoted.isBlank()) {
                for (int i = lines.size() - 1; i >= 0; i--) {
                    if (parseLineBody(lines.get(i)).contains(quoted)) {
                        targetLine = lines.get(i);
                        break;
                    }
                }
            }
            if (targetLine.isBlank()) {
                targetLine = lines.get(lines.size() - 1);
            }
            String spk = formatSpeakerForDisplay(parseLineSender(targetLine), safeCaller, isPublicMention);
            String body = parseLineBody(targetLine);
            LocalDateTime dt = parseLineDateTime(targetLine);
            String timeDesc = dt != null
                    ? "lúc " + dt.format(DateTimeFormatter.ofPattern("HH:mm")) + " ngày " + dt.toLocalDate().format(DATE_VN_FORMAT)
                    : "trong đoạn chat gần đây";
            if (norm.contains("ai noi") || norm.contains("ai nhan")) {
                return spk + " là người nhắn câu \"" + body + "\" (" + timeDesc + ") đó bạn!";
            }
            return spk + " nhắn câu \"" + body + "\" " + timeDesc + " nha bạn!";
        }

        // 3. Hỏi suy luận ngày lịch thực tế ("mai là ngày nào", "mốt là thứ mấy", "3 ngày nữa là ngày nào", "đó là ngày nào"...)
        boolean askingCalendarDate = norm.contains("la ngay nao") || norm.contains("la ngay may")
                || norm.contains("la thu may") || norm.contains("roi vao ngay") || norm.contains("tinh ra ngay")
                || norm.contains("ngay nao") || norm.contains("ngay may") || norm.contains("ngay bao nhieu")
                || norm.contains("thu may");
        ResolvedDate queryRel = resolveRelativeDateFromText(cleanInstr, now.toLocalDate());
        boolean isBareFollowUpDate = norm.equals("la ngay nao") || norm.equals("la ngay may")
                || norm.equals("do la ngay nao") || norm.equals("do la ngay may")
                || norm.equals("vay la ngay nao") || norm.equals("la thu may");
        if (!askingCalendarDate || (queryRel == null && !isBareFollowUpDate)) {
            return null;
        }

        // Tìm dòng tin nhắn liên quan (ưu tiên câu được AI nhắc ở lượt trước hoặc dòng chứa biểu thức ngày tương đối giống câu hỏi)
        String prevAnswer = lastAssistantAnswer(assistantHistory);
        String quoted = extractFirstQuotedText(prevAnswer);
        String matchedChatLine = null;
        ResolvedDate matchedChatDate = null;

        if (!quoted.isBlank()) {
            for (int i = lines.size() - 1; i >= 0; i--) {
                String line = lines.get(i);
                String body = parseLineBody(line);
                if (body.contains(quoted)) {
                    LocalDateTime dt = parseLineDateTime(line);
                    ResolvedDate r = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : now.toLocalDate());
                    if (r != null && (queryRel == null || r.expressionLabel().equalsIgnoreCase(queryRel.expressionLabel()))) {
                        matchedChatLine = line;
                        matchedChatDate = r;
                        break;
                    }
                }
            }
        }
        if (matchedChatLine == null) {
            for (int i = lines.size() - 1; i >= 0; i--) {
                String line = lines.get(i);
                String body = parseLineBody(line);
                LocalDateTime dt = parseLineDateTime(line);
                ResolvedDate r = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : now.toLocalDate());
                if (r != null && (queryRel == null || r.expressionLabel().equalsIgnoreCase(queryRel.expressionLabel()))) {
                    matchedChatLine = line;
                    matchedChatDate = r;
                    break;
                }
            }
        }

        if (matchedChatLine != null && matchedChatDate != null) {
            String spk = formatSpeakerForDisplay(parseLineSender(matchedChatLine), safeCaller, isPublicMention);
            String body = parseLineBody(matchedChatLine);
            LocalDateTime dt = parseLineDateTime(matchedChatLine);
            String atTime = dt != null
                    ? " (" + dt.format(DateTimeFormatter.ofPattern("HH:mm")) + " ngày " + dt.toLocalDate().format(DATE_VN_FORMAT) + ")"
                    : " (hôm nay " + now.toLocalDate().format(DATE_VN_FORMAT) + ")";
            String formattedTarget = formatVietnameseDate(matchedChatDate.date());
            String whoVerb = (!isPublicMention && "Bạn".equals(spk)) ? "bạn nhắn" : spk + " nhắn";
            if (isSupport) {
                return "Theo tin nhắn lúc " + whoVerb + " \"" + body + "\"" + atTime + ", \"" + matchedChatDate.expressionLabel() + "\" tương ứng với " + formattedTarget + " ạ.";
            }
            String banter = matchedChatDate.date().equals(now.toLocalDate())
                    ? " — ngay hôm nay luôn rồi đó, chạy lẹ kẻo muộn nha 😅"
                    : " — nhớ note lịch kẻo trôi nha 😉";
            return "Tính theo lúc " + whoVerb + " \"" + body + "\"" + atTime + " thì \"" + matchedChatDate.expressionLabel() + "\" là " + formattedTarget + " đó bạn" + banter;
        }

        if (queryRel != null) {
            return "Hôm nay là " + formatVietnameseDate(now.toLocalDate())
                    + ", nên \"" + queryRel.expressionLabel() + "\" sẽ là " + formatVietnameseDate(queryRel.date()) + " nha bạn 📅";
        }
        return null;
    }

    private String tryTakoConversationalReply(
            String cleanInstr,
            String norm,
            List<String> lines,
            List<Map<String, String>> assistantHistory,
            String safeCaller,
            String convType,
            boolean isPublicMention,
            boolean onlyPreTranscriptSocial
    ) {
        boolean isSupport = "SUPPORT".equals(convType);

        // Chào hỏi / Gọi AI
        if (containsAnyWord(norm, "chao", "hello", "hi", "alo", "hey", "yo")) {
            if (isSupport) {
                return "Dạ em chào anh/chị ạ! Em có thể tóm tắt đoạn chat, tra cứu tri thức hoặc hỗ trợ soạn câu trả lời cho anh/chị nhé.";
            }
            String nameHint = !safeCaller.isBlank() ? (" " + safeCaller) : " bạn";
            return "Hello" + nameHint + "! Mình là AI nằm vùng sẵn trong đoạn chat đây — soi deadline, tóm tắt chuyện, soạn tin mượt hay chém gió nhẹ cho đỡ căng thẳng cứ ới mình nha ✨";
        }

        // Hỏi danh tính / khả năng AI
        if (norm.contains("ban la ai") || norm.contains("may la ai") || norm.contains("ai day")
                || norm.contains("ten gi") || norm.contains("lam duoc gi") || norm.contains("giup duoc gi")
                || norm.contains("tako")) {
            return "Mình là Trợ lý AI của PulseDesk (kiểu Tako riêng trong đoạn chat của bạn á 😎): đọc được ngữ cảnh chat, tự tính ngày giờ kiểu 'mai/mốt là ngày nào', tóm tắt nhanh, rút đầu việc với soạn tin tự nhiên không bị sượng!";
        }

        // Cảm ơn
        if (norm.contains("cam on") || containsAnyWord(norm, "thanks", "thank", "tks", "ty", "camon")) {
            return isSupport
                    ? "Dạ không có gì ạ, cần hỗ trợ thêm anh/chị cứ nhắn em ngay nhé!"
                    : "Không có gì nè 🙌 Có kèo gì khó hay lười đọc tin nhắn dài cứ gọi mình phát ăn ngay!";
        }

        // Kể chuyện cười / Đùa
        if (norm.contains("chuyen cuoi") || norm.contains("ke chuyen") || norm.contains("vui tinh")
                || norm.contains("troll") || containsAnyWord(norm, "dua", "hai")) {
            return "Code chạy ngon lành từ tối qua, sáng nay mở máy lên tự dưng báo lỗi — đó không phải bug đâu, là máy đang test độ kiên nhẫn của bạn trước deadline đó 😂 Muốn mình tóm tắt hay soạn tin gì tiếp hông?";
        }

        // Cười / Tán thưởng / Xác nhận ngắn
        if (containsAnyWord(norm, "haha", "hahaha", "hehe", "hihi", "kkk", "lol", "ok", "oke", "okie")
                || norm.contains("gioi qua") || norm.contains("hay qua") || norm.contains("xin qua") || norm.contains("thong minh")) {
            return "Hehe chuẩn bài luôn 😎 Cần mình chốt đầu việc hay chế giúp một câu trả lời cực mượt thì nhắn nha!";
        }

        // Than mệt / Áp lực / Deadline
        if (containsAnyWord(norm, "met", "oai", "chan", "buon", "nan", "cuu", "help")
                || norm.contains("ap luc") || norm.contains("deadline")) {
            return "Nghe mùi deadline đang dí sát nút hả 😅 Uống ngụm nước đi đã, rồi cần mình gom nhanh đầu việc trong đoạn chat hay soạn tin khéo xin dời lịch không nè?";
        }

        if (onlyPreTranscriptSocial) {
            return null;
        }

        // Hỏi nối tiếp ngắn sau câu trả lời trước ("thật không", "chắc không", "ý là sao", "cụ thể hơn")
        String prevAnswer = lastAssistantAnswer(assistantHistory);
        if (!prevAnswer.isBlank() && (norm.contains("that khong") || norm.contains("thiet khong")
                || norm.contains("chac khong") || norm.contains("y la sao") || norm.contains("cu the hon")
                || norm.contains("sao vay") || norm.contains("roi sao"))) {
            String quoted = extractFirstQuotedText(prevAnswer);
            if (!quoted.isBlank()) {
                return "Mình đọc y nguyên từ đoạn chat phía trên đó bạn (câu \"" + quoted + "\") — muốn mình soạn sẵn một câu hỏi lại cho chắc kèo không?";
            }
            return "Ý mình là dựa trên những gì mọi người vừa nhắn ở trên á bạn — bạn muốn mình giải thích kỹ hơn đoạn nào nè?";
        }

        // Tám chuyện vặt ("ăn gì", "ngủ", "đói", "trời mưa"...)
        if (norm.contains("an gi") || norm.contains("doi bung") || norm.contains("di ngu") || norm.contains("buon ngu")) {
            return "Chuyện ăn ngủ thì mình không ăn hộ được nhưng làm xong việc lẹ để bạn đi nghỉ sớm thì mình phụ một tay được liền 😄";
        }

        if (lines.isEmpty()) {
            return "Đoạn chat chưa có tin nhắn nào để soi á bạn — cứ nhắn tự nhiên đi, có gì cần hỏi hoặc tám xíu mình tiếp hết!";
        }
        return "Hmm cái này trong đoạn chat lẫn kho tri thức chưa thấy nhắc tới á bạn 🤔 Bạn hỏi rõ thêm chút hoặc cần mình tóm tắt/soạn tin giúp thì ới nha!";
    }

    private static final Pattern SELF_ACTIVITY_PATTERN = Pattern.compile(
            "(?:^|\\b)(?:toi|minh|em|ban than)\\s+(?:da|vua|dang|tung|co|hay|se|lai)?\\s*(hoi|thac mac|yeu cau|can|muon|nhan|noi|gui|bao|viet|tra loi|phan hoi|rep|nhac|de cap)\\b(.*)$"
    );
    private static final Pattern SELF_POSSESSIVE_PATTERN = Pattern.compile(
            "(?:cau hoi|thac mac|tin nhan|tin|loi|phan hoi|cau tra loi)\\s+cua\\s+(?:toi|minh|em|ban than)\\b(.*)$"
    );
    private static final Pattern OTHER_ACTIVITY_PATTERN = Pattern.compile(
            "(?:^|\\b)(?:khach hang|khach|nguoi kia|ben kia|doi phuong|nguoi khac|ban kia|ban ay|anh ay|chi ay|nguoi do|ho)\\s+(?:da|vua|dang|tung|co|hay|se|lai)?\\s*(hoi|thac mac|yeu cau|can|muon|nhan|noi|gui|bao|viet|tra loi|phan hoi|rep|nhac|de cap)\\b(.*)$"
    );
    private static final Pattern OTHER_POSSESSIVE_PATTERN = Pattern.compile(
            "(?:cau hoi|thac mac|tin nhan|tin|loi|phan hoi|cau tra loi)\\s+cua\\s+(?:khach hang|khach|nguoi kia|ben kia|doi phuong|nguoi khac|ban kia|ban ay|anh ay|chi ay|nguoi do|ho)\\b(.*)$"
    );
    private static final Pattern QUESTION_TEXT_PATTERN = Pattern.compile(
            "\\b(?:co|con|duoc|phai|dung|xong|muon|can)\\b.{0,45}\\b(?:khong|ko|kh|chua|ha|chu|hong|hk|hok)\\b"
                    + "|\\b(?:bao nhieu|bao gio|khi nao|may gio|ngay nao|ngay may|o dau|nhu the nao|the nao|ra sao|la gi|cai nao|loai nao|mau nao|ban nao|cau hinh nao|may thang|may ngay)\\b"
                    + "|\\b(?:cho hoi|muon hoi|hoi ve|can mua|muon mua|dat hang|tu van giup|tu van cho|kiem tra giup|xem giup|gui giup|bao gia|xin gia|cho xin)\\b"
    );
    private static final Pattern DECLARATIVE_REPLY_PATTERN = Pattern.compile(
            "^(?:da de em|de em|de minh|da hien|da em da|con nha|con ban|con a|ok|oke|vang|da |roi nha|minh da )"
    );
    private static final java.util.Set<String> TRIVIAL_ACK_PHRASES = java.util.Set.of(
            "hi", "hi b", "hi ban", "hello", "alo", "chao", "chao b", "chao ban",
            "ok", "oke", "okie", "u", "uh", "um", "vang", "da", "da a",
            "cam on", "cam on b", "cam on ban", "thanks", "thank you", "tks",
            "haha", "hahaha", "hehe", "hihi", "kkk", "roi"
    );

    private static boolean isTrivialGreetingOrAck(String body) {
        if (body == null || body.isBlank()) return true;
        String trimmed = body.trim();
        if (trimmed.contains("?")) return false;
        String n = VietnameseSemanticScorer.normalizeVietnamese(trimmed);
        if (n.isBlank()) return true;
        if (TRIVIAL_ACK_PHRASES.contains(n)) return true;
        return n.length() <= 16 && n.matches("^(?:hi|hello|alo|chao|ok+|vang|da)\\b.*")
                && !QUESTION_TEXT_PATTERN.matcher(n).find();
    }

    private static boolean isConcreteQuestionOrRequest(String body) {
        if (body == null || body.isBlank()) return false;
        if (isTrivialGreetingOrAck(body)) return false;
        String n = VietnameseSemanticScorer.normalizeVietnamese(body);
        if (isLeadInQuestion(n)) return false;
        if (body.contains("?")) return true;
        if (DECLARATIVE_REPLY_PATTERN.matcher(n).find()) return false;
        return QUESTION_TEXT_PATTERN.matcher(n).find();
    }

    private static ActivityKind classifyActivityVerb(String normVerb) {
        if (normVerb == null) return ActivityKind.MESSAGES;
        String v = normVerb.trim();
        if (v.equals("hoi") || v.equals("thac mac") || v.equals("can") || v.equals("muon")
                || v.equals("yeu cau") || v.equals("cau hoi")) {
            return ActivityKind.QUESTIONS;
        }
        if (v.equals("tra loi") || v.equals("phan hoi") || v.equals("rep") || v.equals("cau tra loi")) {
            return ActivityKind.REPLIES;
        }
        return ActivityKind.MESSAGES;
    }

    private static String cleanActivityTopic(String rawTail, String originalInstr) {
        if (rawTail == null || rawTail.isBlank()) return "";
        String t = rawTail.trim();
        int veIdx = t.indexOf("ve ");
        if (t.startsWith("ve ")) {
            t = t.substring(3).trim();
        } else if (veIdx >= 0 && t.substring(0, veIdx).trim().matches("^(?:gi|cai gi|nhung gi|chut|xiu|noi dung|van de|chuyen|cau nao|tin nao)?$")) {
            t = t.substring(veIdx + 3).trim();
        } else {
            Matcher relM = Pattern.compile("^(?:.*?\\b)?(?:lien quan den|lien quan toi|chu de|noi dung|van de)\\s+(.+)$").matcher(t);
            if (relM.matches()) {
                t = relM.group(1).trim();
            }
        }
        t = t.replaceFirst("^(?:voi\\s+(?:toi|minh|em|khach|nguoi kia|ben kia|ho)\\b|cho\\s+(?:toi|minh|em|khach)\\b|lai\\s+(?:voi\\s+\\S+|cho\\s+\\S+)\\b)\\s*", "").trim();
        t = t.replaceFirst("^(?:toi|minh|em|ban|khach hang|khach|nguoi kia|ben kia)\\b\\s*", "").trim();
        t = t.replaceAll("\\b(?:dau tien|cu nhat|som nhat|ban dau|moi nhat|gan day nhat|gan nhat|cuoi cung|vua roi)\\b", " ")
                .replaceAll("\\s+", " ").trim();
        t = t.replaceFirst("\\s+(?:khong|ko|kh|chua|vay|nha|nhe|a|ha|the|dau|o dau|giup minh|giup toi|giup em|giup|voi|di|nua)$", "").trim();
        if (t.isBlank() || t.matches("^(?:gi|cai gi|nhung gi|chut|xiu|het|the|vay|sao|nhu nao|the nao|mua gi|can gi|muon gi|tim gi|kiem gi|hoi gi|nhan gi|noi gi|gui gi|tra loi gi|phan hoi gi|gi vay|gi the|gi a)$")) {
            return "";
        }
        if (t.endsWith(" gi")) {
            return "";
        }
        return t;
    }

    private static SpeakerActivityIntent parseSpeakerActivityIntent(
            String cleanInstr,
            List<String> cleanLines,
            String safeCaller,
            boolean hasExplicitSelf
    ) {
        if (cleanInstr == null || cleanInstr.isBlank() || isDraftReplyRequest(cleanInstr)) {
            return null;
        }
        String norm = normalizeIntentVietnamese(cleanInstr);
        String padded = " " + norm + " ";

        String stripped = norm;
        for (int pass = 0; pass < 4; pass++) {
            String prev = stripped;
            stripped = stripped.replaceFirst(
                    "^(?:hay|vui long|luu y|de xem|xem thu|nho|giup minh|giup toi|giup em|giup|cho minh biet|cho toi biet|cho em biet|cho biet|cho minh xem|cho toi xem|cho em xem|minh muon biet|toi muon biet|em muon biet|doc toan bo doan chat de xem|doc toan bo doan chat xem|doc toan bo doan chat|doc doan chat de xem|doc doan chat xem|doc lai doan chat xem|doc lai xem|doc lai|xem giup minh|xem giup toi|xem giup em|xem giup|kiem tra giup minh|kiem tra giup toi|kiem tra giup em|kiem tra xem|xem trong doan chat|trong toan bo doan chat|trong doan chat|trong cuoc tro chuyen|trong hoi thoai|xem)\\b\\s*",
                    ""
            ).trim();
            if (stripped.equals(prev)) break;
        }

        // Các lệnh tìm kiếm tường minh ("tìm tin nhắn...", "liệt kê tất cả tin nhắn...") nhường cho answerMessageSearch
        if (isMessageSearchQuery(cleanInstr)
                && stripped.matches("^(?:tim|kiem|loc|liet ke|tra cuu|truy lai)\\b.*")) {
            return null;
        }

        boolean preferOldest = padded.contains(" dau tien ") || padded.contains(" som nhat ") || padded.contains(" ban dau ");
        boolean preferNewest = !preferOldest && (padded.contains(" moi nhat ") || padded.contains(" gan nhat ")
                || padded.contains(" cuoi cung ") || padded.contains(" vua roi ") || padded.contains(" vua "));

        // 1. Ai hỏi / Tôi hay khách hỏi
        Matcher whoM = Pattern.compile(
                "^(?:toi hay khach|khach hay toi|toi hay nguoi kia|nguoi kia hay toi|ai la nguoi|ai)\\s+(?:da\\s+|vua\\s+|dang\\s+)?(hoi|thac mac|nhan|noi|gui|bao|tra loi|phan hoi)\\b(.*)$"
        ).matcher(stripped);
        if (whoM.matches()) {
            ActivityKind kind = classifyActivityVerb(whoM.group(1));
            String topicNorm = cleanActivityTopic(whoM.group(2), cleanInstr);
            String topicDisp = topicNorm.isBlank() ? "" : extractDisplayTopic(cleanInstr, topicNorm);
            return new SpeakerActivityIntent(SpeakerTarget.WHO_ASKED, kind, "", topicDisp, topicNorm, preferOldest, preferNewest);
        }

        // 2. Xác định chủ thể đứng trước hành động: SELF vs OTHER vs NAMED
        Matcher selfAct = SELF_ACTIVITY_PATTERN.matcher(stripped);
        Matcher selfPos = SELF_POSSESSIVE_PATTERN.matcher(stripped);
        Matcher otherAct = OTHER_ACTIVITY_PATTERN.matcher(stripped);
        Matcher otherPos = OTHER_POSSESSIVE_PATTERN.matcher(stripped);

        int selfIdx = -1;
        String selfVerb = "";
        String selfTail = "";
        if (selfAct.find()) {
            selfIdx = selfAct.start();
            selfVerb = selfAct.group(1);
            selfTail = selfAct.group(2);
        } else if (selfPos.find()) {
            selfIdx = selfPos.start();
            selfVerb = stripped.contains("cau hoi") || stripped.contains("thac mac") ? "hoi"
                    : (stripped.contains("phan hoi") || stripped.contains("cau tra loi") ? "tra loi" : "nhan");
            selfTail = selfPos.group(1);
        }

        int otherIdx = -1;
        String otherVerb = "";
        String otherTail = "";
        if (otherAct.find()) {
            otherIdx = otherAct.start();
            otherVerb = otherAct.group(1);
            otherTail = otherAct.group(2);
        } else if (otherPos.find()) {
            otherIdx = otherPos.start();
            otherVerb = stripped.contains("cau hoi") || stripped.contains("thac mac") ? "hoi"
                    : (stripped.contains("phan hoi") || stripped.contains("cau tra loi") ? "tra loi" : "nhan");
            otherTail = otherPos.group(1);
        }

        String named = detectNamedSpeakerInQuery(cleanInstr, cleanLines, safeCaller, hasExplicitSelf);
        if (!named.isBlank() && hasChatActivityVerb(stripped)) {
            int namedIdx = norm.indexOf(VietnameseSemanticScorer.normalizeVietnamese(
                    extractGivenNameBeforeSeparator(named)));
            if ((selfIdx < 0 && otherIdx < 0) || (namedIdx >= 0 && (selfIdx < 0 || namedIdx < selfIdx) && (otherIdx < 0 || namedIdx < otherIdx))) {
                String givenNorm = VietnameseSemanticScorer.normalizeVietnamese(extractGivenNameBeforeSeparator(named));
                String fullCoreNorm = VietnameseSemanticScorer.normalizeVietnamese(named.split("\\s*[•\\-|(]\\s*")[0].trim());
                Matcher nm = Pattern.compile(
                        "(?:" + Pattern.quote(fullCoreNorm) + "|" + Pattern.quote(givenNorm)
                                + ")\\s+(?:da|vua|dang|tung|co)?\\s*(hoi|thac mac|yeu cau|can|muon|nhan|noi|gui|bao|viet|tra loi|phan hoi|rep|nhac|de cap)\\b(.*)$"
                ).matcher(stripped);
                boolean nmFound = nm.find();
                String verb = nmFound ? nm.group(1) : (stripped.contains("hoi") ? "hoi" : "nhan");
                String tail = nmFound ? nm.group(2) : "";
                ActivityKind kind = classifyActivityVerb(verb);
                String topicNorm = cleanActivityTopic(tail, cleanInstr);
                String topicDisp = topicNorm.isBlank() ? "" : extractDisplayTopic(cleanInstr, topicNorm);
                return new SpeakerActivityIntent(SpeakerTarget.NAMED, kind, named, topicDisp, topicNorm, preferOldest, preferNewest);
            }
        }

        if (selfIdx >= 0 && (otherIdx < 0 || selfIdx <= otherIdx)) {
            ActivityKind kind = classifyActivityVerb(selfVerb);
            String topicNorm = cleanActivityTopic(selfTail, cleanInstr);
            String topicDisp = topicNorm.isBlank() ? "" : extractDisplayTopic(cleanInstr, topicNorm);
            return new SpeakerActivityIntent(SpeakerTarget.SELF, kind, "", topicDisp, topicNorm, preferOldest, preferNewest);
        }
        if (otherIdx >= 0) {
            ActivityKind kind = classifyActivityVerb(otherVerb);
            String topicNorm = cleanActivityTopic(otherTail, cleanInstr);
            String topicDisp = topicNorm.isBlank() ? "" : extractDisplayTopic(cleanInstr, topicNorm);
            return new SpeakerActivityIntent(SpeakerTarget.OTHER, kind, "", topicDisp, topicNorm, preferOldest, preferNewest);
        }

        // Trường hợp user gọi đúng tên của chính mình ("Lan hỏi gì")
        if (safeCaller != null && !safeCaller.isBlank() && hasChatActivityVerb(stripped)) {
            String callerNorm = VietnameseSemanticScorer.normalizeVietnamese(safeCaller);
            String callerGiven = VietnameseSemanticScorer.normalizeVietnamese(extractGivenNameBeforeSeparator(safeCaller));
            String padS = " " + stripped + " ";
            if ((!callerNorm.isBlank() && padS.contains(" " + callerNorm + " "))
                    || (!callerGiven.isBlank() && callerGiven.length() >= 3
                    && !AMBIGUOUS_VIETNAMESE_GIVEN_NAMES.contains(callerGiven) && padS.contains(" " + callerGiven + " "))) {
                ActivityKind kind = stripped.contains("hoi") || stripped.contains("thac mac") ? ActivityKind.QUESTIONS
                        : ((stripped.contains("tra loi") || stripped.contains("phan hoi")) ? ActivityKind.REPLIES : ActivityKind.MESSAGES);
                return new SpeakerActivityIntent(SpeakerTarget.SELF, kind, "", "", "", preferOldest, preferNewest);
            }
        }

        return null;
    }

    private static String formatDateTimeBadge(String line) {
        LocalDateTime dt = parseLineDateTime(line);
        return dt != null ? " (" + dt.format(DateTimeFormatter.ofPattern("HH:mm dd/MM")) + ")" : "";
    }

    private List<Integer> pickTopicMatchingIndices(List<Integer> scopedIndices, List<String> cleanLines, String topicQuery) {
        if (topicQuery == null || topicQuery.isBlank() || scopedIndices.isEmpty()) {
            return scopedIndices;
        }
        List<TokenPair> qPairs = extractOrderedTokenPairs(topicQuery, true);
        if (qPairs.isEmpty()) {
            qPairs = extractOrderedTokenPairs(topicQuery, false);
        }
        if (qPairs.isEmpty()) {
            return scopedIndices;
        }
        String topicNorm = VietnameseSemanticScorer.normalizeVietnamese(topicQuery);
        List<Integer> matched = new ArrayList<>();
        for (int idx : scopedIndices) {
            String body = parseLineBody(cleanLines.get(idx));
            String normBody = VietnameseSemanticScorer.normalizeVietnamese(body);
            if (qPairs.size() >= 2 && (" " + normBody + " ").contains(" " + topicNorm + " ")) {
                matched.add(idx);
                continue;
            }
            java.util.Map<String, java.util.Set<String>> bodyMap = buildAccentedTokenMap(extractOrderedTokenPairs(body, false));
            int hits = 0;
            for (TokenPair qp : qPairs) {
                if (tokensMatchVietnamese(qp.accented(), qp.norm(), bodyMap.get(qp.norm())) > 0) {
                    hits++;
                }
            }
            if ((qPairs.size() == 1 && hits == 1) || (qPairs.size() >= 2 && hits >= Math.min(2, qPairs.size()))) {
                matched.add(idx);
            }
        }
        return matched;
    }

    private String tryAnswerSpeakerActivityFromTranscript(
            String cleanInstr,
            List<String> cleanLines,
            String safeCaller,
            boolean isPublicMention
    ) {
        boolean hasExplicitSelf = transcriptHasExplicitSelfTag(cleanLines);
        SpeakerActivityIntent intent = parseSpeakerActivityIntent(cleanInstr, cleanLines, safeCaller, hasExplicitSelf);
        if (intent == null) {
            return null;
        }
        if (cleanLines == null || cleanLines.isEmpty()) {
            return "Đoạn chat hiện chưa có tin nhắn nào để kiểm tra đâu bạn.";
        }

        List<Integer> scopedIndices = new ArrayList<>();
        java.util.LinkedHashSet<String> matchedSpeakerNames = new java.util.LinkedHashSet<>();
        for (int i = 0; i < cleanLines.size(); i++) {
            String line = cleanLines.get(i);
            boolean self = isSelfLine(line, safeCaller, hasExplicitSelf);
            boolean include = switch (intent.target()) {
                case SELF -> self;
                case OTHER -> !self;
                case NAMED -> !self && matchesSenderFilter(line, intent.namedSpeaker());
                case WHO_ASKED -> true;
            };
            if (include) {
                scopedIndices.add(i);
                matchedSpeakerNames.add(formatSpeakerForDisplay(parseLineSender(line), safeCaller, isPublicMention));
            }
        }

        if (scopedIndices.isEmpty()) {
            return switch (intent.target()) {
                case SELF -> (isPublicMention && !safeCaller.isBlank() ? safeCaller : "Bạn")
                        + " hiện chưa gửi tin nhắn nào trong đoạn chat này.";
                case OTHER -> "Phía đối thoại hiện chưa gửi tin nhắn nào trong đoạn chat này.";
                case NAMED -> intent.namedSpeaker() + " hiện chưa gửi tin nhắn nào trong đoạn chat này.";
                case WHO_ASKED -> "Đoạn chat hiện chưa có tin nhắn nào.";
            };
        }

        if (!intent.topicDisplay().isBlank() || !intent.topicNorm().isBlank()) {
            String topicQ = !intent.topicDisplay().isBlank() ? intent.topicDisplay() : intent.topicNorm();
            scopedIndices = pickTopicMatchingIndices(scopedIndices, cleanLines, topicQ);
            if (scopedIndices.isEmpty()) {
                String who = switch (intent.target()) {
                    case SELF -> isPublicMention && !safeCaller.isBlank() ? safeCaller : "bạn";
                    case OTHER -> matchedSpeakerNames.size() == 1 ? matchedSpeakerNames.iterator().next() : "người đối thoại";
                    case NAMED -> intent.namedSpeaker();
                    case WHO_ASKED -> "mọi người";
                };
                return "Mình đã đọc toàn bộ đoạn chat nhưng chưa thấy " + who
                        + " nhắc tới \"" + (!intent.topicDisplay().isBlank() ? intent.topicDisplay() : intent.topicNorm()) + "\" nha bạn.";
            }
        }

        List<Integer> selected = new ArrayList<>();
        boolean noQuestionsAskedFallback = false;

        if (intent.kind() == ActivityKind.QUESTIONS) {
            for (int idx : scopedIndices) {
                if (isConcreteQuestionOrRequest(parseLineBody(cleanLines.get(idx)))) {
                    selected.add(idx);
                }
            }
            if (selected.isEmpty()) {
                for (int idx : scopedIndices) {
                    if (isLeadInQuestion(VietnameseSemanticScorer.normalizeVietnamese(parseLineBody(cleanLines.get(idx))))) {
                        selected.add(idx);
                    }
                }
            }
            if (selected.isEmpty()) {
                noQuestionsAskedFallback = true;
                for (int idx : scopedIndices) {
                    if (!isTrivialGreetingOrAck(parseLineBody(cleanLines.get(idx)))) {
                        selected.add(idx);
                    }
                }
                if (selected.isEmpty()) {
                    selected.addAll(scopedIndices);
                }
            }
        } else if (intent.kind() == ActivityKind.REPLIES) {
            for (int idx : scopedIndices) {
                String body = parseLineBody(cleanLines.get(idx));
                if (isTrivialGreetingOrAck(body)) continue;
                boolean curSelf = isSelfLine(cleanLines.get(idx), safeCaller, hasExplicitSelf);
                boolean hasPrevOther = false;
                for (int p = idx - 1; p >= 0; p--) {
                    if (isSelfLine(cleanLines.get(p), safeCaller, hasExplicitSelf) != curSelf) {
                        hasPrevOther = true;
                        break;
                    }
                }
                if (hasPrevOther) {
                    selected.add(idx);
                }
            }
            if (selected.isEmpty()) {
                for (int idx : scopedIndices) {
                    if (!isTrivialGreetingOrAck(parseLineBody(cleanLines.get(idx)))) {
                        selected.add(idx);
                    }
                }
            }
            if (selected.isEmpty()) {
                selected.addAll(scopedIndices);
            }
        } else {
            for (int idx : scopedIndices) {
                if (!isTrivialGreetingOrAck(parseLineBody(cleanLines.get(idx)))) {
                    selected.add(idx);
                }
            }
            if (selected.isEmpty()) {
                selected.addAll(scopedIndices);
            }
        }

        if (intent.preferOldest() && selected.size() > 1) {
            selected = List.of(selected.get(0));
        } else if (intent.preferNewest() && selected.size() > 1) {
            selected = List.of(selected.get(selected.size() - 1));
        } else if (selected.size() > 6) {
            List<Integer> trimmed = new ArrayList<>(6);
            trimmed.add(selected.get(0));
            trimmed.add(selected.get(1));
            for (int k = selected.size() - 4; k < selected.size(); k++) {
                trimmed.add(selected.get(k));
            }
            selected = trimmed;
        }

        String subjectLabel = switch (intent.target()) {
            case SELF -> (isPublicMention && !safeCaller.isBlank()) ? safeCaller : "Bạn";
            case OTHER -> matchedSpeakerNames.size() == 1
                    ? matchedSpeakerNames.iterator().next()
                    : "Phía đối thoại";
            case NAMED -> intent.namedSpeaker();
            case WHO_ASKED -> "";
        };

        if (intent.target() == SpeakerTarget.WHO_ASKED) {
            if (selected.size() == 1) {
                String line = cleanLines.get(selected.get(0));
                String spk = formatSpeakerForDisplay(parseLineSender(line), safeCaller, isPublicMention);
                String body = parseLineBody(line);
                LocalDateTime dt = parseLineDateTime(line);
                String when = dt != null ? " lúc " + dt.format(DateTimeFormatter.ofPattern("HH:mm (dd/MM)")) : "";
                return spk + " đã " + (intent.kind() == ActivityKind.QUESTIONS ? "hỏi" : "nhắn")
                        + when + ": \"" + body + "\"";
            }
            StringBuilder sb = new StringBuilder("Các lượt ")
                    .append(intent.kind() == ActivityKind.QUESTIONS ? "hỏi" : "nhắn")
                    .append(" khớp trong đoạn chat:\n");
            for (int idx : selected) {
                String l = cleanLines.get(idx);
                String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
                String body = parseLineBody(l);
                String snippet = body.length() > 160 ? body.substring(0, 157) + "..." : body;
                sb.append("• ").append(spk).append(formatDateTimeBadge(l)).append(": \"").append(snippet).append("\"\n");
            }
            return sb.toString().trim();
        }

        if (!noQuestionsAskedFallback && selected.size() == 1) {
            String l = cleanLines.get(selected.get(0));
            String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
            String body = parseLineBody(l);
            LocalDateTime dt = parseLineDateTime(l);
            ResolvedDate rel = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : LocalDate.now());
            String when = dt != null ? " lúc " + dt.format(DateTimeFormatter.ofPattern("HH:mm (dd/MM)")) : "";
            String verbPhrase = switch (intent.kind()) {
                case QUESTIONS -> "đã hỏi";
                case REPLIES -> "đã trả lời";
                case MESSAGES -> "đã nhắn";
            };
            String snippet = body.length() > 180 ? body.substring(0, 177) + "..." : body;
            String relStr = rel != null ? " (→ " + rel.date().format(DATE_VN_FORMAT) + ")" : "";
            return spk + " " + verbPhrase + when + ": \"" + snippet + "\"" + relStr;
        }

        boolean singleDistinctSpeaker = matchedSpeakerNames.size() == 1;
        String header;
        if (noQuestionsAskedFallback) {
            String whoLower = "Bạn".equals(subjectLabel) ? "bạn" : subjectLabel;
            header = "Trong toàn bộ đoạn chat, " + whoLower + " chưa đặt câu hỏi nào; tin nhắn của " + whoLower + " gồm:";
        } else {
            String verbPhrase = switch (intent.kind()) {
                case QUESTIONS -> "đã hỏi " + selected.size() + " câu";
                case REPLIES -> "đã trả lời " + selected.size() + " tin";
                case MESSAGES -> "đã nhắn " + selected.size() + " tin";
            };
            header = subjectLabel + " " + verbPhrase + " trong đoạn chat:";
        }

        StringBuilder sb = new StringBuilder(header).append("\n");
        for (int idx : selected) {
            String l = cleanLines.get(idx);
            String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
            String body = parseLineBody(l);
            LocalDateTime dt = parseLineDateTime(l);
            ResolvedDate rel = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : LocalDate.now());
            String snippet = body.length() > 160 ? body.substring(0, 157) + "..." : body;
            if (singleDistinctSpeaker && !noQuestionsAskedFallback) {
                String ts = dt != null ? dt.format(DateTimeFormatter.ofPattern("HH:mm dd/MM")) : "";
                sb.append("• ").append(ts.isEmpty() ? "" : ts + ": ").append("\"").append(snippet).append("\"");
            } else {
                sb.append("• ").append(spk).append(formatDateTimeBadge(l)).append(": \"").append(snippet).append("\"");
            }
            if (rel != null) {
                sb.append(" (→ ").append(rel.date().format(DATE_VN_FORMAT)).append(")");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private String summarizeWholeTranscript(List<String> lines, String safeCaller, boolean isPublicMention) {
        if (lines == null || lines.isEmpty()) {
            return "Đoạn chat hiện chưa có tin nhắn nào để tóm tắt đâu bạn.";
        }
        boolean hasExplicitSelf = transcriptHasExplicitSelfTag(lines);
        List<Integer> substantive = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!isTrivialGreetingOrAck(parseLineBody(lines.get(i)))) {
                substantive.add(i);
            }
        }
        List<Integer> pool = !substantive.isEmpty() ? substantive : new ArrayList<>();
        if (pool.isEmpty()) {
            for (int i = 0; i < lines.size(); i++) pool.add(i);
        }

        java.util.TreeSet<Integer> chosen = new java.util.TreeSet<>();
        if (pool.size() <= 6) {
            chosen.addAll(pool);
        } else {
            chosen.add(pool.get(0));
            Integer firstOtherQ = null;
            Integer firstSelfSubst = null;
            for (int idx : pool) {
                boolean self = isSelfLine(lines.get(idx), safeCaller, hasExplicitSelf);
                if (!self && firstOtherQ == null && isConcreteQuestionOrRequest(parseLineBody(lines.get(idx)))) {
                    firstOtherQ = idx;
                }
                if (self && firstSelfSubst == null) {
                    firstSelfSubst = idx;
                }
            }
            if (firstOtherQ != null) chosen.add(firstOtherQ);
            if (firstSelfSubst != null) chosen.add(firstSelfSubst);
            int midIdx = pool.get(pool.size() / 2);
            chosen.add(midIdx);
            chosen.add(pool.get(pool.size() - 2));
            chosen.add(pool.get(pool.size() - 1));
            while (chosen.size() > 6) {
                chosen.remove(midIdx);
                if (chosen.size() > 6 && firstSelfSubst != null && !firstSelfSubst.equals(pool.get(0))) {
                    chosen.remove(firstSelfSubst);
                    firstSelfSubst = null;
                } else {
                    break;
                }
            }
        }

        StringBuilder sb = new StringBuilder("Tóm tắt đoạn chat (trên toàn bộ ")
                .append(lines.size()).append(" tin nhắn):\n");
        for (int idx : chosen) {
            String l = lines.get(idx);
            String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
            String body = parseLineBody(l);
            LocalDateTime dt = parseLineDateTime(l);
            ResolvedDate rel = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : LocalDate.now());
            String snippet = body.length() > 120 ? body.substring(0, 117) + "..." : body;
            sb.append("• ").append(spk).append(formatDateTimeBadge(l)).append(": \"").append(snippet).append("\"");
            if (rel != null) {
                sb.append(" (→ ").append(rel.date().format(DATE_VN_FORMAT)).append(")");
            }
            sb.append("\n");
        }
        sb.append("(Bấm thẻ nguồn bên dưới để nhảy thẳng tới tin gốc)");
        return sb.toString().trim();
    }

    private record VoiceStyle(
            String daPrefix,
            String selfP,
            String capSelf,
            String otherP,
            String tail,
            boolean politeAnhChi,
            boolean isGroup
    ) {}

    private static VoiceStyle resolveVoiceStyle(String habitHint, String convType, boolean isStaffOrAdmin) {
        boolean isSupport = "SUPPORT".equals(convType);
        boolean isGroup = "GROUP".equals(convType);
        String normHabit = VietnameseSemanticScorer.normalizeVietnamese(habitHint != null ? habitHint : "");
        boolean politeAnhChi = (isSupport && isStaffOrAdmin)
                || normHabit.contains("da anh chi")
                || normHabit.contains("lich su")
                || normHabit.contains("da a")
                || normHabit.contains("xung ho em");
        String pronoun = "mình";
        if (normHabit.contains("xung ho em")) {
            pronoun = "em";
        } else if (normHabit.contains("xung ho toi")) {
            pronoun = "tôi";
        } else if (normHabit.contains("xung ho to")) {
            pronoun = "tớ";
        } else if (politeAnhChi && !isGroup) {
            pronoun = "em";
        }
        String tail = "";
        if (politeAnhChi && !isGroup) {
            tail = " ạ";
        } else if (normHabit.contains("than thien") || normHabit.contains("nhe nha") || isGroup || !isSupport) {
            tail = " nhé";
        }
        String otherP = (politeAnhChi && !isGroup) ? "anh/chị" : (isGroup ? "mọi người" : "bạn");
        String daPrefix = (politeAnhChi && !isGroup) ? "Dạ " : "";
        return new VoiceStyle(daPrefix, pronoun, capFirst(pronoun), otherP, tail, politeAnhChi, isGroup);
    }

    private static String extractDraftProductSubject(String directive, List<String> lines) {
        if (directive != null && !directive.isBlank()) {
            String candidate = directive.trim();
            for (int pass = 0; pass < 3; pass++) {
                String prev = candidate;
                candidate = candidate.replaceFirst(
                        "(?iu)^(?:thông\\s+số(?:\\s+kỹ\\s+thuật)?|cấu\\s+hình|chi\\s+tiết|mô\\s+tả|giới\\s+thiệu|báo\\s+giá|giá\\s+bán|giá|ưu\\s+đãi|khuyến\\s+mãi|giảm\\s+giá|tình\\s+trạng|tồn\\s+kho|hết\\s+hàng|còn\\s+hàng|của|về|mẫu|sản\\s+phẩm|máy|chiếc|dòng)\\s+",
                        ""
                ).trim();
                if (candidate.equals(prev)) break;
            }
            candidate = candidate
                    .replaceFirst("(?iu)\\s+(?:giá\\s+(?:bán\\s+)?\\d.*|\\d+(?:[.,]\\d+)?\\s*(?:tr|triệu|k|nghìn|củ|đ|đồng).*|tặng\\s+.*|kèm\\s+.*|giảm\\s+.*|của\\s+.*|cho\\s+khách.*|giúp.*|với|ạ|nhé|nha)$", "")
                    .trim();
            String normCand = VietnameseSemanticScorer.normalizeVietnamese(candidate);
            if (!normCand.isBlank()
                    && !normCand.matches("^(?:thong so|cau hinh|chi tiet|mo ta|bao gia|gia|uu dai|khach|khach hang|san pham|may)$")
                    && normCand.split("\\s+").length <= 5) {
                return candidate;
            }
        }
        return extractProductSubjectFromContext("", lines);
    }

    private static boolean matchesProductSubjectTokens(String subject, String candidateText) {
        if (subject == null || subject.isBlank() || candidateText == null || candidateText.isBlank()) {
            return true;
        }
        String normSub = VietnameseSemanticScorer.normalizeVietnamese(subject);
        String normCand = VietnameseSemanticScorer.normalizeVietnamese(candidateText);
        String compactSub = normSub.replaceAll("\\s+", "");
        String compactCand = normCand.replaceAll("\\s+", "");
        if (!compactSub.isBlank() && compactCand.contains(compactSub)) {
            return true;
        }
        Matcher tokM = Pattern.compile("[a-z]+|\\d+").matcher(normSub);
        int tokenCount = 0;
        while (tokM.find()) {
            String part = tokM.group();
            if (part.length() < 2 && !Character.isDigit(part.charAt(0))) continue;
            tokenCount++;
            if (!normCand.contains(part)) {
                return false;
            }
        }
        return tokenCount > 0;
    }

    private static boolean containsRealSpecOrPriceFact(String body) {
        if (body == null || body.isBlank()) return false;
        String n = VietnameseSemanticScorer.normalizeVietnamese(body);
        return n.matches(".*\\b(?:chip|snapdragon|kirin|ryzen|intel|apple|oled|amoled|lcd|ips|hz|gb|tb|mah|watt|w|pin|sac|camera|mp|cpu|gpu|ram|rom|ssd|inch)\\b.*")
                || n.matches(".*\\d+(?:[.,]\\d+)?\\s*(?:tr|trieu|cu|k|gb|tb|mah|hz|inch|w)\\b.*");
    }

    private String composeCustomDraftOffline(
            String directive,
            String conversationTitle,
            String convType,
            String safeCaller,
            String habitHint,
            List<String> lines,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories
    ) {
        VoiceStyle style = resolveVoiceStyle(habitHint, convType, false);
        String subject = extractDraftProductSubject(directive, lines);
        String subjectLabel = !subject.isBlank() ? subject : "mẫu máy này";
        String normDir = normalizeIntentVietnamese(directive);
        boolean wantsSpecs = normDir.contains("thong so") || normDir.contains("cau hinh")
                || normDir.contains("chi tiet") || normDir.contains("mo ta")
                || normDir.contains("spec") || normDir.contains("gioi thieu");
        boolean wantsPrice = normDir.contains("bao gia") || normDir.contains("gia ban")
                || normDir.contains("gia ") || normDir.equals("gia")
                || normDir.contains("uu dai") || normDir.contains("khuyen mai") || normDir.contains("giam gia");

        // 1. Ưu tiên Trí nhớ AI cá nhân/tổ chức khớp chặt đúng chủ thể sản phẩm
        if (inheritedMemories != null) {
            for (var sm : inheritedMemories) {
                if (sm == null || sm.score() < 0.48 || sm.memory() == null) continue;
                String q = sm.memory().getCanonicalQuestion() != null ? sm.memory().getCanonicalQuestion() : "";
                String a = sm.memory().getVerifiedAnswer() != null ? sm.memory().getVerifiedAnswer().trim() : "";
                if (a.isBlank() || OrgKnowledgeInheritanceService.isAiBoilerplateText(a)) continue;
                if ((wantsSpecs || wantsPrice)
                        && OrgKnowledgeInheritanceService.isProductCatalogMemory(sm.memory())
                        && !containsRealSpecOrPriceFact(a)
                        && extractProductItemsFromCatalogText(a).size() >= 2) {
                    continue;
                }
                if (!subject.isBlank() && !matchesProductSubjectTokens(subject, q + " " + a)) continue;
                return styleKnowledgeAnswerForChat(a, style.selfP(), style.tail(), style.politeAnhChi(), style.isGroup());
            }
        }
        // 2. Tài liệu chính thức khớp chặt đúng chủ thể
        if (officialDocs != null) {
            for (var sd : officialDocs) {
                if (sd == null || sd.score() < 0.48 || sd.doc() == null) continue;
                String title = sd.doc().getTitle() != null ? sd.doc().getTitle() : "";
                String content = sd.doc().getContent() != null ? sd.doc().getContent().trim() : "";
                if (content.isBlank()) continue;
                if (!subject.isBlank() && !matchesProductSubjectTokens(subject, title + " " + content)) continue;
                return styleKnowledgeAnswerForChat(content, style.selfP(), style.tail(), style.politeAnhChi(), style.isGroup());
            }
        }

        // 3. Nếu ngay trong đoạn chat đã có tin nhắn chứa dữ liệu thực tế về chủ đề này
        if (!subject.isBlank() && (wantsSpecs || wantsPrice) && lines != null) {
            for (int i = lines.size() - 1; i >= 0; i--) {
                String body = parseLineBody(lines.get(i));
                if (body.length() < 20 || isConcreteQuestionOrRequest(body) || isTrivialGreetingOrAck(body)) continue;
                if (matchesProductSubjectTokens(subject, body) && containsRealSpecOrPriceFact(body)) {
                    return styleKnowledgeAnswerForChat(body, style.selfP(), style.tail(), style.politeAnhChi(), style.isGroup());
                }
            }
        }

        String sendLead = style.politeAnhChi() && !style.isGroup()
                ? "Dạ " + style.selfP() + " gửi " + style.otherP()
                : ("Gửi " + style.otherP());
        String endNote = style.politeAnhChi() && !style.isGroup() ? " ạ" : style.tail();

        // 4. Soạn khung thông số kỹ thuật / cấu hình chuẩn để chỉnh nhanh & gửi
        if (wantsSpecs) {
            return sendLead + " thông số tham khảo của " + subjectLabel + endNote + ":\n"
                    + "• Màn hình: [nhập kích thước / tấm nền / tần số quét]\n"
                    + "• Hiệu năng & Bộ nhớ: [nhập chip / RAM / ROM]\n"
                    + "• Pin & Sạc: [nhập dung lượng pin / công suất sạc]\n"
                    + "• Tình trạng & Bảo hành: [mới 100% / lướt, thời hạn bảo hành]\n"
                    + "• Giá bán: [nhập giá" + (style.politeAnhChi() ? " ưu đãi" : "") + "]\n"
                    + capFirst(style.otherP()) + " đang quan tâm bản RAM/ROM hoặc màu nào để " + style.selfP() + " báo chi tiết hơn" + endNote + "?\n"
                    + "(Gợi ý: chưa có thông số \"" + subjectLabel + "\" trong Trí nhớ AI — bạn điền nhanh [...] rồi bấm Chèn vào chat, hoặc vào mục Trợ lý AI dạy: \"Ghi nhớ: thông số " + subjectLabel + " là ...\")";
        }

        // 5. Soạn báo giá / ưu đãi
        if (wantsPrice) {
            boolean hasUserFigures = normDir.matches(".*\\d+.*")
                    || normDir.contains("tang ") || normDir.contains("kem ") || normDir.contains("giam ");
            if (hasUserFigures) {
                String cleanDetail = directive.replaceFirst("(?iu)^(?:báo\\s+giá|giá\\s+bán|giá)\\s+", "").trim();
                return style.daPrefix() + cleanDetail.substring(0, 1).toUpperCase(Locale.ROOT) + cleanDetail.substring(1)
                        + endNote + ". " + capFirst(style.otherP()) + " có cần " + style.selfP() + " giữ máy hoặc tư vấn thêm bản nào không" + endNote + "?";
            }
            return sendLead + " báo giá mẫu " + subjectLabel + endNote + ":\n"
                    + "• Giá bán hiện tại: [nhập giá]\n"
                    + "• Ưu đãi kèm theo: [giảm giá / phụ kiện tặng kèm / trả góp 0%]\n"
                    + "• Bảo hành & Giao hàng: [chính sách bảo hành / thời gian giao]\n"
                    + capFirst(style.otherP()) + " muốn " + style.selfP() + " chốt giữ màu/bản nào không" + endNote + "?\n"
                    + "(Gợi ý: điền giá vào [...] rồi bấm Chèn vào chat để gửi ngay)";
        }

        // 6. Hết hàng / Tạm hết
        if (normDir.contains("het hang") || normDir.contains("tam het") || normDir.contains("chay hang") || normDir.contains("khong con")) {
            return style.daPrefix() + "hiện mẫu " + subjectLabel + " bên " + style.selfP() + " đang tạm hết hàng rồi" + endNote
                    + ". Khi nào có đợt hàng mới " + style.selfP() + " báo " + style.otherP() + " ngay, hoặc " + style.otherP()
                    + " có muốn " + style.selfP() + " gợi ý mẫu tương đương cùng tầm giá không" + endNote + "?";
        }

        // 7. Còn hàng / Chốt đơn / Giữ máy
        if (normDir.contains("con hang") || normDir.contains("san hang") || normDir.contains("co san")
                || normDir.contains("chot don") || normDir.contains("giu may") || normDir.contains("dat hang")) {
            return style.daPrefix() + subjectLabel + " hiện đang có sẵn hàng" + endNote
                    + ". " + capFirst(style.otherP()) + " chọn bản cấu hình/màu nào để " + style.selfP() + " giữ máy cho mình" + endNote + "?";
        }

        // 8. Hẹn giao hàng / Hẹn lịch
        if (normDir.contains("giao hang") || normDir.contains("ship") || normDir.contains("hen giao")
                || normDir.contains("hen lich") || normDir.contains("lich hop") || normDir.startsWith("hen ")) {
            ResolvedDate rel = resolveRelativeDateFromText(directive, LocalDate.now());
            String dateSuffix = rel != null ? " (" + formatVietnameseDate(rel.date()) + ")" : "";
            return style.daPrefix() + style.selfP() + " xác nhận lịch hẹn " + directive.trim() + dateSuffix
                    + endNote + ". Có thay đổi gì " + style.otherP() + " nhắn " + style.selfP() + " sớm" + endNote + ".";
        }

        // 9. Xin lỗi / Phản hồi chậm
        if (normDir.contains("xin loi") || normDir.contains("cham") || normDir.contains("tre") || normDir.contains("thong cam")) {
            return style.daPrefix() + style.selfP() + " thành thật xin lỗi " + style.otherP() + " vì đã phản hồi chậm. "
                    + capFirst(style.selfP()) + " đang kiểm tra ngay và sẽ cập nhật lại " + style.otherP() + " trong ít phút tới" + endNote + ".";
        }

        // 10. Cảm ơn
        if (normDir.contains("cam on")) {
            return style.daPrefix() + style.selfP() + " cảm ơn " + style.otherP() + " nhiều" + endNote
                    + ", cần hỗ trợ thêm thông tin gì cứ nhắn " + style.selfP() + " ngay" + endNote + "!";
        }

        // 11. Yêu cầu soạn tự do bất kỳ -> chuyển ngôi thứ nhất/thứ hai tự nhiên theo đúng phong cách người dùng
        String bodyDraft = directive.trim()
                .replaceFirst("^(?iu)(?:báo\\s+lại\\s+(?:cho\\s+)?khách|báo\\s+khách|nhắn\\s+(?:cho\\s+)?khách|nói\\s+với\\s+khách|trả\\s+lời\\s+khách|gửi\\s+khách|báo\\s+rằng|nhắn\\s+rằng|nói\\s+rằng|hỏi\\s+khách|báo|nhắn|rằng|là)\\s+", "")
                .trim();
        if (bodyDraft.isBlank()) {
            bodyDraft = directive.trim();
        }
        bodyDraft = bodyDraft
                .replaceAll("(?iu)\\bkhách\\s+hàng\\b", style.otherP())
                .replaceAll("(?iu)\\bkhách\\b", style.otherP());
        if (bodyDraft.toLowerCase(Locale.ROOT).startsWith("chờ ") || bodyDraft.toLowerCase(Locale.ROOT).startsWith("đợi ")) {
            bodyDraft = capFirst(style.otherP()) + " vui lòng " + bodyDraft.substring(0, 1).toLowerCase(Locale.ROOT) + bodyDraft.substring(1) + " để " + style.selfP() + " xử lý giúp mình";
        }
        String cleanHead = style.daPrefix() + (!style.daPrefix().isBlank() && Character.isLowerCase(bodyDraft.charAt(0))
                ? bodyDraft : (style.daPrefix().isBlank() ? capFirst(bodyDraft) : Character.toLowerCase(bodyDraft.charAt(0)) + bodyDraft.substring(1)));
        if (!cleanHead.endsWith(".") && !cleanHead.endsWith("!") && !cleanHead.endsWith("?")) {
            cleanHead = cleanHead + endNote + ".";
        }
        return cleanHead;
    }

    private String fallbackInChatAssistant(
            String userInstruction,
            String conversationTitle,
            List<String> recentConversationLines,
            List<Map<String, String>> assistantHistory,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories,
            String callerDisplayName,
            String conversationType,
            String habitHint,
            boolean isPublicMention
    ) {
        String cleanInstr = userInstruction != null ? userInstruction.trim() : "";
        String norm = VietnameseSemanticScorer.normalizeVietnamese(cleanInstr);
        List<String> lines = filterCleanConversationLines(recentConversationLines);
        String latestLine = lines.isEmpty() ? "" : lines.get(lines.size() - 1);
        String latestBody = parseLineBody(latestLine);
        String safeCaller = callerDisplayName != null ? callerDisplayName.trim() : "";
        String convType = (conversationType != null && !conversationType.isBlank())
                ? conversationType.trim().toUpperCase(Locale.ROOT)
                : "DM";
        boolean isGroup = "GROUP".equals(convType);

        // 1. Tóm tắt toàn bộ đoạn chat (kèm quy đổi ngày nếu tin có mốc thời gian)
        boolean askingOverviewSummary = norm.contains("tom tat") || norm.contains("summary") || norm.contains("tong hop")
                || ((norm.contains("doan chat") || norm.contains("cuoc tro chuyen") || norm.contains("hoi thoai"))
                && (norm.contains("noi gi") || norm.contains("noi ve gi") || norm.contains("ban gi") || norm.contains("ke gi")));
        if (askingOverviewSummary) {
            return summarizeWholeTranscript(lines, safeCaller, isPublicMention);
        }

        // 2. Đầu việc / task cần làm (không chèn dòng mẫu giả)
        boolean askingTodoOrTasks = norm.contains("dau viec") || norm.contains("todo") || norm.contains("action")
                || norm.contains("nhiem vu") || norm.contains("viec can lam")
                || norm.contains("task") || norm.contains("chua lam") || norm.contains("chua xong")
                || norm.contains("cong viec") || norm.contains("viec gi");
        if (askingTodoOrTasks) {
            if (lines.isEmpty()) {
                return "Chưa có tin nhắn gần đây để tìm đầu việc hay task đâu bạn.";
            }
            List<String> picked = new ArrayList<>();
            for (int i = lines.size() - 1; i >= 0 && picked.size() < 3; i--) {
                String l = lines.get(i);
                String body = parseLineBody(l);
                String ln = VietnameseSemanticScorer.normalizeVietnamese(body);
                if (body.contains("?") || ln.contains("can ") || ln.contains("nho ")
                        || ln.contains("gui ") || ln.contains("kiem tra") || ln.contains("xu ly")
                        || ln.contains("chot ") || ln.contains("cap nhat") || ln.contains("task")
                        || ln.contains("deadline") || ln.contains("xong") || ln.contains("nop")
                        || ln.contains("sua ") || ln.contains("hoan thanh")) {
                    String spk = formatSpeakerForDisplay(parseLineSender(l), safeCaller, isPublicMention);
                    LocalDateTime dt = parseLineDateTime(l);
                    ResolvedDate rel = resolveRelativeDateFromText(body, dt != null ? dt.toLocalDate() : LocalDate.now());
                    if (body.length() > 105) body = body.substring(0, 102) + "...";
                    picked.add("• " + spk + ": " + body + (rel != null ? " (→ " + rel.date().format(DATE_VN_FORMAT) + ")" : ""));
                }
            }
            if (picked.isEmpty()) {
                String spk = formatSpeakerForDisplay(parseLineSender(latestLine), safeCaller, isPublicMention);
                String body = latestBody.length() > 105 ? latestBody.substring(0, 102) + "..." : latestBody;
                picked.add("• " + spk + ": " + body);
            }
            return "Đầu việc / task đáng chú ý trong đoạn chat (nhấn nguồn bên dưới để nhảy tới tin gốc):\n" + String.join("\n", picked);
        }

        // Lọc KB/Trí nhớ liên quan cao trước cho bước gợi ý hoặc hỏi đáp
        List<OrgKnowledgeInheritanceService.ScoredMemory> cleanInherited = inheritedMemories != null
                ? inheritedMemories.stream()
                .filter(m -> m != null && m.score() >= CONTEXTUAL_RELEVANCE_THRESHOLD
                        && !OrgKnowledgeInheritanceService.isAiBoilerplateText(m.memory().getVerifiedAnswer())
                        && !OrgKnowledgeInheritanceService.isAiBoilerplateText(m.memory().getCanonicalQuestion()))
                .toList()
                : List.of();
        List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs = officialDocs != null
                ? officialDocs.stream().filter(d -> d != null && d.score() >= CONTEXTUAL_RELEVANCE_THRESHOLD).toList()
                : List.of();

        // 3. Gợi ý / Soạn tin trả lời theo đúng yêu cầu hoặc diễn biến đoạn chat
        if (isDraftReplyRequest(cleanInstr)) {
            String directive = extractDraftDirective(cleanInstr);
            if (!directive.isBlank()) {
                return composeCustomDraftOffline(
                        directive, conversationTitle, convType, safeCaller, habitHint,
                        lines, officialDocs, inheritedMemories
                );
            }
            boolean lastIsMe = false;
            String counterpartName = "";
            String lastOtherBody = latestBody;
            if (!lines.isEmpty()) {
                boolean hasExplicitSelf = transcriptHasExplicitSelfTag(lines);
                lastIsMe = isSelfLine(latestLine, safeCaller, hasExplicitSelf);
                for (int i = lines.size() - 1; i >= 0; i--) {
                    if (!isSelfLine(lines.get(i), safeCaller, hasExplicitSelf)) {
                        String spk = formatSpeakerForDisplay(parseLineSender(lines.get(i)), safeCaller, false);
                        if (!spk.isBlank() && !"Thành viên".equals(spk)) {
                            counterpartName = spk;
                        }
                        String b = parseLineBody(lines.get(i));
                        if (!isTrivialGreetingOrAck(b)) {
                            lastOtherBody = b;
                            break;
                        }
                    }
                }
            }
            if (counterpartName.isBlank() && !isGroup && conversationTitle != null && !conversationTitle.isBlank()
                    && (safeCaller.isBlank() || !conversationTitle.trim().equalsIgnoreCase(safeCaller))) {
                counterpartName = conversationTitle.trim();
            }
            String effectiveLatest = (lastIsMe && !lastOtherBody.isBlank()) ? lastOtherBody : latestBody;
            var options = fallbackContextualSuggestions(
                    convType, conversationTitle, "USER", safeCaller, "",
                    habitHint, lines, lastIsMe, counterpartName, effectiveLatest,
                    relevantDocs, cleanInherited
            );
            if (!options.isEmpty()) {
                return options.get(0).text();
            }
            return "Mình đã nắm thông tin rồi, có gì mình trao đổi tiếp nhé!";
        }

        // 4. Viết lại lịch sự
        if (norm.contains("viet lai") || norm.contains("chuan hoa") || norm.contains("rewrite") || norm.contains("lich su")) {
            String afterColon = cleanInstr.contains(":") ? cleanInstr.substring(cleanInstr.indexOf(':') + 1).trim() : "";
            String base = !afterColon.isBlank() ? afterColon : latestBody;
            if (base.isBlank()) {
                return "Mình đã nhận thông tin và sẽ kiểm tra phản hồi ngay nhé!";
            }
            if ("SUPPORT".equals(convType)) {
                return "Dạ em đã tiếp nhận thông tin \"" + base + "\" và sẽ kiểm tra phản hồi anh/chị sớm nhất ạ.";
            }
            return "Nhờ bạn kiểm tra giúp mình nội dung \"" + base + "\" và phản hồi lại mình nhé!";
        }

        // 5. Xã giao / Đùa nhẹ trước khi soi transcript (tránh "chào bạn" đi nhầm vào tìm kiếm tin nhắn cũ)
        String preSocial = tryTakoConversationalReply(cleanInstr, norm, lines, assistantHistory, safeCaller, convType, isPublicMention, true);
        if (preSocial != null) {
            return preSocial;
        }

        // 6. Suy luận ngày tháng, thời gian nhắn & hỏi đáp nối tiếp (vd: "mai là ngày nào", "nhắn lúc mấy giờ")
        String dateOrTimeAns = tryAnswerDateOrTimeQuestion(cleanInstr, norm, lines, assistantHistory, safeCaller, convType, isPublicMention);
        if (dateOrTimeAns != null) {
            return dateOrTimeAns;
        }

        // 6a. Đọc toàn bộ đoạn chat theo đúng chủ thể (tôi / khách / người kia / <Tên> / ai hỏi)
        String speakerActivityAns = tryAnswerSpeakerActivityFromTranscript(cleanInstr, lines, safeCaller, isPublicMention);
        if (speakerActivityAns != null) {
            return speakerActivityAns;
        }

        // 6b. Tìm kiếm tin nhắn theo chủ đề / thời điểm / người gửi trong đoạn chat
        if (isMessageSearchQuery(cleanInstr)) {
            return answerMessageSearch(cleanInstr, lines, safeCaller, isPublicMention);
        }

        // 7. Hỏi nội dung trực tiếp trong đoạn chat
        if (isTranscriptQuestion(cleanInstr, lines)) {
            return answerFromTranscript(cleanInstr, lines, safeCaller, isPublicMention);
        }
        TranscriptMatch chatMatch = findBestTranscriptMatch(cleanInstr, lines, safeCaller);
        if (chatMatch.index() >= 0
                && (chatMatch.hits() >= 2 || (chatMatch.queryTokenCount() <= 3 && chatMatch.hits() >= 1))) {
            return formatTranscriptAnswer(lines, chatMatch.index(), safeCaller, isPublicMention);
        }

        // 8. Kiến thức từ Trí nhớ AI / Tài liệu chính thức
        boolean hasInherited = !cleanInherited.isEmpty();
        boolean hasOfficial = !relevantDocs.isEmpty();
        if (hasInherited || hasOfficial) {
            StringBuilder sb = new StringBuilder();
            if (hasInherited && (!hasOfficial || cleanInherited.get(0).score() >= relevantDocs.get(0).score())) {
                var top = cleanInherited.get(0);
                String ans = top.memory().getVerifiedAnswer().trim();
                if (ans.length() > 260) ans = ans.substring(0, 257) + "...";
                sb.append(ans)
                        .append("\n(Nguồn: Trí nhớ AI - ")
                        .append(top.memory().getContributorName())
                        .append(", ").append(Math.round(top.score() * 100)).append("%)");
            } else {
                var top = relevantDocs.get(0);
                String content = top.doc().getContent().trim();
                if (content.length() > 260) content = content.substring(0, 257) + "...";
                sb.append(content)
                        .append("\n(Nguồn: ").append(top.doc().getTitle())
                        .append(", ").append(Math.round(top.score() * 100)).append("%)");
            }
            return sb.toString().trim();
        }

        // 9. Trả lời linh hoạt kiểu Tako (follow-up, đùa nhẹ hoặc gợi ý tiếp)
        return tryTakoConversationalReply(cleanInstr, norm, lines, assistantHistory, safeCaller, convType, isPublicMention, false);
    }

    /**
     * Sinh 2-3 gợi ý trả lời sát với vai trò thành viên, thói quen xưng hô/văn phong
     * và đúng diễn biến hiện tại của đoạn chat (chỉ trích dẫn KB/Trí nhớ khi thực sự khớp >= 0.52).
     */
    public CompletableFuture<List<ContextualSuggestionOption>> generateContextualReplySuggestionsAsync(
            String conversationType,
            String conversationTitle,
            String memberRole,
            String memberDisplayName,
            String memberNickname,
            String habitSummary,
            List<String> userSampleMessages,
            List<String> recentConversationLines,
            boolean lastSpeakerIsMe,
            String latestSpeakerName,
            String latestMessageText,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> relevantMemories
    ) {
        if (!isConfigured()) {
            return CompletableFuture.completedFuture(fallbackContextualSuggestions(
                    conversationType, conversationTitle, memberRole, memberDisplayName, memberNickname,
                    habitSummary, recentConversationLines, lastSpeakerIsMe, latestSpeakerName, latestMessageText, relevantDocs, relevantMemories
            ));
        }

        return CompletableFuture.supplyAsync(() -> {
            String convType = conversationType == null ? "DM" : conversationType.trim().toUpperCase(Locale.ROOT);
            String role = memberRole == null ? "CUSTOMER" : memberRole.trim().toUpperCase(Locale.ROOT);
            boolean isSupport = "SUPPORT".equals(convType);
            boolean isGroup = "GROUP".equals(convType);
            boolean isStaffOrAdmin = "STAFF".equals(role) || "ADMIN".equals(role);
            boolean callerIsAsker = inferCallerIsAsker(convType, role, recentConversationLines, lastSpeakerIsMe, latestMessageText);

            String personaRule;
            if (isSupport && isStaffOrAdmin) {
                personaRule = "Bạn đang đóng vai NHÂN VIÊN CSKH PulseDesk phản hồi khách hàng một cách lịch sự, chuyên nghiệp, rõ ràng.";
            } else if (isSupport) {
                personaRule = "Bạn đang đóng vai KHÁCH HÀNG đang trao đổi với bộ phận CSKH. TUYỆT ĐỐI KHÔNG nói giọng nhân viên CSKH kiểu 'Dạ em đã tiếp nhận thông tin của anh/chị'.";
            } else if (isGroup) {
                String nickNote = (memberNickname != null && !memberNickname.isBlank())
                        ? " (biệt danh nhóm: " + memberNickname.trim() + ")"
                        : "";
                personaRule = "Bạn đang đóng vai THÀNH VIÊN \"" + (memberDisplayName == null ? "Bạn" : memberDisplayName.trim())
                        + "\"" + nickNote + " trong nhóm \"" + (conversationTitle == null ? "Nhóm" : conversationTitle.trim())
                        + "\". Hãy nói chuyện tự nhiên như đồng đội làm việc chung, đúng vai trò/biệt danh, KHÔNG dùng mẫu câu CSKH cứng nhắc trừ khi tin nhắn mẫu của chính người dùng viết vậy.";
            } else if (callerIsAsker) {
                personaRule = "BẠN ĐANG LÀ NGƯỜI HỎI / KHÁCH MUA \"" + (memberDisplayName == null ? "Bạn" : memberDisplayName.trim())
                        + "\" (người đối diện đang là bên bán / tư vấn viên). TUYỆT ĐỐI KHÔNG đóng vai người bán, KHÔNG nói 'Dạ bên em còn hàng...', 'em kiểm tra tồn kho...' hay 'anh/chị đặt hôm nay...'.";
            } else {
                personaRule = "Bạn đang đóng vai người dùng \"" + (memberDisplayName == null ? "Bạn" : memberDisplayName.trim())
                        + "\" trong đoạn chat 1-1. Hãy giữ đúng xưng hô, giọng điệu tự nhiên và sát diễn biến đang nói tới (nếu người kia đang hỏi mua/tư vấn thì trả lời với vai trò người tư vấn).";
            }

            StringBuilder prompt = new StringBuilder();
            prompt.append("=== VAI TRÒ & QUY TẮC ===\n").append(personaRule).append("\n\n");
            prompt.append("=== THÓI QUEN GIAO TIẾP CỦA BẠN ===\n")
                    .append(habitSummary != null && !habitSummary.isBlank() ? habitSummary.trim() : "Chưa có nhiều dữ liệu mẫu — hãy dùng giọng điệu tự nhiên phù hợp ngữ cảnh.")
                    .append("\n");
            if (userSampleMessages != null && !userSampleMessages.isEmpty()) {
                prompt.append("Các câu gần đây chính bạn từng viết:\n");
                for (String s : userSampleMessages) {
                    if (s != null && !s.isBlank()) {
                        prompt.append("- \"").append(s.trim()).append("\"\n");
                    }
                }
            }
            prompt.append("\n=== DIỄN BIẾN ĐOẠN CHAT GẦN NHẤT ===\n");
            if (recentConversationLines != null && !recentConversationLines.isEmpty()) {
                int start = Math.max(0, recentConversationLines.size() - 14);
                for (int i = start; i < recentConversationLines.size(); i++) {
                    String line = recentConversationLines.get(i);
                    if (line != null && !line.isBlank()) {
                        prompt.append(line.trim()).append("\n");
                    }
                }
            } else {
                prompt.append("(Chưa có lịch sử dài)\n");
            }
            prompt.append("\nTrạng thái hiện tại: ")
                    .append(lastSpeakerIsMe
                            ? "Tin nhắn cuối cùng là DO BẠN gửi (gợi ý câu hỏi tiếp theo, bổ sung ý, hoặc nhắc nhẹ phù hợp)."
                            : "Tin nhắn cuối cùng do [" + (latestSpeakerName == null || latestSpeakerName.isBlank() ? "Người khác" : latestSpeakerName.trim()) + "] gửi: \"" + (latestMessageText == null ? "" : latestMessageText.trim()) + "\".")
                    .append("\n\n");

            boolean hasMem = relevantMemories != null && !relevantMemories.isEmpty();
            boolean hasDocs = relevantDocs != null && !relevantDocs.isEmpty();
            List<OrgKnowledgeInheritanceService.ScoredMemory> catalogMemories = new ArrayList<>();
            List<OrgKnowledgeInheritanceService.ScoredMemory> nonCatalogMemories = new ArrayList<>();
            if (hasMem) {
                for (var sm : relevantMemories) {
                    if (sm != null && OrgKnowledgeInheritanceService.isProductCatalogMemory(sm.memory())) {
                        catalogMemories.add(sm);
                    } else if (sm != null) {
                        nonCatalogMemories.add(sm);
                    }
                }
            }
            if (!catalogMemories.isEmpty()) {
                prompt.append("=== DANH SÁCH SẢN PHẨM / KHO HÀNG HIỆN CÓ CỦA BẠN ===\n");
                for (int i = 0; i < catalogMemories.size(); i++) {
                    var mem = catalogMemories.get(i).memory();
                    prompt.append("[SP-").append(i + 1).append("] ")
                            .append(mem.getCanonicalQuestion()).append(": ")
                            .append(mem.getVerifiedAnswer()).append("\n");
                }
                prompt.append("\n");
            }
            if (!nonCatalogMemories.isEmpty() || hasDocs) {
                prompt.append("=== TRI THỨC LIÊN QUAN ĐÃ XÁC THỰC ===\n");
                for (int i = 0; i < nonCatalogMemories.size(); i++) {
                    var sm = nonCatalogMemories.get(i);
                    prompt.append("[MEM-").append(i + 1).append("] (khớp ")
                            .append(Math.round(sm.score() * 100)).append("% | ")
                            .append(sm.memory().getContributorName()).append("): ")
                            .append(sm.memory().getVerifiedAnswer()).append("\n");
                }
                if (hasDocs) {
                    for (int i = 0; i < relevantDocs.size(); i++) {
                        var sd = relevantDocs.get(i);
                        prompt.append("[KB-").append(i + 1).append("] (khớp ")
                                .append(Math.round(sd.score() * 100)).append("% | ")
                                .append(sd.doc().getTitle()).append("): ")
                                .append(sd.doc().getContent()).append("\n");
                    }
                }
                prompt.append("\n");
            } else if (catalogMemories.isEmpty()) {
                prompt.append("=== TRI THỨC LIÊN QUAN ===\nKhông có tài liệu/chính sách nào khớp trực tiếp với chủ đề này. TUYỆT ĐỐI không tự bịa nguồn tài liệu hoặc trích dẫn quy trình hoàn tiền/bảo hành không liên quan.\n\n");
            }

            if (!catalogMemories.isEmpty() && !callerIsAsker) {
                prompt.append("QUY TẮC GỢI Ý TỪ DANH SÁCH SẢN PHẨM HIỆN CÓ:\n")
                        .append("- Nếu khách hỏi chung đang bán sản phẩm/máy nào hoặc nhờ tư vấn lựa chọn -> BẮT BUỘC gợi ý cụ thể các sản phẩm đang có trong danh sách của bạn.\n")
                        .append("- Nếu khách hỏi sản phẩm CÓ trong danh sách -> xác nhận sẵn hàng và mời tư vấn/so sánh cấu hình hoặc báo giá.\n")
                        .append("- Nếu khách hỏi sản phẩm KHÔNG có trong danh sách -> lịch sự báo chưa có mẫu đó và chủ động gợi ý các sản phẩm hiện có trong danh sách thay thế.\n\n");
            }

            prompt.append("Hãy tạo 3 phương án tin nhắn trả lời ngắn gọn, tự nhiên theo đúng phong cách xưng hô cá nhân để người dùng bấm gửi ngay cho khách/người đối thoại. ")
                    .append("Nếu chưa có tài liệu nội bộ khớp trực tiếp, có thể tra cứu Google Search để lấy thông tin sản phẩm/chính sách chuẩn xác nhất (nhưng không bịa đặt giá hay khuyến mãi nội bộ). ")
                    .append("Chỉ trả về JSON array hợp lệ dạng: [{\"text\":\"...\",\"source\":\"...\"},{\"text\":\"...\",\"source\":\"...\"},{\"text\":\"...\",\"source\":\"...\"}]");

            double bestKbScore = 0.0;
            if (hasMem) bestKbScore = Math.max(bestKbScore, relevantMemories.get(0).score());
            if (hasDocs) bestKbScore = Math.max(bestKbScore, relevantDocs.get(0).score());
            boolean useGoogleSearch = (!hasMem && !hasDocs) || bestKbScore < 0.55;

            String systemInstruction = "Bạn là trợ lý gợi ý tin nhắn thông minh cho tư vấn viên PulseDesk. Luôn nhập vai ĐÚNG người dùng hiện tại, bắt chước tự nhiên thói quen xưng hô/độ dài của họ, bám sát diễn biến cuối cùng của đoạn chat và chỉ trả về JSON array hợp lệ.";
            List<Map<String, Object>> contents = List.of(
                    Map.of("role", "user", "parts", List.of(Map.of("text", prompt.toString())))
            );
            String raw = callGeminiText(systemInstruction, contents, 0.45, 420, 12, useGoogleSearch);
            List<ContextualSuggestionOption> parsed = parseContextualSuggestionsJson(raw, relevantDocs, relevantMemories, useGoogleSearch);
            if (!parsed.isEmpty()) {
                return parsed;
            }
            return fallbackContextualSuggestions(
                    conversationType, conversationTitle, memberRole, memberDisplayName, memberNickname,
                    habitSummary, recentConversationLines, lastSpeakerIsMe, latestSpeakerName, latestMessageText, relevantDocs, relevantMemories
            );
        });
    }

    private List<ContextualSuggestionOption> parseContextualSuggestionsJson(
            String raw,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> relevantMemories,
            boolean usedGoogleSearch
    ) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            String trimmed = raw.trim();
            int start = trimmed.indexOf('[');
            int end = trimmed.lastIndexOf(']');
            if (start == -1 || end <= start) return List.of();
            JsonNode arr = objectMapper.readTree(trimmed.substring(start, end + 1));
            if (!arr.isArray()) return List.of();

            String kbSource = "";
            double kbScore = 0.0;
            if (relevantMemories != null && !relevantMemories.isEmpty()) {
                kbSource = "Trí nhớ AI • " + relevantMemories.get(0).memory().getContributorName();
                kbScore = Math.round(relevantMemories.get(0).score() * 1000.0) / 1000.0;
            } else if (relevantDocs != null && !relevantDocs.isEmpty()) {
                kbSource = "Tài liệu • " + relevantDocs.get(0).doc().getTitle();
                kbScore = Math.round(relevantDocs.get(0).score() * 1000.0) / 1000.0;
            } else if (usedGoogleSearch) {
                kbSource = "Google Search • Gemini AI";
                kbScore = 0.72;
            }

            List<ContextualSuggestionOption> result = new ArrayList<>();
            for (JsonNode n : arr) {
                if (result.size() >= 3) break;
                String text = n.path("text").asText("").trim();
                if (text.isBlank()) continue;
                boolean attachKb = result.isEmpty() && !kbSource.isBlank();
                String src = attachKb ? kbSource : "Theo vai trò & thói quen của bạn";
                double conf = attachKb ? kbScore : 0.0;
                result.add(new ContextualSuggestionOption(text, src, conf));
            }
            return result;
        } catch (Exception ex) {
            log.debug("Không parse được JSON gợi ý theo ngữ cảnh: {}", ex.getMessage());
            return List.of();
        }
    }

    private record KnowledgeSuggestCandidate(String rawText, String sourceLabel, double score, boolean internal) {}

    private List<ContextualSuggestionOption> fallbackContextualSuggestions(
            String conversationType,
            String conversationTitle,
            String memberRole,
            String memberDisplayName,
            String memberNickname,
            String habitSummary,
            List<String> recentConversationLines,
            boolean lastSpeakerIsMe,
            String latestSpeakerName,
            String latestMessageText,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> relevantMemories
    ) {
        String convType = conversationType == null ? "DM" : conversationType.trim().toUpperCase(Locale.ROOT);
        String role = memberRole == null ? "CUSTOMER" : memberRole.trim().toUpperCase(Locale.ROOT);
        boolean isSupport = "SUPPORT".equals(convType);
        boolean isGroup = "GROUP".equals(convType);
        boolean isStaffOrAdmin = "STAFF".equals(role) || "ADMIN".equals(role);
        boolean callerIsAsker = inferCallerIsAsker(convType, role, recentConversationLines, lastSpeakerIsMe, latestMessageText);
        String normHabit = VietnameseSemanticScorer.normalizeVietnamese(habitSummary != null ? habitSummary : "");

        boolean politeAnhChi = (isSupport && isStaffOrAdmin)
                || normHabit.contains("da anh chi")
                || normHabit.contains("lich su")
                || normHabit.contains("da a")
                || normHabit.contains("xung ho em");

        String pronoun = "mình";
        if (normHabit.contains("xung ho em")) {
            pronoun = "em";
        } else if (normHabit.contains("xung ho toi")) {
            pronoun = "tôi";
        } else if (normHabit.contains("xung ho to")) {
            pronoun = "tớ";
        } else if (politeAnhChi && !isGroup) {
            pronoun = "em";
        }

        String tail = "";
        if (politeAnhChi && !isGroup) {
            tail = " ạ";
        } else if (normHabit.contains("than thien") || normHabit.contains("nhe nha") || isGroup || !isSupport) {
            tail = " nhé";
        }

        String capPronoun = pronoun.substring(0, 1).toUpperCase(Locale.ROOT) + pronoun.substring(1);
        String callerName = memberDisplayName != null ? memberDisplayName.trim() : "";
        String callerNick = memberNickname != null ? memberNickname.trim() : "";
        String rawLatestSpeaker = latestSpeakerName != null ? stripSelfPrefix(latestSpeakerName) : "";
        boolean latestMatchesCaller = lastSpeakerIsMe
                || (!callerName.isBlank() && rawLatestSpeaker.equalsIgnoreCase(callerName))
                || (!callerNick.isBlank() && rawLatestSpeaker.equalsIgnoreCase(callerNick));
        String otherRef;
        if (isGroup) {
            otherRef = (!latestMatchesCaller && !rawLatestSpeaker.isBlank()) ? rawLatestSpeaker : "mọi người";
        } else if (!latestMatchesCaller && !rawLatestSpeaker.isBlank()) {
            otherRef = rawLatestSpeaker;
        } else if (conversationTitle != null && !conversationTitle.isBlank()
                && (callerName.isBlank() || !conversationTitle.trim().equalsIgnoreCase(callerName))
                && (callerNick.isBlank() || !conversationTitle.trim().equalsIgnoreCase(callerNick))) {
            otherRef = conversationTitle.trim();
        } else {
            otherRef = "bạn";
        }
        String latestClean = latestMessageText == null ? "" : latestMessageText.trim();
        String normLatest = VietnameseSemanticScorer.normalizeVietnamese(latestClean);
        String topicSnippet = buildTopicSnippet(latestClean);

        List<ContextualSuggestionOption> out = new ArrayList<>();
        List<KnowledgeSuggestCandidate> candidates = new ArrayList<>();
        if (relevantMemories != null) {
            for (var sm : relevantMemories) {
                var mem = sm.memory();
                if (mem == null || mem.getVerifiedAnswer() == null || mem.getVerifiedAnswer().isBlank()) continue;
                String memScope = OrgKnowledgeInheritanceService.normalizeScope(mem.getScope());
                boolean isInternal = OrgKnowledgeInheritanceService.SCOPE_INTERNAL.equals(memScope);
                String revBy = mem.getReviewedBy() != null ? mem.getReviewedBy() : "";
                String prefix;
                if (OrgKnowledgeInheritanceService.SCOPE_PERSONAL.equals(memScope)) {
                    prefix = revBy.contains("Tự động") || revBy.contains("Tự cập nhật") ? "AI tự học" : "Tri thức cá nhân";
                } else if (OrgKnowledgeInheritanceService.SCOPE_GROUP.equals(memScope)) {
                    prefix = "Tri thức nhóm";
                } else {
                    prefix = "Kho tri thức";
                }
                String contrib = (mem.getContributorName() != null && !mem.getContributorName().isBlank())
                        ? mem.getContributorName().trim() : "CSKH";
                candidates.add(new KnowledgeSuggestCandidate(
                        mem.getVerifiedAnswer().trim(),
                        prefix + " • " + contrib,
                        Math.round(sm.score() * 1000.0) / 1000.0,
                        isInternal
                ));
            }
        }
        if (relevantDocs != null) {
            for (var sd : relevantDocs) {
                var doc = sd.doc();
                if (doc == null || doc.getContent() == null || doc.getContent().isBlank()) continue;
                String title = doc.getTitle() != null ? doc.getTitle().trim() : "Tài liệu chuẩn";
                candidates.add(new KnowledgeSuggestCandidate(
                        doc.getContent().trim(),
                        "Tài liệu chuẩn • " + title,
                        Math.round(sd.score() * 1000.0) / 1000.0,
                        doc.isInternalOnly()
                ));
            }
        }
        candidates.sort((a, b) -> Double.compare(
                b.score() - (b.internal() ? 0.08 : 0.0),
                a.score() - (a.internal() ? 0.08 : 0.0)
        ));

        String roleSrc = "Theo vai trò & thói quen";
        String flowSrc = "Theo diễn biến đoạn chat";
        String targetRef = (politeAnhChi && !isGroup) ? "anh/chị" : (isGroup ? "mọi người" : "bạn");
        String daPrefix = (politeAnhChi && !isGroup) ? "Dạ " : "";
        String productSubject = extractProductSubjectFromContext(latestClean, recentConversationLines);
        String subjectOrDefault = productSubject.isBlank() ? "mẫu này" : productSubject;
        java.util.Set<String> latestConcepts = VietnameseSemanticScorer.extractConceptTags(normLatest);
        boolean isQuestion = isVietnameseQuestion(latestClean, normLatest);
        boolean isAvailability = latestConcepts.contains("c_stock")
                || normLatest.contains("con hang")
                || normLatest.contains("co ban ")
                || normLatest.contains("co san ")
                || (!productSubject.isBlank() && isAvailabilityInquiry(normLatest));
        boolean isPrice = isPriceInquiry(normLatest) || latestConcepts.contains("c_pricing") || latestConcepts.contains("c_discount_policy");
        boolean isLeadIn = isLeadInQuestion(normLatest);
        String conceptFollowUp = buildConceptFollowUpSuggestion(normLatest, pronoun, tail, politeAnhChi, isGroup);

        if (!callerIsAsker && !lastSpeakerIsMe) {
            List<ContextualSuggestionOption> catalogSuggested = tryBuildCatalogSuggestions(
                    relevantMemories, latestClean, normLatest, recentConversationLines, productSubject,
                    isAvailability, isPrice, latestConcepts,
                    pronoun, capPronoun, tail, politeAnhChi, isGroup, otherRef, daPrefix, targetRef
            );
            if (!catalogSuggested.isEmpty()) {
                return catalogSuggested.size() > 3 ? catalogSuggested.subList(0, 3) : catalogSuggested;
            }
        }

        if (!callerIsAsker && !candidates.isEmpty()) {
            KnowledgeSuggestCandidate first = candidates.get(0);
            String styledFirst = styleKnowledgeAnswerForChat(first.rawText(), pronoun, tail, politeAnhChi, isGroup);
            out.add(new ContextualSuggestionOption(styledFirst, first.sourceLabel(), first.score()));

            for (int i = 1; i < candidates.size() && out.size() < 2; i++) {
                KnowledgeSuggestCandidate sec = candidates.get(i);
                if (sec.score() >= 0.44) {
                    String styledSec = styleKnowledgeAnswerForChat(sec.rawText(), pronoun, tail, politeAnhChi, isGroup);
                    String normSec = VietnameseSemanticScorer.normalizeVietnamese(styledSec);
                    boolean dup = out.stream().anyMatch(e -> VietnameseSemanticScorer.normalizeVietnamese(e.text()).equals(normSec));
                    if (!dup) {
                        out.add(new ContextualSuggestionOption(styledSec, sec.sourceLabel(), sec.score()));
                    }
                }
            }
            if (out.size() < 2) {
                if (!conceptFollowUp.isBlank()) {
                    addDistinct(out, conceptFollowUp, "Gợi ý chốt tư vấn • Thói quen của bạn");
                }
            }
            if (out.size() < 3) {
                String quickConfirm = buildQuickSalesClosing(normLatest, otherRef, pronoun, tail, politeAnhChi, isGroup);
                addDistinct(out, quickConfirm, "Phản hồi nhanh • Thói quen của bạn");
            }
            if (!out.isEmpty()) {
                return out.size() > 3 ? out.subList(0, 3) : out;
            }
        }

        if (callerIsAsker && !lastSpeakerIsMe) {
            buildAskerSideSuggestions(out, normLatest, latestClean, subjectOrDefault, productSubject, pronoun, isSupport, roleSrc, flowSrc);
            if (!out.isEmpty()) {
                return out.size() > 3 ? out.subList(0, 3) : out;
            }
        }

        if (lastSpeakerIsMe) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, pronoun.equals("tôi") ? "Cho tôi hỏi thêm thông tin cập nhật về yêu cầu này với ạ." : capPronoun + " nhờ kiểm tra giúp tiến độ xử lý yêu cầu trên nhé!", roleSrc);
                addDistinct(out, "Khi nào có phản hồi bên mình báo giúp " + pronoun + " nhé.", flowSrc);
                addDistinct(out, "Nếu cần bổ sung thêm thông tin gì bên mình nhắn " + pronoun + " nha.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ anh/chị đã kiểm tra thông tin trên chưa ạ? Nếu cần hỗ trợ thêm em luôn sẵn sàng ạ.", roleSrc);
                addDistinct(out, "Anh/chị cần em gửi thêm hướng dẫn chi tiết bước nào không ạ?", flowSrc);
            } else if (isGroup) {
                addDistinct(out, "Cả nhà xem giúp " + pronoun + " phần này ổn chưa" + tail + ".", roleSrc);
                addDistinct(out, "Ai đang phụ trách mục này cập nhật tiến độ giúp " + pronoun + " với" + tail + ".", flowSrc);
                addDistinct(out, "Nếu mọi người không còn góp ý nào khác thì " + pronoun + " chốt phương án này" + tail + "!", flowSrc);
            } else if (!productSubject.isBlank() && !callerIsAsker) {
                addDistinct(out, capFirst(daPrefix + targetRef + " đang quan tâm " + productSubject + " bản cấu hình hay màu nào để " + pronoun + " báo giá chi tiết" + tail + "?"), flowSrc);
                addDistinct(out, capPronoun + " có thể gửi thêm thông số, giá bán và ưu đãi hiện tại của " + productSubject + " cho " + targetRef + " tham khảo" + tail + ".", flowSrc);
                addDistinct(out, otherRef + " có cần " + pronoun + " giữ trước 1 máy " + productSubject + " hay hỗ trợ thêm gì không" + tail + "?", roleSrc);
            } else {
                addDistinct(out, "Khi nào tiện " + otherRef + " nhắn lại " + pronoun + " trao đổi tiếp" + tail + ".", flowSrc);
                addDistinct(out, capPronoun + " giữ thông tin vừa trao đổi nhé, có thay đổi gì " + otherRef + " báo " + pronoun + tail + ".", roleSrc);
            }
        } else if (normLatest.contains("chao") || normLatest.contains("hello") || normLatest.equals("hi")) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, "Chào bên mình, " + pronoun + " cần hỗ trợ kiểm tra một vấn đề ạ.", roleSrc);
                addDistinct(out, "Chào bạn, hiện " + pronoun + " đang có thắc mắc muốn nhờ tư vấn.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ chào anh/chị, " + pronoun + " có thể hỗ trợ gì cho anh/chị hôm nay ạ?", roleSrc);
                addDistinct(out, "Dạ anh/chị gửi giúp " + pronoun + " nội dung cần hỗ trợ để " + pronoun + " kiểm tra ngay ạ.", flowSrc);
            } else {
                addDistinct(out, "Chào " + (isGroup ? "cả nhà" : otherRef) + "! " + capPronoun + " đây, có việc gì cần trao đổi thế?", roleSrc);
                addDistinct(out, "Hi " + (isGroup ? "mọi người" : otherRef) + ", " + pronoun + " online rồi" + tail + "!", flowSrc);
            }
        } else if (normLatest.contains("cam on") || normLatest.contains("thanks") || normLatest.contains("thank you")) {
            if (isSupport && isStaffOrAdmin) {
                addDistinct(out, "Dạ không có gì ạ, cần hỗ trợ thêm anh/chị cứ nhắn " + pronoun + " bất cứ lúc nào ạ.", roleSrc);
            } else {
                addDistinct(out, "Không có gì đâu" + tail + ", cần gì cứ nhắn " + pronoun + "!", roleSrc);
                addDistinct(out, "Okie nha, chúc mọi việc thuận lợi!", flowSrc);
            }
        } else if (isLeadIn) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, capPronoun + " đang nghe ạ, bên mình cứ trao đổi nhé.", roleSrc);
            } else {
                addDistinct(out, daPrefix + targetRef + " cứ hỏi nhé, " + pronoun + " đang nghe đây" + tail + ".", roleSrc);
                addDistinct(out, daPrefix + targetRef + " cần " + pronoun + " kiểm tra thông tin gì cứ nhắn cụ thể" + tail + ".", flowSrc);
            }
        } else if (isAvailability) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, "Cảm ơn bên mình, khi nào kiểm tra tồn kho " + subjectOrDefault + " xong báo giúp " + pronoun + " nhé ạ.", roleSrc);
                addDistinct(out, "Nếu còn " + subjectOrDefault + " thì giữ giúp " + pronoun + " với ạ.", flowSrc);
            } else {
                addDistinct(out, daPrefix + "để " + pronoun + " kiểm tra tồn kho " + subjectOrDefault + " rồi báo lại " + targetRef + " ngay" + tail + ".", flowSrc);
                addDistinct(out, daPrefix + targetRef + " đang tìm " + subjectOrDefault + " bản cấu hình hay màu sắc nào để " + pronoun + " check chính xác hơn" + tail + "?", roleSrc);
                addDistinct(out, "Nếu " + subjectOrDefault + " chưa sẵn hàng, " + targetRef + " có muốn " + pronoun + " gợi ý mẫu tương đương cùng tầm giá không" + tail + "?", flowSrc);
            }
        } else if (isPrice) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, "Nhờ bên mình báo giúp " + pronoun + " giá và ưu đãi hiện tại của " + subjectOrDefault + " nhé ạ.", roleSrc);
            } else {
                addDistinct(out, daPrefix + "để " + pronoun + " kiểm tra lại giá và ưu đãi mới nhất của " + subjectOrDefault + " rồi gửi " + targetRef + " ngay" + tail + ".", flowSrc);
                addDistinct(out, daPrefix + targetRef + " quan tâm " + subjectOrDefault + " phiên bản/cấu hình nào để " + pronoun + " báo giá đúng nhất" + tail + "?", roleSrc);
                addDistinct(out, capPronoun + " sẽ kèm luôn chính sách bảo hành và giao hàng khi báo giá " + subjectOrDefault + " cho " + targetRef + tail + ".", flowSrc);
            }
        } else if (normLatest.contains("cap nhat") || normLatest.contains("tai lieu") || normLatest.contains("thiet ke")
                || normLatest.contains("deadline") || normLatest.contains("chot") || normLatest.contains("gui ")
                || normLatest.contains("xem ") || normLatest.contains("duyet")) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, capPronoun + " đã nắm thông tin về " + topicSnippet + ", cảm ơn bên mình ạ.", roleSrc);
                addDistinct(out, capPronoun + " gửi bổ sung / kiểm tra phần " + topicSnippet + " rồi phản hồi lại nhé.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ " + pronoun + " đã ghi nhận thông tin về " + topicSnippet + " và sẽ cập nhật ngay khi có kết quả ạ.", roleSrc);
                addDistinct(out, "Anh/chị kiểm tra giúp " + pronoun + " xem nội dung đã đúng chưa ạ.", flowSrc);
            } else {
                addDistinct(out, "Ok " + (isGroup ? "cả nhà" : otherRef) + ", " + pronoun + " xem phần " + topicSnippet + " rồi phản hồi lại" + tail + ".", roleSrc);
                addDistinct(out, capPronoun + " nắm được tiến độ rồi, khi nào xong " + pronoun + " báo lên " + (isGroup ? "nhóm" : "đây") + " ngay" + tail + ".", flowSrc);
                addDistinct(out, "Chốt vậy nha, nếu có chỉnh sửa gì thêm " + (isGroup ? "mọi người tag @" : otherRef + " nhắn ") + pronoun + " biết" + tail + ".", flowSrc);
            }
        } else if (normLatest.contains("loi") || normLatest.contains("hong") || normLatest.contains("khong duoc") || normLatest.contains("bug")) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, "Bên mình kiểm tra giúp " + pronoun + " lỗi \"" + topicSnippet + "\" sớm với ạ.", roleSrc);
                addDistinct(out, capPronoun + " có thể gửi thêm ảnh/thông tin chi tiết nếu bên mình cần.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ " + pronoun + " rất tiếc về sự cố " + topicSnippet + ". Anh/chị gửi giúp " + pronoun + " ảnh chụp màn hình để kiểm tra ngay ạ.", roleSrc);
                addDistinct(out, "Em đã ghi nhận lỗi và đang kiểm tra lại ngay, sẽ phản hồi sớm nhất ạ.", flowSrc);
            } else {
                addDistinct(out, "Để " + pronoun + " check lại chỗ " + topicSnippet + " xem nguyên nhân ở đâu" + tail + ".", roleSrc);
                addDistinct(out, "Bạn gửi giúp " + pronoun + " log hoặc bước tái hiện lỗi để xử lý nhanh hơn" + tail + ".", flowSrc);
            }
        } else if (!conceptFollowUp.isBlank() && (!isSupport || isStaffOrAdmin)) {
            addDistinct(out, conceptFollowUp, flowSrc);
            addDistinct(out, daPrefix + "để " + pronoun + " kiểm tra thông tin chi tiết rồi phản hồi lại " + targetRef + " ngay" + tail + ".", roleSrc);
            addDistinct(out, daPrefix + targetRef + " cần " + pronoun + " hỗ trợ thêm phần nào nữa không" + tail + "?", flowSrc);
        } else if (isQuestion) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, "Đúng rồi ạ, bên mình hỗ trợ giúp " + pronoun + " theo hướng đó nhé.", roleSrc);
                addDistinct(out, capPronoun + " đang kiểm tra lại rồi sẽ xác nhận ngay với bên mình ạ.", flowSrc);
            } else if (!productSubject.isBlank()) {
                addDistinct(out, daPrefix + "để " + pronoun + " kiểm tra lại thông tin về " + productSubject + " rồi trả lời " + targetRef + " ngay" + tail + ".", flowSrc);
                addDistinct(out, daPrefix + targetRef + " đang cần hỏi cụ thể phần nào của " + productSubject + " để " + pronoun + " giải đáp đúng trọng tâm" + tail + "?", roleSrc);
                addDistinct(out, daPrefix + targetRef + " chờ " + pronoun + " ít phút xác minh lại rồi báo ngay" + tail + ".", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ " + pronoun + " đang kiểm tra thông tin về " + topicSnippet + " và sẽ trả lời chính xác ngay ạ.", roleSrc);
                addDistinct(out, "Anh/chị chờ " + pronoun + " ít phút để xác minh lại chi tiết nhé ạ.", flowSrc);
            } else {
                addDistinct(out, daPrefix + "để " + pronoun + " kiểm tra lại rồi trả lời chính xác cho " + targetRef + " ngay" + tail + ".", flowSrc);
                addDistinct(out, daPrefix + targetRef + " nói rõ thêm chút để " + pronoun + " tư vấn đúng trọng tâm hơn" + tail + "?", roleSrc);
                addDistinct(out, daPrefix + targetRef + " chờ " + pronoun + " ít phút xác nhận lại rồi báo ngay" + tail + ".", flowSrc);
            }
        } else {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, capPronoun + " đã rõ thông tin ạ, cảm ơn bên mình đã phản hồi!", roleSrc);
                addDistinct(out, "Nhờ bên mình tiếp tục theo dõi giúp " + pronoun + " nhé ạ.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ " + pronoun + " đã tiếp nhận thông tin về " + topicSnippet + " và sẽ hỗ trợ xử lý sớm nhất ạ.", roleSrc);
                addDistinct(out, "Anh/chị cần " + pronoun + " hỗ trợ thêm phần nào nữa không ạ?", flowSrc);
            } else if (isGroup) {
                addDistinct(out, "Ok mọi người, " + pronoun + " nắm được thông tin rồi" + tail + ".", roleSrc);
                addDistinct(out, "Nghe ổn đó, cứ triển khai theo hướng này rồi có gì cập nhật tiếp" + tail + ".", flowSrc);
                addDistinct(out, "Để " + pronoun + " xem kỹ hơn phần " + topicSnippet + " rồi phản hồi lại" + tail + ".", flowSrc);
            } else {
                addDistinct(out, daPrefix + "để " + pronoun + " kiểm tra rồi phản hồi lại " + targetRef + " ngay" + tail + ".", flowSrc);
                addDistinct(out, daPrefix + targetRef + " chia sẻ thêm giúp " + pronoun + " chi tiết cần hỗ trợ" + tail + ".", roleSrc);
                addDistinct(out, "Ok " + otherRef + ", " + pronoun + " đã ghi nhận thông tin rồi" + tail + ".", roleSrc);
            }
        }

        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private static String styleKnowledgeAnswerForChat(
            String rawAnswer,
            String pronoun,
            String tail,
            boolean politeAnhChi,
            boolean isGroup
    ) {
        if (rawAnswer == null || rawAnswer.isBlank()) return "";
        String clean = rawAnswer.trim()
                .replaceFirst("(?iu)^Quy định nội bộ CSKH:\\s*", "")
                .replaceFirst("(?iu)^Với ngân sách [^,]+,\\s*CSKH nên tư vấn\\s*",
                        politeAnhChi ? "Với tầm ngân sách này, bên em gợi ý anh/chị " : "Với tầm ngân sách này, mình gợi ý bạn ")
                .trim();

        if (clean.length() > 340) {
            int cut = clean.lastIndexOf('.', 340);
            if (cut < 180) cut = clean.lastIndexOf('\n', 340);
            if (cut < 180) cut = clean.lastIndexOf(' ', 340);
            if (cut < 120) cut = 340;
            clean = clean.substring(0, cut).trim();
            if (!clean.endsWith(".") && !clean.endsWith("!") && !clean.endsWith("?")) {
                clean += "...";
            }
        }

        if (politeAnhChi && !isGroup) {
            String low = clean.toLowerCase(Locale.ROOT);
            if (!low.startsWith("dạ") && !low.startsWith("bên em") && !low.startsWith("em ")) {
                char first = clean.charAt(0);
                boolean keepCap = clean.length() > 1 && Character.isUpperCase(clean.charAt(1));
                String body = keepCap ? clean : (Character.toLowerCase(first) + clean.substring(1));
                clean = "Dạ " + body;
            }
            if (!low.endsWith("ạ") && !low.endsWith("ạ.") && !low.endsWith("ạ!") && !low.endsWith("...")) {
                if (clean.endsWith(".")) {
                    clean = clean.substring(0, clean.length() - 1).trim() + " ạ.";
                } else {
                    clean = clean + " ạ.";
                }
            }
        }
        return clean;
    }

    private static String buildConceptFollowUpSuggestion(
            String normLatest,
            String pronoun,
            String tail,
            boolean politeAnhChi,
            boolean isGroup
    ) {
        java.util.Set<String> concepts = VietnameseSemanticScorer.extractConceptTags(normLatest);
        String target = (politeAnhChi && !isGroup) ? "anh/chị" : "bạn";
        if (concepts.contains("c_stock")) {
            return capFirst((politeAnhChi ? "Dạ " : "") + target + " đang quan tâm cụ thể dòng/cấu hình nào để " + pronoun
                    + " kiểm tra tồn kho giữ máy giao hỏa tốc 2h cho " + target + tail + "?");
        }
        if (concepts.contains("c_laptop_consult")) {
            return (politeAnhChi ? "Dạ " : "") + target + " chia sẻ giúp " + pronoun
                    + " tầm ngân sách và ngành học/công việc chính để " + pronoun + " lọc ra 2 mẫu tối ưu nhất" + tail + ".";
        }
        if (concepts.contains("c_installment")) {
            return (politeAnhChi ? "Dạ " : "") + target + " dự định trả góp qua thẻ tín dụng 0% (không cần trả trước) hay qua CCCD gắn chip" + tail + "?";
        }
        if (concepts.contains("c_warranty") || concepts.contains("c_hardware_defect")) {
            return (politeAnhChi ? "Dạ " : "") + target + " gửi giúp " + pronoun
                    + " mã đơn/tem Serial đáy máy kèm 1 clip ngắn mô tả lỗi để kỹ thuật kiểm tra đổi mới nhanh nhất" + tail + ".";
        }
        if (concepts.contains("c_upgrade")) {
            return (politeAnhChi ? "Dạ " : "") + target + " cho " + pronoun
                    + " biết tên model máy hiện tại để " + pronoun + " báo đúng chuẩn RAM/SSD tương thích và đặt lịch lắp miễn phí" + tail + ".";
        }
        if (concepts.contains("c_shipping")) {
            return (politeAnhChi ? "Dạ " : "") + target + " nhắn giúp " + pronoun
                    + " địa chỉ nhận hàng để " + pronoun + " kiểm tra khung giờ giao hỏa tốc 2h hôm nay" + tail + ".";
        }
        if (concepts.contains("c_invoice")) {
            return (politeAnhChi ? "Dạ " : "") + target + " gửi giúp " + pronoun
                    + " tên công ty, MST và email nhận hóa đơn để hệ thống xuất bản PDF ký số gửi ngay" + tail + ".";
        }
        if (concepts.contains("c_screen") || concepts.contains("c_battery")) {
            return (politeAnhChi ? "Dạ " : "") + pronoun + " có thể so sánh chi tiết ưu/nhược điểm từng tùy chọn theo đúng thói quen dùng hằng ngày của " + target + tail + ".";
        }
        return "";
    }

    private static String buildQuickSalesClosing(
            String normLatest,
            String otherRef,
            String pronoun,
            String tail,
            boolean politeAnhChi,
            boolean isGroup
    ) {
        if (politeAnhChi && !isGroup) {
            return "Dạ anh/chị cần em gửi thêm báo giá chi tiết hoặc giữ suất ưu đãi cho mình hôm nay không ạ?";
        }
        return (isGroup ? "Mọi người" : otherRef) + " xem thông tin trên giúp " + pronoun + " ổn chưa" + tail + "?";
    }

    private static void addDistinct(List<ContextualSuggestionOption> list, String text, String sourceLabel) {
        if (text == null || text.isBlank() || list.size() >= 3) return;
        String norm = VietnameseSemanticScorer.normalizeVietnamese(text);
        for (ContextualSuggestionOption existing : list) {
            if (VietnameseSemanticScorer.normalizeVietnamese(existing.text()).equals(norm)) return;
        }
        list.add(new ContextualSuggestionOption(text.trim(), sourceLabel, 0.0));
    }

    // Gửi prompt kèm trí nhớ cá nhân, danh mục sản phẩm và lịch sử chat sang Google Gemini API bất đồng bộ
    public CompletableFuture<String> generatePersonalTrainerReplyAsync(
            String displayName,
            String habitSummary,
            String personalMemoriesSummary,
            String userMessage,
            List<Map<String, String>> history
    ) {
        return generatePersonalTrainerReplyAsync(
                displayName, habitSummary, personalMemoriesSummary, userMessage, history, "", List.of()
        );
    }

    public CompletableFuture<String> generatePersonalTrainerReplyAsync(
            String displayName,
            String habitSummary,
            String personalMemoriesSummary,
            String userMessage,
            List<Map<String, String>> history,
            String linkedConversationTitle,
            List<String> linkedConversationLines
    ) {
        if (!isConfigured() || userMessage == null || userMessage.isBlank()) {
            return CompletableFuture.completedFuture("");
        }
        String safeName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : "bạn";
        String safeHabit = (habitSummary != null && !habitSummary.isBlank()) ? habitSummary.trim() : "Tự nhiên, ngắn gọn, dễ hiểu.";
        String safeMemories = (personalMemoriesSummary != null && !personalMemoriesSummary.isBlank())
                ? personalMemoriesSummary.trim()
                : "Chưa có ghi chú riêng nào.";
        List<String> cleanLinked = filterCleanConversationLines(linkedConversationLines);
        boolean hasLinkedChat = !cleanLinked.isEmpty();

        StringBuilder chatBlock = new StringBuilder();
        if (hasLinkedChat) {
            String convLabel = (linkedConversationTitle != null && !linkedConversationTitle.isBlank())
                    ? linkedConversationTitle.trim() : "Cuộc trò chuyện đang chọn";
            chatBlock.append("\n\nLỊCH SỬ ĐOẠN CHAT ĐANG ĐƯỢC CHỌN (\"").append(convLabel).append("\"):\n");
            List<Integer> idxs = selectPromptLineIndices(userMessage, cleanLinked, safeName, 80);
            for (int idx : idxs) {
                chatBlock.append(formatLineForGeminiPrompt(cleanLinked.get(idx))).append("\n");
            }
        }

        String linkedInstruction = hasLinkedChat
                ? """
                4. ĐỌC TIN NHẮN ĐOẠN CHAT: Người dùng đã gắn kèm lịch sử đoạn chat bên dưới. Trong đó [BẠN - ...] là tin nhắn của chính %s, còn [<Tên khác>] là của người đối thoại/khách.
                5. Khi người dùng hỏi về nội dung chat (VD: khách hỏi gì, tôi đã nói gì, tóm tắt), hãy đọc kỹ toàn bộ lịch sử và trả lời chính xác theo đúng chủ thể.
                6. Khi người dùng nhờ soạn hoặc gợi ý câu trả lời cho đoạn chat này, hãy soạn trực tiếp tin nhắn hoàn chỉnh bằng đúng xưng hô/văn phong của %s (ƯU TIÊN gợi ý đúng các sản phẩm hiện có trong TRÍ NHỚ RIÊNG ĐÃ DẠY nếu khách hỏi mua/tư vấn, hoặc dùng kiến thức Gemini nếu cần, KHÔNG bọc lời mở đầu thừa).
                """.formatted(safeName, safeName)
                : "4. Nếu người dùng muốn bạn đọc tin nhắn trong một cuộc trò chuyện mà chưa chọn đoạn chat, hãy nhắc nhẹ họ chọn đoạn chat ở thanh 'Đọc đoạn chat' hoặc nêu rõ tên người/nhóm trong câu hỏi.\n";

        String systemInstruction = """
                Bạn là Trợ lý AI Google Gemini riêng của %s trong PulseDesk.
                NGUYÊN TẮC HOẠT ĐỘNG:
                1. Bạn hoạt động như một trợ lý Gemini đầy đủ: trả lời tự nhiên, thông minh, chính xác mọi câu hỏi (sản phẩm, công nghệ, kiến thức chung, soạn thảo nội dung, gợi ý câu trả lời...) bằng tiếng Việt, KHÔNG từ chối bằng câu "chưa được dạy" khi người dùng hỏi kiến thức mở.
                2. NẾU trong phần TRÍ NHỚ RIÊNG ĐÃ DẠY có thông tin cá nhân, danh sách sản phẩm, giá bán, quy tắc hoặc chính sách riêng do %s tự lưu thì ƯU TIÊN tuyệt đối theo dữ liệu đó (đặc biệt khi gợi ý sản phẩm cho khách).
                3. Luôn giữ giọng điệu tự nhiên, gọn gàng và phù hợp xưng hô trong THÓI QUEN GIAO TIẾP; KHÔNG tự bịa quy trình hóa đơn VAT hay CSKH nội bộ nếu không liên quan.
                %s
                7. TỰ ĐỘNG LƯU VÀO TRÍ NHỚ RIÊNG KHI CẦN THIẾT:
                   - Mỗi khi %s cung cấp thông tin cá nhân/kinh doanh để bạn ghi nhớ (nhất là danh sách sản phẩm đang bán, thêm sản phẩm mới, giá bán, thông số, chính sách, vai trò bản thân) HOẶC yêu cầu bạn lưu/nhớ lại nội dung vừa trao đổi (kể cả gõ sai chính tả như "luư vào trí nhớ đi", "lưu đi", "nhớ lại đi"), HÃY LUÔN kèm 1 dòng chỉ thị ẩn ở CUỐI CÙNG phản hồi theo đúng định dạng:
                     [[SAVE_MEMORY | category=<Danh mục sản phẩm hoặc Hồ sơ cá nhân hoặc Kiến thức đã dạy> | question=<Chủ đề ngắn gọn> | answer=<Nội dung đầy đủ, chính xác cần lưu>]]
                   - Với danh sách các sản phẩm %s đang bán: LUÔN dùng category=Danh mục sản phẩm và question=Danh sách sản phẩm đang bán, đồng thời gộp cả sản phẩm cũ trong TRÍ NHỚ RIÊNG ĐÃ DẠY lẫn sản phẩm mới (ví dụ answer=Mate 80, Mate 90, Mate 100).
                   - Với thông tin/giá riêng của một mẫu cụ thể: dùng category=Danh mục sản phẩm và question ngắn gọn chỉ rõ tên mẫu (ví dụ: Mate 90 — giá & thông tin).
                   - CẤM nói "em đã lưu vào trí nhớ/bộ nhớ" nếu không xuất thẻ [[SAVE_MEMORY | ...]] ở cuối. Nếu chỉ hỏi đáp bình thường không có dữ liệu mới cần lưu thì KHÔNG xuất thẻ này.
                THÓI QUEN GIAO TIẾP CỦA NGƯỜI DÙNG:
                %s

                TRÍ NHỚ RIÊNG ĐÃ DẠY:
                %s%s
                """.formatted(safeName, safeName, linkedInstruction, safeName, safeName, safeHabit, safeMemories, chatBlock.toString());

        return CompletableFuture.supplyAsync(() -> {
            List<Map<String, Object>> contents = new ArrayList<>();
            if (history != null && !history.isEmpty()) {
                int start = Math.max(0, history.size() - 6);
                for (int i = start; i < history.size(); i++) {
                    Map<String, String> turn = history.get(i);
                    String text = turn.getOrDefault("text", "");
                    if (text.isBlank()) continue;
                    String role = "model".equalsIgnoreCase(turn.getOrDefault("role", "user")) ? "model" : "user";
                    contents.add(Map.of("role", role, "parts", List.of(Map.of("text", text))));
                }
            }
            contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", userMessage.trim()))));
            String out = callGeminiText(systemInstruction, contents, 0.55, 1024, 18, true);
            return out != null ? out.trim() : "";
        });
    }

    public CompletableFuture<Optional<ExtractedMemoryDraft>> extractMemoryToSaveFromHistoryAsync(
            String displayName,
            String existingMemoriesSummary,
            List<Map<String, String>> recentHistory,
            String userRequest
    ) {
        if (!isConfigured() || recentHistory == null || recentHistory.isEmpty()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String safeName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : "bạn";
        String safeExisting = (existingMemoriesSummary != null && !existingMemoriesSummary.isBlank())
                ? existingMemoriesSummary.trim()
                : "(Chưa có)";

        StringBuilder histSb = new StringBuilder();
        int start = Math.max(0, recentHistory.size() - 8);
        for (int i = start; i < recentHistory.size(); i++) {
            Map<String, String> turn = recentHistory.get(i);
            String t = turn.getOrDefault("text", "").trim();
            if (t.isBlank()) continue;
            String roleLabel = "model".equalsIgnoreCase(turn.getOrDefault("role", "user")) ? "AI" : safeName;
            histSb.append(roleLabel).append(": ").append(t).append("\n");
        }
        String sys = "Bạn là bộ trích xuất dữ liệu trí nhớ từ hội thoại tiếng Việt. "
                + "Hãy trích chính xác thông tin mà người dùng muốn lưu vào Trí nhớ riêng dựa trên lịch sử hội thoại và trả về DUY NHẤT JSON hợp lệ dạng: "
                + "{\"category\":\"...\",\"question\":\"...\",\"answer\":\"...\"}.\n"
                + "Quy tắc:\n"
                + "- Nếu là danh sách các sản phẩm/mặt hàng người dùng đang bán: category = \"Danh mục sản phẩm\", question = \"Danh sách sản phẩm đang bán\", "
                + "answer = liệt kê đầy đủ các sản phẩm (gộp cả sản phẩm cũ trong TRÍ NHỚ HIỆN CÓ nếu người dùng bổ sung thêm).\n"
                + "- Nếu là giá hoặc thông số chi tiết 1 sản phẩm <Tên>: category = \"Danh mục sản phẩm\", question = \"<Tên> — giá & thông tin\", answer = thông tin chi tiết.\n"
                + "- Nếu là thông tin cá nhân/vai trò: category = \"Hồ sơ cá nhân\". Khác thì \"Kiến thức đã dạy\".\n"
                + "- Chỉ trả JSON thuần, không markdown.";

        String prompt = "=== TRÍ NHỚ HIỆN CÓ ===\n" + safeExisting
                + "\n\n=== LỊCH SỬ HỘI THOẠI GẦN ĐÂY ===\n" + histSb
                + "\n=== LỆNH LƯU CỦA NGƯỜI DÙNG ===\n" + (userRequest != null ? userRequest.trim() : "Lưu vào trí nhớ");

        return CompletableFuture.supplyAsync(() -> {
            String raw = callGeminiText(sys, List.of(Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))), 0.1, 450, 12, false);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            try {
                int s = raw.indexOf('{');
                int e = raw.lastIndexOf('}');
                if (s == -1 || e <= s) return Optional.empty();
                JsonNode node = objectMapper.readTree(raw.substring(s, e + 1));
                String cat = node.path("category").asText("Kiến thức đã dạy").trim();
                String q = node.path("question").asText("").trim();
                String a = node.path("answer").asText("").trim();
                if (q.isBlank() || a.isBlank()) return Optional.empty();
                return Optional.of(new ExtractedMemoryDraft(cat, q, a));
            } catch (Exception ex) {
                return Optional.empty();
            }
        });
    }

    public static List<String> extractProductItemsFromCatalogText(String catalogText) {
        if (catalogText == null || catalogText.isBlank()) {
            return List.of();
        }
        String normalizedRaw = catalogText.replace("**", "").trim();
        java.util.LinkedHashMap<String, String> itemsByKey = new java.util.LinkedHashMap<>();

        String[] rawLines = normalizedRaw.split("\\r?\\n");
        for (String rawLine : rawLines) {
            String line = rawLine.replaceFirst("^[\\s•\\-*\\d.)]+", "").trim();
            if (line.isBlank()) continue;

            int colonIdx = line.indexOf(':');
            if (colonIdx > 0 && colonIdx < line.length() - 1) {
                String prefixNorm = VietnameseSemanticScorer.normalizeVietnamese(line.substring(0, colonIdx));
                if (prefixNorm.contains("danh sach")
                        || prefixNorm.contains("san pham")
                        || prefixNorm.contains("dong may")
                        || prefixNorm.contains("dong dien thoai")
                        || prefixNorm.contains("ben minh")
                        || prefixNorm.contains("ben toi")
                        || prefixNorm.contains("toi ban")
                        || prefixNorm.contains("shop")
                        || prefixNorm.contains("hien co")
                        || prefixNorm.contains("dang ban")
                        || prefixNorm.contains("kinh doanh")
                        || prefixNorm.contains("bao gom")
                        || prefixNorm.contains("gom")) {
                    line = line.substring(colonIdx + 1).trim();
                }
            }

            line = line.replaceFirst("^(?iu)(?:hiện\\s+)?(?:bên\\s+(?:mình|tôi|em)|tôi|mình|shop)\\s+(?:đang\\s+)?(?:bán|có|kinh\\s+doanh|cung\\s+cấp)\\s*(?:\\d+\\s+(?:dòng|sản\\s+phẩm|mẫu|máy)\\s*)?", "").trim();
            if (line.isBlank()) continue;

            String[] parts = line.split("\\s*(?:,|;|\\||•|\\bvà\\b|\\b&\\b)\\s*");
            for (String part : parts) {
                String cleaned = part.trim()
                        .replaceFirst("(?iu)\\s+(?:-|–|:)\\s+.*$", "")
                        .replaceAll("\\s*\\([^)]*\\)$", "")
                        .replaceAll("^[\\s\"'*•\\-]+|[\\s\"'*.,;!?]+$", "")
                        .trim();
                if (cleaned.length() < 2 || cleaned.length() > 48) continue;
                String normPart = VietnameseSemanticScorer.normalizeVietnamese(cleaned);
                if (normPart.isBlank()
                        || normPart.matches("\\d+")
                        || normPart.equals("vv")
                        || normPart.equals("v v")
                        || normPart.equals("san pham")
                        || normPart.equals("dien thoai")
                        || normPart.equals("cac dong may")
                        || normPart.equals("hien co")
                        || normPart.equals("dang ban")) {
                    continue;
                }
                String compactKey = normPart.replaceAll("\\s+", "");
                itemsByKey.putIfAbsent(compactKey, cleaned);
            }
        }
        return new ArrayList<>(itemsByKey.values());
    }

    static boolean productMatchesCatalogItem(String productSubject, String catalogItem) {
        if (productSubject == null || productSubject.isBlank() || catalogItem == null || catalogItem.isBlank()) {
            return false;
        }
        String subjNorm = VietnameseSemanticScorer.normalizeVietnamese(productSubject);
        String itemNorm = VietnameseSemanticScorer.normalizeVietnamese(catalogItem);
        if (subjNorm.isBlank() || itemNorm.isBlank()) return false;
        String subjCompact = subjNorm.replaceAll("\\s+", "");
        String itemCompact = itemNorm.replaceAll("\\s+", "");
        if (subjCompact.equals(itemCompact)
                || subjCompact.contains(itemCompact)
                || itemCompact.contains(subjCompact)) {
            return true;
        }
        return matchesProductSubjectTokens(productSubject, catalogItem);
    }

    private static List<ContextualSuggestionOption> tryBuildCatalogSuggestions(
            List<OrgKnowledgeInheritanceService.ScoredMemory> relevantMemories,
            String latestClean,
            String normLatest,
            List<String> recentConversationLines,
            String productSubject,
            boolean isAvailability,
            boolean isPrice,
            java.util.Set<String> latestConcepts,
            String pronoun,
            String capPronoun,
            String tail,
            boolean politeAnhChi,
            boolean isGroup,
            String otherRef,
            String daPrefix,
            String targetRef
    ) {
        if (relevantMemories == null || relevantMemories.isEmpty()) {
            return List.of();
        }
        boolean hasCatalogMemory = relevantMemories.stream()
                .anyMatch(sm -> sm != null && OrgKnowledgeInheritanceService.isProductCatalogMemory(sm.memory()));
        if (!hasCatalogMemory) {
            return List.of();
        }
        boolean shoppingInquiry = SecureAiRagEngine.isProductOrShoppingInquiry(latestClean, recentConversationLines)
                || !productSubject.isBlank()
                || isAvailability
                || isPrice
                || latestConcepts.contains("c_stock")
                || latestConcepts.contains("c_laptop_consult");
        if (!shoppingInquiry) {
            return List.of();
        }

        java.util.LinkedHashMap<String, String> allItemsMap = new java.util.LinkedHashMap<>();
        String directSpecMatch = "";
        for (var sm : relevantMemories) {
            if (sm == null || sm.memory() == null) continue;
            var mem = sm.memory();
            String q = mem.getCanonicalQuestion() != null ? mem.getCanonicalQuestion() : "";
            String a = mem.getVerifiedAnswer() != null ? mem.getVerifiedAnswer().trim() : "";
            if (a.isBlank()) continue;
            if (OrgKnowledgeInheritanceService.isProductCatalogMemory(mem)) {
                List<String> items = extractProductItemsFromCatalogText(a);
                if (items.isEmpty() && !q.isBlank()) {
                    items = extractProductItemsFromCatalogText(q);
                }
                for (String item : items) {
                    String k = VietnameseSemanticScorer.normalizeVietnamese(item).replaceAll("\\s+", "");
                    if (!k.isBlank()) allItemsMap.putIfAbsent(k, item);
                }
            }
            if (!productSubject.isBlank() && directSpecMatch.isBlank()
                    && matchesProductSubjectTokens(productSubject, q + " " + a)
                    && containsRealSpecOrPriceFact(a)) {
                directSpecMatch = a;
            }
        }
        List<String> catalogItems = new ArrayList<>(allItemsMap.values());
        if (catalogItems.isEmpty()) {
            return List.of();
        }

        String catalogSrc = "Danh mục sản phẩm của bạn";
        String allItemsStr = String.join(", ", catalogItems);

        String cleanSpecificSubject = productSubject != null ? productSubject.trim() : "";
        String normSubj = VietnameseSemanticScorer.normalizeVietnamese(cleanSpecificSubject);
        if (java.util.Set.of("dien thoai", "dien thoai nao", "may nao", "san pham nao", "mau nao", "dong nao", "laptop", "may tinh", "dien thoai gi", "may gi", "loai nao")
                .contains(normSubj)
                || normSubj.endsWith(" nao")
                || normSubj.endsWith(" gi")) {
            cleanSpecificSubject = "";
        }

        List<ContextualSuggestionOption> out = new ArrayList<>();
        if (!cleanSpecificSubject.isBlank()) {
            String matchedItem = null;
            List<String> otherItems = new ArrayList<>();
            for (String item : catalogItems) {
                if (matchedItem == null && productMatchesCatalogItem(cleanSpecificSubject, item)) {
                    matchedItem = item;
                } else {
                    otherItems.add(item);
                }
            }
            if (matchedItem != null || !directSpecMatch.isBlank()) {
                String label = matchedItem != null ? matchedItem : cleanSpecificSubject;
                if (!directSpecMatch.isBlank()) {
                    addDistinct(out, styleKnowledgeAnswerForChat(directSpecMatch, pronoun, tail, politeAnhChi, isGroup), catalogSrc);
                } else {
                    addDistinct(out, daPrefix + "hiện mẫu " + label + " bên " + pronoun + " đang có sẵn hàng" + tail
                            + ". " + capFirst(targetRef) + " quan tâm bản cấu hình hay mức giá như thế nào để " + pronoun + " tư vấn chi tiết" + tail + "?", catalogSrc);
                }
                if (!otherItems.isEmpty()) {
                    addDistinct(out, "Ngoài " + label + ", bên " + pronoun + " còn có sẵn " + String.join(", ", otherItems)
                            + " nếu " + targetRef + " muốn so sánh thêm trước khi chọn" + tail + ".", catalogSrc);
                }
                addDistinct(out, buildQuickSalesClosing(normLatest, otherRef, pronoun, tail, politeAnhChi, isGroup), catalogSrc);
                return out;
            }
            // Sản phẩm khách hỏi KHÔNG nằm trong danh sách hiện có -> gợi ý từ danh sách hiện có
            addDistinct(out, daPrefix + "hiện " + cleanSpecificSubject + " bên " + pronoun + " chưa kinh doanh rồi" + tail
                    + ". Hiện bên " + pronoun + " đang có sẵn các dòng: " + allItemsStr + ", " + targetRef + " xem thử có ưng mẫu nào không" + tail + "?", catalogSrc);
            addDistinct(out, daPrefix + targetRef + " chia sẻ thêm nhu cầu hoặc tầm giá mong muốn để " + pronoun
                    + " gợi ý mẫu phù hợp nhất trong nhóm " + allItemsStr + tail + ".", catalogSrc);
            addDistinct(out, capPronoun + " có thể gửi nhanh thông số và giá của " + allItemsStr + " để " + targetRef + " tham khảo nha" + (politeAnhChi ? " ạ" : "") + ".", catalogSrc);
            return out;
        }

        // Khách hỏi chung bán sản phẩm gì / có máy nào / cần tư vấn
        addDistinct(out, daPrefix + "hiện bên " + pronoun + " đang có các sản phẩm: " + allItemsStr + tail
                + ". " + capFirst(targetRef) + " đang quan tâm mẫu nào để " + pronoun + " tư vấn chi tiết" + tail + "?", catalogSrc);
        addDistinct(out, daPrefix + targetRef + " đang ưu tiên tầm giá hoặc nhu cầu nào (pin, camera, hiệu năng) để "
                + pronoun + " gợi ý mẫu hợp nhất trong danh sách " + allItemsStr + tail + "?", catalogSrc);
        addDistinct(out, capPronoun + " có thể gửi nhanh thông số nổi bật và báo giá của " + allItemsStr + " cho " + targetRef + " chọn nhé" + (politeAnhChi ? " ạ" : "") + ".", catalogSrc);
        return out;
    }

    private static final java.util.regex.Pattern AVAILABILITY_PATTERN = java.util.regex.Pattern.compile(
            "(?:^|\\s)(?:co|con)(?:\\s+(?:ban|san|hang|may|mau|loai|chiec|con))?\\s+[a-z0-9]+(?:\\s+[a-z0-9]+){0,4}\\s+(?:kh|ko|k|khong|chua|hok|hong|hk|kg|hem)(?:\\s|$)"
    );
    private static final java.util.regex.Pattern PRICE_PATTERN = java.util.regex.Pattern.compile(
            "(?:^|\\s)(?:bao nhieu|bnhieu|bnh|bn|nhiu|may tien|bao gia|gia sao|gia the nao|gia ca|gia ban)(?:\\s|$)"
    );
    private static final java.util.regex.Pattern QUESTION_TOKEN_PATTERN = java.util.regex.Pattern.compile(
            "(?:^|\\s)(?:kh|ko|khong|chua|chx|hok|hong|hk|kg|hem|sao|the nao|ntn|o dau|khi nao|bao gio|may gio|bao nhieu|bnhieu|bnh|bn|nhiu|tai sao|vi sao|loai nao|mau nao|phien ban nao)(?:\\s|$)"
    );
    private static final java.util.regex.Pattern PRODUCT_AVAIL_EXTRACT = java.util.regex.Pattern.compile(
            "(?iu)^(?:.*?\\b)?(?:có\\s+bán|có\\s+hàng|có\\s+sẵn|còn\\s+hàng|còn\\s+máy|có|còn)\\s+(.+?)(?:\\s+(?:kh|ko|k|không|khong|chưa|chua|hok|hông|hong|hk|kg|hem|vậy|vay|thế|the|ạ|a|nhé|nhe|nha|b|bạn|shop|ad|ơi|oi))*\\s*\\??$"
    );
    private static final java.util.regex.Pattern PRODUCT_PRICE_EXTRACT = java.util.regex.Pattern.compile(
            "(?iu)^(?:.*?\\b(?:giá|báo\\s+giá)\\s+)?(.+?)\\s+(?:giá\\s+)?(?:bao\\s+nhiêu(?:\\s+tiền)?|bnhieu|bnh|bn|nhiêu|nhiu|mấy\\s+tiền)(?:\\s+(?:vậy|vay|thế|the|ạ|a|nhé|nhe|nha|b|bạn|shop|ad|ơi|oi))*\\s*\\??$"
    );
    private static final java.util.Set<String> NON_PRODUCT_SUBJECTS = java.util.Set.of(
            "no", "nay", "cai nay", "do", "cai do", "gi", "j", "hang", "may", "sp", "san pham",
            "di", "lam", "gui", "xem", "duoc", "dc", "dk", "phai", "bi", "nen", "can", "muon", "biet", "dung", "thay",
            "nha", "nhe", "a", "ha", "luon", "roi", "chua", "dau", "day", "ne", "ngay", "nua", "hon",
            "khong", "ko", "kh", "b", "ban", "anh", "chi", "em", "minh", "toi", "ay", "kia", "voi", "ma"
    );

    static boolean isVietnameseQuestion(String latestClean, String normLatest) {
        if (latestClean != null && latestClean.contains("?")) return true;
        if (normLatest == null || normLatest.isBlank()) return false;
        if (QUESTION_TOKEN_PATTERN.matcher(normLatest).find()) return true;
        return normLatest.endsWith(" k") || normLatest.endsWith(" j") || normLatest.endsWith(" ha");
    }

    static boolean isAvailabilityInquiry(String normLatest) {
        if (normLatest == null || normLatest.isBlank()) return false;
        if (normLatest.contains("con hang") || normLatest.contains("co ban ") || normLatest.contains("co san ")) {
            return true;
        }
        return AVAILABILITY_PATTERN.matcher(normLatest).find();
    }

    static boolean isPriceInquiry(String normLatest) {
        if (normLatest == null || normLatest.isBlank()) return false;
        return PRICE_PATTERN.matcher(normLatest).find();
    }

    static boolean isLeadInQuestion(String normLatest) {
        if (normLatest == null || normLatest.isBlank()) return false;
        return normLatest.contains("hoi chut")
                || normLatest.contains("hoi xiu")
                || normLatest.contains("cho hoi")
                || normLatest.contains("cho minh hoi")
                || normLatest.contains("cho em hoi")
                || normLatest.contains("cho toi hoi")
                || normLatest.contains("nho tu van");
    }

    static String extractProductSubject(String latestClean) {
        if (latestClean == null || latestClean.isBlank()) return "";
        String compact = latestClean.replaceAll("\\s+", " ").trim();
        String normCompact = VietnameseSemanticScorer.normalizeVietnamese(compact);
        if (isSellerResponderCue(normCompact)) return "";
        for (java.util.regex.Pattern pattern : java.util.List.of(PRODUCT_AVAIL_EXTRACT, PRODUCT_PRICE_EXTRACT)) {
            java.util.regex.Matcher m = pattern.matcher(compact);
            if (!m.find()) continue;
            String candidate = m.group(1)
                    .replaceAll("^(?iu)(?:bán|hàng|sẵn|mẫu|con|chiếc|máy|cái)\\s+", "")
                    .replaceAll("[,.;:!?\"]+$", "")
                    .trim();
            if (candidate.isBlank() || candidate.length() > 40) continue;
            if (candidate.split("\\s+").length > 5 || candidate.contains("%")) continue;
            String normCand = VietnameseSemanticScorer.normalizeVietnamese(candidate);
            if (normCand.isBlank() || NON_PRODUCT_SUBJECTS.contains(normCand)) continue;
            String firstTok = normCand.split("\\s+")[0];
            if (java.util.Set.of("di", "lam", "gui", "xem", "duoc", "dc", "dk", "bi", "nen", "can", "muon", "biet", "thay", "moi").contains(firstTok)) {
                continue;
            }
            return candidate;
        }
        return "";
    }

    private static String capFirst(String text) {
        if (text == null || text.isBlank()) return "";
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    static boolean inferCallerIsAsker(
            String conversationType,
            String memberRole,
            List<String> recentConversationLines,
            boolean lastSpeakerIsMe,
            String latestMessageText
    ) {
        String convType = conversationType == null ? "DM" : conversationType.trim().toUpperCase(Locale.ROOT);
        if ("GROUP".equals(convType)) return false;
        String role = memberRole == null ? "USER" : memberRole.trim().toUpperCase(Locale.ROOT);
        boolean isSupport = "SUPPORT".equals(convType);
        boolean isStaffOrAdmin = "STAFF".equals(role) || "ADMIN".equals(role);
        if (isSupport && isStaffOrAdmin) return false;

        int myAsker = 0;
        int mySeller = 0;
        int otherAsker = 0;
        int otherSeller = 0;

        if (recentConversationLines != null && !recentConversationLines.isEmpty()) {
            int start = Math.max(0, recentConversationLines.size() - 12);
            for (int i = start; i < recentConversationLines.size(); i++) {
                String raw = recentConversationLines.get(i);
                if (raw == null || raw.isBlank()) continue;
                boolean mine = raw.startsWith("[BẠN");
                String body = raw.replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                String norm = VietnameseSemanticScorer.normalizeVietnamese(body);
                if (isBuyerAskerCue(body, norm)) {
                    if (mine) myAsker += 2; else otherAsker += 2;
                }
                if (isSellerResponderCue(norm)) {
                    if (mine) mySeller += 2; else otherSeller += 2;
                }
            }
        } else if (latestMessageText != null && !latestMessageText.isBlank()) {
            String norm = VietnameseSemanticScorer.normalizeVietnamese(latestMessageText);
            if (isBuyerAskerCue(latestMessageText, norm)) {
                if (lastSpeakerIsMe) myAsker += 2; else otherAsker += 2;
            }
            if (isSellerResponderCue(norm)) {
                if (lastSpeakerIsMe) mySeller += 2; else otherSeller += 2;
            }
        }

        if (isSupport) {
            // Trong kênh SUPPORT: nếu phía đối diện rõ ràng đang hỏi như khách (vd unit test truyền câu hỏi khách), giữ false
            if (otherAsker > 0 && otherSeller == 0 && myAsker == 0) {
                return false;
            }
            return true;
        }
        return (myAsker + otherSeller) > (mySeller + otherAsker);
    }

    private static boolean isBuyerAskerCue(String raw, String norm) {
        if (norm == null || norm.isBlank()) return false;
        return isLeadInQuestion(norm)
                || isAvailabilityInquiry(norm)
                || isPriceInquiry(norm)
                || norm.contains("ben b co")
                || norm.contains("ben ban co")
                || norm.contains("shop co")
                || norm.contains("co ban")
                || norm.contains("cho minh xin gia")
                || norm.contains("cho em xin gia")
                || norm.contains("check giup")
                || norm.contains("kiem tra giup")
                || norm.contains("can ho tro")
                || norm.contains("nho kiem tra")
                || norm.contains("tu van giup")
                || norm.contains("muon mua")
                || norm.contains("dat mua")
                || (raw != null && raw.contains("?") && (norm.contains("shop") || norm.contains("ben b") || norm.contains("mua") || norm.contains("gia")));
    }

    private static boolean isSellerResponderCue(String norm) {
        if (norm == null || norm.isBlank()) return false;
        return norm.startsWith("da ")
                || norm.contains("ben em")
                || norm.contains("ben minh dang")
                || norm.contains("de em kiem tra")
                || norm.contains("de minh kiem tra")
                || norm.contains("kiem tra ton kho")
                || norm.contains("bao lai anh chi")
                || norm.contains("bao lai ban")
                || norm.contains("giu may")
                || norm.contains("giao hoa toc")
                || norm.contains("nguyen seal")
                || norm.contains("tai kho")
                || norm.contains("em gui bao gia")
                || norm.contains("anh chi dat")
                || norm.contains("anh chi dang tim")
                || norm.contains("anh chi can")
                || norm.contains("anh chi gui giup")
                || norm.contains("ho tro kiem tra")
                || norm.contains("da tiep nhan")
                || norm.contains("da ghi nhan")
                || norm.contains("kiem tra ngoai quan")
                || norm.contains("check serial hang");
    }

    static String extractProductSubjectFromContext(String latestClean, List<String> recentConversationLines) {
        String direct = extractProductSubject(latestClean);
        if (!direct.isBlank()) return direct;
        if (recentConversationLines == null) return "";
        for (int i = recentConversationLines.size() - 1; i >= Math.max(0, recentConversationLines.size() - 25); i--) {
            String line = recentConversationLines.get(i);
            if (line == null || line.isBlank()) continue;
            String body = line.replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
            String found = extractProductSubject(body);
            if (!found.isBlank()) return found;
        }
        return "";
    }

    private static void buildAskerSideSuggestions(
            List<ContextualSuggestionOption> out,
            String normLatest,
            String latestClean,
            String subjectOrDefault,
            String productSubject,
            String pronoun,
            boolean isSupport,
            String roleSrc,
            String flowSrc
    ) {
        String sellerRef = isSupport ? "bên mình" : "bạn";
        String askEnd = isSupport ? " nhé ạ." : " nhé.";
        String politeEnd = isSupport ? " ạ." : " nhé.";
        String buyerPronoun = (isSupport && "tôi".equals(pronoun)) ? "tôi" : "mình";
        String capBuyer = capFirst(buyerPronoun);

        if (normLatest.contains("chao") || normLatest.contains("hello") || normLatest.equals("hi")) {
            addDistinct(out, "Chào " + sellerRef + ", " + buyerPronoun + " cần nhờ kiểm tra một sản phẩm" + politeEnd, roleSrc);
            addDistinct(out, "Chào " + sellerRef + ", hiện " + buyerPronoun + " đang có thắc mắc muốn nhờ tư vấn" + politeEnd, flowSrc);
            return;
        }
        if (normLatest.contains("cam on") || normLatest.contains("thanks") || normLatest.contains("thank you")) {
            addDistinct(out, "Cảm ơn " + sellerRef + " đã hỗ trợ nhanh" + politeEnd, roleSrc);
            addDistinct(out, "Có thông tin mới " + sellerRef + " nhắn giúp " + buyerPronoun + askEnd, flowSrc);
            return;
        }
        if (normLatest.contains("dang kiem tra") || normLatest.contains("de em kiem tra") || normLatest.contains("de minh kiem tra")
                || normLatest.contains("bao lai") || normLatest.contains("cho em") || normLatest.contains("cho minh") || normLatest.contains("it phut")) {
            addDistinct(out, "Ok cảm ơn " + sellerRef + ", khi nào kiểm tra " + subjectOrDefault + " xong báo giúp " + buyerPronoun + askEnd, flowSrc);
            addDistinct(out, "Nếu còn " + subjectOrDefault + " thì cho " + buyerPronoun + " xin luôn giá và ưu đãi hiện tại" + politeEnd, flowSrc);
            addDistinct(out, capBuyer + " ưu tiên bản chính hãng còn nguyên seal, có gì " + sellerRef + " nhắn " + buyerPronoun + " sớm" + politeEnd, roleSrc);
            return;
        }
        if (normLatest.contains("cau hinh") || normLatest.contains("mau sac") || normLatest.contains("phien ban") || isVietnameseQuestion(latestClean, normLatest)) {
            addDistinct(out, capBuyer + " đang tìm " + subjectOrDefault + " bản tiêu chuẩn giá tốt, " + sellerRef + " gửi giúp các lựa chọn hiện có" + politeEnd, flowSrc);
            addDistinct(out, sellerRef.substring(0, 1).toUpperCase(Locale.ROOT) + sellerRef.substring(1) + " báo giúp " + buyerPronoun + " giá từng phiên bản của " + subjectOrDefault + " để " + buyerPronoun + " chọn" + askEnd, flowSrc);
            addDistinct(out, capBuyer + " dùng nhu cầu cơ bản, " + sellerRef + " tư vấn giúp bản phù hợp nhất" + politeEnd, roleSrc);
            return;
        }
        if (normLatest.contains("con hang") || normLatest.contains("nguyen seal") || normLatest.contains("giu may")) {
            addDistinct(out, "Vậy cho " + buyerPronoun + " xin giá chi tiết và ưu đãi hiện tại của " + subjectOrDefault + askEnd, flowSrc);
            addDistinct(out, "Bên mình có hỗ trợ giao hỏa tốc hoặc ship COD kiểm tra máy trước không" + (isSupport ? " ạ?" : "?"), flowSrc);
            addDistinct(out, "Cho " + buyerPronoun + " giữ 1 máy " + subjectOrDefault + " nhé, " + buyerPronoun + " cần gửi thông tin gì tiếp theo" + (isSupport ? " ạ?" : "?"), roleSrc);
            return;
        }
        if (!productSubject.isBlank()) {
            addDistinct(out, "Cảm ơn " + sellerRef + ", " + buyerPronoun + " xem thông tin " + productSubject + " rồi phản hồi lại" + askEnd, flowSrc);
            addDistinct(out, "Cho " + buyerPronoun + " hỏi thêm về giá và chính sách bảo hành của " + productSubject + askEnd, flowSrc);
            addDistinct(out, "Nếu cần thêm thông tin gì " + buyerPronoun + " nhắn " + sellerRef + askEnd, roleSrc);
        } else {
            addDistinct(out, capBuyer + " đã rõ thông tin" + politeEnd + " Cảm ơn " + sellerRef + " đã phản hồi!", roleSrc);
            addDistinct(out, "Nhờ " + sellerRef + " tiếp tục theo dõi và cập nhật giúp " + buyerPronoun + askEnd, flowSrc);
        }
    }

    private static String buildTopicSnippet(String latestClean) {
        if (latestClean == null || latestClean.isBlank()) return "nội dung vừa rồi";
        String compact = latestClean.replaceAll("\\s+", " ").trim();
        if (compact.length() <= 46) return compact;
        return compact.substring(0, 43).trim() + "...";
    }
}
