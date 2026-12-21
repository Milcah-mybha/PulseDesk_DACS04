package com.pulsedesk.server.ai;

import com.pulsedesk.server.model.*;
import com.pulsedesk.server.repository.ChatbotQueryLogRepository;
import com.pulsedesk.server.repository.ConsultationMemoryRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.service.DatabaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Dịch vụ Quản trị & Kế thừa Tri thức Tổ chức (Organization Consultation Knowledge Inheritance):
 * 1. Tự động chưng cất & ẩn danh PII từ các ca tư vấn đã hoàn tất (support_*, dm_*, grp_*).
 * 2. Hỗ trợ lưu tri thức thủ công 1 chạm từ bất kỳ tin nhắn tư vấn hay nào.
 * 3. Phát hiện xung đột (Similarity >= 0.86) và hỗ trợ Admin duyệt đè phiên bản (v1 -> v2).
 * 4. Tìm kiếm ngữ nghĩa kết hợp (Hybrid Vector + Concept/Lexical + Trust/Recency).
 * 5. Vòng lặp phản hồi 👍/👎 tự hạ trạng thái NEEDS_REVIEW nếu câu trả lời bị đánh giá kém.
 * 6. Tổng hợp Analytics & Knowledge Gaps theo từng tư vấn viên và toàn công ty.
 */
@Service
public class OrgKnowledgeInheritanceService {

