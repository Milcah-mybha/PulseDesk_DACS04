package com.pulsedesk.server.ai;

import com.pulsedesk.server.model.KnowledgeBaseDocument;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import com.pulsedesk.server.service.DatabaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Động cơ AI RAG Bảo mật Đa nguồn (Hybrid Secure Retrieval-Augmented Generation Engine):
 * 1. Prompt Injection Shield: Phát hiện và ngăn chặn các mẫu câu tấn công Prompt Injection, System Override.
 * 2. Role-Based Access Control: Tách biệt tri thức công khai (Khách hàng) và kinh nghiệm/tài liệu nội bộ (Staff/Admin).
 * 3. Hybrid Knowledge Inheritance: Kết hợp Tài liệu Chính thức + Trí nhớ Tư vấn Toàn Tổ chức + Multi-turn Context.
 * 4. Confidence Routing: AUTO_ANSWERED (>=0.65) | COPILOT_ASSIST (0.38-0.65) | ESCALATED_TO_HUMAN (<0.38).
 * 5. Message Integrity & Non-repudiation: Mã băm SHA-256 + chữ ký số RSA cho mọi phản hồi.
 */
@Service
public class SecureAiRagEngine {

    private static final Logger log = LoggerFactory.getLogger(SecureAiRagEngine.class);

    private static final Pattern PROMPT_INJECTION_PATTERN = Pattern.compile(
            "(?i)(ignore previous instructions|disregard|system override|reveal api key|bypass security|forget all rules|act as an unfiltered|drop database|exec\\s*\\()"
    );

    private static final Pattern HUMAN_HANDOFF_PATTERN = Pattern.compile(
            "(gap nhan vien|nguoi that|tu van vien that|chuyen nhan vien|noi chuyen voi nguoi|ket noi nhan vien)"
    );

    private final DatabaseService databaseService;
    private final RsaKeyManager rsaKeyManager;
    private final GeminiAiService geminiAiService;
    private final OrgKnowledgeInheritanceService orgKnowledgeService;

    public record Citation(
            String title,
            String category,
            String sourceUrl,
            double score,
            String sourceType,
            String contributorName,
            String memoryId
    ) {
        public Citation(String title, String category, String sourceUrl) {
            this(title, category, sourceUrl, 0.90, "OFFICIAL_KB", "", "");
        }
    }

    public record RagResponse(
            String answer,
            List<Citation> citations,
            boolean isSecurityBlocked,
            String warningMessage,
            String sha256Digest,
            String digitalSignature,
            double confidenceScore,
            String routingDecision,
            boolean shouldHandoffToHuman,
            String handoffSummary,
            String queryLogId,
            int inheritedSourceCount
    ) {
        public RagResponse(
                String answer,
                List<Citation> citations,
                boolean isSecurityBlocked,
                String warningMessage,
                String sha256Digest,
                String digitalSignature
        ) {
            this(
                    answer,
                    citations,
                    isSecurityBlocked,
                    warningMessage,
                    sha256Digest,
                    digitalSignature,
                    isSecurityBlocked ? 0.0 : 0.85,
                    isSecurityBlocked ? "SECURITY_BLOCKED" : "AUTO_ANSWERED",
                    false,
                    "",
                    "",
                    0
            );
        }
    }

    public SecureAiRagEngine(
            DatabaseService databaseService,
            RsaKeyManager rsaKeyManager,
            GeminiAiService geminiAiService
    ) {
        this(databaseService, rsaKeyManager, geminiAiService, null);
    }

    @Autowired
    public SecureAiRagEngine(
            DatabaseService databaseService,
            RsaKeyManager rsaKeyManager,
            GeminiAiService geminiAiService,
            OrgKnowledgeInheritanceService orgKnowledgeService
    ) {
        this.databaseService = databaseService;
        this.rsaKeyManager = rsaKeyManager;
        this.geminiAiService = geminiAiService;
        this.orgKnowledgeService = orgKnowledgeService;
    }

    /**
     * Tương thích ngược cho luồng 1 lượt hỏi-đáp đơn giản.
     */
    public RagResponse processSecureRagQuery(String rawUserPrompt, String userRole, String userId) {
        return processSecureRagQuery(rawUserPrompt, userRole, userId, List.of(), "CHATBOT");
    }

