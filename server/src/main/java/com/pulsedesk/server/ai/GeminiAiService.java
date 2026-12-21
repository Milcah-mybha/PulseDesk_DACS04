package com.pulsedesk.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.model.KnowledgeBaseDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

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

    @Value("${pulsedesk.ai.gemini.api-key:}")
    private String apiKey;

    @Value("${pulsedesk.ai.gemini.model:gemini-3.5-flash-lite}")
    private String modelName;

    @Value("${pulsedesk.ai.gemini.embedding-model:gemini-embedding-001}")
    private String embeddingModelName;

    @Value("${pulsedesk.ai.gemini.temperature:0.2}")
    private double temperature;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public record DistilledQa(String question, String answer, String category, List<String> tags) {}
    public record ContextualSuggestionOption(String text, String sourceLabel, double confidence) {}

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
        if (!isConfigured()) {
            return CompletableFuture.completedFuture(
                    fallbackInChatAssistant(userInstruction, conversationTitle, recentConversationLines, officialDocs, inheritedMemories)
            );
        }

        return CompletableFuture.supplyAsync(() -> {
            StringBuilder context = new StringBuilder();
            context.append("=== CUỘC HỘI THOẠI: ")
                    .append(conversationTitle != null && !conversationTitle.isBlank() ? conversationTitle.trim() : "Đoạn chat")
                    .append(" ===\n");
            if (recentConversationLines != null && !recentConversationLines.isEmpty()) {
                int start = Math.max(0, recentConversationLines.size() - 16);
                for (int i = start; i < recentConversationLines.size(); i++) {
                    String line = recentConversationLines.get(i);
                    if (line != null && !line.isBlank()) {
                        context.append(line.trim()).append("\n");
                    }
                }
            } else {
                context.append("(Chưa có tin nhắn nào trong đoạn chat)\n");
            }
            context.append("\n");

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

            if (inheritedMemories != null && !inheritedMemories.isEmpty()) {
                context.append("=== TẦNG 2: TRÍ NHỚ AI TOÀN TỔ CHỨC ===\n");
                for (int i = 0; i < inheritedMemories.size(); i++) {
                    var item = inheritedMemories.get(i);
                    var mem = item.memory();
                    context.append("[MEM-").append(i + 1).append("] (Khớp ")
                            .append(Math.round(item.score() * 100)).append("% | Nguồn: ")
                            .append(mem.getContributorName()).append(" - ").append(mem.getDepartment()).append(")\n")
                            .append("Hỏi: ").append(mem.getCanonicalQuestion()).append("\n")
                            .append("Đáp: ").append(mem.getVerifiedAnswer()).append("\n\n");
                }
            }

            String systemInstruction = "Bạn là Trợ lý AI tích hợp trực tiếp trong khung chat PulseDesk. "
                    + "Bạn đọc được lịch sử tin nhắn gần nhất của đoạn chat hiện tại, Tài liệu Chính thức (Tầng 1) "
                    + "và Trí nhớ AI Tổ chức (Tầng 2). Hãy trả lời trực tiếp, đúng trọng tâm câu hỏi bằng tiếng Việt ngắn gọn, rõ ràng. "
                    + "Khi người dùng hỏi về nội dung đã trao đổi trong đoạn chat (ví dụ: bao giờ, ngày nào, ai nói gì, đã chốt chưa), "
                    + "hãy ưu tiên trích đúng câu trả lời thực tế từ lịch sử đoạn chat hiện tại; tuyệt đối KHÔNG lặp lại mẫu đầu việc gợi ý, "
                    + "tin nhắn tự động cũ hoặc tài liệu không liên quan. Nếu soạn tin nhắn trả lời, viết tự nhiên để người dùng bấm Chèn/Gửi ngay.";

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

            String userPrompt = context + "=== YÊU CẦU NGƯỜI DÙNG ===\n" + userInstruction;
            contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt))));

            String answer = callGeminiText(systemInstruction, contents, 0.35, 900, 15);
            if (answer != null && !answer.isBlank()) {
                return answer.trim();
            }
            return fallbackInChatAssistant(userInstruction, conversationTitle, recentConversationLines, officialDocs, inheritedMemories);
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
        try {
            String endpoint = GEMINI_API_BASE + modelName + ":generateContent?key=" + apiKey.trim();
            Map<String, Object> requestBody = Map.of(
                    "systemInstruction", Map.of("parts", List.of(Map.of("text", systemInstruction))),
                    "contents", contents,
                    "generationConfig", Map.of("temperature", temp, "maxOutputTokens", maxTokens)
            );
            String jsonPayload = objectMapper.writeValueAsString(requestBody);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode candidates = objectMapper.readTree(response.body()).path("candidates");
                if (candidates.isArray() && !candidates.isEmpty()) {
                    String answer = candidates.get(0).path("content").path("parts").get(0).path("text").asText();
                    log.info("✅ Google Gemini (Model: {}) đã sinh câu trả lời thành công!", modelName);
                    return answer;
                }
            } else {
                log.warn("Lỗi phản hồi từ Gemini API (Status {}): {}", response.statusCode(), response.body());
            }
        } catch (Exception e) {
            log.warn("Gemini API fallback triggered: {}", e.getMessage());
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
            "ve", "nay", "kia", "thi", "cho", "xem", "giup", "noi", "bao", "gio", "khi",
            "may", "ngay", "nhieu", "chua", "roi", "ai", "dau", "sao", "nha", "nhe", "a"
    );

    public static boolean isTranscriptQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String n = VietnameseSemanticScorer.normalizeVietnamese(text);
        return n.contains("doan chat")
                || n.contains("trong chat")
                || n.contains("cuoc tro chuyen")
                || n.contains("hoi thoai")
                || n.contains("vua noi")
                || n.contains("da noi")
                || n.contains("noi gi")
                || n.contains("ai noi")
                || n.contains("ai bao")
                || n.contains("ai gui")
                || n.contains("bao gio")
                || n.contains("khi nao")
                || n.contains("ngay nao")
                || n.contains("ngay bao nhieu")
                || n.contains("may gio")
                || n.contains("da chot")
                || n.contains("chot chua")
                || n.contains("da tra loi")
                || n.contains("tra loi gi")
                || n.contains("co nhac")
                || n.contains("nhac den")
                || n.contains("nhac toi");
    }

    private static String parseLineSender(String line) {
        if (line == null) return "";
        String trimmed = line.trim();
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf("]:");
            if (close > 1) return trimmed.substring(1, close).trim();
        }
        return "";
    }

    private static String parseLineBody(String line) {
        if (line == null) return "";
        return line.trim().replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
    }

    private static java.util.Set<String> extractContentTokens(String text) {
        String norm = VietnameseSemanticScorer.normalizeVietnamese(text == null ? "" : text);
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String tok : norm.split("[^a-z0-9]+")) {
            if (tok.length() >= 2 && !TRANSCRIPT_STOP_WORDS.contains(tok)) {
                out.add(tok);
            }
        }
        return out;
    }

    private String answerFromTranscript(String userInstruction, List<String> lines) {
        List<String> cleanLines = lines.stream()
                .filter(l -> l != null && !l.isBlank())
                .filter(l -> !OrgKnowledgeInheritanceService.isAiBoilerplateText(parseLineBody(l)))
                .toList();
        if (cleanLines.isEmpty()) {
            return "Đoạn chat hiện chưa có nội dung trao đổi phù hợp để trả lời câu hỏi này.";
        }

        java.util.Set<String> qTokens = extractContentTokens(userInstruction);
        int bestIdx = -1;
        int bestHits = 0;
        for (int i = cleanLines.size() - 1; i >= 0; i--) {
            String body = parseLineBody(cleanLines.get(i));
            if (body.length() < 3) continue;
            java.util.Set<String> lTokens = extractContentTokens(body);
            int hits = 0;
            for (String t : qTokens) {
                if (lTokens.contains(t)) hits++;
            }
            if (hits > bestHits) {
                bestHits = hits;
                bestIdx = i;
            }
        }

        if (bestIdx < 0 || bestHits == 0) {
            return "Mình chưa thấy đoạn chat nhắc trực tiếp tới nội dung \"" + userInstruction.trim() + "\".";
        }

        String matchedLine = cleanLines.get(bestIdx);
        String matchedSender = parseLineSender(matchedLine);
        String matchedBody = parseLineBody(matchedLine);
        String matchedNorm = VietnameseSemanticScorer.normalizeVietnamese(matchedBody);
        boolean matchedIsQuestion = matchedBody.contains("?")
                || matchedNorm.contains("bao nhieu")
                || matchedNorm.contains("bao gio")
                || matchedNorm.contains("khi nao")
                || matchedNorm.contains("ngay nao")
                || matchedNorm.contains("may gio");

        if (matchedIsQuestion) {
            for (int j = bestIdx + 1; j < cleanLines.size(); j++) {
                String nextLine = cleanLines.get(j);
                String nextSender = parseLineSender(nextLine);
                String nextBody = parseLineBody(nextLine);
                if (nextBody.isBlank()) continue;
                boolean differentSender = matchedSender.isBlank() || nextSender.isBlank()
                        || !matchedSender.equalsIgnoreCase(nextSender);
                if (differentSender) {
                    String who = nextSender.isBlank() ? "Người trả lời" : nextSender;
                    String asker = matchedSender.isBlank() ? "người hỏi" : matchedSender;
                    return "Theo đoạn chat gần đây:\n"
                            + "• " + who + " trả lời: \"" + nextBody + "\"\n"
                            + "• (Trả lời cho câu hỏi của " + asker + ": \"" + matchedBody + "\")";
                }
            }
        }

        String speaker = matchedSender.isBlank() ? "Trong đoạn chat" : matchedSender;
        return "Theo đoạn chat gần đây:\n• " + speaker + " nói: \"" + matchedBody + "\"";
    }

    private String fallbackInChatAssistant(
            String userInstruction,
            String conversationTitle,
            List<String> recentConversationLines,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories
    ) {
        String norm = VietnameseSemanticScorer.normalizeVietnamese(userInstruction != null ? userInstruction : "");
        List<String> lines = recentConversationLines != null
                ? recentConversationLines.stream().filter(l -> l != null && !l.isBlank()).toList()
                : List.of();
        String latestLine = lines.isEmpty() ? "" : lines.get(lines.size() - 1);

        if (norm.contains("tom tat") || norm.contains("summary") || norm.contains("tong hop")) {
            if (lines.isEmpty()) {
                return "Đoạn chat hiện chưa có tin nhắn nào để tóm tắt.";
            }
            StringBuilder sb = new StringBuilder("Tóm tắt cuộc hội thoại");
            if (conversationTitle != null && !conversationTitle.isBlank()) {
                sb.append(" \"").append(conversationTitle.trim()).append("\"");
            }
            sb.append(" (").append(lines.size()).append(" tin nhắn gần nhất):\n");
            int start = Math.max(0, lines.size() - 5);
            for (int i = start; i < lines.size(); i++) {
                String l = lines.get(i).trim();
                sb.append("• ").append(l.length() > 140 ? l.substring(0, 137) + "..." : l).append("\n");
            }
            return sb.toString().trim();
        }

        if (norm.contains("dau viec") || norm.contains("todo") || norm.contains("action")
                || norm.contains("nhiem vu") || norm.contains("viec can lam")) {
            StringBuilder sb = new StringBuilder("Các đầu việc gợi ý từ đoạn chat:\n");
            if (lines.isEmpty()) {
                sb.append("• Chưa có tin nhắn gần đây — hãy bổ sung thêm ngữ cảnh để AI rút trích đầu việc.");
                return sb.toString();
            }
            List<String> picked = new ArrayList<>();
            for (int i = lines.size() - 1; i >= 0 && picked.size() < 3; i--) {
                String l = lines.get(i).trim();
                if (OrgKnowledgeInheritanceService.isAiBoilerplateText(parseLineBody(l))) {
                    continue;
                }
                String ln = VietnameseSemanticScorer.normalizeVietnamese(l);
                if (l.contains("?") || ln.contains("can ") || ln.contains("nho ")
                        || ln.contains("gui ") || ln.contains("kiem tra") || ln.contains("xu ly")) {
                    picked.add(l);
                }
            }
            if (picked.isEmpty()) {
                for (int i = lines.size() - 1; i >= 0; i--) {
                    String l = lines.get(i).trim();
                    if (!OrgKnowledgeInheritanceService.isAiBoilerplateText(parseLineBody(l))) {
                        picked.add(l);
                        break;
                    }
                }
            }
            if (picked.isEmpty()) {
                picked.add(latestLine);
            }
            for (String p : picked) {
                sb.append("• Theo dõi / phản hồi: ").append(p.length() > 120 ? p.substring(0, 117) + "..." : p).append("\n");
            }
            sb.append("• Xác nhận lại kết quả xử lý với người trao đổi để lưu Trí nhớ AI chuẩn.");
            return sb.toString().trim();
        }

        if (norm.contains("lich su") || norm.contains("viet lai") || norm.contains("chuan hoa") || norm.contains("rewrite")) {
            String raw = userInstruction != null ? userInstruction.trim() : "";
            String afterColon = raw.contains(":") ? raw.substring(raw.indexOf(':') + 1).trim() : "";
            String base = !afterColon.isBlank() ? afterColon : (!latestLine.isBlank() ? latestLine.replaceFirst("^\\[[^\\]]+]:\\s*", "") : "");
            if (base.isBlank()) {
                return "Dạ em đã tiếp nhận thông tin của anh/chị và sẽ kiểm tra, phản hồi sớm nhất ạ.";
            }
            return "Dạ em cảm ơn anh/chị đã trao đổi. Về nội dung \"" + base
                    + "\", em xin phép kiểm tra kỹ và phản hồi anh/chị ngay trong ít phút tới ạ.";
        }

        if (isTranscriptQuestion(userInstruction)) {
            return answerFromTranscript(userInstruction, lines);
        }

        List<OrgKnowledgeInheritanceService.ScoredMemory> cleanInherited = inheritedMemories != null
                ? inheritedMemories.stream()
                .filter(m -> m != null && m.score() >= 0.45
                        && !OrgKnowledgeInheritanceService.isAiBoilerplateText(m.memory().getVerifiedAnswer()))
                .toList()
                : List.of();
        List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs = officialDocs != null
                ? officialDocs.stream().filter(d -> d != null && d.score() >= 0.40).toList()
                : List.of();
        boolean hasInherited = !cleanInherited.isEmpty();
        boolean hasOfficial = !relevantDocs.isEmpty();
        if (hasInherited || hasOfficial) {
            StringBuilder sb = new StringBuilder();
            if (hasInherited && (!hasOfficial || cleanInherited.get(0).score() >= relevantDocs.get(0).score())) {
                var top = cleanInherited.get(0);
                sb.append(top.memory().getVerifiedAnswer().trim())
                        .append("\n\n(Nguồn: Trí nhớ AI - ")
                        .append(top.memory().getContributorName())
                        .append(", khớp ").append(Math.round(top.score() * 100)).append("%)");
                if (hasOfficial) {
                    sb.append("\n• Tài liệu liên quan: ").append(relevantDocs.get(0).doc().getTitle());
                }
            } else {
                var top = relevantDocs.get(0);
                sb.append(top.doc().getContent().trim())
                        .append("\n\n(Nguồn: Tài liệu chính thức - ")
                        .append(top.doc().getTitle())
                        .append(", khớp ").append(Math.round(top.score() * 100)).append("%)");
            }
            return sb.toString().trim();
        }

        if (!lines.isEmpty()) {
            return answerFromTranscript(userInstruction, lines);
        }
        return "Dạ em sẵn sàng hỗ trợ! Bạn có thể nhờ em tóm tắt đoạn chat, rút trích đầu việc hoặc soạn câu trả lời theo Trí nhớ AI.";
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
                    habitSummary, lastSpeakerIsMe, latestSpeakerName, latestMessageText, relevantDocs, relevantMemories
            ));
        }

        return CompletableFuture.supplyAsync(() -> {
            String convType = conversationType == null ? "DM" : conversationType.trim().toUpperCase(Locale.ROOT);
            String role = memberRole == null ? "CUSTOMER" : memberRole.trim().toUpperCase(Locale.ROOT);
            boolean isSupport = "SUPPORT".equals(convType);
            boolean isGroup = "GROUP".equals(convType);
            boolean isStaffOrAdmin = "STAFF".equals(role) || "ADMIN".equals(role);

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
            } else {
                personaRule = "Bạn đang đóng vai người dùng \"" + (memberDisplayName == null ? "Bạn" : memberDisplayName.trim())
                        + "\" trong đoạn chat 1-1. Hãy giữ đúng xưng hô, giọng điệu tự nhiên và sát diễn biến đang nói tới.";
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
            if (hasMem || hasDocs) {
                prompt.append("=== TRI THỨC LIÊN QUAN ĐÃ XÁC THỰC ===\n");
                if (hasMem) {
                    for (int i = 0; i < relevantMemories.size(); i++) {
                        var sm = relevantMemories.get(i);
                        prompt.append("[MEM-").append(i + 1).append("] (khớp ")
                                .append(Math.round(sm.score() * 100)).append("% | ")
                                .append(sm.memory().getContributorName()).append("): ")
                                .append(sm.memory().getVerifiedAnswer()).append("\n");
                    }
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
            } else {
                prompt.append("=== TRI THỨC LIÊN QUAN ===\nKhông có tài liệu/chính sách nào khớp trực tiếp với chủ đề này. TUYỆT ĐỐI không tự bịa nguồn tài liệu hoặc trích dẫn quy trình hoàn tiền/bảo hành không liên quan.\n\n");
            }

            prompt.append("Hãy tạo 3 phương án tin nhắn trả lời ngắn gọn, khác nhau (từ xác nhận nhanh -> hỏi rõ/trao đổi -> chủ động hành động) để người dùng bấm gửi ngay. ")
                    .append("Chỉ trả về JSON array hợp lệ dạng: [{\"text\":\"...\",\"source\":\"...\"},{\"text\":\"...\",\"source\":\"...\"},{\"text\":\"...\",\"source\":\"...\"}]");

            String systemInstruction = "Bạn là trợ lý gợi ý tin nhắn thông minh của PulseDesk. Luôn nhập vai ĐÚNG người dùng hiện tại, bắt chước tự nhiên thói quen xưng hô/độ dài của họ, bám sát diễn biến cuối cùng của đoạn chat và chỉ trả về JSON array hợp lệ.";
            List<Map<String, Object>> contents = List.of(
                    Map.of("role", "user", "parts", List.of(Map.of("text", prompt.toString())))
            );
            String raw = callGeminiText(systemInstruction, contents, 0.45, 420, 10);
            List<ContextualSuggestionOption> parsed = parseContextualSuggestionsJson(raw, relevantDocs, relevantMemories);
            if (!parsed.isEmpty()) {
                return parsed;
            }
            return fallbackContextualSuggestions(
                    conversationType, conversationTitle, memberRole, memberDisplayName, memberNickname,
                    habitSummary, lastSpeakerIsMe, latestSpeakerName, latestMessageText, relevantDocs, relevantMemories
            );
        });
    }

    private List<ContextualSuggestionOption> parseContextualSuggestionsJson(
            String raw,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs,
            List<OrgKnowledgeInheritanceService.ScoredMemory> relevantMemories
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

    private List<ContextualSuggestionOption> fallbackContextualSuggestions(
            String conversationType,
            String conversationTitle,
            String memberRole,
            String memberDisplayName,
            String memberNickname,
            String habitSummary,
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
        String normHabit = VietnameseSemanticScorer.normalizeVietnamese(habitSummary != null ? habitSummary : "");

        String pronoun = "mình";
        if (normHabit.contains("xung ho: em")) {
            pronoun = "em";
        } else if (normHabit.contains("xung ho: toi")) {
            pronoun = "tôi";
        } else if (normHabit.contains("xung ho: to")) {
            pronoun = "tớ";
        } else if (isSupport && isStaffOrAdmin) {
            pronoun = "em";
        }

        String tail = "";
        if (isSupport && isStaffOrAdmin) {
            tail = " ạ";
        } else if (normHabit.contains("lich su") || normHabit.contains("da/a")) {
            tail = " ạ";
        } else if (normHabit.contains("than thien") || normHabit.contains("nhe/nha") || isGroup || !isSupport) {
            tail = " nhé";
        }

        String capPronoun = pronoun.substring(0, 1).toUpperCase(Locale.ROOT) + pronoun.substring(1);
        String otherRef = (latestSpeakerName != null && !latestSpeakerName.isBlank()) ? latestSpeakerName.trim() : "mọi người";
        String latestClean = latestMessageText == null ? "" : latestMessageText.trim();
        String normLatest = VietnameseSemanticScorer.normalizeVietnamese(latestClean);
        String topicSnippet = buildTopicSnippet(latestClean);

        List<ContextualSuggestionOption> out = new ArrayList<>();
        boolean hasMem = relevantMemories != null && !relevantMemories.isEmpty();
        boolean hasDoc = relevantDocs != null && !relevantDocs.isEmpty();
        if (hasMem) {
            var sm = relevantMemories.get(0);
            String ans = sm.memory().getVerifiedAnswer() != null ? sm.memory().getVerifiedAnswer().trim() : "";
            if (!ans.isBlank()) {
                out.add(new ContextualSuggestionOption(
                        ans,
                        "Trí nhớ AI • " + sm.memory().getContributorName(),
                        Math.round(sm.score() * 1000.0) / 1000.0
                ));
            }
        } else if (hasDoc) {
            var sd = relevantDocs.get(0);
            String content = sd.doc().getContent() != null ? sd.doc().getContent().trim() : "";
            if (content.length() > 220) {
                content = content.substring(0, 217) + "...";
            }
            if (!content.isBlank()) {
                out.add(new ContextualSuggestionOption(
                        content,
                        "Tài liệu • " + sd.doc().getTitle(),
                        Math.round(sd.score() * 1000.0) / 1000.0
                ));
            }
        }

        String roleSrc = "Theo vai trò & thói quen";
        String flowSrc = "Theo diễn biến đoạn chat";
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
            } else {
                addDistinct(out, otherRef + " xem giúp " + pronoun + " tin nhắn trên chưa" + tail + "?", roleSrc);
                addDistinct(out, "Khi nào tiện nhắn lại " + pronoun + " trao đổi tiếp" + tail + ".", flowSrc);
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
        } else if (latestClean.contains("?") || normLatest.contains("khong") || normLatest.contains("chua") || normLatest.contains("the nao") || normLatest.contains("bao gio")) {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, "Đúng rồi ạ, bên mình hỗ trợ giúp " + pronoun + " theo hướng đó nhé.", roleSrc);
                addDistinct(out, capPronoun + " đang kiểm tra lại rồi sẽ xác nhận ngay với bên mình ạ.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ " + pronoun + " đang kiểm tra thông tin về " + topicSnippet + " và sẽ trả lời chính xác ngay ạ.", roleSrc);
                addDistinct(out, "Anh/chị chờ " + pronoun + " ít phút để xác minh lại chi tiết nhé ạ.", flowSrc);
            } else {
                addDistinct(out, "Để " + pronoun + " xem lại rồi chốt câu trả lời cho " + (isGroup ? "cả nhà" : otherRef) + " ngay" + tail + ".", roleSrc);
                addDistinct(out, "Phần " + topicSnippet + " này " + pronoun + " thấy ổn rồi, mọi người có ý kiến khác không?", flowSrc);
                addDistinct(out, "Theo " + pronoun + " thì ưu tiên xử lý gọn trước rồi báo lại" + tail + ".", flowSrc);
            }
        } else {
            if (isSupport && !isStaffOrAdmin) {
                addDistinct(out, capPronoun + " đã rõ thông tin ạ, cảm ơn bên mình đã phản hồi!", roleSrc);
                addDistinct(out, "Nhờ bên mình tiếp tục theo dõi giúp " + pronoun + " nhé ạ.", flowSrc);
            } else if (isSupport) {
                addDistinct(out, "Dạ " + pronoun + " đã tiếp nhận thông tin về " + topicSnippet + " và sẽ hỗ trợ xử lý sớm nhất ạ.", roleSrc);
                addDistinct(out, "Anh/chị cần " + pronoun + " hỗ trợ thêm phần nào nữa không ạ?", flowSrc);
            } else {
                addDistinct(out, "Ok " + (isGroup ? "mọi người" : otherRef) + ", " + pronoun + " nắm được thông tin rồi" + tail + ".", roleSrc);
                addDistinct(out, "Nghe ổn đó, cứ triển khai theo hướng này rồi có gì cập nhật tiếp" + tail + ".", flowSrc);
                addDistinct(out, "Để " + pronoun + " xem kỹ hơn phần " + topicSnippet + " rồi phản hồi lại nha.", flowSrc);
            }
        }

        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private static void addDistinct(List<ContextualSuggestionOption> list, String text, String sourceLabel) {
        if (text == null || text.isBlank() || list.size() >= 3) return;
        String norm = VietnameseSemanticScorer.normalizeVietnamese(text);
        for (ContextualSuggestionOption existing : list) {
            if (VietnameseSemanticScorer.normalizeVietnamese(existing.text()).equals(norm)) return;
        }
        list.add(new ContextualSuggestionOption(text.trim(), sourceLabel, 0.0));
    }

    private static String buildTopicSnippet(String latestClean) {
        if (latestClean == null || latestClean.isBlank()) return "nội dung vừa rồi";
        String compact = latestClean.replaceAll("\\s+", " ").trim();
        if (compact.length() <= 46) return compact;
        return compact.substring(0, 43).trim() + "...";
    }
}
