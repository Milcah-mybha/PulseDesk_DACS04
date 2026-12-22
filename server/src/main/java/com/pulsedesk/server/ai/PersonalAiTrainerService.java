package com.pulsedesk.server.ai;

import com.pulsedesk.server.model.ConsultationMemoryDocument;
import com.pulsedesk.server.model.UserHabitProfileDocument;
import com.pulsedesk.server.security.ApiSessionManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trợ lý AI cá nhân dùng để trò chuyện, dạy mới, chỉnh lý, xóa và kiểm tra trí nhớ riêng
 * của từng người dùng (tách biệt hoàn toàn khỏi luồng nghiệp vụ CSKH / hóa đơn).
 */
@Service
public class PersonalAiTrainerService {

    public record PersonalAiReply(
            String reply,
            String actionType,
            String affectedMemoryId,
            String affectedQuestion,
            String affectedAnswer,
            boolean memoryChanged,
            boolean habitChanged,
            List<Map<String, Object>> sources
    ) {}

    private static final Set<String> GREETINGS = Set.of(
            "chao", "xin chao", "chao ban", "chao ai", "hi", "hello", "hey", "alo", "yo"
    );

    private static final Set<String> QUERY_NOISE_TOKENS = new HashSet<>(Arrays.asList(
            "toi", "em", "anh", "chi", "minh", "ban", "la", "cua", "cho", "thi",
            "voi", "va", "o", "trong", "khi", "da", "se", "nhung", "cac", "mot",
            "ve", "nay", "kia", "nhu", "the", "nao", "xin", "giup", "gium", "nhe",
            "nha", "a", "ah", "ha", "vay", "duoc", "kh", "ko", "co", "gi",
            "ai", "sao", "dau", "may", "bi", "bo", "di", "ra", "vao", "khong",
            "lam", "hoi", "biet", "nho", "xem", "thu", "noi", "tra", "loi"
    ));