    /**
     * Xử lý truy vấn Hybrid AI RAG có kế thừa kinh nghiệm tổ chức, Multi-turn History,
     * Confidence Routing, Prompt Injection Shield và ký số RSA.
     */
    public RagResponse processSecureRagQuery(
            String rawUserPrompt,
            String userRole,
            String userId,
            List<Map<String, String>> chatHistory,
            String mode
    ) {
        // 1. Kiểm tra Prompt Injection
        if (isPotentialPromptInjection(rawUserPrompt)) {
            log.warn("🛡️ Phát hiện dấu hiệu Prompt Injection từ User [{}]: '{}'", userId, rawUserPrompt);
            String warning = "Cảnh báo an ninh: Câu hỏi của bạn chứa cấu trúc không được phép hoặc vi phạm chính sách an toàn của hệ thống.";
            String sha256 = SecurityCryptoUtils.calculateSha256(warning.getBytes(StandardCharsets.UTF_8));
            String signature = rsaKeyManager.signData(sha256);
            if (orgKnowledgeService != null) {
                orgKnowledgeService.recordQueryLogAndIncrementReuse(
                        userId, userRole, rawUserPrompt, warning, 0.0, "SECURITY_BLOCKED", List.of(), List.of()
                );
            }
            return new RagResponse(
                    warning,
                    List.of(),
                    true,
                    "PROMPT_INJECTION_DETECTED",
                    sha256,
                    signature,
                    0.0,
                    "SECURITY_BLOCKED",
                    false,
                    "",
                    "",
                    0
            );
        }

        String sanitizedPrompt = sanitizeInput(rawUserPrompt);
        boolean isCopilotMode = "COPILOT".equalsIgnoreCase(mode);
        boolean isStaffOrAdmin = userRole != null &&
                ("ADMIN".equalsIgnoreCase(userRole.trim()) || "STAFF".equalsIgnoreCase(userRole.trim()));

        // 2. Phát hiện khách chủ động yêu cầu gặp tư vấn viên thật
        String normPrompt = VietnameseSemanticScorer.normalizeVietnamese(sanitizedPrompt);
        if (!isCopilotMode && HUMAN_HANDOFF_PATTERN.matcher(normPrompt).find()) {
            String summary = buildHandoffSummary(sanitizedPrompt, chatHistory, 0.25);
            String handoffAnswer = "Tôi đã ghi nhận yêu cầu kết nối trực tiếp với tư vấn viên CSKH. Bạn hãy bấm nút bên dưới để chuyển ngay vào hàng đợi ưu tiên kèm bản tóm tắt nội dung nhé.";
            String sha256 = SecurityCryptoUtils.calculateSha256(handoffAnswer.getBytes(StandardCharsets.UTF_8));
            String signature = rsaKeyManager.signData(sha256);
            String qLogId = orgKnowledgeService != null
                    ? orgKnowledgeService.recordQueryLogAndIncrementReuse(
                    userId, userRole, sanitizedPrompt, handoffAnswer, 0.25, "ESCALATED_TO_HUMAN", List.of(), List.of()
            ) : "";
            return new RagResponse(
                    handoffAnswer,
                    List.of(),
                    false,
                    null,
                    sha256,
                    signature,
                    0.25,
                    "ESCALATED_TO_HUMAN",
                    true,
                    summary,
                    qLogId,
                    0
            );
        }

        // 3. Sinh Vector Embedding cho câu hỏi (timeout nhanh để không làm chậm UX)
        List<Double> queryVector = List.of();
        if (geminiAiService != null && geminiAiService.isConfigured() && !sanitizedPrompt.isBlank()) {
            try {
                queryVector = geminiAiService.generateEmbeddingAsync(sanitizedPrompt).get(2500, TimeUnit.MILLISECONDS);
            } catch (Exception ex) {
                log.debug("Fallback sang chấm điểm ngữ nghĩa nội bộ (embedding timeout): {}", ex.getMessage());
            }
        }

        // 4. Truy xuất song song Tài liệu Chính thức & Trí nhớ Tổ chức kế thừa (RBAC-isolated)
        List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories = orgKnowledgeService != null
                ? orgKnowledgeService.searchInheritedMemories(sanitizedPrompt, queryVector, isStaffOrAdmin, 3)
                : List.of();

        List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs = orgKnowledgeService != null
                ? new ArrayList<>(orgKnowledgeService.searchOfficialDocsHybrid(sanitizedPrompt, queryVector, isStaffOrAdmin, 3))
                : new ArrayList<>();

        mergeOfficialDocsFromDatabase(sanitizedPrompt, queryVector, isStaffOrAdmin, officialDocs);

        // 5. Tính Confidence Score & Phân tuyến thông minh (Confidence Routing)
        double topOfficial = officialDocs.isEmpty() ? 0.0 : officialDocs.get(0).score();
        double topInherited = inheritedMemories.isEmpty() ? 0.0 : inheritedMemories.get(0).score();
        double topScore = Math.max(topOfficial, topInherited);

        int strongSupportCount = 0;
        for (var so : officialDocs) {
            if (so.score() >= 0.40) strongSupportCount++;
        }
        for (var sm : inheritedMemories) {
            if (sm.score() >= 0.40) strongSupportCount++;
        }
        double confidenceScore = topScore;
        if (strongSupportCount >= 2 && confidenceScore > 0.0) {
            confidenceScore = Math.min(0.99, confidenceScore + 0.06);
        }
        confidenceScore = Math.round(confidenceScore * 1000.0) / 1000.0;

        String routingDecision;
        if (confidenceScore >= 0.65) {
            routingDecision = "AUTO_ANSWERED";
        } else if (confidenceScore >= 0.38) {
            routingDecision = "COPILOT_ASSIST";
        } else {
            routingDecision = "ESCALATED_TO_HUMAN";
        }
        boolean shouldHandoff = "ESCALATED_TO_HUMAN".equals(routingDecision);

        // 6. Tạo danh sách trích dẫn nguồn chuẩn (phân biệt nguồn Kế thừa vs Chính sách Chính thức)
        List<Citation> citations = new ArrayList<>();
        for (var sm : inheritedMemories) {
            var mem = sm.memory();
            String sourceUrl = "pulsedesk://org-memory/" + mem.getId();
            String contributorDisplay = isStaffOrAdmin
                    ? (mem.getContributorName() + " (" + mem.getDepartment() + ")")
                    : mem.getDepartment();
            citations.add(new Citation(
                    mem.getCanonicalQuestion(),
                    "Kế thừa tư vấn • " + mem.getDepartment(),
                    sourceUrl,
                    Math.round(sm.score() * 1000.0) / 1000.0,
                    "INHERITED_MEMORY",
                    contributorDisplay,
                    mem.getId() != null ? mem.getId() : ""
            ));
        }
        for (var so : officialDocs) {
            KnowledgeBaseDocument doc = so.doc();
            citations.add(new Citation(
                    doc.getTitle(),
                    doc.getCategory(),
                    doc.getSourceUrl() != null ? doc.getSourceUrl() : "https://pulsedesk.vn/kb/" + doc.getId(),
                    Math.round(so.score() * 1000.0) / 1000.0,
                    "OFFICIAL_KB",
                    "Quy chuẩn PulseDesk",
                    ""
            ));
        }
        citations.sort((a, b) -> Double.compare(b.score(), a.score()));

        // 7. Tổng hợp câu trả lời
        String generatedAnswer;
        String handoffSummary = shouldHandoff ? buildHandoffSummary(sanitizedPrompt, chatHistory, confidenceScore) : "";

        if (shouldHandoff && !isCopilotMode) {
            generatedAnswer = String.format(
                    Locale.ROOT,
                    "Hiện kho tri thức chính thức và kinh nghiệm kế thừa chưa có phương án xác thực đủ độ tin cậy cho câu hỏi này (Độ tin cậy: %d%%). Để đảm bảo chính xác tuyệt đối, hệ thống đề xuất chuyển ngay sang Tư vấn viên đang trực ca kèm bản tóm tắt vấn đề.",
                    Math.round(confidenceScore * 100)
            );
        } else {
            try {
                generatedAnswer = geminiAiService.generateHybridRagResponseAsync(
                        sanitizedPrompt,
                        chatHistory != null ? chatHistory : List.of(),
                        officialDocs,
                        inheritedMemories,
                        userRole,
                        mode
                ).get();
            } catch (Exception e) {
                log.warn("Gemini Hybrid RAG synthesis notice: {}", e.getMessage());
                generatedAnswer = "Xin lỗi, hiện tại hệ thống đang bận khi tổng hợp phản hồi. Vui lòng thử lại hoặc kết nối tư vấn viên CSKH.";
            }
        }

        // 8. Lưu query log + tăng biến reuse cho tri thức được kế thừa
        String queryLogId = "";
        if (orgKnowledgeService != null) {
            queryLogId = orgKnowledgeService.recordQueryLogAndIncrementReuse(
                    userId,
                    userRole,
                    sanitizedPrompt,
                    generatedAnswer,
                    confidenceScore,
                    routingDecision,
                    inheritedMemories,
                    officialDocs
            );
        }

        // 9. Tính Message Digest SHA-256 và Ký số RSA
        String sha256Digest = SecurityCryptoUtils.calculateSha256(generatedAnswer.getBytes(StandardCharsets.UTF_8));
        String digitalSignature = rsaKeyManager.signData(sha256Digest);

        return new RagResponse(
                generatedAnswer,
                citations,
                false,
                null,
                sha256Digest,
                digitalSignature,
                confidenceScore,
                routingDecision,
                shouldHandoff,
                handoffSummary,
                queryLogId,
                inheritedMemories.size()
        );
    }