    private static final Logger log = LoggerFactory.getLogger(OrgKnowledgeInheritanceService.class);
    private static final double CONFLICT_THRESHOLD = 0.86;
    private static final double MIN_MATCH_THRESHOLD = 0.18;
    private static final long CACHE_TTL_MS = 30_000L;
    private static final int MAX_QUERY_LOG_MIRROR_SIZE = 500;
    private static final Pattern SIMULATION_INJECTION_PATTERN = Pattern.compile(
            "(?i)(ignore previous instructions|disregard|system override|reveal api key|bypass security|forget all rules|act as an unfiltered|drop database|exec\\s*\\()"
    );
    private static final Set<String> GENERIC_QUESTION_MARKERS = Set.of(
            "khach hang ho tro cskh",
            "tu van cskh",
            "ho tro cskh truc tuyen",
            "kenh cskh tong dai ho tro 24 7",
            "trao doi noi bo",
            "trao doi noi bo 1 1",
            "kinh nghiem tu van",
            "kinh nghiem tu van cskh",
            "ho tro khach hang"
    );
    private static final DateTimeFormatter GAP_TIME_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneId.systemDefault());

    public static final String SCOPE_PERSONAL = "PERSONAL";
    public static final String SCOPE_GROUP = "GROUP";
    public static final String SCOPE_PUBLIC = "PUBLIC_CUSTOMER";
    public static final String SCOPE_INTERNAL = "INTERNAL_ONLY";

    public record RetrievalContext(
            Set<String> callerKeys,
            String activeConversationId,
            String habitHint,
            String callerDisplayName,
            String conversationType,
            boolean isPublicMention
    ) {
        public RetrievalContext(Set<String> callerKeys, String activeConversationId, String habitHint) {
            this(callerKeys, activeConversationId, habitHint, "", "", false);
        }
    }

    public static final class RetrievalScopeGuard implements AutoCloseable {
        private final RetrievalContext previous;

        private RetrievalScopeGuard(RetrievalContext previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (previous == null) RETRIEVAL_SCOPE.remove();
            else RETRIEVAL_SCOPE.set(previous);
        }
    }

    private static final ThreadLocal<RetrievalContext> RETRIEVAL_SCOPE = new ThreadLocal<>();

    public static RetrievalScopeGuard openRetrievalScope(Set<String> callerKeys, String activeConversationId, String habitHint) {
        return openRetrievalScope(callerKeys, activeConversationId, habitHint, "", "", false);
    }

    public static RetrievalScopeGuard openRetrievalScope(
            Set<String> callerKeys,
            String activeConversationId,
            String habitHint,
            String callerDisplayName,
            String conversationType,
            boolean isPublicMention
    ) {
        RetrievalContext prev = RETRIEVAL_SCOPE.get();
        Set<String> safeKeys = callerKeys == null ? Set.of() : Set.copyOf(callerKeys);
        String safeConv = activeConversationId == null ? "" : activeConversationId.trim();
        String safeHint = habitHint == null ? "" : habitHint.trim();
        String safeCaller = callerDisplayName == null ? "" : callerDisplayName.trim();
        String safeConvType = conversationType == null ? "" : conversationType.trim();
        RETRIEVAL_SCOPE.set(new RetrievalContext(safeKeys, safeConv, safeHint, safeCaller, safeConvType, isPublicMention));
        return new RetrievalScopeGuard(prev);
    }

    public static RetrievalContext currentRetrievalScope() {
        return RETRIEVAL_SCOPE.get();
    }

    public static String normalizeScope(String scope) {
        if (scope == null || scope.isBlank()) return SCOPE_PUBLIC;
        String up = scope.trim().toUpperCase(Locale.ROOT);
        if (SCOPE_PERSONAL.equals(up)) return SCOPE_PERSONAL;
        if (SCOPE_GROUP.equals(up)) return SCOPE_GROUP;
        if (SCOPE_INTERNAL.equals(up)) return SCOPE_INTERNAL;
        return SCOPE_PUBLIC;
    }

    public static boolean isOrgWideScope(String scope) {
        String s = normalizeScope(scope);
        return SCOPE_PUBLIC.equals(s) || SCOPE_INTERNAL.equals(s);
    }

    public record ScoredMemory(ConsultationMemoryDocument memory, double score) {}
    public record ScoredOfficialDoc(KnowledgeBaseDocument doc, double score) {}
    public record PolishDraftResult(
            String question,
            String answer,
            String category,
            String department,
            List<String> tags,
            String suggestedScope,
            int piiRedactedCount,
            boolean usedGemini,
            String conflictId,
            double conflictSimilarity,
            String conflictQuestion,
            String conflictAnswer
    ) {}
    public record SimulationResult(
            String answer,
            double confidenceScore,
            String routingDecision,
            boolean shouldHandoffToHuman,
            boolean isSecurityBlocked,
            List<Map<String, Object>> matchedMemories,
            List<Map<String, Object>> matchedDocs
    ) {}
    public record ContributorStat(
            String contributorName,
            String role,
            String department,
            int approvedCount,
            int totalReuses,
            int helpfulCount
    ) {}
    public record KnowledgeGap(String question, int askCount, double avgConfidence, String lastAskedAt) {}
    public record AnalyticsSnapshot(
            int totalMemories,
            int approvedMemories,
            int pendingReviewCount,
            int needsReviewCount,
            int supersededCount,
            int totalQueries,
            int autoAnsweredCount,
            int copilotAssistCount,
            int escalatedCount,
            double deflectionRatePercent,
            int helpfulFeedbackCount,
            int unhelpfulFeedbackCount,
            double satisfactionRatePercent,
            List<ContributorStat> topContributors,
            List<KnowledgeGap> knowledgeGaps
    ) {}

    private final ConsultationMemoryRepository memoryRepository;
    private final ChatbotQueryLogRepository queryLogRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final DatabaseService databaseService;
    private final GeminiAiService geminiAiService;

    private final ConcurrentHashMap<String, ConsultationMemoryDocument> memoryMirror = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ChatbotQueryLogDocument> queryLogMirror = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, KnowledgeBaseDocument> officialKbMirror = new ConcurrentHashMap<>();
    private final Set<String> syncedRemoteMemoryIds = ConcurrentHashMap.newKeySet();
    private final Set<String> syncedRemoteKbIds = ConcurrentHashMap.newKeySet();
    private volatile long memoriesLoadedAtMs = 0L;
    private volatile long officialKbLoadedAtMs = 0L;
    private volatile long queryLogsLoadedAtMs = 0L;

    private final ExecutorService distillationExecutor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "pulsedesk-knowledge-distill");
        t.setDaemon(true);
        return t;
    });

    public OrgKnowledgeInheritanceService(
            ConsultationMemoryRepository memoryRepository,
            ChatbotQueryLogRepository queryLogRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            DatabaseService databaseService,
            GeminiAiService geminiAiService
    ) {
        this.memoryRepository = memoryRepository;
        this.queryLogRepository = queryLogRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.databaseService = databaseService;
        this.geminiAiService = geminiAiService;
    }

    /**
     * Chạy nền chưng cất tri thức từ lịch sử một cuộc hội thoại vừa hoàn tất.
     */
    public CompletableFuture<Optional<ConsultationMemoryDocument>> distillFromConversationAsync(
            String conversationId,
            String resolvedByUserId,
            String resolvedByName,
            String resolvedByRole
    ) {
        return CompletableFuture.supplyAsync(() -> {
            if (conversationId == null || conversationId.isBlank()) {
                return Optional.empty();
            }
            try {
                List<MessageDocument> messages = databaseService.getConversationMessagesAsync(conversationId)
                        .get(4, TimeUnit.SECONDS);
                if (messages == null || messages.size() < 2) {
                    return Optional.empty();
                }

                boolean isInternalConv = conversationId.startsWith("dm_") || conversationId.startsWith("grp_") || conversationId.startsWith("group_");

                String detectedCustomerName = null;
                List<String> questionTurns = new ArrayList<>();
                List<String> answerTurns = new ArrayList<>();
                String latestContributorId = resolvedByUserId;
                String latestContributorName = resolvedByName;
                String latestContributorRole = resolvedByRole;

                if (!isInternalConv) {
                    for (MessageDocument m : messages) {
                        if (m == null || m.isRecalled() || m.getContent() == null) continue;
                        String content = m.getContent().trim();
                        if (content.length() < 6 || isAiBoilerplateText(content)) continue;
                        if (m.getSenderType() == SenderType.CUSTOMER) {
                            if (detectedCustomerName == null && m.getSenderName() != null && !m.getSenderName().isBlank()) {
                                detectedCustomerName = m.getSenderName().trim();
                            }
                            questionTurns.add(content);
                        } else if (m.getSenderType() == SenderType.STAFF || m.getSenderType() == SenderType.ADMIN) {
                            if (!questionTurns.isEmpty()) {
                                answerTurns.add(content);
                            }
                            if (m.getSenderId() != null && !m.getSenderId().isBlank()) {
                                latestContributorId = m.getSenderId();
                            }
                            if (m.getSenderName() != null && !m.getSenderName().isBlank()) {
                                latestContributorName = m.getSenderName();
                            }
                            if (m.getSenderType() == SenderType.ADMIN) {
                                latestContributorRole = "ADMIN";
                            }
                        }
                    }
                } else {
                    List<MessageDocument> nonSystem = messages.stream()
                            .filter(m -> m != null
                                    && !m.isRecalled()
                                    && m.getSenderType() != SenderType.SYSTEM
                                    && m.getSenderType() != SenderType.AI_ASSISTANT
                                    && m.getContent() != null
                                    && m.getContent().trim().length() >= 8
                                    && !isAiBoilerplateText(m.getContent()))
                            .toList();
                    if (nonSystem.size() >= 2) {
                        MessageDocument pickedQ = null;
                        List<MessageDocument> pickedAnswers = new ArrayList<>();
                        if (nonSystem.size() > 2) {
                            for (int i = nonSystem.size() - 2; i >= 0; i--) {
                                MessageDocument candidateQ = nonSystem.get(i);
                                if (!looksLikeSubstantiveQuestion(candidateQ.getContent())) {
                                    continue;
                                }
                                String qSender = candidateQ.getSenderId() != null ? candidateQ.getSenderId() : "";
                                List<MessageDocument> replies = new ArrayList<>();
                                List<MessageDocument> sameSenderReplies = new ArrayList<>();
                                for (int j = i + 1; j < nonSystem.size() && replies.size() < 3; j++) {
                                    MessageDocument r = nonSystem.get(j);
                                    String rContent = r.getContent().trim();
                                    if (rContent.length() < 20) continue;
                                    String rSender = r.getSenderId() != null ? r.getSenderId() : "";
                                    if (!qSender.isBlank() && !rSender.equalsIgnoreCase(qSender)) {
                                        replies.add(r);
                                    } else {
                                        sameSenderReplies.add(r);
                                    }
                                }
                                if (replies.isEmpty() && !sameSenderReplies.isEmpty()) {
                                    replies.addAll(sameSenderReplies.subList(0, Math.min(3, sameSenderReplies.size())));
                                }
                                if (!replies.isEmpty()) {
                                    pickedQ = candidateQ;
                                    pickedAnswers.addAll(replies);
                                    break;
                                }
                            }
                        }
                        if (pickedQ == null || pickedAnswers.isEmpty()) {
                            pickedQ = nonSystem.get(nonSystem.size() - 2);
                            pickedAnswers.add(nonSystem.get(nonSystem.size() - 1));
                        }
                        questionTurns.add(pickedQ.getContent().trim());
                        MessageDocument primaryAns = pickedAnswers.get(0);
                        for (MessageDocument ans : pickedAnswers) {
                            answerTurns.add(ans.getContent().trim());
                            if (ans.getContent().trim().length() > primaryAns.getContent().trim().length()) {
                                primaryAns = ans;
                            }
                        }
                        if (primaryAns.getSenderId() != null && !primaryAns.getSenderId().isBlank()) {
                            latestContributorId = primaryAns.getSenderId();
                        }
                        if (primaryAns.getSenderName() != null && !primaryAns.getSenderName().isBlank()) {
                            latestContributorName = primaryAns.getSenderName();
                        }
                        if (primaryAns.getSenderType() != null) {
                            latestContributorRole = switch (primaryAns.getSenderType()) {
                                case ADMIN -> "ADMIN";
                                case STAFF -> "STAFF";
                                default -> "CUSTOMER";
                            };
                        }
                    }
                }

                if (questionTurns.isEmpty() || answerTurns.isEmpty()) {
                    return Optional.empty();
                }

                String rawQuestion = String.join("\n", questionTurns.subList(Math.max(0, questionTurns.size() - 2), questionTurns.size()));
                String rawAnswer = String.join("\n", answerTurns.subList(Math.max(0, answerTurns.size() - 3), answerTurns.size()));

                String cleanQ = PiiRedactor.redact(rawQuestion, detectedCustomerName).redactedText();
                String cleanA = PiiRedactor.redact(rawAnswer, detectedCustomerName).redactedText();
                if (cleanQ.length() < 6 || cleanA.length() < 8) {
                    return Optional.empty();
                }

                String category = inferCategory(cleanQ + " " + cleanA);
                List<String> tags = new ArrayList<>(VietnameseSemanticScorer.extractConceptTags(cleanQ + " " + cleanA));

                if (geminiAiService != null && geminiAiService.isConfigured()) {
                    try {
                        var distilledOpt = geminiAiService.distillConsultationQaAsync(cleanQ, cleanA)
                                .get(5, TimeUnit.SECONDS);
                        if (distilledOpt != null && distilledOpt.isPresent()) {
                            var distilled = distilledOpt.get();
                            if (distilled.question() != null && distilled.question().trim().length() >= 8) {
                                cleanQ = PiiRedactor.redact(distilled.question(), detectedCustomerName).redactedText();
                            }
                            if (distilled.answer() != null && distilled.answer().trim().length() >= 10) {
                                cleanA = PiiRedactor.redact(distilled.answer(), detectedCustomerName).redactedText();
                            }
                            if (distilled.category() != null && !distilled.category().isBlank()) {
                                category = distilled.category().trim();
                            }
                            if (distilled.tags() != null && !distilled.tags().isEmpty()) {
                                tags = new ArrayList<>(distilled.tags());
                            }
                        }
                    } catch (Exception ex) {
                        log.debug("Fallback chưng cất nội bộ cho {}: {}", conversationId, ex.getMessage());
                    }
                }

                String scope = resolveLearningScopeForConversation(conversationId);
                String ownerKey = SCOPE_PERSONAL.equals(scope)
                        ? com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(latestContributorId)
                        : null;
                String targetGroupId = SCOPE_GROUP.equals(scope) ? conversationId.trim() : null;

                if (!isSubstantiveConsultationPair(cleanQ, cleanA)) {
                    log.debug("Bỏ qua chưng cất câu trao đổi ngắn/xã giao tại [{}]", conversationId);
                    return Optional.empty();
                }

                Optional<ConsultationMemoryDocument> evolved = evolveOrTouchScopedMemory(
                        scope, ownerKey, targetGroupId, conversationId, cleanQ, cleanA, category, ""
                );
                if (evolved.isPresent()) {
                    return evolved;
                }

                String department = inferDepartment(category, latestContributorRole);
                boolean autoApprove = isAdminRole(latestContributorRole);
                ConsultationMemoryDocument saved = captureManualKnowledge(
                        cleanQ,
                        cleanA,
                        category,
                        department,
                        scope,
                        latestContributorId,
                        latestContributorName,
                        latestContributorRole,
                        conversationId,
                        "distill_" + System.currentTimeMillis(),
                        autoApprove,
                        false,
                        ownerKey,
                        targetGroupId
                );
                log.info("🧠 Đã chưng cất tri thức [{}] từ hội thoại [{}] của [{}] -> trạng thái [{}]",
                        saved.getScope(), conversationId, saved.getContributorName(), saved.getApprovalStatus());
                return Optional.of(saved);
            } catch (Exception ex) {
                log.warn("Không thể chưng cất tri thức từ hội thoại {}: {}", conversationId, ex.getMessage());
                return Optional.empty();
            }
        }, distillationExecutor);
    }

    private static String resolveLearningScopeForConversation(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return SCOPE_PERSONAL;
        }
        String conv = conversationId.trim();
        if (conv.startsWith("support_")) {
            return SCOPE_PUBLIC;
        }
        if (conv.startsWith("grp_") || conv.startsWith("group_")) {
            return SCOPE_GROUP;
        }
        return SCOPE_PERSONAL;
    }

    public static boolean isSubstantiveConsultationPair(String cleanQ, String cleanA) {
        if (cleanQ == null || cleanA == null) return false;
        String q = cleanQ.trim();
        String a = cleanA.trim();
        if (q.length() < 10 || a.length() < 18) return false;
        if (isAiBoilerplateText(q) || isAiBoilerplateText(a)) return false;

        String normA = VietnameseSemanticScorer.normalizeVietnamese(a);
        if (normA.isBlank()
                || normA.equals("mai nha")
                || normA.equals("ok")
                || normA.equals("oke")
                || normA.equals("okie")
                || normA.equals("chot nhe")
                || normA.equals("cam on")
                || normA.equals("da ro")
                || normA.equals("duoc roi")
                || normA.equals("de xem")
                || normA.equals("cho chut")
                || normA.equals("hahaha")
                || normA.equals("hehe")
                || normA.equals("vang")
                || normA.equals("uh")
                || normA.startsWith("ok chot")
                || normA.startsWith("ok nhe")
                || (normA.startsWith("cam on ") && normA.length() < 35)) {
            return false;
        }

        String[] aWords = normA.split("\\s+");
        if (aWords.length < 4) return false;
        int meaningfulWords = 0;
        for (String w : aWords) {
            if (w.length() >= 2) meaningfulWords++;
        }
        if (meaningfulWords < 3) return false;

        return q.contains("?") || looksLikeSubstantiveQuestion(q);
    }

    private static boolean looksLikeSubstantiveQuestion(String content) {
        if (content == null) return false;
        String trimmed = content.trim();
        if (trimmed.length() < 10) return false;
        if (trimmed.contains("?")) return true;
        String norm = VietnameseSemanticScorer.normalizeVietnamese(trimmed);
        return norm.contains("quy trinh")
                || norm.contains("cach ")
                || norm.contains("xu ly")
                || norm.contains("lam sao")
                || norm.contains("nhu the nao")
                || norm.contains("the nao")
                || norm.contains("tai sao")
                || norm.contains("bao lau")
                || norm.contains("cau hinh")
                || norm.contains("thu tu nao")
                || norm.contains("con khong")
                || norm.contains("con hang")
                || norm.contains("gia ")
                || norm.contains("bao nhieu")
                || norm.contains("tu van")
                || norm.contains("nen mua")
                || norm.contains("chon ")
                || norm.contains("laptop")
                || norm.contains("tra gop")
                || norm.contains("bao hanh")
                || norm.contains("doi moi")
                || norm.contains("nang cap")
                || norm.contains("ram")
                || norm.contains("ssd")
                || norm.contains("giao hang")
                || norm.contains("hoa don")
                || norm.contains("vat")
                || norm.contains("pin")
                || norm.contains("man hinh")
                || norm.contains("ho tro")
                || norm.contains("cho hoi")
                || norm.contains("co sac")
                || norm.contains("sac duoc")
                || norm.contains("co ho tro");
    }

    /**
     * Tự động học trí nhớ AI từ mọi cuộc hội thoại 2 chiều có nội dung tư vấn thực chất.
     * - Lọc chặt câu xã giao / trả lời quá ngắn ("mai nha", "ok")
     * - Cách ly đúng phạm vi: DM -> PERSONAL của người tư vấn, Group -> GROUP, Support -> PUBLIC_CUSTOMER
     * - Tiến hóa phiên bản (v1 -> v2) nếu hỏi lại cùng chủ đề với câu trả lời cập nhật
     */
    public CompletableFuture<Optional<ConsultationMemoryDocument>> autoLearnFromConversationAsync(
            String conversationId,
            String actorUserId,
            String actorName,
            String actorRole
    ) {
        return CompletableFuture.supplyAsync(() -> {
            if (conversationId == null || conversationId.isBlank()) {
                return Optional.empty();
            }
            try {
                List<MessageDocument> messages = databaseService.getConversationMessagesAsync(conversationId)
                        .get(4, TimeUnit.SECONDS);
                if (messages == null || messages.size() < 2) {
                    return Optional.empty();
                }

                List<MessageDocument> nonSystem = messages.stream()
                        .filter(m -> m != null
                                && !m.isRecalled()
                                && m.getSenderType() != SenderType.SYSTEM
                                && m.getSenderType() != SenderType.AI_ASSISTANT
                                && m.getContent() != null
                                && m.getContent().trim().length() >= 8
                                && !isAiBoilerplateText(m.getContent()))
                        .toList();
                if (nonSystem.size() < 2) {
                    return Optional.empty();
                }

                MessageDocument lastMsg = nonSystem.get(nonSystem.size() - 1);
                String lastSenderKey = normalizeSenderKey(lastMsg);
                MessageDocument prevOtherMsg = null;
                for (int i = nonSystem.size() - 2; i >= 0; i--) {
                    MessageDocument candidate = nonSystem.get(i);
                    String candidateKey = normalizeSenderKey(candidate);
                    if (!lastSenderKey.isBlank() && !candidateKey.isBlank() && !lastSenderKey.equals(candidateKey)) {
                        prevOtherMsg = candidate;
                        break;
                    }
                }
                if (prevOtherMsg == null) {
                    return Optional.empty();
                }

                String cleanQ = PiiRedactor.redact(prevOtherMsg.getContent().trim(), null).redactedText().trim();
                String cleanA = PiiRedactor.redact(lastMsg.getContent().trim(), null).redactedText().trim();
                if (!isSubstantiveConsultationPair(cleanQ, cleanA)) {
                    return Optional.empty();
                }

                String scope = resolveLearningScopeForConversation(conversationId);
                String contributorId = (lastMsg.getSenderId() != null && !lastMsg.getSenderId().isBlank())
                        ? lastMsg.getSenderId()
                        : actorUserId;
                String contributorName = (lastMsg.getSenderName() != null && !lastMsg.getSenderName().isBlank())
                        ? lastMsg.getSenderName()
                        : actorName;
                String contributorRole = lastMsg.getSenderType() != null
                        ? switch (lastMsg.getSenderType()) {
                    case ADMIN -> "ADMIN";
                    case STAFF -> "STAFF";
                    default -> "CUSTOMER";
                }
                        : actorRole;
                String ownerKey = SCOPE_PERSONAL.equals(scope)
                        ? com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(contributorId)
                        : null;
                String targetGroupId = SCOPE_GROUP.equals(scope) ? conversationId.trim() : null;
                String realSourceMsgId = (lastMsg.getId() != null && !lastMsg.getId().isBlank())
                        ? lastMsg.getId().trim()
                        : ("auto_" + System.currentTimeMillis());

                String category = inferCategory(cleanQ + " " + cleanA);
                if (geminiAiService != null && geminiAiService.isConfigured()) {
                    try {
                        var distilledOpt = geminiAiService.distillConsultationQaAsync(cleanQ, cleanA)
                                .get(4, TimeUnit.SECONDS);
                        if (distilledOpt != null && distilledOpt.isPresent()) {
                            var distilled = distilledOpt.get();
                            if (distilled.question() != null && distilled.question().trim().length() >= 8) {
                                cleanQ = PiiRedactor.redact(distilled.question(), null).redactedText().trim();
                            }
                            if (distilled.answer() != null && distilled.answer().trim().length() >= 10) {
                                cleanA = PiiRedactor.redact(distilled.answer(), null).redactedText().trim();
                            }
                            if (distilled.category() != null && !distilled.category().isBlank()) {
                                category = distilled.category().trim();
                            }
                        }
                    } catch (Exception ex) {
                        log.debug("Fallback tự học nội bộ cho {}: {}", conversationId, ex.getMessage());
                    }
                }

                if (!isSubstantiveConsultationPair(cleanQ, cleanA)) {
                    return Optional.empty();
                }

                Optional<ConsultationMemoryDocument> evolved = evolveOrTouchScopedMemory(
                        scope, ownerKey, targetGroupId, conversationId, cleanQ, cleanA, category, realSourceMsgId
                );
                if (evolved.isPresent()) {
                    return evolved;
                }

                String department = inferDepartment(category, contributorRole);
                ConsultationMemoryDocument saved = captureManualKnowledge(
                        cleanQ,
                        cleanA,
                        category,
                        department,
                        scope,
                        contributorId,
                        contributorName,
                        contributorRole,
                        conversationId,
                        realSourceMsgId,
                        false,
                        true,
                        ownerKey,
                        targetGroupId
                );
                saved.setReviewedBy("Tự động học từ hội thoại");
                saved.setReviewedAt(Instant.now());
                saved = saveMemory(saved);
                log.debug("Tự học trí nhớ AI [{}] từ [{}] -> trạng thái [{}]", saved.getScope(), conversationId, saved.getApprovalStatus());
                return Optional.of(saved);
            } catch (Exception ex) {
                log.warn("Không thể tự học trí nhớ AI từ hội thoại {}: {}", conversationId, ex.getMessage());
                return Optional.empty();
            }
        }, distillationExecutor);
    }

    private Optional<ConsultationMemoryDocument> evolveOrTouchScopedMemory(
            String scope,
            String ownerKey,
            String targetGroupId,
            String conversationId,
            String cleanQ,
            String cleanA,
            String category,
            String sourceMsgId
    ) {
        String resolvedScope = normalizeScope(scope);
        String normOwner = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(ownerKey);
        String normGroup = targetGroupId != null ? targetGroupId.trim() : "";
        String normQ = VietnameseSemanticScorer.normalizeVietnamese(cleanQ);
        String normA = VietnameseSemanticScorer.normalizeVietnamese(cleanA);

        ConsultationMemoryDocument bestSemanticMatch = null;
        double bestSim = 0.0;

        for (ConsultationMemoryDocument existing : loadAllMemories()) {
            String st = existing.getApprovalStatus() != null ? existing.getApprovalStatus().toUpperCase(Locale.ROOT) : "";
            if ("REJECTED".equals(st) || "SUPERSEDED".equals(st) || "DELETED".equals(st)) {
                continue;
            }
            String existingScope = normalizeScope(existing.getScope());
            if (!resolvedScope.equals(existingScope)) {
                continue;
            }
            if (SCOPE_PERSONAL.equals(resolvedScope)) {
                String existingOwner = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(existing.getOwnerUserId());
                if (normOwner.isBlank() || !normOwner.equals(existingOwner)) continue;
            } else if (SCOPE_GROUP.equals(resolvedScope)) {
                String existingGroup = existing.getTargetConversationId() != null ? existing.getTargetConversationId().trim() : "";
                if (normGroup.isBlank() || !normGroup.equals(existingGroup)) continue;
            }

            String existingNormQ = VietnameseSemanticScorer.normalizeVietnamese(existing.getCanonicalQuestion());
            String existingNormA = VietnameseSemanticScorer.normalizeVietnamese(existing.getVerifiedAnswer());
            if (normQ.equals(existingNormQ) && normA.equals(existingNormA)) {
                existing.setReuseCount(existing.getReuseCount() + 1);
                existing.setUpdatedAt(Instant.now());
                return Optional.of(saveMemory(existing));
            }
            if (hasConflictingModelNumbers(normQ, existingNormQ)) {
                continue;
            }
            double qSim = VietnameseSemanticScorer.lexicalConceptSimilarity(cleanQ, existing.getCanonicalQuestion());
            if (qSim >= 0.72 && qSim > bestSim) {
                bestSim = qSim;
                bestSemanticMatch = existing;
            }
        }

        if (bestSemanticMatch != null) {
            bestSemanticMatch.setVerifiedAnswer(cleanA);
            bestSemanticMatch.setVersion(Math.max(1, bestSemanticMatch.getVersion()) + 1);
            bestSemanticMatch.setReuseCount(bestSemanticMatch.getReuseCount() + 1);
            if (category != null && !category.isBlank()) {
                bestSemanticMatch.setCategory(category.trim());
            }
            if (sourceMsgId != null && !sourceMsgId.isBlank()) {
                bestSemanticMatch.setSourceMessageId(sourceMsgId.trim());
            }
            bestSemanticMatch.setTags(buildTags(
                    bestSemanticMatch.getCanonicalQuestion(),
                    cleanA,
                    bestSemanticMatch.getCategory()
            ));
            bestSemanticMatch.setEmbeddingVector(generateEmbeddingSafe(
                    bestSemanticMatch.getCanonicalQuestion() + "\n" + cleanA
            ));
            bestSemanticMatch.setReviewedBy("Tự cập nhật từ hội thoại");
            bestSemanticMatch.setReviewedAt(Instant.now());
            bestSemanticMatch.setUpdatedAt(Instant.now());
            return Optional.of(saveMemory(bestSemanticMatch));
        }
        return Optional.empty();
    }

    private static boolean hasConflictingModelNumbers(String normA, String normB) {
        Set<String> numsA = extractNumberTokens(normA);
        Set<String> numsB = extractNumberTokens(normB);
        return !numsA.isEmpty() && !numsB.isEmpty() && Collections.disjoint(numsA, numsB);
    }

    private static Set<String> extractNumberTokens(String normText) {
        Set<String> nums = new LinkedHashSet<>();
        if (normText == null || normText.isBlank()) {
            return nums;
        }
        var m = Pattern.compile("\\d+").matcher(normText);
        while (m.find()) {
            nums.add(m.group());
        }
        return nums;
    }

    /**
     * Nhận diện các mẫu câu phản hồi tự động do AI sinh ra để không tự học ngược vào Trí nhớ AI
     * (tránh vòng lặp tự ô nhiễm khi người dùng bấm "Gửi vào chat" từ AI Box).
     */
    public static boolean isAiBoilerplateText(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        // normalizeVietnamese thay ký tự '/', '(', ':', '-' bằng dấu cách nên cần so khớp theo chuỗi đã tách dấu cách
        String n = VietnameseSemanticScorer.normalizeVietnamese(text);
        return n.startsWith("cac dau viec goi y tu doan chat")
                || n.startsWith("tom tat cuoc hoi thoai")
                || n.startsWith("tom tat nhanh")
                || n.startsWith("da em cam on anh chi da trao doi")
                || n.startsWith("da em da nhan duoc tin nhan ve")
                || n.startsWith("da em da tiep nhan thong tin")
                || n.startsWith("theo doan chat gan day")
                || n.contains("xac nhan lai ket qua xu ly voi nguoi trao doi de luu tri nho ai chuan")
                || n.contains("nguon tri nho ai")
                || n.contains("nguon tai lieu chinh thuc")
                || (n.contains("ve noi dung") && n.contains("kinh nghiem tu van cskh"));
    }

    private static String normalizeSenderKey(MessageDocument msg) {
        if (msg == null) return "";
        String raw = (msg.getSenderId() != null && !msg.getSenderId().isBlank())
                ? msg.getSenderId()
                : (msg.getSenderName() != null ? msg.getSenderName() : "");
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private Optional<ConsultationMemoryDocument> touchDuplicateMemory(String conversationId, String cleanQ, String cleanA) {
        String normQ = VietnameseSemanticScorer.normalizeVietnamese(cleanQ);
        String normA = VietnameseSemanticScorer.normalizeVietnamese(cleanA);
        for (ConsultationMemoryDocument existing : loadAllMemories()) {
            if (conversationId.equals(existing.getSourceConversationId())
                    && !"REJECTED".equalsIgnoreCase(existing.getApprovalStatus())
                    && normQ.equals(VietnameseSemanticScorer.normalizeVietnamese(existing.getCanonicalQuestion()))
                    && normA.equals(VietnameseSemanticScorer.normalizeVietnamese(existing.getVerifiedAnswer()))) {
                existing.setUpdatedAt(Instant.now());
                return Optional.of(saveMemory(existing));
            }
        }
        return Optional.empty();
    }

    /**
     * Lưu tri thức mới (từ nút "Lưu làm tri thức chung" trong khung chat hoặc form Quản trị/Knowledge Gap).
     */
    public ConsultationMemoryDocument captureManualKnowledge(
            String question,
            String answer,
            String category,
            String department,
            String scope,
            String contributorId,
            String contributorName,
            String contributorRole,
            String sourceConversationId,
            String sourceMessageId,
            boolean autoApproveIfAdmin
    ) {
        return captureManualKnowledge(
                question,
                answer,
                category,
                department,
                scope,
                contributorId,
                contributorName,
                contributorRole,
                sourceConversationId,
                sourceMessageId,
                autoApproveIfAdmin,
                false
        );
    }

    public ConsultationMemoryDocument captureManualKnowledge(
            String question,
            String answer,
            String category,
            String department,
            String scope,
            String contributorId,
            String contributorName,
            String contributorRole,
            String sourceConversationId,
            String sourceMessageId,
            boolean autoApproveIfAdmin,
            boolean forceApproveIfNoConflict
    ) {
        return captureManualKnowledge(
                question, answer, category, department, scope,
                contributorId, contributorName, contributorRole,
                sourceConversationId, sourceMessageId,
                autoApproveIfAdmin, forceApproveIfNoConflict,
                null, null
        );
    }

    public ConsultationMemoryDocument captureManualKnowledge(
            String question,
            String answer,
            String category,
            String department,
            String scope,
            String contributorId,
            String contributorName,
            String contributorRole,
            String sourceConversationId,
            String sourceMessageId,
            boolean autoApproveIfAdmin,
            boolean forceApproveIfNoConflict,
            String ownerUserId,
            String targetConversationId
    ) {
        String safeA = PiiRedactor.redact(answer, null).redactedText().trim();
        String rawQuestionInput = question != null ? question : "";
        String safeQ = PiiRedactor.redact(rawQuestionInput, null).redactedText().trim();
        if (safeA.isBlank()) {
            throw new IllegalArgumentException("Câu trả lời chuẩn không được để trống!");
        }

        String resolvedCategory = (category != null && !category.isBlank())
                ? category.trim()
                : inferCategory(safeQ + " " + safeA);

        if (isGenericPlaceholderQuestion(safeQ)) {
            String upgradedQ = "";
            if (geminiAiService != null && geminiAiService.isConfigured()) {
                try {
                    var distilledOpt = geminiAiService.distillConsultationQaAsync(
                            safeQ.isBlank() ? "Khách hàng cần tư vấn về tình huống này" : safeQ,
                            safeA
                    ).get(4, TimeUnit.SECONDS);
                    if (distilledOpt != null && distilledOpt.isPresent()) {
                        var distilled = distilledOpt.get();
                        if (distilled.question() != null && !isGenericPlaceholderQuestion(distilled.question())) {
                            upgradedQ = PiiRedactor.redact(distilled.question(), null).redactedText().trim();
                        }
                        if ((category == null || category.isBlank())
                                && distilled.category() != null && !distilled.category().isBlank()) {
                            resolvedCategory = distilled.category().trim();
                        }
                    }
                } catch (Exception ex) {
                    log.debug("Fallback tự đặt câu hỏi chuẩn cho manual capture: {}", ex.getMessage());
                }
            }
            if (upgradedQ.isBlank()) {
                upgradedQ = synthesizeCanonicalQuestion(safeQ, safeA, resolvedCategory);
            }
            safeQ = upgradedQ;
        }
        if (safeQ.isBlank()) {
            throw new IllegalArgumentException("Câu hỏi và câu trả lời chuẩn không được để trống!");
        }
        String resolvedRole = (contributorRole != null && !contributorRole.isBlank())
                ? contributorRole.trim().toUpperCase(Locale.ROOT)
                : "STAFF";
        String resolvedDept = (department != null && !department.isBlank())
                ? department.trim()
                : inferDepartment(resolvedCategory, resolvedRole);
        String resolvedScope = normalizeScope(scope);
        String resolvedOwner = null;
        String resolvedTargetConv = null;
        if (SCOPE_PERSONAL.equals(resolvedScope)) {
            String candidate = (ownerUserId != null && !ownerUserId.isBlank()) ? ownerUserId : contributorId;
            resolvedOwner = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(candidate);
            if (resolvedOwner.isBlank()) {
                throw new IllegalArgumentException("Thiếu chủ sở hữu cho tri thức cá nhân.");
            }
        } else if (SCOPE_GROUP.equals(resolvedScope)) {
            resolvedTargetConv = (targetConversationId != null && !targetConversationId.isBlank())
                    ? targetConversationId.trim()
                    : (sourceConversationId != null ? sourceConversationId.trim() : "");
            if (resolvedTargetConv.isBlank()) {
                throw new IllegalArgumentException("Thiếu nhóm chat cho tri thức nhóm.");
            }
        }

        List<Double> embedding = generateEmbeddingSafe(safeQ + "\n" + safeA);
        ConflictCandidate conflict = detectBestConflict(safeQ, safeA, embedding, null, resolvedScope, resolvedOwner, resolvedTargetConv);

        ConsultationMemoryDocument doc = new ConsultationMemoryDocument();
        doc.setCanonicalQuestion(safeQ);
        doc.setVerifiedAnswer(safeA);
        doc.setCategory(resolvedCategory);
        doc.setDepartment(resolvedDept);
        doc.setTags(buildTags(safeQ, safeA, resolvedCategory));
        doc.setContributorId(contributorId != null && !contributorId.isBlank() ? contributorId.trim() : "staff_org");
        doc.setContributorName(contributorName != null && !contributorName.isBlank() ? contributorName.trim() : "Tư vấn viên PulseDesk");
        doc.setContributorRole(resolvedRole);
        doc.setSourceConversationId(sourceConversationId != null ? sourceConversationId : "");
        doc.setSourceMessageId(sourceMessageId != null ? sourceMessageId : "");
        doc.setScope(resolvedScope);
        doc.setOwnerUserId(resolvedOwner);
        doc.setTargetConversationId(resolvedTargetConv);
        doc.setEmbeddingVector(embedding);
        doc.setPiiRedacted(true);
        doc.setCreatedAt(Instant.now());
        doc.setUpdatedAt(Instant.now());

        if (conflict != null) {
            doc.setConflictWithMemoryId(conflict.memory.getId());
            doc.setConflictSimilarity(conflict.similarity);
        }

        if (SCOPE_PERSONAL.equals(resolvedScope) || SCOPE_GROUP.equals(resolvedScope)) {
            doc.setApprovalStatus("APPROVED");
            doc.setReviewedBy(doc.getContributorName());
            doc.setReviewedAt(Instant.now());
        } else if (forceApproveIfNoConflict && conflict == null) {
            doc.setApprovalStatus("APPROVED");
            doc.setReviewedBy("Tự động học từ hội thoại");
            doc.setReviewedAt(Instant.now());
        } else if (autoApproveIfAdmin && isAdminRole(resolvedRole) && conflict == null) {
            doc.setApprovalStatus("APPROVED");
            doc.setReviewedBy(doc.getContributorName());
            doc.setReviewedAt(Instant.now());
        } else {
            doc.setApprovalStatus("PENDING_REVIEW");
        }

        return saveMemory(doc);
    }

    /**
     * Admin duyệt / sửa / thay thế phiên bản cũ / từ chối hoặc xóa tri thức kế thừa.
     */
    public Optional<ConsultationMemoryDocument> reviewMemory(
            String memoryId,
            String action,
            String reviewerName,
            String editedQuestion,
            String editedAnswer,
            String editedCategory,
            String editedScope
    ) {
        if (memoryId == null || memoryId.isBlank() || action == null || action.isBlank()) {
            return Optional.empty();
        }
        Optional<ConsultationMemoryDocument> targetOpt = findMemoryById(memoryId.trim());
        if (targetOpt.isEmpty()) {
            return Optional.empty();
        }
        ConsultationMemoryDocument doc = targetOpt.get();
        String normAction = action.trim().toUpperCase(Locale.ROOT);

        if ("DELETE".equals(normAction)) {
            memoryMirror.remove(doc.getId());
            syncedRemoteMemoryIds.remove(doc.getId());
            memoriesLoadedAtMs = 0L;
            try {
                memoryRepository.deleteById(doc.getId());
            } catch (Exception ex) {
                log.debug("Lỗi xóa memory khỏi SQLite {}: {}", doc.getId(), ex.getMessage());
            }
            doc.setApprovalStatus("DELETED");
            return Optional.of(doc);
        }

        boolean contentChanged = false;
        if (editedQuestion != null && !editedQuestion.isBlank()) {
            String cleanQ = PiiRedactor.redact(editedQuestion, null).redactedText();
            if (!cleanQ.equals(doc.getCanonicalQuestion())) {
                doc.setCanonicalQuestion(cleanQ);
                contentChanged = true;
            }
        }
        if (editedAnswer != null && !editedAnswer.isBlank()) {
            String cleanA = PiiRedactor.redact(editedAnswer, null).redactedText();
            if (!cleanA.equals(doc.getVerifiedAnswer())) {
                doc.setVerifiedAnswer(cleanA);
                contentChanged = true;
            }
        }
        if (editedCategory != null && !editedCategory.isBlank()) {
            doc.setCategory(editedCategory.trim());
        }
        if (editedScope != null && !editedScope.isBlank()) {
            String nextScope = normalizeScope(editedScope);
            if (isOrgWideScope(nextScope)) {
                doc.setScope(nextScope);
                doc.setOwnerUserId(null);
                doc.setTargetConversationId(null);
            } else if (SCOPE_PERSONAL.equals(nextScope) && !SCOPE_PERSONAL.equals(doc.getScope())) {
                doc.setScope(SCOPE_PERSONAL);
                String fallbackOwner = (doc.getOwnerUserId() != null && !doc.getOwnerUserId().isBlank())
                        ? doc.getOwnerUserId()
                        : doc.getContributorId();
                doc.setOwnerUserId(com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(fallbackOwner));
                doc.setTargetConversationId(null);
            }
        }
        if (contentChanged) {
            doc.setTags(buildTags(doc.getCanonicalQuestion(), doc.getVerifiedAnswer(), doc.getCategory()));
            doc.setEmbeddingVector(generateEmbeddingSafe(doc.getCanonicalQuestion() + "\n" + doc.getVerifiedAnswer()));
        }

        switch (normAction) {
            case "APPROVE_REPLACE_CONFLICT" -> {
                String conflictId = doc.getConflictWithMemoryId();
                if (conflictId != null && !conflictId.isBlank()) {
                    findMemoryById(conflictId).ifPresent(oldDoc -> {
                        oldDoc.setApprovalStatus("SUPERSEDED");
                        oldDoc.setUpdatedAt(Instant.now());
                        saveMemory(oldDoc);
                        doc.setVersion(Math.max(2, oldDoc.getVersion() + 1));
                        doc.setSupersedesMemoryId(oldDoc.getId());
                    });
                }
                doc.setConflictWithMemoryId(null);
                doc.setConflictSimilarity(0.0);
                doc.setApprovalStatus("APPROVED");
            }
            case "APPROVE" -> {
                doc.setApprovalStatus("APPROVED");
                doc.setConflictWithMemoryId(null);
                doc.setConflictSimilarity(0.0);
            }
            case "EDIT" -> {
                if (doc.getApprovalStatus() == null || doc.getApprovalStatus().isBlank()
                        || "PENDING_REVIEW".equalsIgnoreCase(doc.getApprovalStatus())
                        || "NEEDS_REVIEW".equalsIgnoreCase(doc.getApprovalStatus())) {
                    doc.setApprovalStatus("APPROVED");
                }
                if (contentChanged) {
                    doc.setVersion(Math.max(1, doc.getVersion()) + 1);
                }
                doc.setConflictWithMemoryId(null);
                doc.setConflictSimilarity(0.0);
            }
            case "PROMOTE_TO_SHARED" -> {
                doc.setScope(SCOPE_PUBLIC);
                doc.setOwnerUserId(null);
                doc.setTargetConversationId(null);
                doc.setApprovalStatus("APPROVED");
                doc.setConflictWithMemoryId(null);
                doc.setConflictSimilarity(0.0);
            }
            case "REJECT" -> doc.setApprovalStatus("REJECTED");
            case "NEEDS_REVIEW" -> doc.setApprovalStatus("NEEDS_REVIEW");
            default -> {
                return Optional.empty();
            }
        }

        doc.setReviewedBy(reviewerName != null && !reviewerName.isBlank() ? reviewerName.trim() : "Administrator");
        doc.setReviewedAt(Instant.now());
        doc.setUpdatedAt(Instant.now());
        return Optional.of(saveMemory(doc));
    }

    /**
     * Nạp tài liệu chính thức (tự chia chunk ~650 ký tự nếu dài & sinh Embedding).
     */
    public List<KnowledgeBaseDocument> ingestOfficialDocument(
            String title,
            String category,
            String content,
            List<String> tags,
            boolean internalOnly,
            String authorName
    ) {
        if (title == null || title.isBlank() || content == null || content.isBlank()) {
            throw new IllegalArgumentException("Tiêu đề và nội dung tài liệu không được để trống!");
        }
        String cleanTitle = title.trim();
        String cleanCategory = (category != null && !category.isBlank()) ? category.trim() : "Quy chuẩn SME";
        String cleanContent = PiiRedactor.redact(content, null).redactedText();

        List<String> chunks = splitIntoChunks(cleanContent, 650, 80);
        List<String> normalizedTags = tags != null && !tags.isEmpty()
                ? tags
                : buildTags(cleanTitle, cleanContent, cleanCategory);

        List<KnowledgeBaseDocument> savedChunks = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            String chunkText = chunks.get(i);
            String chunkTitle = chunks.size() == 1 ? cleanTitle : cleanTitle + " (Phần " + (i + 1) + "/" + chunks.size() + ")";
            KnowledgeBaseDocument doc = new KnowledgeBaseDocument(
                    chunkTitle,
                    chunkText,
                    authorName != null && !authorName.isBlank() ? authorName : "Quản trị tri thức PulseDesk",
                    normalizedTags
            );
            doc.setCategory(cleanCategory);
            doc.setInternalOnly(internalOnly);
            doc.setEmbeddingVector(generateEmbeddingSafe(chunkTitle + "\n" + chunkText));
            doc.setCreatedAt(Instant.now());
            doc.setUpdatedAt(Instant.now());
            savedChunks.add(saveOfficialDoc(doc));
        }
        return savedChunks;
    }

    public PolishDraftResult polishKnowledgeDraft(
            String rawQuestion,
            String rawAnswer,
            String categoryHint,
            String excludeId
    ) {
        var redQ = PiiRedactor.redact(rawQuestion != null ? rawQuestion : "", null);
        var redA = PiiRedactor.redact(rawAnswer != null ? rawAnswer : "", null);
        int redactedCount = redQ.redactedCount() + redA.redactedCount();

        String cleanA = redA.redactedText().replaceAll("\\s+", " ").trim();
        String cleanQ = redQ.redactedText().replaceAll("\\s+", " ").trim();
        if (cleanA.isBlank() && cleanQ.isBlank()) {
            throw new IllegalArgumentException("Cần nhập ít nhất Câu hỏi hoặc Câu trả lời để AI chuẩn hóa.");
        }

        String inferredCat = (categoryHint != null && !categoryHint.isBlank()
                && !"Kinh nghiệm Tư vấn CSKH".equalsIgnoreCase(categoryHint.trim()))
                ? categoryHint.trim()
                : inferCategory(cleanQ + " " + cleanA);

        boolean usedGemini = false;
        if (geminiAiService != null && geminiAiService.isConfigured() && !cleanA.isBlank()) {
            try {
                String promptQ = isGenericPlaceholderQuestion(cleanQ)
                        ? "Khách hàng cần hỏi tình huống CSKH liên quan đến câu trả lời sau"
                        : cleanQ;
                var distilledOpt = geminiAiService.distillConsultationQaAsync(promptQ, cleanA)
                        .get(5, TimeUnit.SECONDS);
                if (distilledOpt != null && distilledOpt.isPresent()) {
                    var distilled = distilledOpt.get();
                    if (distilled.question() != null && !isGenericPlaceholderQuestion(distilled.question())) {
                        var polishedQ = PiiRedactor.redact(distilled.question(), null);
                        cleanQ = polishedQ.redactedText().trim();
                        redactedCount += polishedQ.redactedCount();
                        usedGemini = true;
                    }
                    if (distilled.answer() != null && distilled.answer().trim().length() >= 10) {
                        var polishedA = PiiRedactor.redact(distilled.answer(), null);
                        cleanA = polishedA.redactedText().trim();
                        redactedCount += polishedA.redactedCount();
                        usedGemini = true;
                    }
                    if ((categoryHint == null || categoryHint.isBlank()
                            || "Kinh nghiệm Tư vấn CSKH".equalsIgnoreCase(categoryHint.trim()))
                            && distilled.category() != null && !distilled.category().isBlank()) {
                        inferredCat = distilled.category().trim();
                    }
                }
            } catch (Exception ex) {
                log.debug("Fallback chuẩn hóa tri thức nội bộ: {}", ex.getMessage());
            }
        }

        if (isGenericPlaceholderQuestion(cleanQ)) {
            cleanQ = synthesizeCanonicalQuestion(cleanQ, cleanA, inferredCat);
        }

        String resolvedDept = inferDepartment(inferredCat, "STAFF");
        List<String> tags = buildTags(cleanQ, cleanA, inferredCat);
        String lowerAll = VietnameseSemanticScorer.normalizeVietnamese(cleanQ + " " + cleanA);
        String suggestedScope = (lowerAll.contains("noi bo") || lowerAll.contains("port ")
                || lowerAll.contains("admin") || lowerAll.contains("redis"))
                ? "INTERNAL_ONLY"
                : "PUBLIC_CUSTOMER";

        List<Double> embedding = generateEmbeddingSafe(cleanQ + "\n" + cleanA);
        String cleanExclude = (excludeId != null && !excludeId.isBlank()) ? excludeId.trim() : null;
        ConflictCandidate conflict = detectBestConflict(cleanQ, cleanA, embedding, cleanExclude);

        return new PolishDraftResult(
                cleanQ,
                cleanA,
                inferredCat,
                resolvedDept,
                tags,
                suggestedScope,
                redactedCount,
                usedGemini,
                conflict != null && conflict.memory().getId() != null ? conflict.memory().getId() : "",
                conflict != null ? Math.round(conflict.similarity() * 1000.0) / 1000.0 : 0.0,
                conflict != null ? conflict.memory().getCanonicalQuestion() : "",
                conflict != null ? conflict.memory().getVerifiedAnswer() : ""
        );
    }

    public SimulationResult simulateQuery(String rawQuestion, boolean allowInternal) {
        String cleanPrompt = rawQuestion != null ? rawQuestion.trim() : "";
        if (cleanPrompt.isBlank()) {
            throw new IllegalArgumentException("Câu hỏi thử nghiệm không được để trống!");
        }
        if (SIMULATION_INJECTION_PATTERN.matcher(cleanPrompt).find()) {
            return new SimulationResult(
                    "Cảnh báo an ninh: Câu hỏi chứa cấu trúc Prompt Injection bị chặn bởi lớp bảo vệ.",
                    0.0,
                    "SECURITY_BLOCKED",
                    true,
                    true,
                    List.of(),
                    List.of()
            );
        }

        List<Double> queryVector = generateEmbeddingSafe(cleanPrompt);
        List<ScoredMemory> memories = searchInheritedMemories(cleanPrompt, queryVector, allowInternal, 3);
        List<ScoredOfficialDoc> docs = searchOfficialDocsHybrid(cleanPrompt, queryVector, allowInternal, 3);

        double topOfficial = docs.isEmpty() ? 0.0 : docs.get(0).score();
        double topInherited = memories.isEmpty() ? 0.0 : memories.get(0).score();
        double confidenceScore = Math.max(topOfficial, topInherited);

        int strongSupportCount = 0;
        for (var so : docs) {
            if (so.score() >= 0.40) strongSupportCount++;
        }
        for (var sm : memories) {
            if (sm.score() >= 0.40) strongSupportCount++;
        }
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

        String answer;
        if (shouldHandoff) {
            answer = String.format(
                    Locale.ROOT,
                    "Hiện chưa có tri thức đạt độ tin cậy tối thiểu (Độ khớp: %d%% < 38%%). Khi khách hỏi câu này, AI sẽ chuyển thẳng cho nhân viên trực ca kèm gợi ý bổ sung tri thức.",
                    Math.round(confidenceScore * 100)
            );
        } else {
            try {
                answer = geminiAiService.generateHybridRagResponseAsync(
                        cleanPrompt,
                        List.of(),
                        docs,
                        memories,
                        allowInternal ? "STAFF" : "CUSTOMER",
                        "CHATBOT"
                ).get(12, TimeUnit.SECONDS);
            } catch (Exception ex) {
                log.debug("Fallback tổng hợp mô phỏng: {}", ex.getMessage());
                answer = memories.isEmpty()
                        ? docs.get(0).doc().getContent()
                        : memories.get(0).memory().getVerifiedAnswer();
            }
        }

        List<Map<String, Object>> matchedMemMaps = memories.stream().map(sm -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", sm.memory().getId() != null ? sm.memory().getId() : "");
            m.put("title", sm.memory().getCanonicalQuestion() != null ? sm.memory().getCanonicalQuestion() : "");
            m.put("category", sm.memory().getCategory() != null ? sm.memory().getCategory() : "");
            m.put("contributorName", allowInternal
                    ? (sm.memory().getContributorName() != null ? sm.memory().getContributorName() : "")
                    : (sm.memory().getDepartment() != null ? sm.memory().getDepartment() : "Bộ phận CSKH"));
            m.put("score", Math.round(sm.score() * 1000.0) / 1000.0);
            return m;
        }).toList();

        List<Map<String, Object>> matchedDocMaps = docs.stream().map(sd -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", sd.doc().getId() != null ? sd.doc().getId() : "");
            m.put("title", sd.doc().getTitle() != null ? sd.doc().getTitle() : "");
            m.put("category", sd.doc().getCategory() != null ? sd.doc().getCategory() : "");
            m.put("contributorName", sd.doc().getSource() != null ? sd.doc().getSource() : "Tài liệu SME");
            m.put("score", Math.round(sd.score() * 1000.0) / 1000.0);
            return m;
        }).toList();

        return new SimulationResult(
                answer != null ? answer : "",
                confidenceScore,
                routingDecision,
                shouldHandoff,
                false,
                matchedMemMaps,
                matchedDocMaps
        );
    }

    public List<KnowledgeBaseDocument> listOfficialDocs(boolean allowInternal) {
        return loadAllOfficialDocs().stream()
                .filter(d -> allowInternal || !d.isInternalOnly())
                .sorted((a, b) -> {
                    Instant t1 = a.getUpdatedAt() != null ? a.getUpdatedAt() : Instant.EPOCH;
                    Instant t2 = b.getUpdatedAt() != null ? b.getUpdatedAt() : Instant.EPOCH;
                    return t2.compareTo(t1);
                })
                .toList();
    }

    public boolean deleteOfficialDoc(String docId) {
        if (docId == null || docId.isBlank()) return false;
        String cleanId = docId.trim();
        KnowledgeBaseDocument removed = officialKbMirror.remove(cleanId);
        syncedRemoteKbIds.remove(cleanId);
        boolean deletedRemote = false;
        try {
            if (knowledgeBaseRepository.existsById(cleanId)) {
                knowledgeBaseRepository.deleteById(cleanId);
                deletedRemote = true;
            }
        } catch (Exception ex) {
            log.warn("Lỗi xóa Official Doc {} trên SQLite: {}", cleanId, ex.getMessage());
        }
        return removed != null || deletedRemote;
    }

    public static boolean isGenericPlaceholderQuestion(String question) {
        if (question == null || question.isBlank()) return true;
        String norm = VietnameseSemanticScorer.normalizeVietnamese(question);
        if (norm.length() < 10) return true;
        return GENERIC_QUESTION_MARKERS.contains(norm)
                || norm.startsWith("khach hang ho tro cskh")
                || norm.startsWith("trao doi noi bo");
    }

    public static String synthesizeCanonicalQuestion(String rawQuestion, String answer, String category) {
        String source = (rawQuestion != null ? rawQuestion : "") + " " + (answer != null ? answer : "")
                + " " + (category != null ? category : "");
        Set<String> concepts = VietnameseSemanticScorer.extractConceptTags(source);
        if (concepts.contains("c_invoice")) {
            return "Yêu cầu xuất hóa đơn VAT điện tử cho đơn hàng như thế nào?";
        }
        if (concepts.contains("c_refund") && concepts.contains("c_payment")) {
            return "Xử lý lỗi thanh toán trùng và quy trình hoàn tiền như thế nào?";
        }
        if (concepts.contains("c_refund")) {
            return "Điều kiện và quy trình hoàn tiền cho khách hàng như thế nào?";
        }
        if (concepts.contains("c_warranty") || concepts.contains("c_hardware_defect")) {
            return "Chính sách bảo hành và đổi mới sản phẩm áp dụng ra sao?";
        }
        if (concepts.contains("c_shipping")) {
            return "Thời gian, phí vận chuyển và xử lý giao hàng như thế nào?";
        }
        if (concepts.contains("c_auth")) {
            return "Hướng dẫn xác thực, bảo mật và khôi phục tài khoản như thế nào?";
        }
        if (concepts.contains("c_cancel")) {
            return "Quy trình hủy đơn hàng và xử lý sau hủy như thế nào?";
        }
        if (concepts.contains("c_pricing")) {
            return "Chính sách giá bán, chiết khấu và ưu đãi áp dụng ra sao?";
        }
        if (concepts.contains("c_outage")) {
            return "Cách xử lý khi hệ thống gặp sự cố kết nối hoặc lỗi 502?";
        }
        if (answer != null && !answer.isBlank()) {
            String trimmed = answer.trim()
                    .replaceFirst("^(?i)(dạ\\s+)?(em\\s+)?(xin\\s+)?(chào\\s+anh/chị,?\\s*)?(em\\s+đã\\s+tiếp\\s+nhận\\s+)?", "")
                    .trim();
            if (trimmed.length() > 72) {
                int cut = trimmed.lastIndexOf(' ', 72);
                trimmed = (cut > 20 ? trimmed.substring(0, cut) : trimmed.substring(0, 72)) + "...";
            }
            if (!trimmed.isBlank()) {
                return "Hướng dẫn xử lý: " + Character.toUpperCase(trimmed.charAt(0)) + trimmed.substring(1);
            }
        }
        return (category != null && !category.isBlank()) ? "Tình huống: " + category : "Hướng dẫn xử lý nghiệp vụ CSKH";
    }

    /**
     * Tìm kiếm Hybrid Semantic các kinh nghiệm tư vấn đã duyệt trong toàn tổ chức.
     */
    public List<ScoredMemory> searchInheritedMemories(
            String query,
            List<Double> queryVector,
            boolean allowInternal,
            int limit
    ) {
        RetrievalContext ctx = currentRetrievalScope();
        return searchInheritedMemories(
                query,
                queryVector,
                allowInternal,
                limit,
                ctx != null ? ctx.callerKeys() : Set.of(),
                ctx != null ? ctx.activeConversationId() : ""
        );
    }

    public List<ScoredMemory> searchInheritedMemories(
            String query,
            List<Double> queryVector,
            boolean allowInternal,
            int limit,
            Set<String> callerKeys,
            String activeConversationId
    ) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        Set<String> safeCallerKeys = callerKeys != null ? callerKeys : Set.of();
        String safeConvId = activeConversationId != null ? activeConversationId.trim() : "";
        List<ScoredMemory> scored = new ArrayList<>();
        for (ConsultationMemoryDocument doc : loadAllMemories()) {
            if (!"APPROVED".equalsIgnoreCase(doc.getApprovalStatus())) {
                continue;
            }
            if (isAiBoilerplateText(doc.getVerifiedAnswer()) || isAiBoilerplateText(doc.getCanonicalQuestion())) {
                continue;
            }
            String scope = normalizeScope(doc.getScope());
            double priorityBoost = 0.0;
            if (SCOPE_PERSONAL.equals(scope)) {
                String ownerKey = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(doc.getOwnerUserId());
                if (ownerKey.isBlank() || !safeCallerKeys.contains(ownerKey)) {
                    continue;
                }
                priorityBoost = 0.12;
            } else if (SCOPE_GROUP.equals(scope)) {
                String targetConv = doc.getTargetConversationId() != null ? doc.getTargetConversationId().trim() : "";
                if (safeConvId.isBlank() || !safeConvId.equals(targetConv)) {
                    continue;
                }
                priorityBoost = 0.10;
            } else if (!allowInternal && SCOPE_INTERNAL.equals(scope)) {
                continue;
            } else if (SCOPE_PUBLIC.equals(scope)) {
                priorityBoost = 0.06;
            }
            String combinedText = doc.getCanonicalQuestion() + "\n" + doc.getVerifiedAnswer()
                    + " " + String.join(" ", doc.getTags());
            double hybrid = VietnameseSemanticScorer.hybridScore(query, queryVector, combinedText, doc.getEmbeddingVector());
            double questionOnly = VietnameseSemanticScorer.lexicalConceptSimilarity(query, doc.getCanonicalQuestion());
            double base = Math.max(hybrid, questionOnly * 0.98);
            double finalScore = VietnameseSemanticScorer.applyTrustAndRecencyAdjustment(
                    base,
                    false,
                    doc.getHelpfulCount(),
                    doc.getUnhelpfulCount(),
                    doc.getReuseCount(),
                    doc.getUpdatedAt()
            );
            if (finalScore >= MIN_MATCH_THRESHOLD) {
                double boosted = Math.min(0.99, finalScore + priorityBoost);
                scored.add(new ScoredMemory(doc, boosted));
            }
        }
        scored.sort((a, b) -> Double.compare(b.score(), a.score()));
        return scored.size() > limit ? scored.subList(0, limit) : scored;
    }

    /**
     * Tìm kiếm Hybrid Semantic trong kho tài liệu chính thức (KnowledgeBaseDocument).
     */
    public List<ScoredOfficialDoc> searchOfficialDocsHybrid(
            String query,
            List<Double> queryVector,
            boolean allowInternal,
            int limit
    ) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        List<ScoredOfficialDoc> scored = new ArrayList<>();
        for (KnowledgeBaseDocument doc : loadAllOfficialDocs()) {
            if (doc.isInternalOnly() && !allowInternal) {
                continue;
            }
            String title = doc.getTitle() != null ? doc.getTitle() : "";
            String combinedText = title
                    + "\n" + (doc.getContent() != null ? doc.getContent() : "")
                    + " " + String.join(" ", doc.getTags() != null ? doc.getTags() : List.of());
            double hybrid = VietnameseSemanticScorer.hybridScore(query, queryVector, combinedText, doc.getEmbeddingVector());
            double titleOnly = VietnameseSemanticScorer.lexicalConceptSimilarity(query, title);
            double base = Math.max(hybrid, titleOnly * 0.95);
            double finalScore = VietnameseSemanticScorer.applyTrustAndRecencyAdjustment(
                    base,
                    true,
                    doc.getHelpfulCount(),
                    0,
                    doc.getViewCount(),
                    doc.getUpdatedAt()
            );
            if (finalScore >= MIN_MATCH_THRESHOLD) {
                scored.add(new ScoredOfficialDoc(doc, finalScore));
            }
        }
        scored.sort((a, b) -> Double.compare(b.score(), a.score()));
        return scored.size() > limit ? scored.subList(0, limit) : scored;
    }

    /**
     * Lưu log truy vấn Chatbot (đã ẩn danh PII) & cộng lượt tái sử dụng cho tri thức được trích dẫn.
     */
    public String recordQueryLogAndIncrementReuse(
            String userId,
            String userRole,
            String rawQuestion,
            String answerPreview,
            double confidenceScore,
            String routingDecision,
            List<ScoredMemory> matchedMemories,
            List<ScoredOfficialDoc> matchedOfficialDocs
    ) {
        List<String> memoryIds = new ArrayList<>();
        List<String> contributors = new ArrayList<>();
        if (matchedMemories != null) {
            for (ScoredMemory sm : matchedMemories) {
                ConsultationMemoryDocument mem = sm.memory();
                if (mem.getId() != null) {
                    memoryIds.add(mem.getId());
                }
                if (mem.getContributorName() != null && !mem.getContributorName().isBlank()) {
                    contributors.add(mem.getContributorName());
                }
                mem.setReuseCount(mem.getReuseCount() + 1);
                mem.setUpdatedAt(Instant.now());
                saveMemory(mem);
            }
        }

        List<String> kbIds = new ArrayList<>();
        if (matchedOfficialDocs != null) {
            for (ScoredOfficialDoc so : matchedOfficialDocs) {
                if (so.doc().getId() != null) {
                    kbIds.add(so.doc().getId());
                }
            }
        }

        ChatbotQueryLogDocument logDoc = new ChatbotQueryLogDocument();
        logDoc.setUserId(userId != null ? userId : "desktop_user");
        logDoc.setUserRole(userRole != null ? userRole : "CUSTOMER");
        logDoc.setQuestion(PiiRedactor.redact(rawQuestion, null).redactedText());
        String preview = answerPreview != null ? answerPreview.trim() : "";
        if (preview.length() > 220) {
            preview = preview.substring(0, 217) + "...";
        }
        logDoc.setAnswerPreview(preview);
        logDoc.setConfidenceScore(confidenceScore);
        logDoc.setRoutingDecision(routingDecision != null ? routingDecision : "AUTO_ANSWERED");
        logDoc.setMatchedMemoryIds(memoryIds);
        logDoc.setMatchedKbIds(kbIds);
        logDoc.setContributorNames(contributors.stream().distinct().toList());
        logDoc.setFeedback("NONE");
        logDoc.setCreatedAt(Instant.now());

        ChatbotQueryLogDocument saved = saveQueryLog(logDoc);
        return saved.getId();
    }

    /**
     * Vòng lặp phản hồi 👍 / 👎: cập nhật chỉ số hài lòng & tự gắn NEEDS_REVIEW khi bị chê nhiều.
     */
    public Optional<ChatbotQueryLogDocument> recordFeedback(String queryLogId, boolean helpful) {
        if (queryLogId == null || queryLogId.isBlank()) {
            return Optional.empty();
        }
        Optional<ChatbotQueryLogDocument> logOpt = findQueryLogById(queryLogId.trim());
        if (logOpt.isEmpty()) {
            return Optional.empty();
        }
        ChatbotQueryLogDocument logDoc = logOpt.get();
        String targetFeedback = helpful ? "HELPFUL" : "UNHELPFUL";
        if (targetFeedback.equals(logDoc.getFeedback())) {
            return Optional.of(logDoc);
        }

        String previousFeedback = logDoc.getFeedback();
        logDoc.setFeedback(targetFeedback);
        ChatbotQueryLogDocument savedLog = saveQueryLog(logDoc);

        for (String memId : logDoc.getMatchedMemoryIds()) {
            findMemoryById(memId).ifPresent(mem -> {
                if ("HELPFUL".equals(previousFeedback)) {
                    mem.setHelpfulCount(Math.max(0, mem.getHelpfulCount() - 1));
                } else if ("UNHELPFUL".equals(previousFeedback)) {
                    mem.setUnhelpfulCount(Math.max(0, mem.getUnhelpfulCount() - 1));
                }

                if (helpful) {
                    mem.setHelpfulCount(mem.getHelpfulCount() + 1);
                } else {
                    mem.setUnhelpfulCount(mem.getUnhelpfulCount() + 1);
                }

                if (mem.getUnhelpfulCount() >= 2 && mem.getUnhelpfulCount() > mem.getHelpfulCount()) {
                    mem.setApprovalStatus("NEEDS_REVIEW");
                    log.warn("⚠️ Tri thức [{}] bị đánh giá chưa chuẩn nhiều lần -> chuyển NEEDS_REVIEW.", mem.getId());
                }
                mem.setUpdatedAt(Instant.now());
                saveMemory(mem);
            });
        }
        return Optional.of(savedLog);
    }

    public List<ConsultationMemoryDocument> listMemories(String statusFilter, boolean allowInternal) {
        String filter = statusFilter != null ? statusFilter.trim().toUpperCase(Locale.ROOT) : "ALL";
        return loadAllMemories().stream()
                .filter(m -> isOrgWideScope(m.getScope()))
                .filter(m -> allowInternal || !SCOPE_INTERNAL.equalsIgnoreCase(m.getScope()))
                .filter(m -> "ALL".equals(filter) || filter.isEmpty() || filter.equalsIgnoreCase(m.getApprovalStatus()))
                .toList();
    }

    public Optional<ConsultationMemoryDocument> saveOrEvolvePersonalMemory(
            String ownerUserId,
            String contributorId,
            String contributorName,
            String contributorRole,
            String question,
            String answer,
            String category
    ) {
        String ownerKey = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(ownerUserId);
        if (ownerKey.isBlank()) {
            return Optional.empty();
        }
        String cleanA = PiiRedactor.redact(answer, null).redactedText().trim();
        String cleanQ = PiiRedactor.redact(question != null ? question : "", null).redactedText().trim();
        if (cleanQ.isBlank() || cleanA.isBlank()) {
            return Optional.empty();
        }
        String cat = (category != null && !category.isBlank()) ? category.trim() : "Trí nhớ cá nhân";
        String msgId = "trainer_" + System.currentTimeMillis();

        Optional<ConsultationMemoryDocument> evolved = evolveOrTouchScopedMemory(
                SCOPE_PERSONAL,
                ownerKey,
                "",
                "personal_trainer",
                cleanQ,
                cleanA,
                cat,
                msgId
        );
        if (evolved.isPresent()) {
            ConsultationMemoryDocument doc = evolved.get();
            doc.setReviewedBy("Dạy trực tiếp qua Trợ lý AI");
            doc.setReviewedAt(Instant.now());
            return Optional.of(saveMemory(doc));
        }

        ConsultationMemoryDocument saved = captureManualKnowledge(
                cleanQ,
                cleanA,
                cat,
                "Cá nhân",
                SCOPE_PERSONAL,
                contributorId,
                contributorName,
                contributorRole,
                "personal_trainer",
                msgId,
                false,
                true,
                ownerKey,
                ""
        );
        saved.setReviewedBy("Dạy trực tiếp qua Trợ lý AI");
        saved.setReviewedAt(Instant.now());
        return Optional.of(saveMemory(saved));
    }

    public List<ConsultationMemoryDocument> listPersonalMemories(Set<String> callerKeys, String statusFilter) {
        if (callerKeys == null || callerKeys.isEmpty()) return List.of();
        String filter = statusFilter != null ? statusFilter.trim().toUpperCase(Locale.ROOT) : "ALL";
        return loadAllMemories().stream()
                .filter(m -> SCOPE_PERSONAL.equalsIgnoreCase(m.getScope()))
                .filter(m -> callerKeys.contains(com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(m.getOwnerUserId())))
                .filter(m -> {
                    String st = m.getApprovalStatus() != null ? m.getApprovalStatus().toUpperCase(Locale.ROOT) : "";
                    if ("ALL".equals(filter) || filter.isEmpty()) {
                        return !"REJECTED".equals(st) && !"DELETED".equals(st) && !"SUPERSEDED".equals(st);
                    }
                    return filter.equalsIgnoreCase(st);
                })
                .toList();
    }

    public static boolean isProductCatalogMemory(ConsultationMemoryDocument m) {
        if (m == null || !SCOPE_PERSONAL.equalsIgnoreCase(normalizeScope(m.getScope()))) {
            return false;
        }
        String st = m.getApprovalStatus() != null ? m.getApprovalStatus().trim().toUpperCase(Locale.ROOT) : "";
        if ("REJECTED".equals(st) || "DELETED".equals(st) || "SUPERSEDED".equals(st)) {
            return false;
        }
        String normCat = VietnameseSemanticScorer.normalizeVietnamese(m.getCategory());
        if (normCat.contains("danh muc")
                || normCat.equals("san pham")
                || normCat.contains("san pham cua")
                || normCat.contains("bang gia")
                || normCat.contains("kho hang")
                || normCat.contains("catalog")
                || normCat.contains("dich vu")) {
            return true;
        }
        String combined = (m.getCanonicalQuestion() != null ? m.getCanonicalQuestion() : "")
                + " "
                + (m.getVerifiedAnswer() != null ? m.getVerifiedAnswer() : "");
        String norm = VietnameseSemanticScorer.normalizeVietnamese(combined);
        return norm.contains("danh sach san pham")
                || norm.contains("san pham dang ban")
                || norm.contains("san pham hien co")
                || norm.contains("san pham cua toi")
                || norm.contains("san pham cua shop")
                || norm.contains("cac san pham")
                || norm.contains("dang ban")
                || norm.contains("kinh doanh")
                || norm.contains("bang gia")
                || norm.contains("thong tin san pham")
                || norm.contains("cac dong may")
                || norm.contains("dong dien thoai")
                || norm.contains("cac mau")
                || norm.contains("shop ban")
                || norm.contains("ben minh ban")
                || norm.contains("ben toi ban")
                || norm.contains("co ban ")
                || norm.contains("co san ")
                || norm.contains("cung cap ");
    }

    public List<ConsultationMemoryDocument> listPersonalCatalogMemories(Set<String> callerKeys, int maxResults) {
        if (callerKeys == null || callerKeys.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(1, maxResults);
        return listPersonalMemories(callerKeys, "ALL").stream()
                .filter(OrgKnowledgeInheritanceService::isProductCatalogMemory)
                .sorted(Comparator
                        .comparingInt((ConsultationMemoryDocument m) -> isPrimaryCatalogList(m) ? 0 : 1)
                        .thenComparing(Comparator.comparing(
                                (ConsultationMemoryDocument m) -> m.getUpdatedAt() != null ? m.getUpdatedAt() : Instant.EPOCH
                        ).reversed()))
                .limit(limit)
                .toList();
    }

    private static boolean isPrimaryCatalogList(ConsultationMemoryDocument m) {
        if (m == null) return false;
        String normQ = VietnameseSemanticScorer.normalizeVietnamese(m.getCanonicalQuestion());
        String normCat = VietnameseSemanticScorer.normalizeVietnamese(m.getCategory());
        return normQ.contains("danh sach san pham")
                || normQ.contains("san pham dang ban")
                || normCat.contains("danh muc");
    }

    public List<ConsultationMemoryDocument> listGroupMemories(String conversationId, String statusFilter) {
        if (conversationId == null || conversationId.isBlank()) return List.of();
        String target = conversationId.trim();
        String filter = statusFilter != null ? statusFilter.trim().toUpperCase(Locale.ROOT) : "ALL";
        return loadAllMemories().stream()
                .filter(m -> SCOPE_GROUP.equalsIgnoreCase(m.getScope()))
                .filter(m -> target.equals(m.getTargetConversationId() != null ? m.getTargetConversationId().trim() : ""))
                .filter(m -> "ALL".equals(filter) || filter.isEmpty() || filter.equalsIgnoreCase(m.getApprovalStatus()))
                .toList();
    }

    public Optional<ConsultationMemoryDocument> findMemoryById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        ConsultationMemoryDocument cached = memoryMirror.get(id);
        if (cached != null) return Optional.of(cached);
        try {
            Optional<ConsultationMemoryDocument> remote = memoryRepository.findById(id);
            remote.ifPresent(d -> memoryMirror.put(d.getId(), d));
            return remote;
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /**
     * Tổng hợp Dashboard thống kê hiệu quả kế thừa & Knowledge Gaps.
     */
    public AnalyticsSnapshot getAnalyticsSnapshot() {
        List<ConsultationMemoryDocument> memories = loadAllMemories().stream()
                .filter(m -> isOrgWideScope(m.getScope()))
                .toList();
        int totalMemories = memories.size();
        int approved = 0;
        int pending = 0;
        int needsReview = 0;
        int superseded = 0;

        Map<String, ContributorAccumulator> contributorMap = new LinkedHashMap<>();
        for (ConsultationMemoryDocument m : memories) {
            String status = m.getApprovalStatus() != null ? m.getApprovalStatus().toUpperCase(Locale.ROOT) : "";
            switch (status) {
                case "APPROVED" -> approved++;
                case "PENDING_REVIEW" -> pending++;
                case "NEEDS_REVIEW" -> needsReview++;
                case "SUPERSEDED" -> superseded++;
                default -> {}
            }
            if ("APPROVED".equals(status)) {
                String name = m.getContributorName() != null && !m.getContributorName().isBlank()
                        ? m.getContributorName().trim() : "Tư vấn viên";
                ContributorAccumulator acc = contributorMap.computeIfAbsent(name,
                        k -> new ContributorAccumulator(name, m.getContributorRole(), m.getDepartment()));
                acc.approvedCount++;
                acc.totalReuses += m.getReuseCount();
                acc.helpfulCount += m.getHelpfulCount();
            }
        }

        List<ContributorStat> topContributors = contributorMap.values().stream()
                .map(a -> new ContributorStat(a.name, a.role, a.department, a.approvedCount, a.totalReuses, a.helpfulCount))
                .sorted((a, b) -> {
                    int cmp = Integer.compare(b.approvedCount(), a.approvedCount());
                    return cmp != 0 ? cmp : Integer.compare(b.totalReuses(), a.totalReuses());
                })
                .limit(10)
                .toList();

        List<ChatbotQueryLogDocument> logs = loadAllQueryLogs();
        int totalQueries = logs.size();
        int autoAnswered = 0;
        int copilotAssist = 0;
        int escalated = 0;
        int helpfulFeedback = 0;
        int unhelpfulFeedback = 0;

        Map<String, GapAccumulator> gapMap = new LinkedHashMap<>();
        for (ChatbotQueryLogDocument q : logs) {
            String decision = q.getRoutingDecision() != null ? q.getRoutingDecision() : "";
            switch (decision) {
                case "AUTO_ANSWERED" -> autoAnswered++;
                case "COPILOT_ASSIST" -> copilotAssist++;
                case "ESCALATED_TO_HUMAN" -> escalated++;
                default -> {}
            }
            if ("HELPFUL".equalsIgnoreCase(q.getFeedback())) helpfulFeedback++;
            if ("UNHELPFUL".equalsIgnoreCase(q.getFeedback())) unhelpfulFeedback++;

            if ("ESCALATED_TO_HUMAN".equals(decision) && q.getQuestion() != null && !q.getQuestion().isBlank()) {
                String normKey = VietnameseSemanticScorer.normalizeVietnamese(q.getQuestion());
                GapAccumulator gap = gapMap.computeIfAbsent(normKey, k -> new GapAccumulator(q.getQuestion()));
                gap.askCount++;
                gap.totalConfidence += q.getConfidenceScore();
                if (q.getCreatedAt() != null && q.getCreatedAt().isAfter(gap.lastAskedAt)) {
                    gap.lastAskedAt = q.getCreatedAt();
                    gap.displayQuestion = q.getQuestion();
                }
            }
        }

        double deflectionRate = totalQueries > 0
                ? Math.round((autoAnswered * 1000.0) / totalQueries) / 10.0
                : 0.0;
        int totalRated = helpfulFeedback + unhelpfulFeedback;
        double satisfactionRate = totalRated > 0
                ? Math.round((helpfulFeedback * 1000.0) / totalRated) / 10.0
                : 100.0;

        List<ConsultationMemoryDocument> approvedMemories = memories.stream()
                .filter(m -> "APPROVED".equalsIgnoreCase(m.getApprovalStatus()))
                .toList();

        List<KnowledgeGap> gaps = gapMap.values().stream()
                .filter(g -> {
                    for (ConsultationMemoryDocument m : approvedMemories) {
                        String memText = (m.getCanonicalQuestion() != null ? m.getCanonicalQuestion() : "")
                                + " " + (m.getVerifiedAnswer() != null ? m.getVerifiedAnswer() : "");
                        if (VietnameseSemanticScorer.lexicalConceptSimilarity(g.displayQuestion, memText) >= 0.55) {
                            return false;
                        }
                    }
                    return true;
                })
                .map(g -> new KnowledgeGap(
                        g.displayQuestion,
                        g.askCount,
                        Math.round((g.totalConfidence / g.askCount) * 1000.0) / 10.0,
                        GAP_TIME_FORMAT.format(g.lastAskedAt)
                ))
                .sorted((a, b) -> Integer.compare(b.askCount(), a.askCount()))
                .limit(10)
                .toList();

        return new AnalyticsSnapshot(
                totalMemories,
                approved,
                pending,
                needsReview,
                superseded,
                totalQueries,
                autoAnswered,
                copilotAssist,
                escalated,
                deflectionRate,
                helpfulFeedback,
                unhelpfulFeedback,
                satisfactionRate,
                topContributors,
                gaps
        );
    }

    private record ConflictCandidate(ConsultationMemoryDocument memory, double similarity) {}

    private ConflictCandidate detectBestConflict(
            String question,
            String answer,
            List<Double> embedding,
            String excludeId
    ) {
        return detectBestConflict(question, answer, embedding, excludeId, SCOPE_PUBLIC, null, null);
    }

    private ConflictCandidate detectBestConflict(
            String question,
            String answer,
            List<Double> embedding,
            String excludeId,
            String scope,
            String ownerUserId,
            String targetConversationId
    ) {
        String normScope = normalizeScope(scope);
        String normOwner = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(ownerUserId);
        String normGroup = targetConversationId != null ? targetConversationId.trim() : "";
        String combined = question + "\n" + answer;
        ConsultationMemoryDocument bestDoc = null;
        double bestSim = 0.0;
        for (ConsultationMemoryDocument existing : loadAllMemories()) {
            if (excludeId != null && excludeId.equals(existing.getId())) continue;
            if (!"APPROVED".equalsIgnoreCase(existing.getApprovalStatus())
                    && !"PENDING_REVIEW".equalsIgnoreCase(existing.getApprovalStatus())) {
                continue;
            }
            String existingScope = normalizeScope(existing.getScope());
            if (SCOPE_PERSONAL.equals(normScope)) {
                if (!SCOPE_PERSONAL.equals(existingScope)) continue;
                String existingOwner = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(existing.getOwnerUserId());
                if (normOwner.isBlank() || !normOwner.equals(existingOwner)) continue;
            } else if (SCOPE_GROUP.equals(normScope)) {
                if (!SCOPE_GROUP.equals(existingScope)) continue;
                String existingGroup = existing.getTargetConversationId() != null ? existing.getTargetConversationId().trim() : "";
                if (normGroup.isBlank() || !normGroup.equals(existingGroup)) continue;
            } else if (!isOrgWideScope(existingScope)) {
                continue;
            }
            String existingCombined = existing.getCanonicalQuestion() + "\n" + existing.getVerifiedAnswer();
            double sim = VietnameseSemanticScorer.hybridScore(combined, embedding, existingCombined, existing.getEmbeddingVector());
            // Bổ sung chấm riêng theo câu hỏi để bắt trùng ý hỏi dù câu trả lời khác cách diễn đạt
            double qSim = VietnameseSemanticScorer.lexicalConceptSimilarity(question, existing.getCanonicalQuestion());
            double effectiveSim = Math.max(sim, qSim);
            if (effectiveSim >= CONFLICT_THRESHOLD && effectiveSim > bestSim) {
                bestSim = effectiveSim;
                bestDoc = existing;
            }
        }
        return bestDoc != null ? new ConflictCandidate(bestDoc, Math.round(bestSim * 1000.0) / 1000.0) : null;
    }

    private List<ConsultationMemoryDocument> loadAllMemories() {
        long now = System.currentTimeMillis();
        if (now - memoriesLoadedAtMs > CACHE_TTL_MS) {
            try {
                List<ConsultationMemoryDocument> remote = memoryRepository.findAllByOrderByUpdatedAtDesc();
                memoriesLoadedAtMs = now;
                if (remote != null && !remote.isEmpty()) {
                    Set<String> remoteIds = new HashSet<>();
                    for (ConsultationMemoryDocument doc : remote) {
                        if (doc.getId() != null) {
                            remoteIds.add(doc.getId());
                            memoryMirror.put(doc.getId(), doc);
                        }
                    }
                    for (String prevRemoteId : new ArrayList<>(syncedRemoteMemoryIds)) {
                        if (!remoteIds.contains(prevRemoteId)) {
                            memoryMirror.remove(prevRemoteId);
                            syncedRemoteMemoryIds.remove(prevRemoteId);
                        }
                    }
                    syncedRemoteMemoryIds.addAll(remoteIds);
                }
            } catch (Exception ex) {
                log.warn("Dùng mirror bộ nhớ OrgKnowledge (SQLite lỗi hoặc offline): {}", ex.getMessage());
            }
        }
        return memoryMirror.values().stream()
                .sorted((a, b) -> {
                    Instant t1 = a.getUpdatedAt() != null ? a.getUpdatedAt() : Instant.EPOCH;
                    Instant t2 = b.getUpdatedAt() != null ? b.getUpdatedAt() : Instant.EPOCH;
                    return t2.compareTo(t1);
                })
                .toList();
    }

    private ConsultationMemoryDocument saveMemory(ConsultationMemoryDocument doc) {
        if (doc.getId() == null || doc.getId().isBlank()) {
            doc.setId("mem_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        }
        memoryMirror.put(doc.getId(), doc);
        try {
            ConsultationMemoryDocument saved = memoryRepository.save(doc);
            if (saved != null) {
                if (saved.getId() != null) {
                    memoryMirror.put(saved.getId(), saved);
                }
                memoriesLoadedAtMs = System.currentTimeMillis();
                return saved;
            }
        } catch (Exception ex) {
            log.warn("Lưu OrgMemory vào SQLite thất bại, tạm giữ trong cache: {}", ex.getMessage());
        }
        return doc;
    }

    private List<KnowledgeBaseDocument> loadAllOfficialDocs() {
        long now = System.currentTimeMillis();
        if (now - officialKbLoadedAtMs > CACHE_TTL_MS) {
            try {
                List<KnowledgeBaseDocument> remote = knowledgeBaseRepository.findAll();
                officialKbLoadedAtMs = now;
                if (remote != null && !remote.isEmpty()) {
                    Set<String> remoteIds = new HashSet<>();
                    for (KnowledgeBaseDocument doc : remote) {
                        if (doc.getId() != null) {
                            remoteIds.add(doc.getId());
                            officialKbMirror.put(doc.getId(), doc);
                        }
                    }
                    for (String prevRemoteId : new ArrayList<>(syncedRemoteKbIds)) {
                        if (!remoteIds.contains(prevRemoteId)) {
                            officialKbMirror.remove(prevRemoteId);
                            syncedRemoteKbIds.remove(prevRemoteId);
                        }
                    }
                    syncedRemoteKbIds.addAll(remoteIds);
                }
            } catch (Exception ex) {
                log.warn("Dùng cache Official KB (SQLite lỗi hoặc offline): {}", ex.getMessage());
            }
        }
        return new ArrayList<>(officialKbMirror.values());
    }

    private KnowledgeBaseDocument saveOfficialDoc(KnowledgeBaseDocument doc) {
        if (doc.getId() == null || doc.getId().isBlank()) {
            doc.setId("kb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14));
        }
        officialKbMirror.put(doc.getId(), doc);
        try {
            KnowledgeBaseDocument saved = knowledgeBaseRepository.save(doc);
            if (saved != null) {
                if (saved.getId() != null) officialKbMirror.put(saved.getId(), saved);
                officialKbLoadedAtMs = System.currentTimeMillis();
                return saved;
            }
        } catch (Exception ex) {
            log.warn("Lưu Official KB vào SQLite thất bại, tạm giữ trong cache: {}", ex.getMessage());
        }
        return doc;
    }

    private List<ChatbotQueryLogDocument> loadAllQueryLogs() {
        long now = System.currentTimeMillis();
        if (now - queryLogsLoadedAtMs > CACHE_TTL_MS) {
            try {
                List<ChatbotQueryLogDocument> remote = queryLogRepository.findAllByOrderByCreatedAtDesc();
                queryLogsLoadedAtMs = now;
                if (remote != null && !remote.isEmpty()) {
                    for (ChatbotQueryLogDocument doc : remote.stream().limit(MAX_QUERY_LOG_MIRROR_SIZE).toList()) {
                        if (doc.getId() != null) {
                            queryLogMirror.put(doc.getId(), doc);
                        }
                    }
                    trimQueryLogMirrorIfNeeded();
                }
            } catch (Exception ex) {
                log.warn("Dùng cache QueryLog (SQLite lỗi hoặc offline): {}", ex.getMessage());
            }
        }
        return queryLogMirror.values().stream()
                .sorted((a, b) -> {
                    Instant t1 = a.getCreatedAt() != null ? a.getCreatedAt() : Instant.EPOCH;
                    Instant t2 = b.getCreatedAt() != null ? b.getCreatedAt() : Instant.EPOCH;
                    return t2.compareTo(t1);
                })
                .toList();
    }

    private Optional<ChatbotQueryLogDocument> findQueryLogById(String id) {
        ChatbotQueryLogDocument cached = queryLogMirror.get(id);
        if (cached != null) return Optional.of(cached);
        try {
            Optional<ChatbotQueryLogDocument> remote = queryLogRepository.findById(id);
            remote.ifPresent(d -> {
                queryLogMirror.put(d.getId(), d);
                trimQueryLogMirrorIfNeeded();
            });
            return remote;
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private ChatbotQueryLogDocument saveQueryLog(ChatbotQueryLogDocument doc) {
        if (doc.getId() == null || doc.getId().isBlank()) {
            doc.setId("qlog_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        }
        queryLogMirror.put(doc.getId(), doc);
        trimQueryLogMirrorIfNeeded();
        try {
            ChatbotQueryLogDocument saved = queryLogRepository.save(doc);
            if (saved != null) {
                if (saved.getId() != null) queryLogMirror.put(saved.getId(), saved);
                trimQueryLogMirrorIfNeeded();
                return saved;
            }
        } catch (Exception ex) {
            log.warn("Lưu QueryLog vào SQLite thất bại, tạm giữ trong cache: {}", ex.getMessage());
        }
        return doc;
    }

    private void trimQueryLogMirrorIfNeeded() {
        if (queryLogMirror.size() <= MAX_QUERY_LOG_MIRROR_SIZE) {
            return;
        }
        List<ChatbotQueryLogDocument> sortedOldestFirst = queryLogMirror.values().stream()
                .sorted(Comparator.comparing(d -> d.getCreatedAt() != null ? d.getCreatedAt() : Instant.EPOCH))
                .toList();
        int toRemove = queryLogMirror.size() - MAX_QUERY_LOG_MIRROR_SIZE;
        for (int i = 0; i < toRemove && i < sortedOldestFirst.size(); i++) {
            String oldId = sortedOldestFirst.get(i).getId();
            if (oldId != null) {
                queryLogMirror.remove(oldId);
            }
        }
    }

    private List<Double> generateEmbeddingSafe(String text) {
        if (geminiAiService == null || !geminiAiService.isConfigured() || text == null || text.isBlank()) {
            return List.of();
        }
        try {
            return geminiAiService.generateEmbeddingAsync(text).get(3, TimeUnit.SECONDS);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static List<String> splitIntoChunks(String text, int maxChars, int overlapChars) {
        if (text.length() <= maxChars + 150) {
            return List.of(text);
        }
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + maxChars);
            if (end < text.length()) {
                int breakPos = text.lastIndexOf(' ', end);
                if (breakPos > start + (maxChars / 2)) {
                    end = breakPos;
                }
            }
            String part = text.substring(start, end).trim();
            if (!part.isBlank()) {
                chunks.add(part);
            }
            if (end >= text.length()) break;
            start = Math.max(start + 1, end - overlapChars);
        }
        return chunks;
    }

    public static String inferCategory(String text) {
        Set<String> concepts = VietnameseSemanticScorer.extractConceptTags(text);
        if (concepts.contains("c_refund") || concepts.contains("c_payment")) return "Thanh toán & Hoàn tiền";
        if (concepts.contains("c_warranty") || concepts.contains("c_hardware_defect")) return "Bảo hành & Kỹ thuật";
        if (concepts.contains("c_invoice")) return "Hóa đơn & Chứng từ VAT";
        if (concepts.contains("c_shipping")) return "Giao nhận & Vận chuyển";
        if (concepts.contains("c_auth")) return "Tài khoản & Bảo mật";
        if (concepts.contains("c_pricing")) return "Chính sách Giá & Ưu đãi";
        return "Kinh nghiệm Tư vấn CSKH";
    }

    private static String inferDepartment(String category, String role) {
        String lower = category != null ? category.toLowerCase(Locale.ROOT) : "";
        if (lower.contains("kỹ thuật") || lower.contains("bảo hành")) return "Tổ Kỹ thuật & Bảo hành";
        if (lower.contains("thanh toán") || lower.contains("hoàn tiền") || lower.contains("hóa đơn")) return "Tổ Đối soát & Kế toán";
        if ("ADMIN".equalsIgnoreCase(role)) return "Ban Quản trị Vận hành";
        return "Bộ phận CSKH";
    }

    private static List<String> buildTags(String q, String a, String category) {
        Set<String> tags = new LinkedHashSet<>(VietnameseSemanticScorer.extractReadableTags(q + " " + a));
        String normCat = VietnameseSemanticScorer.normalizeVietnamese(category).replace(" ", "-");
        if (!normCat.isBlank()) tags.add(normCat);
        return tags.stream().limit(6).collect(Collectors.toList());
    }

    private static boolean isAdminRole(String role) {
        return role != null && role.toUpperCase(Locale.ROOT).contains("ADMIN");
    }

    private static final class ContributorAccumulator {
        final String name;
        final String role;
        final String department;
        int approvedCount = 0;
        int totalReuses = 0;
        int helpfulCount = 0;

        ContributorAccumulator(String name, String role, String department) {
            this.name = name;
            this.role = role != null ? role : "STAFF";
            this.department = department != null ? department : "Bộ phận CSKH";
        }
    }

    private static final class GapAccumulator {
        String displayQuestion;
        int askCount = 0;
        double totalConfidence = 0.0;
        Instant lastAskedAt = Instant.EPOCH;

        GapAccumulator(String question) {
            this.displayQuestion = question;
        }
    }
}