    private static final Pattern CONDITIONAL_QA_PATTERN = Pattern.compile(
            "^(?:khi|nếu)\\s+(?:(?:khách(?:\\s+hàng)?|người\\s+(?:khác|dùng|ta)|mọi\\s+người|ai)\\s+)?hỏi(?:\\s+về)?\\s+(.+?)\\s*(?:,|thì|->|=>)\\s*(?:(?:hãy|em|bạn|cứ)\\s+)?(?:trả\\s+lời|đáp|nói|nhắn|báo)(?:\\s+(?:là|rằng))?\\s*[:\\-]?\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern QA_PIPE_PATTERN = Pattern.compile(
            "^(?:hỏi|q)\\s*[:\\-]\\s*(.+?)\\s*(?:\\||\\n|->|=>|;)\\s*(?:đáp|trả\\s+lời|a)\\s*[:\\-]\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern EXPLICIT_LEARN_PREFIX = Pattern.compile(
            "^(?:ghi\\s+nhớ|nhớ\\s+(?:rằng|giúp(?:\\s+(?:tôi|mình|em))?|kỹ|nhé|lại)|l[uư]u\\s+(?:vào\\s+trí\\s+nhớ(?:\\s+của\\s+(?:tôi|mình|em))?|trí\\s+nhớ|thông\\s+tin|sản\\s+phẩm|danh\\s+sách(?:\\s+sản\\s+phẩm)?)|thêm\\s+(?:vào\\s+trí\\s+nhớ|thông\\s+tin)|học\\s+(?:đi|thêm|cái\\s+này)|dạy\\s+ai|train|quy\\s+tắc(?:\\s+mới)?|lưu\\s+ý|từ\\s+(?:giờ|nay)\\s+hãy)\\s*[:\\-]?\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern SAVE_MEMORY_TAG_PATTERN = Pattern.compile(
            "\\[\\[\\s*SAVE_MEMORY\\s*\\|\\s*(.*?)\\s*]]",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern SELF_FACT_PATTERN = Pattern.compile(
            "^(?:tôi\\s+là|mình\\s+là|em\\s+là|tên\\s+(?:tôi|mình|em)\\s+là|(?:tôi|mình|em)\\s+tên\\s+là|công\\s+việc\\s+của\\s+(?:tôi|mình|em)\\s+là|(?:tôi|mình|em)\\s+chuyên|(?:tôi|mình|em)\\s+làm|(?:tôi|mình|em)\\s+thích|shop\\s+(?:của\\s+)?(?:tôi|mình|em)|bên\\s+(?:tôi|mình|em))\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern DELETE_COMMAND_PATTERN = Pattern.compile(
            "^(?:quên|xóa|xoá|bỏ)(?:\\s+(?:đi|giúp|trí\\s+nhớ|kiến\\s+thức|ghi\\s+nhớ|quy\\s+tắc|nội\\s+dung))*\\s*[:\\-]?\\s*(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern INDEX_REF_PATTERN = Pattern.compile(
            "(?:mục|số|#)\\s*(\\d+)|^(\\d+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern EDIT_INDEX_PATTERN = Pattern.compile(
            "^(?:sửa|chỉnh|cập\\s+nhật|đổi)(?:\\s+lại)?\\s*(?:mục|số|#)\\s*(\\d+)\\s*[:\\-=]\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern EDIT_REPLACE_PATTERN = Pattern.compile(
            "^(?:sửa|chỉnh|đổi)(?:\\s+lại)?\\s+(.+?)\\s+(?:thành|lại\\s+là|->|=>)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private static final Pattern EDIT_CORRECTION_PREFIX = Pattern.compile(
            "^(?:đính\\s+chính|sửa\\s+lại|chỉnh\\s+lại)\\s*[:\\-]\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
    );

    private final OrgKnowledgeInheritanceService orgKnowledgeService;
    private final UserHabitLearningService userHabitLearningService;
    private final GeminiAiService geminiAiService;

    @Autowired
    public PersonalAiTrainerService(
            OrgKnowledgeInheritanceService orgKnowledgeService,
            UserHabitLearningService userHabitLearningService,
            GeminiAiService geminiAiService
    ) {
        this.orgKnowledgeService = orgKnowledgeService;
        this.userHabitLearningService = userHabitLearningService;
        this.geminiAiService = geminiAiService;
    }

    // Luồng xử lý chính của Trợ lý AI cá nhân: dạy trí nhớ, chỉnh xưng hô, tự lưu danh mục sản phẩm và hỏi đáp Gemini
    public PersonalAiReply handleMessage(
            String userId,
            String displayName,
            String username,
            String email,
            String role,
            Set<String> callerKeys,
            String rawMessage,
            List<Map<String, String>> history
    ) {
        return handleMessage(
                userId, displayName, username, email, role, callerKeys,
                rawMessage, history, "", "", List.of()
        );
    }

    public PersonalAiReply handleMessage(
            String userId,
            String displayName,
            String username,
            String email,
            String role,
            Set<String> callerKeys,
            String rawMessage,
            List<Map<String, String>> history,
            String linkedConversationId,
            String linkedConversationTitle,
            List<String> linkedConversationLines
    ) {
        String cleanMsg = rawMessage == null ? "" : rawMessage.trim();
        if (cleanMsg.isBlank()) {
            return simpleReply("Bạn hãy nhập nội dung cần hỏi, dạy hoặc chỉnh lý cho tôi nhé.", "CHAT");
        }

        String norm = VietnameseSemanticScorer.normalizeVietnamese(cleanMsg);
        String safeName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : "bạn";
        String safeUserId = (userId != null && !userId.isBlank())
                ? userId
                : (email != null && !email.isBlank() ? email : safeName);

        Set<String> effectiveKeys = new LinkedHashSet<>();
        if (callerKeys != null) {
            for (String k : callerKeys) {
                String nk = ApiSessionManager.normalizeAccountKey(k);
                if (!nk.isBlank()) effectiveKeys.add(nk);
            }
        }
        String normUid = ApiSessionManager.normalizeAccountKey(safeUserId);
        if (!normUid.isBlank()) effectiveKeys.add(normUid);

        List<ConsultationMemoryDocument> personalMemories = loadSortedPersonalMemories(effectiveKeys);

        // 1. Kiểm tra danh tính / hồ sơ hiện tại của chính người dùng
        if (isIdentityQuery(norm)) {
            return handleIdentityQuery(safeUserId, safeName, username, email, personalMemories);
        }

        // 2. Xem danh sách trí nhớ riêng đã dạy
        if (isListMemoriesQuery(norm)) {
            return handleListMemories(personalMemories);
        }

        // 3. Bật / tắt tự động học thói quen từ hội thoại
        if (isToggleLearningCommand(norm)) {
            boolean enable = !(norm.contains("tat tu hoc") || norm.contains("ngung tu hoc")
                    || norm.contains("dung tu hoc") || norm.contains("khong tu hoc")
                    || norm.contains("tat hoc thoi quen"));
            userHabitLearningService.setLearningEnabled(safeUserId, enable);
            String reply = enable
                    ? "Đã bật chế độ tự động học thói quen & kiến thức từ các cuộc hội thoại của bạn."
                    : "Đã tắt chế độ tự động học từ hội thoại. Tôi sẽ chỉ ghi nhớ khi bạn dạy trực tiếp tại đây.";
            return new PersonalAiReply(reply, "LEARNING_TOGGLED", "", "", "", false, true, List.of());
        }

        // 4. Thiết lập / đổi xưng hô & văn phong cá nhân
        if (isSalutationCommand(norm)) {
            return handleSalutationCommand(safeUserId, cleanMsg, norm);
        }

        // 5. Quên / xóa mục trí nhớ cá nhân
        Optional<PersonalAiReply> forgetRes = tryHandleForgetCommand(cleanMsg, safeName, personalMemories);
        if (forgetRes.isPresent()) {
            return forgetRes.get();
        }

        // 6. Sửa / đính chính mục trí nhớ cá nhân
        Optional<PersonalAiReply> editRes = tryHandleEditCommand(cleanMsg, safeName, personalMemories);
        if (editRes.isPresent()) {
            return editRes.get();
        }

        // 6b. Lệnh lưu lại nội dung vừa trao đổi ở lượt chat trước (VD: "luư vào trí nhớ đi", "lưu lại đi")
        Optional<PersonalAiReply> saveFromHistRes = tryHandleSaveFromHistoryCommand(
                cleanMsg, norm, safeUserId, safeName, role, personalMemories, history
        );
        if (saveFromHistRes.isPresent()) {
            return saveFromHistRes.get();
        }

        // 7. Dạy mới hoặc cập nhật quy tắc / danh mục sản phẩm / kiến thức cá nhân
        Optional<PersonalAiReply> teachRes = tryHandleTeachCommand(
                cleanMsg, safeUserId, safeName, role, personalMemories
        );
        if (teachRes.isPresent()) {
            return teachRes.get();
        }

        // 8. Nếu có gắn cuộc hội thoại -> ưu tiên đọc toàn bộ đoạn chat để trả lời hoặc soạn tin
        if (linkedConversationLines != null && !linkedConversationLines.isEmpty()) {
            return handleLinkedConversationRequest(
                    cleanMsg, safeUserId, safeName, role, effectiveKeys, personalMemories, history,
                    linkedConversationId, linkedConversationTitle, linkedConversationLines
            );
        }

        // 9. Trò chuyện Gemini đầy đủ hoặc kiểm tra trí nhớ đã dạy
        return handleTestOrConversation(
                cleanMsg, norm, safeUserId, safeName, role, personalMemories, history
        );
    }

    private PersonalAiReply handleIdentityQuery(
            String userId,
            String displayName,
            String username,
            String email,
            List<ConsultationMemoryDocument> personalMemories
    ) {
        UserHabitProfileDocument profile = userHabitLearningService.getOrCreateDefaultProfile(userId);
        String salutation = profile.getPreferredSalutation().isBlank() ? "Tự nhiên (mặc định)" : profile.getPreferredSalutation();
        String handle = (username != null && !username.isBlank())
                ? (username.startsWith("@") ? username : "@" + username)
                : "";

        StringBuilder sb = new StringBuilder();
        sb.append("Bạn là ").append(displayName);
        if (!handle.isBlank()) sb.append(" (").append(handle).append(")");
        if (email != null && !email.isBlank() && !email.equalsIgnoreCase(displayName)) {
            sb.append(" • ").append(email);
        }
        sb.append(".\n");
        sb.append("• Xưng hô tôi đang dùng với bạn: ").append(salutation).append("\n");
        sb.append("• Tự học thói quen từ chat: ").append(profile.isLearningEnabled() ? "Đang bật" : "Đang tắt").append("\n");
        sb.append("• Số trí nhớ riêng bạn đã dạy: ").append(personalMemories.size()).append(" mục");

        List<String> personalNotes = new ArrayList<>();
        for (ConsultationMemoryDocument m : personalMemories) {
            String nq = VietnameseSemanticScorer.normalizeVietnamese(m.getCanonicalQuestion());
            String na = VietnameseSemanticScorer.normalizeVietnamese(m.getVerifiedAnswer());
            if ("Hồ sơ cá nhân".equalsIgnoreCase(m.getCategory())
                    || nq.contains("ten cua toi") || nq.contains("vai tro ban than")
                    || nq.contains("toi la ai") || nq.contains("chuyen mon")
                    || na.startsWith("ban la ") || na.startsWith("toi la ") || na.startsWith("minh la ")) {
                personalNotes.add(m.getVerifiedAnswer());
            }
            if (personalNotes.size() >= 4) break;
        }
        if (!personalNotes.isEmpty()) {
            sb.append("\n\nThông tin riêng bạn từng dạy tôi:");
            for (String note : personalNotes) {
                sb.append("\n• ").append(note);
            }
        }
        return new PersonalAiReply(sb.toString(), "IDENTITY", "", "", "", false, false, List.of());
    }

    private PersonalAiReply handleListMemories(List<ConsultationMemoryDocument> personalMemories) {
        if (personalMemories.isEmpty()) {
            return simpleReply(
                    "Hiện bạn chưa dạy tôi mục trí nhớ riêng nào. Bạn có thể thử nhắn:\n"
                            + "• \"Ghi nhớ: Tôi chuyên làm mảng ...\"\n"
                            + "• \"Khi hỏi <câu hỏi> thì trả lời <câu trả lời>\"",
                    "LIST_MEMORIES"
            );
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Tôi đang ghi nhớ ").append(personalMemories.size()).append(" mục riêng của bạn (mới nhất ở trên):");
        int limit = Math.min(personalMemories.size(), 15);
        for (int i = 0; i < limit; i++) {
            ConsultationMemoryDocument m = personalMemories.get(i);
            sb.append("\n").append(i + 1).append(". [").append(m.getCanonicalQuestion()).append("] → ")
                    .append(m.getVerifiedAnswer());
            if (m.getVersion() > 1) {
                sb.append(" (v").append(m.getVersion()).append(")");
            }
        }
        if (personalMemories.size() > limit) {
            sb.append("\n...và ").append(personalMemories.size() - limit).append(" mục khác trong ngăn \"Trí nhớ đã dạy\".");
        }
        sb.append("\n\nMẹo chỉnh lý: gõ \"Sửa mục 1: <nội dung mới>\" hoặc \"Quên mục 1\".");
        return new PersonalAiReply(sb.toString(), "LIST_MEMORIES", "", "", "", false, false, List.of());
    }

    private PersonalAiReply handleSalutationCommand(String userId, String cleanMsg, String norm) {
        String target;
        if (norm.contains("xoa xung ho") || norm.contains("bo xung ho") || norm.contains("mac dinh")) {
            target = "";
        } else if (norm.contains("da anh chi") || norm.contains("lich su") || norm.contains("xung em")) {
            target = "Dạ / Anh-Chị";
        } else if (norm.contains("toi ban") || norm.contains("xung toi")) {
            target = "Tôi / Bạn";
        } else if (norm.contains("minh ban") || norm.contains("than thien") || norm.contains("xung minh") || norm.contains("xung to")) {
            target = "Mình / Bạn";
        } else {
            Matcher custom = Pattern.compile("(?:xưng\\s*hô(?:\\s*(?:là|thành))?|đổi\\s+xưng\\s+hô\\s*(?:thành|là)?)\\s*[:\\-]?\\s*(.+)$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(cleanMsg);
            if (custom.find()) {
                target = custom.group(1).trim();
            } else {
                target = "Dạ / Anh-Chị";
            }
        }
        UserHabitProfileDocument saved = userHabitLearningService.setPreferredSalutation(userId, target);
        String msg = saved.getPreferredSalutation().isBlank()
                ? "Đã khôi phục cách xưng hô tự nhiên mặc định."
                : "Đã cập nhật xưng hô cá nhân thành \"" + saved.getPreferredSalutation() + "\". Các gợi ý trả lời của tôi sẽ ưu tiên văn phong này.";
        return new PersonalAiReply(msg, "STYLE_UPDATED", "", "", "", false, true, List.of());
    }

    private Optional<PersonalAiReply> tryHandleForgetCommand(
            String cleanMsg,
            String displayName,
            List<ConsultationMemoryDocument> personalMemories
    ) {
        Matcher dm = DELETE_COMMAND_PATTERN.matcher(cleanMsg);
        if (!dm.matches()) {
            return Optional.empty();
        }
        String targetText = dm.group(1).trim();
        if (targetText.isBlank()) {
            return Optional.of(simpleReply(
                    "Bạn muốn tôi quên mục nào? Hãy ghi rõ số thứ tự (VD: \"Quên mục 1\") hoặc từ khóa nội dung.",
                    "CHAT"
            ));
        }
        if (personalMemories.isEmpty()) {
            return Optional.of(simpleReply("Hiện chưa có mục trí nhớ riêng nào để xóa.", "CHAT"));
        }

        ConsultationMemoryDocument target = resolveTargetByIndexOrQuery(targetText, personalMemories);
        if (target == null) {
            return Optional.of(simpleReply(
                    "Tôi chưa tìm thấy mục nào khớp với \"" + targetText + "\". Bạn gõ \"Bạn đang nhớ gì?\" để xem số thứ tự rồi nhắn \"Quên mục <số>\" nhé.",
                    "CHAT"
            ));
        }
        Optional<ConsultationMemoryDocument> deleted = orgKnowledgeService.reviewMemory(
                target.getId(), "DELETE", displayName, null, null, null, null
        );
        if (deleted.isPresent()) {
            return Optional.of(new PersonalAiReply(
                    "Đã quên và xóa khỏi trí nhớ riêng: [" + target.getCanonicalQuestion() + "].",
                    "FORGOTTEN",
                    target.getId(),
                    target.getCanonicalQuestion(),
                    target.getVerifiedAnswer(),
                    true,
                    false,
                    List.of()
            ));
        }
        return Optional.of(simpleReply("Không thể xóa mục trí nhớ này lúc này.", "CHAT"));
    }

    private Optional<PersonalAiReply> tryHandleEditCommand(
            String cleanMsg,
            String displayName,
            List<ConsultationMemoryDocument> personalMemories
    ) {
        Matcher byIndex = EDIT_INDEX_PATTERN.matcher(cleanMsg);
        if (byIndex.matches()) {
            int idx;
            try {
                idx = Integer.parseInt(byIndex.group(1));
            } catch (NumberFormatException ex) {
                return Optional.of(simpleReply("Số thứ tự mục cần sửa không hợp lệ.", "CHAT"));
            }
            if (idx < 1 || idx > personalMemories.size()) {
                return Optional.of(simpleReply(
                        "Không tìm thấy mục số " + idx + " (bạn hiện có " + personalMemories.size() + " mục).",
                        "CHAT"
                ));
            }
            ConsultationMemoryDocument target = personalMemories.get(idx - 1);
            String payload = byIndex.group(2).trim();
            return Optional.of(applyEditOnMemory(target, payload, displayName));
        }

        Matcher replace = EDIT_REPLACE_PATTERN.matcher(cleanMsg);
        if (replace.matches()) {
            String queryPart = replace.group(1).trim();
            String normQ = VietnameseSemanticScorer.normalizeVietnamese(queryPart);
            if (!normQ.contains("xung ho")) {
                String newAnswer = replace.group(2).trim();
                ConsultationMemoryDocument target = resolveTargetByIndexOrQuery(queryPart, personalMemories);
                if (target != null) {
                    return Optional.of(applyEditOnMemory(target, newAnswer, displayName));
                }
            }
        }

        Matcher correction = EDIT_CORRECTION_PREFIX.matcher(cleanMsg);
        if (correction.matches()) {
            String payload = correction.group(1).trim();
            ConsultationMemoryDocument target = resolveTargetByIndexOrQuery(payload, personalMemories);
            if (target != null) {
                return Optional.of(applyEditOnMemory(target, payload, displayName));
            }
            return Optional.of(simpleReply(
                    "Tôi chưa rõ bạn muốn đính chính mục nào. Hãy gõ \"Sửa mục 1: <nội dung đúng>\" nhé.",
                    "CHAT"
            ));
        }

        return Optional.empty();
    }

    private PersonalAiReply applyEditOnMemory(ConsultationMemoryDocument target, String payload, String displayName) {
        String newQ = null;
        String newA = payload;
        Matcher pipe = QA_PIPE_PATTERN.matcher(payload);
        if (pipe.matches()) {
            newQ = pipe.group(1).trim();
            newA = pipe.group(2).trim();
        } else {
            String[] arrowSplit = payload.split("\\s*(?:=>|->)\\s*", 2);
            if (arrowSplit.length == 2 && !arrowSplit[0].isBlank() && !arrowSplit[1].isBlank()) {
                newQ = arrowSplit[0].trim();
                newA = arrowSplit[1].trim();
            }
        }
        Optional<ConsultationMemoryDocument> updatedOpt = orgKnowledgeService.reviewMemory(
                target.getId(), "EDIT", displayName, newQ, newA, target.getCategory(), OrgKnowledgeInheritanceService.SCOPE_PERSONAL
        );
        if (updatedOpt.isPresent()) {
            ConsultationMemoryDocument updated = updatedOpt.get();
            return new PersonalAiReply(
                    "Đã chỉnh lý lại mục [" + updated.getCanonicalQuestion() + "] → \"" + updated.getVerifiedAnswer()
                            + "\" (v" + updated.getVersion() + ").",
                    "UPDATED",
                    updated.getId(),
                    updated.getCanonicalQuestion(),
                    updated.getVerifiedAnswer(),
                    true,
                    false,
                    List.of()
            );
        }
        return simpleReply("Không cập nhật được mục trí nhớ này.", "CHAT");
    }

    private Optional<PersonalAiReply> tryHandleTeachCommand(
            String cleanMsg,
            String userId,
            String displayName,
            String role,
            List<ConsultationMemoryDocument> personalMemories
    ) {
        String norm = VietnameseSemanticScorer.normalizeVietnamese(cleanMsg);
        boolean endsWithQuestion = cleanMsg.endsWith("?");

        // 1. Quy tắc điều kiện: Khi hỏi X thì trả lời Y
        Matcher cond = CONDITIONAL_QA_PATTERN.matcher(cleanMsg);
        if (cond.matches()) {
            return Optional.of(saveLearnedRule(
                    userId, displayName, role, cond.group(1).trim(), cond.group(2).trim(), "Kiến thức đã dạy"
            ));
        }

        // 2. Cặp Hỏi: X | Đáp: Y
        Matcher pipe = QA_PIPE_PATTERN.matcher(cleanMsg);
        if (pipe.matches()) {
            return Optional.of(saveLearnedRule(
                    userId, displayName, role, pipe.group(1).trim(), pipe.group(2).trim(), "Kiến thức đã dạy"
            ));
        }

        // 3. Lệnh tường minh: Ghi nhớ: ..., Lưu vào trí nhớ: ..., Nhớ rằng: ..., Học đi: ..., Train: ...
        Matcher explicit = EXPLICIT_LEARN_PREFIX.matcher(cleanMsg);
        if (explicit.matches()) {
            String inner = explicit.group(1).trim();
            String innerNorm = VietnameseSemanticScorer.normalizeVietnamese(inner);
            if (inner.isBlank() || isSaveFillerOnly(innerNorm)) {
                return Optional.empty();
            }
            Matcher innerCond = CONDITIONAL_QA_PATTERN.matcher(inner);
            if (innerCond.matches()) {
                return Optional.of(saveLearnedRule(
                        userId, displayName, role, innerCond.group(1).trim(), innerCond.group(2).trim(), "Kiến thức đã dạy"
                ));
            }
            Matcher innerPipe = QA_PIPE_PATTERN.matcher(inner);
            if (innerPipe.matches()) {
                return Optional.of(saveLearnedRule(
                        userId, displayName, role, innerPipe.group(1).trim(), innerPipe.group(2).trim(), "Kiến thức đã dạy"
                ));
            }
            String[] arrow = inner.split("\\s*(?:=>|->)\\s*", 2);
            if (arrow.length == 2 && !arrow[0].isBlank() && !arrow[1].isBlank()) {
                return Optional.of(saveLearnedRule(
                        userId, displayName, role, arrow[0].trim(), arrow[1].trim(), "Kiến thức đã dạy"
                ));
            }
            if (isProductCatalogDeclaration(inner, innerNorm)) {
                return Optional.of(saveCatalogDeclaration(inner, userId, displayName, role, personalMemories, innerNorm));
            }
            Optional<PersonalAiReply> detailRes = trySaveProductDetailDeclaration(inner, innerNorm, userId, displayName, role);
            if (detailRes.isPresent()) {
                return detailRes;
            }
            return Optional.of(savePersonalFact(userId, displayName, role, inner));
        }

        // 4. Khai báo tự nhiên danh sách sản phẩm / thông tin sản phẩm đang bán (không phải câu hỏi)
        if (!endsWithQuestion && !looksLikeQuestionSentence(norm)) {
            if (isProductCatalogDeclaration(cleanMsg, norm)) {
                return Optional.of(saveCatalogDeclaration(cleanMsg, userId, displayName, role, personalMemories, norm));
            }
            Optional<PersonalAiReply> detailRes = trySaveProductDetailDeclaration(cleanMsg, norm, userId, displayName, role);
            if (detailRes.isPresent()) {
                return detailRes;
            }
        }

        // 5. Tự giới thiệu / khai báo sự thật cá nhân (chỉ khi KHÔNG phải câu hỏi)
        if (!endsWithQuestion && !looksLikeQuestionSentence(norm)) {
            Matcher selfFact = SELF_FACT_PATTERN.matcher(cleanMsg);
            if (selfFact.matches()) {
                return Optional.of(savePersonalFact(userId, displayName, role, cleanMsg));
            }
        }

        return Optional.empty();
    }

    private Optional<PersonalAiReply> tryHandleSaveFromHistoryCommand(
            String cleanMsg,
            String norm,
            String userId,
            String displayName,
            String role,
            List<ConsultationMemoryDocument> personalMemories,
            List<Map<String, String>> history
    ) {
        if (!isSaveFromHistoryCommand(cleanMsg, norm)) {
            return Optional.empty();
        }
        List<Map<String, String>> priorTurns = stripTrailingSelfEcho(history, cleanMsg);
        if (priorTurns.isEmpty()) {
            return Optional.of(simpleReply(
                    "Bạn muốn tôi lưu nội dung gì vào Trí nhớ riêng? Hãy nhắn thông tin hoặc gõ \"Ghi nhớ: <nội dung>\".",
                    "CHAT"
            ));
        }

        if (geminiAiService != null && geminiAiService.isConfigured()) {
            try {
                String existingSummary = buildMemoriesSummaryText(personalMemories, 20);
                Optional<GeminiAiService.ExtractedMemoryDraft> extractedOpt = geminiAiService
                        .extractMemoryToSaveFromHistoryAsync(displayName, existingSummary, priorTurns, cleanMsg)
                        .get(12, TimeUnit.SECONDS);
                if (extractedOpt.isPresent()) {
                    GeminiAiService.ExtractedMemoryDraft draft = extractedOpt.get();
                    String normCat = VietnameseSemanticScorer.normalizeVietnamese(draft.category());
                    String normQ = VietnameseSemanticScorer.normalizeVietnamese(draft.question());
                    boolean isCatalog = normCat.contains("danh muc")
                            || normQ.contains("danh sach san pham")
                            || normQ.contains("san pham dang ban");
                    if (isCatalog) {
                        return Optional.of(saveCatalogDeclaration(
                                draft.answer(), userId, displayName, role, personalMemories,
                                VietnameseSemanticScorer.normalizeVietnamese(draft.answer())
                        ));
                    }
                    String cat = draft.category().isBlank() ? "Kiến thức đã dạy" : draft.category();
                    return Optional.of(saveLearnedRule(userId, displayName, role, draft.question(), draft.answer(), cat));
                }
            } catch (Exception ignored) {
            }
        }

        return Optional.of(saveFallbackFromHistory(priorTurns, userId, displayName, role, personalMemories));
    }

    private PersonalAiReply saveFallbackFromHistory(
            List<Map<String, String>> priorTurns,
            String userId,
            String displayName,
            String role,
            List<ConsultationMemoryDocument> personalMemories
    ) {
        String latestSubstantiveUser = "";
        String latestSubstantiveModel = "";
        for (int i = priorTurns.size() - 1; i >= 0; i--) {
            Map<String, String> turn = priorTurns.get(i);
            String turnRole = turn.getOrDefault("role", "user");
            String text = turn.getOrDefault("text", "").trim();
            if (text.isBlank()) continue;
            String n = VietnameseSemanticScorer.normalizeVietnamese(text);
            if ("model".equalsIgnoreCase(turnRole)) {
                if (latestSubstantiveModel.isBlank()) {
                    latestSubstantiveModel = text;
                }
            } else {
                if (!isSaveFromHistoryCommand(text, n) && !isGreeting(n) && text.length() >= 4 && latestSubstantiveUser.isBlank()) {
                    latestSubstantiveUser = text;
                }
            }
            if (!latestSubstantiveUser.isBlank() && !latestSubstantiveModel.isBlank()) {
                break;
            }
        }

        // Ưu tiên danh sách sản phẩm nếu phát hiện từ câu người dùng hoặc từ phần liệt kê trong phản hồi AI ngay trước đó
        if (!latestSubstantiveUser.isBlank()) {
            String uNorm = VietnameseSemanticScorer.normalizeVietnamese(latestSubstantiveUser);
            List<String> uItems = GeminiAiService.extractProductItemsFromCatalogText(latestSubstantiveUser);
            if (isProductCatalogDeclaration(latestSubstantiveUser, uNorm) || uItems.size() >= 2) {
                return saveCatalogDeclaration(latestSubstantiveUser, userId, displayName, role, personalMemories, uNorm);
            }
        }
        if (!latestSubstantiveModel.isBlank()) {
            String firstLine = latestSubstantiveModel.split("\\r?\\n")[0];
            List<String> mItems = GeminiAiService.extractProductItemsFromCatalogText(firstLine);
            if (mItems.isEmpty()) {
                mItems = GeminiAiService.extractProductItemsFromCatalogText(latestSubstantiveModel);
            }
            String mNorm = VietnameseSemanticScorer.normalizeVietnamese(latestSubstantiveModel);
            if (mItems.size() >= 2 && (mNorm.contains("san pham") || mNorm.contains("danh sach") || mNorm.contains("dong may"))) {
                return saveCatalogDeclaration(String.join(", ", mItems), userId, displayName, role, personalMemories, mNorm);
            }
        }
        String candidateFact = !latestSubstantiveUser.isBlank() ? latestSubstantiveUser : shorten(latestSubstantiveModel, 220);
        if (candidateFact.isBlank()) {
            return simpleReply("Tôi chưa thấy nội dung cụ thể ở lượt trước để lưu. Bạn hãy nhắn: \"Ghi nhớ: <nội dung>\".", "CHAT");
        }
        return savePersonalFact(userId, displayName, role, candidateFact);
    }

    // Tách danh sách/giá sản phẩm người dùng khai báo tự nhiên rồi lưu hoặc gộp bổ sung vào danh mục riêng
    private PersonalAiReply saveCatalogDeclaration(
            String rawText,
            String userId,
            String displayName,
            String role,
            List<ConsultationMemoryDocument> personalMemories,
            String normText
    ) {
        List<String> extracted = GeminiAiService.extractProductItemsFromCatalogText(rawText);
        boolean additive = normText.startsWith("them ")
                || normText.startsWith("bo sung")
                || normText.startsWith("nhap them")
                || normText.contains("them vao danh sach")
                || normText.contains("them vao danh muc")
                || normText.contains("co them ");

        List<String> finalItems = new ArrayList<>(extracted);
        if (additive && personalMemories != null) {
            for (ConsultationMemoryDocument m : personalMemories) {
                if (!OrgKnowledgeInheritanceService.isProductCatalogMemory(m)) continue;
                String mq = VietnameseSemanticScorer.normalizeVietnamese(m.getCanonicalQuestion());
                if (mq.contains("danh sach san pham") || mq.contains("san pham dang ban")
                        || VietnameseSemanticScorer.normalizeVietnamese(m.getCategory()).contains("danh muc")) {
                    List<String> merged = new ArrayList<>();
                    Set<String> seen = new LinkedHashSet<>();
                    for (String oldItem : GeminiAiService.extractProductItemsFromCatalogText(m.getVerifiedAnswer())) {
                        String k = VietnameseSemanticScorer.normalizeVietnamese(oldItem).replaceAll("\\s+", "");
                        if (!k.isBlank() && seen.add(k)) merged.add(oldItem);
                    }
                    for (String newItem : extracted) {
                        String k = VietnameseSemanticScorer.normalizeVietnamese(newItem).replaceAll("\\s+", "");
                        if (!k.isBlank() && seen.add(k)) merged.add(newItem);
                    }
                    if (!merged.isEmpty()) {
                        finalItems = merged;
                    }
                    break;
                }
            }
        }

        String formattedAnswer = !finalItems.isEmpty()
                ? "Danh sách sản phẩm hiện có: " + String.join(", ", finalItems) + "."
                : rawText.replaceAll("\\s+", " ").trim();

        PersonalAiReply base = saveLearnedRule(
                userId, displayName, role,
                "Danh sách sản phẩm đang bán",
                formattedAnswer,
                "Danh mục sản phẩm"
        );
        return new PersonalAiReply(
                base.reply() + "\n(Khi khách hàng hỏi mua hoặc cần tư vấn, AI sẽ tự gợi ý từ danh sách này.)",
                base.actionType(),
                base.affectedMemoryId(),
                base.affectedQuestion(),
                base.affectedAnswer(),
                base.memoryChanged(),
                base.habitChanged(),
                base.sources()
        );
    }

    private Optional<PersonalAiReply> trySaveProductDetailDeclaration(
            String cleanMsg,
            String norm,
            String userId,
            String displayName,
            String role
    ) {
        Pattern detailPattern = Pattern.compile(
                "^(?:giá(?:\\s+bán)?|thông\\s+số|cấu\\s+hình|chi\\s+tiết|mô\\s+tả)\\s+(.+?)\\s*(?:là|[:\\-])\\s*(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
        );
        Matcher m = detailPattern.matcher(cleanMsg.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        String productName = m.group(1).trim().replaceAll("[,.;:]+$", "").trim();
        String detailValue = m.group(2).trim();
        if (productName.isBlank() || detailValue.isBlank() || productName.length() > 48) {
            return Optional.empty();
        }
        String question = norm.startsWith("gia") ? ("Giá " + productName) : ("Thông số " + productName);
        return Optional.of(saveLearnedRule(
                userId, displayName, role, question, cleanMsg.trim(), "Danh mục sản phẩm"
        ));
    }

    private static boolean isSaveFromHistoryCommand(String cleanMsg, String norm) {
        if (norm == null || norm.isBlank()) return false;
        int colonIdx = cleanMsg != null ? cleanMsg.indexOf(':') : -1;
        if (colonIdx >= 0 && cleanMsg.substring(colonIdx + 1).trim().length() >= 4) {
            return false;
        }
        if (norm.split("\\s+").length > 12) {
            return false;
        }
        if ((norm.contains("luu") || norm.contains("them") || norm.contains("cap nhat") || norm.contains("save") || norm.contains("ghi nho"))
                && (norm.contains("tri nho") || norm.contains("bo nho") || norm.contains("nho rieng"))) {
            return true;
        }
        return norm.matches("^(?:luu|ghi nho|nho|save)(?:\\s+(?:lai|cai nay|cai do|thong tin nay|san pham nay|danh sach nay|danh sach|giup|giup toi|giup minh|giup em|vao|vo))?(?:\\s+(?:di|nhe|nha|voi|ngay|luon))?$");
    }

    private static boolean isSaveFillerOnly(String innerNorm) {
        return innerNorm.matches("^(?:di|nhe|nha|voi|ngay|giup|gium|lai|cai nay|cai do|vao tri nho|vao bo nho)(?:\\s+(?:di|nhe|nha|giup|gium))*$");
    }

    private static boolean isProductCatalogDeclaration(String cleanMsg, String norm) {
        if (norm == null || norm.isBlank() || norm.length() < 8) {
            return false;
        }
        if (norm.contains("danh sach san pham")
                || norm.contains("danh muc san pham")
                || norm.contains("san pham cua toi")
                || norm.contains("san pham cua minh")
                || norm.contains("san pham cua em")
                || norm.contains("san pham cua shop")
                || norm.contains("san pham dang ban")
                || norm.contains("san pham hien co")
                || norm.contains("cac san pham hien co")
                || norm.contains("mat hang dang ban")) {
            return true;
        }
        if (norm.matches("^(?:them|bo sung|nhap them|cap nhat them)\\s+.+?(?:vao danh sach|vao danh muc|san pham|vao kho).*")
                || norm.matches("^(?:them|bo sung|nhap them)\\s+(?:san pham|mau|may|dong)\\s+.+")) {
            return true;
        }
        if (norm.startsWith("toi ban ") || norm.startsWith("minh ban ") || norm.startsWith("em ban ")
                || norm.startsWith("ben toi ban ") || norm.startsWith("ben minh ban ") || norm.startsWith("ben em ban ")
                || norm.startsWith("shop ban ") || norm.startsWith("shop co ") || norm.startsWith("shop hien co ")
                || norm.startsWith("ben minh co ") || norm.startsWith("ben toi co ") || norm.startsWith("ben em co ")
                || norm.startsWith("ben minh dang ban ") || norm.startsWith("toi kinh doanh ") || norm.startsWith("minh kinh doanh ")
                || norm.startsWith("ben minh kinh doanh ")) {
            return true;
        }
        List<String> items = GeminiAiService.extractProductItemsFromCatalogText(cleanMsg);
        return items.size() >= 2 && (norm.contains("san pham") || norm.contains("dong may") || norm.contains("kinh doanh") || norm.contains("dang ban"));
    }

    private static List<Map<String, String>> stripTrailingSelfEcho(List<Map<String, String>> history, String cleanMsg) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        List<Map<String, String>> out = new ArrayList<>(history);
        while (!out.isEmpty()) {
            Map<String, String> last = out.get(out.size() - 1);
            String role = last.getOrDefault("role", "user");
            String text = last.getOrDefault("text", "").trim();
            if ("user".equalsIgnoreCase(role) && text.equalsIgnoreCase(cleanMsg.trim())) {
                out.remove(out.size() - 1);
            } else {
                break;
            }
        }
        return out;
    }

    private PersonalAiReply savePersonalFact(String userId, String displayName, String role, String factText) {
        String cleanFact = factText.replaceAll("\\s+", " ").trim();
        String norm = VietnameseSemanticScorer.normalizeVietnamese(cleanFact);

        String category = (norm.startsWith("toi ") || norm.startsWith("minh ") || norm.startsWith("ten toi ")
                || norm.startsWith("cong viec") || norm.startsWith("em "))
                ? "Hồ sơ cá nhân"
                : "Kiến thức đã dạy";

        String canonicalQuestion;
        if (norm.contains("ten toi la") || norm.contains("toi ten la") || norm.contains("minh ten la")) {
            canonicalQuestion = "Tên của tôi là gì?";
        } else if (norm.startsWith("toi la ") || norm.startsWith("minh la ") || norm.startsWith("em la ")) {
            canonicalQuestion = "Vai trò bản thân: " + shorten(cleanFact, 65);
        } else if (norm.contains("chuyen ") || norm.contains("cong viec")) {
            canonicalQuestion = "Chuyên môn & công việc: " + shorten(cleanFact, 65);
        } else if (norm.contains("thich ")) {
            canonicalQuestion = "Sở thích cá nhân: " + shorten(cleanFact, 65);
        } else {
            canonicalQuestion = "Ghi chú: " + shorten(cleanFact, 75);
        }

        String formattedAnswer = formatFactAsAnswer(cleanFact);
        return saveLearnedRule(userId, displayName, role, canonicalQuestion, formattedAnswer, category);
    }

    private PersonalAiReply saveLearnedRule(
            String userId,
            String displayName,
            String role,
            String question,
            String answer,
            String category
    ) {
        Optional<ConsultationMemoryDocument> savedOpt = orgKnowledgeService.saveOrEvolvePersonalMemory(
                userId, userId, displayName, role, question, answer, category
        );
        if (savedOpt.isEmpty()) {
            return simpleReply("Không thể lưu nội dung này vì câu hỏi hoặc câu trả lời đang trống.", "CHAT");
        }
        ConsultationMemoryDocument saved = savedOpt.get();
        boolean evolved = saved.getVersion() > 1;
        String reply = (evolved ? "Đã cập nhật (v" + saved.getVersion() + ")" : "Đã ghi nhớ")
                + " vào trí nhớ riêng của bạn:\n• Hỏi / Chủ đề: " + saved.getCanonicalQuestion()
                + "\n• Trả lời: " + saved.getVerifiedAnswer();
        return new PersonalAiReply(
                reply,
                evolved ? "UPDATED" : "LEARNED",
                saved.getId(),
                saved.getCanonicalQuestion(),
                saved.getVerifiedAnswer(),
                true,
                false,
                List.of()
        );
    }

    private PersonalAiReply handleLinkedConversationRequest(
            String cleanMsg,
            String userId,
            String displayName,
            String role,
            Set<String> effectiveKeys,
            List<ConsultationMemoryDocument> personalMemories,
            List<Map<String, String>> history,
            String linkedConversationId,
            String linkedConversationTitle,
            List<String> linkedConversationLines
    ) {
        UserHabitProfileDocument profile = userHabitLearningService.getOrCreateDefaultProfile(userId);
        String habitSummary = userHabitLearningService.buildPersonalizationHint(userId);

        if (geminiAiService != null && geminiAiService.isConfigured()) {
            String llm = callGeminiTrainerSafe(
                    displayName, profile, personalMemories, cleanMsg, history,
                    linkedConversationTitle, linkedConversationLines
            );
            if (!llm.isBlank()) {
                return applyGeminiMemoryDirectives(llm, userId, displayName, role, "CHAT_DRAFT", List.of());
            }
        }

        List<OrgKnowledgeInheritanceService.ScoredMemory> scoredMems = new ArrayList<>();
        if (orgKnowledgeService != null) {
            String retrievalQ = GeminiAiService.isDraftReplyRequest(cleanMsg)
                    ? (!GeminiAiService.extractDraftDirective(cleanMsg).isBlank() ? GeminiAiService.extractDraftDirective(cleanMsg) : cleanMsg)
                    : cleanMsg;
            scoredMems.addAll(orgKnowledgeService.searchInheritedMemories(
                    retrievalQ, List.of(), true, 3, effectiveKeys, linkedConversationId
            ));
            Set<String> seenIds = new LinkedHashSet<>();
            for (var sm : scoredMems) {
                if (sm.memory() != null && sm.memory().getId() != null) {
                    seenIds.add(sm.memory().getId());
                }
            }
            for (var cat : orgKnowledgeService.listPersonalCatalogMemories(effectiveKeys, 4)) {
                if (cat.getId() != null && seenIds.add(cat.getId())) {
                    scoredMems.add(new OrgKnowledgeInheritanceService.ScoredMemory(cat, 0.84));
                }
            }
        }
        String convType = (linkedConversationId != null && linkedConversationId.startsWith("grp_")) ? "GROUP" : "DM";
        GeminiAiService engine = geminiAiService;
        var future = engine != null
                ? engine.generateInChatAssistantResponseAsync(
                cleanMsg, linkedConversationTitle, linkedConversationLines, history,
                List.of(), scoredMems, displayName, convType, habitSummary, false)
                : null;
        if (future == null) {
            future = new GeminiAiService().generateInChatAssistantResponseAsync(
                    cleanMsg, linkedConversationTitle, linkedConversationLines, history,
                    List.of(), scoredMems, displayName, convType, habitSummary, false
            );
        }
        try {
            String ans = future.get(15, TimeUnit.SECONDS);
            return simpleReply(ans != null && !ans.isBlank() ? ans.trim() : "Chưa có phản hồi từ Trợ lý AI.", "CHAT_DRAFT");
        } catch (Exception ex) {
            return simpleReply("Không thể đọc đoạn chat lúc này: " + ex.getMessage(), "CHAT");
        }
    }

    private PersonalAiReply handleTestOrConversation(
            String cleanMsg,
            String norm,
            String userId,
            String displayName,
            String role,
            List<ConsultationMemoryDocument> personalMemories,
            List<Map<String, String>> history
    ) {
        UserHabitProfileDocument profile = userHabitLearningService.getOrCreateDefaultProfile(userId);
        String salutation = profile.getPreferredSalutation();

        // 1. Tìm trực tiếp trong trí nhớ riêng của chính người dùng
        ScoredPersonal bestPersonal = findBestPersonalMatch(cleanMsg, personalMemories);
        if (bestPersonal != null) {
            String answer = bestPersonal.memory().getVerifiedAnswer();
            List<Map<String, Object>> sources = List.of(Map.of(
                    "id", bestPersonal.memory().getId() != null ? bestPersonal.memory().getId() : "",
                    "question", bestPersonal.memory().getCanonicalQuestion(),
                    "scope", "PERSONAL",
                    "score", Math.round(bestPersonal.score() * 100.0) / 100.0
            ));
            if (geminiAiService != null && geminiAiService.isConfigured()) {
                List<ConsultationMemoryDocument> prioritized = new ArrayList<>();
                prioritized.add(bestPersonal.memory());
                for (ConsultationMemoryDocument m : personalMemories) {
                    if (m != bestPersonal.memory() && !Objects.equals(m.getId(), bestPersonal.memory().getId())) {
                        prioritized.add(m);
                    }
                }
                String prompt = "Người dùng đang hỏi hoặc kiểm tra lại: \"" + cleanMsg + "\". "
                        + "Hãy ưu tiên trả lời chuẩn xác theo trí nhớ đã học và giữ phong cách xưng hô \""
                        + (salutation.isBlank() ? "Tự nhiên" : salutation) + "\".";
                String llm = callGeminiTrainerSafe(displayName, profile, prioritized, prompt, history, "", List.of());
                if (!llm.isBlank()) {
                    return applyGeminiMemoryDirectives(llm, userId, displayName, role, "TEST_ANSWER", sources);
                }
            }
            return new PersonalAiReply(
                    answer,
                    "TEST_ANSWER",
                    bestPersonal.memory().getId() != null ? bestPersonal.memory().getId() : "",
                    bestPersonal.memory().getCanonicalQuestion(),
                    answer,
                    false,
                    false,
                    sources
            );
        }

        // 2. Nếu có Gemini Online -> trả lời đầy đủ mọi câu hỏi trực tiếp như Gemini thực thụ (không ép train thủ công)
        if (geminiAiService != null && geminiAiService.isConfigured()) {
            String llm = callGeminiTrainerSafe(displayName, profile, personalMemories, cleanMsg, history, "", List.of());
            if (!llm.isBlank()) {
                return applyGeminiMemoryDirectives(llm, userId, displayName, role, "GEMINI_CHAT", List.of());
            }
        }

        if (isGreeting(norm)) {
            String greetPrefix = salutation.contains("Anh-Chị") ? "Dạ chào anh/chị " + displayName + "!"
                    : "Chào " + displayName + "!";
            String reply = greetPrefix + " Tôi là Trợ lý AI riêng của bạn (hiện đang nhớ "
                    + personalMemories.size() + " mục).\nBạn có thể hỏi đáp bất cứ điều gì, chọn đoạn chat để tôi đọc và soạn câu trả lời, hoặc dạy tôi bằng \"Ghi nhớ: ...\".";
            return simpleReply(reply, "CHAT");
        }

        // 3. Offline & chưa bật Gemini API Key -> hướng dẫn cả dạy nhanh lẫn nút kết nối Gemini
        String politePrefix = salutation.contains("Anh-Chị") ? "Dạ " : "";
        String reply = politePrefix + "Nội dung này tôi chưa được bạn dạy và hiện máy chủ chưa kích hoạt Gemini API Key online.\n"
                + "• Dạy nhanh ngay tại đây: \"Ghi nhớ: <nội dung cần nhớ>\" hoặc \"Khi hỏi " + shorten(cleanMsg, 45) + " thì trả lời <câu trả lời chuẩn>\"\n"
                + "• Hoặc bấm nút \"Kết nối Gemini Key\" ở góc trên để bật Gemini AI trả lời tự do mọi chủ đề (miễn phí từ Google AI Studio).";
        return simpleReply(reply, "CHAT");
    }

    // Bóc các thẻ ẩn [[SAVE_MEMORY | ...]] do Gemini sinh ra để lưu xuống SQLite rồi xóa thẻ khỏi câu trả lời
    private PersonalAiReply applyGeminiMemoryDirectives(
            String rawReply,
            String userId,
            String displayName,
            String role,
            String defaultActionType,
            List<Map<String, Object>> sources
    ) {
        if (rawReply == null || rawReply.isBlank()) {
            return simpleReply("", defaultActionType);
        }
        Matcher m = SAVE_MEMORY_TAG_PATTERN.matcher(rawReply);
        StringBuffer visibleBuf = new StringBuffer();
        List<ConsultationMemoryDocument> savedDocs = new ArrayList<>();
        boolean anyEvolved = false;

        while (m.find()) {
            m.appendReplacement(visibleBuf, "");
            String payload = m.group(1) != null ? m.group(1).trim() : "";
            String category = "Kiến thức đã dạy";
            String question = "";
            String answer = "";
            for (String segment : payload.split("\\|")) {
                String seg = segment.trim();
                int eq = seg.indexOf('=');
                if (eq <= 0) continue;
                String k = seg.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String v = seg.substring(eq + 1).trim();
                if (k.equals("category") || k.equals("cat") || k.equals("loai")) {
                    if (!v.isBlank()) category = v;
                } else if (k.equals("question") || k.equals("topic") || k.equals("q") || k.equals("hoi")) {
                    question = v;
                } else if (k.equals("answer") || k.equals("content") || k.equals("a") || k.equals("dap")) {
                    answer = v;
                }
            }
            if (question.isBlank() && !answer.isBlank()) {
                question = "Ghi chú: " + shorten(answer, 65);
            }
            if (!question.isBlank() && !answer.isBlank() && orgKnowledgeService != null) {
                Optional<ConsultationMemoryDocument> savedOpt = orgKnowledgeService.saveOrEvolvePersonalMemory(
                        userId, userId, displayName, role, question, answer, category
                );
                if (savedOpt.isPresent()) {
                    ConsultationMemoryDocument saved = savedOpt.get();
                    savedDocs.add(saved);
                    if (saved.getVersion() > 1) {
                        anyEvolved = true;
                    }
                }
            }
        }
        m.appendTail(visibleBuf);
        String cleanReply = visibleBuf.toString().replaceAll("\\n{3,}", "\n\n").trim();

        if (!savedDocs.isEmpty()) {
            ConsultationMemoryDocument last = savedDocs.get(savedDocs.size() - 1);
            String normVisible = VietnameseSemanticScorer.normalizeVietnamese(cleanReply);
            if (!normVisible.contains("da luu") && !normVisible.contains("da ghi nho") && !normVisible.contains("da cap nhat")) {
                cleanReply = cleanReply + "\n\n(Đã tự động lưu vào Trí nhớ riêng: " + last.getCanonicalQuestion() + ")";
            } else if (cleanReply.isBlank()) {
                cleanReply = "Đã lưu vào Trí nhớ riêng: " + last.getCanonicalQuestion() + " → " + last.getVerifiedAnswer();
            }
            return new PersonalAiReply(
                    cleanReply,
                    anyEvolved ? "UPDATED" : "LEARNED",
                    last.getId() != null ? last.getId() : "",
                    last.getCanonicalQuestion(),
                    last.getVerifiedAnswer(),
                    true,
                    false,
                    sources != null ? sources : List.of()
            );
        }

        if (!sources.isEmpty()) {
            String bestId = String.valueOf(sources.get(0).getOrDefault("id", ""));
            String bestQ = String.valueOf(sources.get(0).getOrDefault("question", ""));
            return new PersonalAiReply(cleanReply, defaultActionType, bestId, bestQ, cleanReply, false, false, sources);
        }
        return simpleReply(cleanReply, defaultActionType);
    }

    private static String buildMemoriesSummaryText(List<ConsultationMemoryDocument> memories, int maxItems) {
        if (memories == null || memories.isEmpty()) {
            return "";
        }
        StringBuilder memSb = new StringBuilder();
        int limit = Math.min(memories.size(), maxItems);
        for (int i = 0; i < limit; i++) {
            ConsultationMemoryDocument m = memories.get(i);
            String cat = (m.getCategory() != null && !m.getCategory().isBlank()) ? m.getCategory().trim() : "Trí nhớ";
            memSb.append("- [").append(cat).append("] [").append(m.getCanonicalQuestion()).append("]: ")
                    .append(m.getVerifiedAnswer()).append("\n");
        }
        return memSb.toString();
    }

    private String callGeminiTrainerSafe(
            String displayName,
            UserHabitProfileDocument profile,
            List<ConsultationMemoryDocument> memories,
            String userMsg,
            List<Map<String, String>> history,
            String linkedConvTitle,
            List<String> linkedConvLines
    ) {
        try {
            String habitSummary = userHabitLearningService.buildPersonalizationHint(profile.getUserId());
            String memSummary = buildMemoriesSummaryText(memories, 25);
            var future = geminiAiService.generatePersonalTrainerReplyAsync(
                    displayName, habitSummary, memSummary, userMsg,
                    history != null ? history : List.of(), linkedConvTitle, linkedConvLines
            );
            String out = future != null ? future.get(20, TimeUnit.SECONDS) : "";
            return out != null ? out.trim() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private List<ConsultationMemoryDocument> loadSortedPersonalMemories(Set<String> callerKeys) {
        List<ConsultationMemoryDocument> list = new ArrayList<>(orgKnowledgeService.listPersonalMemories(callerKeys, "ALL"));
        list.sort(Comparator.comparing(
                (ConsultationMemoryDocument m) -> m.getUpdatedAt() != null ? m.getUpdatedAt().toEpochMilli() : 0L
        ).reversed());
        return list;
    }

    private ConsultationMemoryDocument resolveTargetByIndexOrQuery(
            String targetText,
            List<ConsultationMemoryDocument> personalMemories
    ) {
        if (targetText == null || targetText.isBlank() || personalMemories.isEmpty()) {
            return null;
        }
        Matcher idxMatcher = INDEX_REF_PATTERN.matcher(targetText.trim());
        if (idxMatcher.find()) {
            String numStr = idxMatcher.group(1) != null ? idxMatcher.group(1) : idxMatcher.group(2);
            if (numStr != null) {
                try {
                    int idx = Integer.parseInt(numStr);
                    if (idx >= 1 && idx <= personalMemories.size()) {
                        return personalMemories.get(idx - 1);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        ScoredPersonal match = findBestPersonalMatch(targetText, personalMemories);
        return match != null ? match.memory() : null;
    }

    private record ScoredPersonal(ConsultationMemoryDocument memory, double score) {}

    private ScoredPersonal findBestPersonalMatch(String query, List<ConsultationMemoryDocument> memories) {
        if (query == null || query.isBlank() || memories.isEmpty()) return null;
        String normQuery = VietnameseSemanticScorer.normalizeVietnamese(query);
        Set<String> qTokens = meaningfulTokens(normQuery);

        ConsultationMemoryDocument bestDoc = null;
        double bestScore = 0.0;

        for (ConsultationMemoryDocument m : memories) {
            String qText = m.getCanonicalQuestion() != null ? m.getCanonicalQuestion() : "";
            String aText = m.getVerifiedAnswer() != null ? m.getVerifiedAnswer() : "";
            String combined = qText + "\n" + aText;
            String normCombined = VietnameseSemanticScorer.normalizeVietnamese(combined);

            double lexQ = VietnameseSemanticScorer.lexicalConceptSimilarity(query, qText) * 1.05;
            double lexFull = VietnameseSemanticScorer.lexicalConceptSimilarity(query, combined);
            double score = Math.max(lexQ, lexFull);

            if (!qTokens.isEmpty()) {
                Set<String> docTokens = meaningfulTokens(normCombined);
                int hits = 0;
                for (String qt : qTokens) {
                    if (docTokens.contains(qt) || normCombined.contains(qt)) {
                        hits++;
                    }
                }
                double coverage = (double) hits / qTokens.size();
                if (hits >= 1 && coverage >= 0.33) {
                    score = Math.max(score, 0.36 + 0.45 * coverage);
                }
            }

            if (normCombined.contains(normQuery) && normQuery.length() >= 4) {
                score = Math.max(score, 0.88);
            }

            if (score >= 0.35 && score > bestScore) {
                bestScore = score;
                bestDoc = m;
            }
        }
        return bestDoc != null ? new ScoredPersonal(bestDoc, Math.min(0.99, bestScore)) : null;
    }

    private static Set<String> meaningfulTokens(String normText) {
        Set<String> out = new LinkedHashSet<>();
        if (normText == null || normText.isBlank()) return out;
        for (String t : normText.split("\\s+")) {
            if (t.length() >= 2 && !QUERY_NOISE_TOKENS.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    private static boolean isIdentityQuery(String norm) {
        return norm.equals("toi la ai") || norm.equals("minh la ai") || norm.equals("em la ai")
                || norm.equals("toi la gi") || norm.equals("ten toi la gi") || norm.equals("toi ten la gi")
                || norm.contains("ban biet gi ve toi") || norm.contains("ban biet gi ve minh")
                || norm.contains("ho so cua toi") || norm.contains("thoi quen cua toi")
                || norm.contains("xung ho hien tai") || norm.equals("toi la nguoi nhu the nao");
    }

    private static boolean isListMemoriesQuery(String norm) {
        return norm.contains("xem tri nho") || norm.contains("ban dang nho gi")
                || norm.contains("ban nho gi") || norm.contains("ban da hoc duoc gi")
                || norm.contains("liet ke tri nho") || norm.contains("liet ke kien thuc")
                || norm.contains("danh sach da day") || norm.contains("tri nho cua toi")
                || norm.contains("da day gi") || norm.contains("nho duoc nhung gi");
    }

    private static boolean isToggleLearningCommand(String norm) {
        return norm.contains("tat tu hoc") || norm.contains("ngung tu hoc")
                || norm.contains("dung tu hoc") || norm.contains("tat hoc thoi quen")
                || norm.contains("bat tu hoc") || norm.contains("mo tu hoc")
                || norm.contains("bat hoc thoi quen");
    }

    private static boolean isSalutationCommand(String norm) {
        return norm.contains("xung ho") || norm.contains("xung em")
                || norm.contains("xung minh") || norm.contains("xung toi")
                || norm.contains("noi chuyen lich su") || norm.contains("noi chuyen than thien");
    }

    private static boolean isGreeting(String norm) {
        if (GREETINGS.contains(norm)) return true;
        return norm.startsWith("chao ban") || norm.startsWith("chao tro ly") || norm.startsWith("xin chao");
    }

    private static boolean looksLikeQuestionSentence(String norm) {
        return norm.endsWith(" khong") || norm.endsWith(" chua") || norm.endsWith(" sao")
                || norm.endsWith(" nhi") || norm.endsWith(" vay") || norm.contains(" la gi")
                || norm.contains(" la ai") || norm.contains(" bao nhieu");
    }

    private static String formatFactAsAnswer(String cleanFact) {
        if (cleanFact.toLowerCase(Locale.ROOT).startsWith("tôi là ")) {
            return "Bạn là " + cleanFact.substring(7).trim() + ".";
        }
        if (cleanFact.toLowerCase(Locale.ROOT).startsWith("mình là ")) {
            return "Bạn là " + cleanFact.substring(8).trim() + ".";
        }
        return cleanFact;
    }

    private static String shorten(String text, int maxLen) {
        if (text == null) return "";
        String clean = text.replaceAll("\\s+", " ").trim();
        if (clean.length() <= maxLen) return clean;
        return clean.substring(0, Math.max(0, maxLen - 3)).trim() + "...";
    }

    private static PersonalAiReply simpleReply(String reply, String actionType) {
        return new PersonalAiReply(reply, actionType, "", "", "", false, false, List.of());
    }
}