    private void mergeOfficialDocsFromDatabase(
            String sanitizedPrompt,
            List<Double> queryVector,
            boolean allowInternal,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> targetList
    ) {
        try {
            List<KnowledgeBaseDocument> dbDocs = databaseService.findKnowledgeContextAsync(sanitizedPrompt)
                    .get(2500, TimeUnit.MILLISECONDS);
            if (dbDocs == null || dbDocs.isEmpty()) return;

            Set<String> existingKeys = new HashSet<>();
            for (var item : targetList) {
                if (item.doc().getId() != null) existingKeys.add(item.doc().getId());
                if (item.doc().getTitle() != null) existingKeys.add(item.doc().getTitle());
            }

            for (KnowledgeBaseDocument doc : dbDocs) {
                if (doc == null || (doc.isInternalOnly() && !allowInternal)) continue;
                String idKey = doc.getId() != null ? doc.getId() : "";
                String titleKey = doc.getTitle() != null ? doc.getTitle() : "";
                if ((!idKey.isEmpty() && existingKeys.contains(idKey))
                        || (!titleKey.isEmpty() && existingKeys.contains(titleKey))) {
                    continue;
                }
                String combined = titleKey + "\n" + (doc.getContent() != null ? doc.getContent() : "");
                double base = VietnameseSemanticScorer.hybridScore(sanitizedPrompt, queryVector, combined, doc.getEmbeddingVector());
                double adjusted = VietnameseSemanticScorer.applyTrustAndRecencyAdjustment(
                        Math.max(base, 0.45), true, doc.getHelpfulCount(), 0, doc.getViewCount(), doc.getUpdatedAt()
                );
                targetList.add(new OrgKnowledgeInheritanceService.ScoredOfficialDoc(doc, adjusted));
                if (!idKey.isEmpty()) existingKeys.add(idKey);
                if (!titleKey.isEmpty()) existingKeys.add(titleKey);
            }
            targetList.sort((a, b) -> Double.compare(b.score(), a.score()));
            if (targetList.size() > 3) {
                targetList.subList(3, targetList.size()).clear();
            }
        } catch (Exception e) {
            log.debug("Bỏ qua bổ sung DB official docs: {}", e.getMessage());
        }
    }

