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

    private static final double CONTEXTUAL_RELEVANCE_THRESHOLD = 0.40;

    public record UserHabitProfile(
            String dominantPronoun,
            String toneStyle,
            String avgLengthStyle,
            String summary,
            List<String> sampleMessages
    ) {}

    public record ContextualSuggestionResult(
            String primarySuggestion,
            List<GeminiAiService.ContextualSuggestionOption> suggestions,
            double confidenceScore,
            String routingDecision,
            List<Citation> citations,
            int inheritedSourceCount,
            String queryLogId
    ) {}

    public record Citation(
            String title,
            String category,
            String sourceUrl,
            double score,
            String sourceType,
            String contributorName,
            String memoryId,
            String sourceConversationId,
            String sourceMessageId,
            String messageSnippet
    ) {
        public Citation(String title, String category, String sourceUrl) {
            this(title, category, sourceUrl, 0.90, "OFFICIAL_KB", "", "", "", "", "");
        }

        public Citation(
                String title,
                String category,
                String sourceUrl,
                double score,
                String sourceType,
                String contributorName,
                String memoryId
        ) {
            this(title, category, sourceUrl, score, sourceType, contributorName, memoryId, "", "", "");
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
            citations.add(buildMemoryCitation(sm, isStaffOrAdmin, "Kế thừa tư vấn • "));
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
                OrgKnowledgeInheritanceService.RetrievalContext scopeCtx = OrgKnowledgeInheritanceService.currentRetrievalScope();
                String synthesisPrompt = (scopeCtx != null && !scopeCtx.habitHint().isBlank())
                        ? sanitizedPrompt + "\n[" + scopeCtx.habitHint() + "]"
                        : sanitizedPrompt;
                generatedAnswer = geminiAiService.generateHybridRagResponseAsync(
                        synthesisPrompt,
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

    /**
     * Xử lý yêu cầu từ Chatbox Trợ lý AI tích hợp ngay bên trong từng cuộc hội thoại.
     */
    private static Citation buildMemoryCitation(
            OrgKnowledgeInheritanceService.ScoredMemory sm,
            boolean showContributorName,
            String orgCategoryPrefix
    ) {
        var mem = sm.memory();
        String memScope = OrgKnowledgeInheritanceService.normalizeScope(mem.getScope());
        String catLabel = OrgKnowledgeInheritanceService.SCOPE_PERSONAL.equals(memScope)
                ? "Trí nhớ cá nhân"
                : (OrgKnowledgeInheritanceService.SCOPE_GROUP.equals(memScope)
                ? "Tri thức riêng của nhóm"
                : orgCategoryPrefix + mem.getDepartment());
        String contributorDisplay = OrgKnowledgeInheritanceService.SCOPE_PERSONAL.equals(memScope)
                ? "Cá nhân của bạn"
                : (OrgKnowledgeInheritanceService.SCOPE_GROUP.equals(memScope)
                ? "Tri thức nhóm"
                : (showContributorName ? (mem.getContributorName() + " (" + mem.getDepartment() + ")") : mem.getDepartment()));
        String srcConvId = mem.getSourceConversationId() != null ? mem.getSourceConversationId().trim() : "";
        String rawMsgId = mem.getSourceMessageId() != null ? mem.getSourceMessageId().trim() : "";
        String realMsgId = (!rawMsgId.isEmpty() && !rawMsgId.startsWith("auto_") && !rawMsgId.startsWith("distill_"))
                ? rawMsgId
                : "";
        String rawAns = mem.getVerifiedAnswer() != null && !mem.getVerifiedAnswer().isBlank()
                ? mem.getVerifiedAnswer().trim()
                : (mem.getCanonicalQuestion() != null ? mem.getCanonicalQuestion().trim() : "");
        String snippet = rawAns.length() > 90 ? rawAns.substring(0, 87) + "..." : rawAns;
        return new Citation(
                mem.getCanonicalQuestion(),
                catLabel,
                "pulsedesk://org-memory/" + mem.getId(),
                Math.round(sm.score() * 1000.0) / 1000.0,
                "INHERITED_MEMORY",
                contributorDisplay,
                mem.getId() != null ? mem.getId() : "",
                srcConvId,
                realMsgId,
                snippet
        );
    }

    public RagResponse processInChatAssistantQuery(
            String userInstruction,
            String conversationTitle,
            List<String> recentConversationLines,
            String userRole,
            String userId,
            List<Map<String, String>> assistantHistory
    ) {
        OrgKnowledgeInheritanceService.RetrievalContext scopeCtx = OrgKnowledgeInheritanceService.currentRetrievalScope();
        String callerDisplayName = scopeCtx != null ? scopeCtx.callerDisplayName() : "";
        String conversationType = scopeCtx != null ? scopeCtx.conversationType() : "";
        boolean isPublicMention = scopeCtx != null && scopeCtx.isPublicMention();
        return processInChatAssistantQuery(
                userInstruction, conversationTitle, recentConversationLines, userRole, userId, assistantHistory,
                callerDisplayName, conversationType, isPublicMention
        );
    }

    public RagResponse processInChatAssistantQuery(
            String userInstruction,
            String conversationTitle,
            List<String> recentConversationLines,
            String userRole,
            String userId,
            List<Map<String, String>> assistantHistory,
            String callerDisplayName,
            String conversationType,
            boolean isPublicMention
    ) {
        if (isPotentialPromptInjection(userInstruction)) {
            log.warn("Phát hiện Prompt Injection trong AI chatbox từ User [{}]: '{}'", userId, userInstruction);
            String warning = "Cảnh báo an ninh: Yêu cầu chứa cấu trúc không được phép hoặc vi phạm chính sách an toàn.";
            String sha256 = SecurityCryptoUtils.calculateSha256(warning.getBytes(StandardCharsets.UTF_8));
            String signature = rsaKeyManager.signData(sha256);
            if (orgKnowledgeService != null) {
                orgKnowledgeService.recordQueryLogAndIncrementReuse(
                        userId, userRole, userInstruction, warning, 0.0, "SECURITY_BLOCKED", List.of(), List.of()
                );
            }
            return new RagResponse(
                    warning, List.of(), true, "PROMPT_INJECTION_DETECTED",
                    sha256, signature, 0.0, "SECURITY_BLOCKED", false, "", "", 0
            );
        }

        String sanitizedInstruction = sanitizeInput(userInstruction);
        List<String> cleanTranscript = new ArrayList<>();
        if (recentConversationLines != null) {
            for (String line : recentConversationLines) {
                if (line == null || line.isBlank()) continue;
                String body = line.trim().replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                if (!body.isBlank() && !OrgKnowledgeInheritanceService.isAiBoilerplateText(body)) {
                    cleanTranscript.add(line.trim());
                }
            }
        }

        boolean transcriptQuestion = GeminiAiService.isTranscriptQuestion(sanitizedInstruction, cleanTranscript);
        boolean utilityCommand = isChatLocalUtilityCommand(sanitizedInstruction);
        boolean draftRequest = GeminiAiService.isDraftReplyRequest(sanitizedInstruction);
        String draftDirective = draftRequest ? GeminiAiService.extractDraftDirective(sanitizedInstruction) : "";

        String retrievalQuery;
        if (draftRequest && !draftDirective.isBlank()) {
            // Tác vụ soạn nội dung theo chủ đề cụ thể (vd "soạn thông số mate90"): chỉ truy xuất đúng chủ đề người dùng yêu cầu
            String spacedModel = draftDirective.replaceAll("(?i)([a-z])(\\d)", "$1 $2");
            retrievalQuery = spacedModel.equalsIgnoreCase(draftDirective)
                    ? draftDirective
                    : (draftDirective + "\n" + spacedModel);
        } else {
            StringBuilder retrievalBuilder = new StringBuilder(sanitizedInstruction);
            if (!transcriptQuestion && !utilityCommand && !cleanTranscript.isEmpty()) {
                int start = Math.max(0, cleanTranscript.size() - 2);
                for (int i = start; i < cleanTranscript.size(); i++) {
                    String body = cleanTranscript.get(i).replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                    if (!body.isBlank()) {
                        retrievalBuilder.append("\n").append(body);
                    }
                }
            }
            retrievalQuery = retrievalBuilder.toString().trim();
        }

        List<Double> queryVector = List.of();
        if (!transcriptQuestion && !utilityCommand && geminiAiService != null && geminiAiService.isConfigured() && !retrievalQuery.isBlank()) {
            try {
                queryVector = geminiAiService.generateEmbeddingAsync(retrievalQuery).get(2500, TimeUnit.MILLISECONDS);
            } catch (Exception ex) {
                log.debug("Fallback chấm điểm ngữ nghĩa nội bộ cho AI chatbox: {}", ex.getMessage());
            }
        }

        OrgKnowledgeInheritanceService.RetrievalContext scopeCtx = OrgKnowledgeInheritanceService.currentRetrievalScope();
        String callerDisplayNameForScope = scopeCtx != null ? scopeCtx.callerDisplayName() : "";
        String convTypeForScope = scopeCtx != null ? scopeCtx.conversationType() : "";
        boolean effectivePublicScope = isPublicMention || (scopeCtx != null && scopeCtx.isPublicMention());

        boolean allowInternal = true;
        List<OrgKnowledgeInheritanceService.ScoredMemory> inheritedMemories = (!transcriptQuestion && !utilityCommand && orgKnowledgeService != null)
                ? new ArrayList<>(orgKnowledgeService.searchInheritedMemories(retrievalQuery, queryVector, allowInternal, 3).stream()
                .filter(sm -> sm.score() >= CONTEXTUAL_RELEVANCE_THRESHOLD)
                .toList())
                : new ArrayList<>();
        if (!transcriptQuestion && !utilityCommand && !effectivePublicScope) {
            inheritedMemories = mergePersonalCatalogMemories(inheritedMemories, scopeCtx, retrievalQuery, cleanTranscript);
        }
        List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> officialDocs = (!transcriptQuestion && !utilityCommand && orgKnowledgeService != null)
                ? new ArrayList<>(orgKnowledgeService.searchOfficialDocsHybrid(retrievalQuery, queryVector, allowInternal, 3).stream()
                .filter(sd -> sd.score() >= CONTEXTUAL_RELEVANCE_THRESHOLD)
                .toList())
                : new ArrayList<>();
        if (!transcriptQuestion && !utilityCommand) {
            mergeRelevantDbDocsStrict(retrievalQuery, queryVector, allowInternal, officialDocs);
        }

        double topOfficial = officialDocs.isEmpty() ? 0.0 : officialDocs.get(0).score();
        double topInherited = inheritedMemories.isEmpty() ? 0.0 : inheritedMemories.get(0).score();
        double confidenceScore = Math.max(topOfficial, topInherited);
        if (officialDocs.size() + inheritedMemories.size() >= 2 && confidenceScore > 0.0) {
            confidenceScore = Math.min(0.99, confidenceScore + 0.05);
        }
        confidenceScore = Math.round(confidenceScore * 1000.0) / 1000.0;

        String routingDecision = confidenceScore >= 0.65
                ? "AUTO_ANSWERED"
                : (confidenceScore >= 0.35 ? "COPILOT_ASSIST" : "IN_CHAT_ASSISTANT");

        List<Citation> citations = new ArrayList<>();
        for (var sm : inheritedMemories) {
            citations.add(buildMemoryCitation(sm, true, "Trí nhớ AI • "));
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

        String answer;
        String activeConvId = "";
        String effectiveCaller = "";
        boolean effectivePublic = isPublicMention;
        try {
            activeConvId = scopeCtx != null ? scopeCtx.activeConversationId() : "";
            String habitHint = scopeCtx != null ? scopeCtx.habitHint() : "";
            effectiveCaller = (callerDisplayName != null && !callerDisplayName.isBlank())
                    ? callerDisplayName
                    : callerDisplayNameForScope;
            String effectiveConvType = (conversationType != null && !conversationType.isBlank())
                    ? conversationType
                    : convTypeForScope;
            effectivePublic = effectivePublicScope;
            answer = geminiAiService.generateInChatAssistantResponseAsync(
                    sanitizedInstruction,
                    conversationTitle,
                    cleanTranscript,
                    assistantHistory != null ? assistantHistory : List.of(),
                    officialDocs,
                    inheritedMemories,
                    effectiveCaller,
                    effectiveConvType,
                    habitHint,
                    effectivePublic
            ).get();
        } catch (Exception e) {
            log.warn("Lỗi sinh phản hồi AI chatbox: {}", e.getMessage());
            answer = "Xin lỗi, hiện Trợ lý AI đang bận khi xử lý yêu cầu. Vui lòng thử lại sau giây lát.";
        }

        // Gắn các tin nhắn nguồn trực tiếp từ đoạn chat để người dùng bấm nhảy thẳng tới tin gốc
        List<Citation> chatSourceCitations = GeminiAiService.extractReferencedChatCitations(
                activeConvId, sanitizedInstruction, answer, cleanTranscript, effectiveCaller, effectivePublic
        );
        if (!chatSourceCitations.isEmpty()) {
            List<Citation> merged = new ArrayList<>(chatSourceCitations);
            for (Citation c : citations) {
                if (merged.size() >= 5) break;
                boolean duplicateMsg = c.sourceMessageId() != null && !c.sourceMessageId().isBlank()
                        && merged.stream().anyMatch(m -> c.sourceMessageId().equals(m.sourceMessageId()));
                if (!duplicateMsg) {
                    merged.add(c);
                }
            }
            citations = merged;
        }

        String queryLogId = "";
        if (orgKnowledgeService != null) {
            queryLogId = orgKnowledgeService.recordQueryLogAndIncrementReuse(
                    userId,
                    userRole,
                    sanitizedInstruction,
                    answer,
                    confidenceScore,
                    routingDecision,
                    inheritedMemories,
                    officialDocs
            );
        }

        String sha256Digest = SecurityCryptoUtils.calculateSha256(answer.getBytes(StandardCharsets.UTF_8));
        String digitalSignature = rsaKeyManager.signData(sha256Digest);

        return new RagResponse(
                answer,
                citations,
                false,
                null,
                sha256Digest,
                digitalSignature,
                confidenceScore,
                routingDecision,
                false,
                "",
                queryLogId,
                inheritedMemories.size()
        );
    }

    public static boolean isProductOrShoppingInquiry(String query, List<String> recentLines) {
        StringBuilder combined = new StringBuilder(query != null ? query : "");
        if (recentLines != null && !recentLines.isEmpty()) {
            int start = Math.max(0, recentLines.size() - 4);
            for (int i = start; i < recentLines.size(); i++) {
                String line = recentLines.get(i);
                if (line != null && !line.isBlank()) {
                    combined.append(" ").append(line.replaceFirst("^\\[[^\\]]+]:\\s*", ""));
                }
            }
        }
        String norm = VietnameseSemanticScorer.normalizeVietnamese(combined.toString());
        if (norm.isBlank()) {
            return false;
        }
        if (GeminiAiService.isAvailabilityInquiry(norm) || GeminiAiService.isPriceInquiry(norm)) {
            return true;
        }
        if (!GeminiAiService.extractProductSubjectFromContext(query, recentLines).isBlank()) {
            return true;
        }
        return norm.contains("san pham")
                || norm.contains("dien thoai")
                || norm.contains("may nao")
                || norm.contains("may gi")
                || norm.contains("dong may")
                || norm.contains("mau nao")
                || norm.contains("loai nao")
                || norm.contains("ban gi")
                || norm.contains("ban nhung")
                || norm.contains("co gi")
                || norm.contains("co ban")
                || norm.contains("co san")
                || norm.contains("con hang")
                || norm.contains("con may")
                || norm.contains("het hang")
                || norm.contains("tu van")
                || norm.contains("goi y")
                || norm.contains("gioi thieu")
                || norm.contains("de xuat")
                || norm.contains("bao gia")
                || norm.contains("gia bao nhieu")
                || norm.contains("gia sao")
                || norm.contains("mua ")
                || norm.contains("nen chon")
                || norm.contains("tam gia")
                || norm.contains("ngan sach")
                || norm.contains("so sanh");
    }

    // Nạp ưu tiên danh mục sản phẩm riêng của nhân viên vào ngữ cảnh RAG khi khách hàng hỏi mua/so sánh sản phẩm
    private List<OrgKnowledgeInheritanceService.ScoredMemory> mergePersonalCatalogMemories(
            List<OrgKnowledgeInheritanceService.ScoredMemory> base,
            OrgKnowledgeInheritanceService.RetrievalContext scopeCtx,
            String query,
            List<String> recentLines
    ) {
        if (orgKnowledgeService == null || scopeCtx == null
                || scopeCtx.callerKeys() == null || scopeCtx.callerKeys().isEmpty()) {
            return base != null ? base : List.of();
        }
        List<com.pulsedesk.server.model.ConsultationMemoryDocument> catalogs =
                orgKnowledgeService.listPersonalCatalogMemories(scopeCtx.callerKeys(), 5);
        if (catalogs.isEmpty()) {
            return base != null ? base : List.of();
        }
        boolean shopping = isProductOrShoppingInquiry(query, recentLines);
        double catalogScore = shopping ? 0.86 : 0.56;

        Map<String, OrgKnowledgeInheritanceService.ScoredMemory> merged = new java.util.LinkedHashMap<>();
        if (base != null) {
            for (var sm : base) {
                if (sm != null && sm.memory() != null && sm.memory().getId() != null) {
                    merged.put(sm.memory().getId(), sm);
                }
            }
        }
        for (var cat : catalogs) {
            if (cat.getId() == null) continue;
            var existing = merged.get(cat.getId());
            double effectiveScore = existing != null ? Math.max(existing.score(), catalogScore) : catalogScore;
            if (existing == null || effectiveScore > existing.score()) {
                merged.put(cat.getId(), new OrgKnowledgeInheritanceService.ScoredMemory(cat, effectiveScore));
            }
        }
        return merged.values().stream()
                .sorted((a, b) -> Double.compare(b.score(), a.score()))
                .limit(6)
                .toList();
    }

    /**
     * Phân tích nhanh thói quen giao tiếp (xưng hô, giọng điệu, độ dài câu) từ tin nhắn chính chủ.
     */
    public static UserHabitProfile analyzeUserHabits(List<String> ownMessages, String memberRole, String conversationType) {
        String role = memberRole == null ? "CUSTOMER" : memberRole.trim().toUpperCase(Locale.ROOT);
        String convType = conversationType == null ? "DM" : conversationType.trim().toUpperCase(Locale.ROOT);
        boolean isSupportStaff = "SUPPORT".equals(convType) && ("STAFF".equals(role) || "ADMIN".equals(role));

        List<String> cleaned = new ArrayList<>();
        if (ownMessages != null) {
            for (String m : ownMessages) {
                if (m != null && !m.isBlank()) {
                    cleaned.add(m.trim());
                }
            }
        }
        int start = Math.max(0, cleaned.size() - 12);
        List<String> recent = cleaned.subList(start, cleaned.size());

        int emCount = 0, minhCount = 0, toiCount = 0, anhChiCount = 0, toCount = 0;
        int politeCount = 0, friendlyCount = 0, casualOkCount = 0;
        int totalChars = 0;

        for (String msg : recent) {
            totalChars += msg.length();
            String norm = " " + VietnameseSemanticScorer.normalizeVietnamese(msg) + " ";
            if (norm.contains(" em ")) emCount++;
            if (norm.contains(" minh ")) minhCount++;
            if (norm.contains(" toi ")) toiCount++;
            if (norm.contains(" anh ") || norm.contains(" chi ")) anhChiCount++;
            if (norm.contains(" to ")) toCount++;
            if (norm.contains(" da ") || norm.contains(" a ") || norm.endsWith(" a ")) politeCount++;
            if (norm.contains(" nhe ") || norm.contains(" nha ") || norm.contains(" ne ")) friendlyCount++;
            if (norm.contains(" ok ") || norm.contains(" oke ") || norm.contains(" okie ")) casualOkCount++;
        }

        String dominantPronoun = isSupportStaff ? "em" : "mình";
        int maxCount = 0;
        if (emCount > maxCount) { maxCount = emCount; dominantPronoun = "em"; }
        if (minhCount > maxCount) { maxCount = minhCount; dominantPronoun = "mình"; }
        if (toiCount > maxCount) { maxCount = toiCount; dominantPronoun = "tôi"; }
        if (toCount > maxCount) { maxCount = toCount; dominantPronoun = "tớ"; }
        if (anhChiCount > maxCount && maxCount == 0) { dominantPronoun = "mình"; }

        String toneStyle;
        if (isSupportStaff || politeCount >= Math.max(1, friendlyCount + 1)) {
            toneStyle = "lịch sự (dạ/ạ)";
        } else if (friendlyCount > 0 || casualOkCount > 0) {
            toneStyle = "thân thiện (nhé/nha)";
        } else {
            toneStyle = "tự nhiên, gọn gàng";
        }

        int avgLen = recent.isEmpty() ? 35 : totalChars / recent.size();
        String avgLengthStyle = avgLen < 35 ? "ngắn gọn" : (avgLen < 90 ? "vừa phải" : "chi tiết");

        List<String> samples = new ArrayList<>();
        for (int i = Math.max(0, recent.size() - 4); i < recent.size(); i++) {
            String s = recent.get(i);
            samples.add(s.length() > 140 ? s.substring(0, 137) + "..." : s);
        }

        String summary = String.format(
                Locale.ROOT,
                "Xưng hô: %s | Giọng điệu: %s | Độ dài thường dùng: %s%s",
                dominantPronoun,
                toneStyle,
                avgLengthStyle,
                recent.isEmpty() ? " (chưa có tin mẫu)" : " (" + recent.size() + " tin mẫu)"
        );
        return new UserHabitProfile(dominantPronoun, toneStyle, avgLengthStyle, summary, samples);
    }

    /**
     * Tạo gợi ý tin nhắn theo vai trò thành viên, thói quen giao tiếp và đúng diễn biến đoạn chat.
     * Chỉ giữ lại Trí nhớ AI / Tài liệu thực sự liên quan (score >= 0.52) để tránh trích dẫn lạc đề.
     */
    public ContextualSuggestionResult generateContextualSuggestions(
            String conversationId,
            String conversationTitle,
            String conversationType,
            String memberRole,
            String memberDisplayName,
            String memberNickname,
            String userId,
            List<String> recentConversationLines,
            List<String> ownRecentMessages,
            boolean lastSpeakerIsMe,
            String latestSpeakerName,
            String latestMessageText
    ) {
        String safeLatest = sanitizeInput(latestMessageText);
        if (OrgKnowledgeInheritanceService.isAiBoilerplateText(safeLatest)) {
            safeLatest = "";
        }
        if (isPotentialPromptInjection(safeLatest)) {
            return new ContextualSuggestionResult(
                    "", List.of(), 0.0, "SECURITY_BLOCKED", List.of(), 0, ""
            );
        }

        List<String> cleanRecentLines = new ArrayList<>();
        if (recentConversationLines != null) {
            for (String line : recentConversationLines) {
                if (line == null || line.isBlank()) continue;
                String stripped = line.replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                if (!stripped.isBlank() && !OrgKnowledgeInheritanceService.isAiBoilerplateText(stripped)) {
                    cleanRecentLines.add(line.trim());
                }
            }
        }
        if (safeLatest.isBlank() && !cleanRecentLines.isEmpty()) {
            safeLatest = cleanRecentLines.get(cleanRecentLines.size() - 1).replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
        }

        StringBuilder retrievalBuilder = new StringBuilder();
        if (!lastSpeakerIsMe && safeLatest.length() >= 15) {
            retrievalBuilder.append(safeLatest);
        } else if (!cleanRecentLines.isEmpty()) {
            int start = Math.max(0, cleanRecentLines.size() - 2);
            for (int i = start; i < cleanRecentLines.size(); i++) {
                String stripped = cleanRecentLines.get(i).replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                if (!stripped.isBlank()) {
                    if (!retrievalBuilder.isEmpty()) retrievalBuilder.append("\n");
                    retrievalBuilder.append(stripped);
                }
            }
        }
        if (retrievalBuilder.isEmpty() && !safeLatest.isBlank()) {
            retrievalBuilder.append(safeLatest);
        }
        String retrievalQuery = retrievalBuilder.toString().trim();

        List<Double> queryVector = List.of();
        if (geminiAiService != null && geminiAiService.isConfigured() && !retrievalQuery.isBlank()) {
            try {
                queryVector = geminiAiService.generateEmbeddingAsync(retrievalQuery).get(2500, TimeUnit.MILLISECONDS);
            } catch (Exception ex) {
                log.debug("Fallback chấm điểm ngữ nghĩa nội bộ cho gợi ý theo ngữ cảnh: {}", ex.getMessage());
            }
        }

        OrgKnowledgeInheritanceService.RetrievalContext scopeCtx = OrgKnowledgeInheritanceService.currentRetrievalScope();
        boolean allowInternal = true;
        boolean callerIsAsker = GeminiAiService.inferCallerIsAsker(
                conversationType, memberRole, cleanRecentLines, lastSpeakerIsMe, safeLatest);
        List<OrgKnowledgeInheritanceService.ScoredMemory> relevantMemories = (!callerIsAsker && orgKnowledgeService != null && !retrievalQuery.isBlank())
                ? new ArrayList<>(orgKnowledgeService.searchInheritedMemories(retrievalQuery, queryVector, allowInternal, 3).stream()
                .filter(sm -> sm.score() >= CONTEXTUAL_RELEVANCE_THRESHOLD)
                .toList())
                : new ArrayList<>();
        if (!callerIsAsker && orgKnowledgeService != null) {
            relevantMemories = mergePersonalCatalogMemories(relevantMemories, scopeCtx, safeLatest, cleanRecentLines);
        }

        List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> relevantDocs = new ArrayList<>();
        if (!callerIsAsker && orgKnowledgeService != null && !retrievalQuery.isBlank()) {
            for (var sd : orgKnowledgeService.searchOfficialDocsHybrid(retrievalQuery, queryVector, allowInternal, 3)) {
                if (sd.score() >= CONTEXTUAL_RELEVANCE_THRESHOLD) {
                    relevantDocs.add(sd);
                }
            }
        }
        if (!callerIsAsker) {
            mergeRelevantDbDocsStrict(retrievalQuery, queryVector, allowInternal, relevantDocs);
        }

        UserHabitProfile habits = analyzeUserHabits(ownRecentMessages, memberRole, conversationType);
        String globalHabit = scopeCtx != null ? scopeCtx.habitHint() : "";
        String mergedHabitSummary = (!globalHabit.isBlank() && habits.summary() != null && !habits.summary().isBlank())
                ? (habits.summary() + " | " + globalHabit)
                : (!globalHabit.isBlank() ? globalHabit : habits.summary());

        List<GeminiAiService.ContextualSuggestionOption> suggestions;
        try {
            suggestions = geminiAiService.generateContextualReplySuggestionsAsync(
                    conversationType,
                    conversationTitle,
                    memberRole,
                    memberDisplayName,
                    memberNickname,
                    mergedHabitSummary,
                    habits.sampleMessages(),
                    cleanRecentLines,
                    lastSpeakerIsMe,
                    latestSpeakerName,
                    safeLatest,
                    relevantDocs,
                    relevantMemories
            ).get();
        } catch (Exception ex) {
            log.warn("Lỗi sinh gợi ý theo ngữ cảnh: {}", ex.getMessage());
            suggestions = List.of();
        }

        if (suggestions == null || suggestions.isEmpty()) {
            List<GeminiAiService.ContextualSuggestionOption> fallback = new ArrayList<>();
            for (var sm : relevantMemories) {
                if (fallback.size() >= 3) break;
                var mem = sm.memory();
                if (mem != null && mem.getVerifiedAnswer() != null && !mem.getVerifiedAnswer().isBlank()) {
                    fallback.add(new GeminiAiService.ContextualSuggestionOption(
                            mem.getVerifiedAnswer().trim(),
                            "Trí nhớ AI • " + mem.getDepartment(),
                            sm.score()
                    ));
                }
            }
            if (fallback.size() < 3) {
                for (var sd : relevantDocs) {
                    if (fallback.size() >= 3) break;
                    var doc = sd.doc();
                    if (doc != null && doc.getContent() != null && !doc.getContent().isBlank()) {
                        fallback.add(new GeminiAiService.ContextualSuggestionOption(
                                doc.getContent().trim(),
                                "Tài liệu chính thức • " + doc.getTitle(),
                                sd.score()
                        ));
                    }
                }
            }
            suggestions = fallback;
        }

        List<Citation> citations = new ArrayList<>();
        for (var sm : relevantMemories) {
            var mem = sm.memory();
            citations.add(new Citation(
                    mem.getCanonicalQuestion(),
                    "Trí nhớ AI • " + mem.getDepartment(),
                    "pulsedesk://org-memory/" + mem.getId(),
                    Math.round(sm.score() * 1000.0) / 1000.0,
                    "INHERITED_MEMORY",
                    mem.getContributorName() + " (" + mem.getDepartment() + ")",
                    mem.getId() != null ? mem.getId() : ""
            ));
        }
        for (var sd : relevantDocs) {
            KnowledgeBaseDocument doc = sd.doc();
            citations.add(new Citation(
                    doc.getTitle(),
                    doc.getCategory(),
                    doc.getSourceUrl() != null ? doc.getSourceUrl() : "https://pulsedesk.vn/kb/" + doc.getId(),
                    Math.round(sd.score() * 1000.0) / 1000.0,
                    "OFFICIAL_KB",
                    "Quy chuẩn PulseDesk",
                    ""
            ));
        }
        citations.sort((a, b) -> Double.compare(b.score(), a.score()));

        double topScore = citations.isEmpty() ? 0.0 : citations.get(0).score();
        String routing = !citations.isEmpty()
                ? (topScore >= 0.65 ? "AUTO_ANSWERED" : "COPILOT_ASSIST")
                : "CONTEXTUAL_HABIT";
        String primary = suggestions.isEmpty() ? "" : suggestions.get(0).text();
        String queryLogId = "";
        if (orgKnowledgeService != null && !primary.isBlank() && !citations.isEmpty()) {
            queryLogId = orgKnowledgeService.recordQueryLogAndIncrementReuse(
                    userId, memberRole, retrievalQuery, primary, topScore, routing, relevantMemories, relevantDocs
            );
        }

        return new ContextualSuggestionResult(
                primary,
                suggestions,
                topScore,
                routing,
                citations,
                relevantMemories.size(),
                queryLogId
        );
    }

    private void mergeRelevantDbDocsStrict(
            String query,
            List<Double> queryVector,
            boolean allowInternal,
            List<OrgKnowledgeInheritanceService.ScoredOfficialDoc> targetList
    ) {
        if (query == null || query.isBlank()) return;
        try {
            List<KnowledgeBaseDocument> dbDocs = databaseService.findKnowledgeContextAsync(query)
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
                double rawScore = VietnameseSemanticScorer.hybridScore(query, queryVector, combined, doc.getEmbeddingVector());
                if (rawScore >= CONTEXTUAL_RELEVANCE_THRESHOLD) {
                    targetList.add(new OrgKnowledgeInheritanceService.ScoredOfficialDoc(doc, rawScore));
                    if (!idKey.isEmpty()) existingKeys.add(idKey);
                    if (!titleKey.isEmpty()) existingKeys.add(titleKey);
                }
            }
            targetList.sort((a, b) -> Double.compare(b.score(), a.score()));
            if (targetList.size() > 3) {
                targetList.subList(3, targetList.size()).clear();
            }
        } catch (Exception e) {
            log.debug("Bỏ qua bổ sung DB docs nghiêm ngặt: {}", e.getMessage());
        }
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
                // Không ép điểm tối thiểu 0.45 cho tài liệu không liên quan (tránh kéo tài liệu hoàn tiền vào câu hỏi lịch/dự án).
                if (base < 0.25) {
                    continue;
                }
                double adjusted = VietnameseSemanticScorer.applyTrustAndRecencyAdjustment(
                        base, true, doc.getHelpfulCount(), 0, doc.getViewCount(), doc.getUpdatedAt()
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

    private static boolean isChatLocalUtilityCommand(String input) {
        if (input == null || input.isBlank()) return false;
        String n = VietnameseSemanticScorer.normalizeVietnamese(input);
        return n.contains("tom tat")
                || n.contains("summary")
                || n.contains("tong hop")
                || n.contains("dau viec")
                || n.contains("todo")
                || n.contains("task")
                || n.contains("chua lam")
                || n.contains("chua xong")
                || n.contains("cong viec")
                || n.contains("viec gi")
                || n.contains("nhiem vu")
                || n.contains("viec can lam")
                || n.contains("viet lai")
                || n.contains("chuan hoa")
                || n.contains("rewrite");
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
