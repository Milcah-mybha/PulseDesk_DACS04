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
}