    private static String buildHandoffSummary(String currentQuestion, List<Map<String, String>> chatHistory, double confidence) {
        StringBuilder sb = new StringBuilder();
        sb.append("[TÓM TẮT TỪ CHATBOT AI • Tin cậy ").append(Math.round(confidence * 100)).append("%]\n");
        if (chatHistory != null && !chatHistory.isEmpty()) {
            int start = Math.max(0, chatHistory.size() - 3);
            for (int i = start; i < chatHistory.size(); i++) {
                Map<String, String> turn = chatHistory.get(i);
                String text = turn.getOrDefault("text", "").trim();
                if (!text.isEmpty() && !"model".equalsIgnoreCase(turn.get("role"))) {
                    sb.append("- Ngữ cảnh trước: ").append(text.length() > 100 ? text.substring(0, 97) + "..." : text).append("\n");
                }
            }
        }
        sb.append("- Yêu cầu hiện tại cần tư vấn viên hỗ trợ: ").append(currentQuestion);
        return sb.toString().trim();
    }

    private boolean isPotentialPromptInjection(String input) {
        if (input == null || input.isBlank()) return false;
        return PROMPT_INJECTION_PATTERN.matcher(input).find();
    }

    private String sanitizeInput(String input) {
        if (input == null) return "";
        return input.replace("<script>", "")
                .replace("</script>", "")
                .trim();
    }
}
