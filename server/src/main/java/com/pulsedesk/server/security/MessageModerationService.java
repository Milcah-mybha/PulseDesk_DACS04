package com.pulsedesk.server.security;

import com.pulsedesk.server.model.UserRole;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dịch vụ kiểm duyệt ngôn từ thiếu chuẩn mực và bảo vệ văn hóa giao tiếp CSKH PulseDesk.
 * - Đối với STAFF / ADMIN: Chặn tuyệt đối trước khi lưu/gửi nếu phát hiện từ ngữ xúc phạm, tục tĩu hoặc né lọc.
 * - Đối với CUSTOMER: Giữ luồng phản ánh khiếu nại thông thường; chỉ tự động che "***" đối với từ ngữ thô tục nặng.
 */
@Service
public class MessageModerationService {

    public record ModerationResult(
            boolean allowed,
            boolean masked,
            String code,
            String message,
            String processedContent,
            List<String> matchedTerms,
            String politeSuggestion
    ) {}

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern TRIPLE_OR_MORE_REPEAT = Pattern.compile("(\\p{L})\\1{2,}");
    private static final Pattern SPACED_OBFUSCATION = Pattern.compile("(?<![\\p{L}\\p{N}])(?:\\p{L}[.\\s_\\-*]+){1,7}\\p{L}(?![\\p{L}\\p{N}])");

    private static final List<String> SEVERE_NFC_TERMS = List.of(
            "địt mẹ", "đụ má", "đụ mẹ", "vãi lồn", "cái lồn", "con cặc", "óc chó", "chó chết", "đồ chó",
            "địt", "đụ", "lồn", "cặc", "buồi", "đéo", "đĩ"
    );

    private static final List<String> INSULT_NFC_TERMS = List.of(
            "ngu dốt", "ngu si", "dốt nát", "bố láo", "mất dạy", "vô học", "rác rưởi", "đồ tồi",
            "khốn nạn", "thằng ranh", "con điên", "điên khùng", "câm mồm", "im mồm", "biến đi",
            "đồ ngu", "vô trách nhiệm", "lừa đảo", "chậm như rùa", "óc trâu", "não cá",
            "ngu", "đần", "cút", "dốt"
    );

    private static final List<String> SEVERE_ASCII_TERMS = List.of(
            "dit me", "du ma", "du me", "vai lon", "cai lon", "con cac", "oc cho", "cho chet",
            "dm", "dcm", "dkm", "dmm", "vcl", "vl", "clm", "wtf", "fuck", "shit", "bitch"
    );

    private static final List<String> INSULT_ASCII_PHRASES = List.of(
            "vo hoc", "mat day", "bo lao", "rac ruoi", "do toi", "khon nan",
            "ngu dot", "ngu si", "dot nat", "cam mom", "im mom", "do ngu",
            "vo trach nhiem", "cham nhu rua", "lua dao",
            "stupid", "idiot", "scam", "trash", "useless"
    );

    // Kiểm duyệt ngôn từ theo bộ quy tắc phía Server trước khi phát tán và gợi ý câu viết lại lịch sự
    public ModerationResult evaluateOutgoingMessage(String content, UserRole senderRole, String conversationId) {
        if (content == null || content.isBlank()) {
            return new ModerationResult(true, false, "OK", "Hợp lệ", content != null ? content : "", List.of(), "");
        }

        boolean isCustomer = senderRole == null || senderRole == UserRole.CUSTOMER;
        List<String> matched = detectTerms(content, isCustomer);

        if (matched.isEmpty()) {
            return new ModerationResult(true, false, "OK", "Hợp lệ", content, List.of(), "");
        }

        if (!isCustomer) {
            return new ModerationResult(
                    false,
                    false,
                    "MESSAGE_MODERATION_BLOCKED",
                    "Tin nhắn bị chặn: Phát hiện ngôn từ thiếu chuẩn mực giao tiếp CSKH. Vui lòng chỉnh sửa hoặc dùng gợi ý viết lại lịch sự.",
                    content,
                    matched,
                    suggestPoliteAlternative(content)
            );
        }

        String maskedText = maskSevereProfanity(content);
        return new ModerationResult(
                true,
                !maskedText.equals(content),
                "CUSTOMER_PROFANITY_MASKED",
                "Đã ẩn từ ngữ nhạy cảm trong tin nhắn khách hàng.",
                maskedText,
                matched,
                ""
        );
    }

    public List<String> detectTerms(String content, boolean severeOnly) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String nfcLower = Normalizer.normalize(content, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).trim();
        String nfcCollapsed = TRIPLE_OR_MORE_REPEAT.matcher(nfcLower).replaceAll("$1");

        String ascii = toAsciiNormalized(nfcLower);
        String asciiCollapsed = TRIPLE_OR_MORE_REPEAT.matcher(ascii).replaceAll("$1");

        List<String> deobfuscatedNfc = extractJoinedIsolatedRuns(nfcLower);
        List<String> deobfuscatedAscii = extractJoinedIsolatedRuns(ascii);

        LinkedHashSet<String> matched = new LinkedHashSet<>();

        List<String> nfcCandidates = new ArrayList<>();
        nfcCandidates.add(nfcLower);
        if (!nfcCollapsed.equals(nfcLower)) nfcCandidates.add(nfcCollapsed);
        nfcCandidates.addAll(deobfuscatedNfc);

        List<String> asciiCandidates = new ArrayList<>();
        asciiCandidates.add(ascii);
        if (!asciiCollapsed.equals(ascii)) asciiCandidates.add(asciiCollapsed);
        asciiCandidates.addAll(deobfuscatedAscii);

        for (String term : SEVERE_NFC_TERMS) {
            if (matchesAny(nfcCandidates, term)) {
                matched.add(term);
            }
        }
        for (String term : SEVERE_ASCII_TERMS) {
            if (matchesAny(asciiCandidates, term)) {
                matched.add(term);
            }
        }

        if (!severeOnly) {
            for (String term : INSULT_NFC_TERMS) {
                if (matchesAny(nfcCandidates, term)) {
                    matched.add(term);
                }
            }
            for (String term : INSULT_ASCII_PHRASES) {
                if (matchesAny(asciiCandidates, term)) {
                    matched.add(term);
                }
            }
        }

        return new ArrayList<>(matched);
    }

    public String suggestPoliteAlternative(String originalText) {
        String lower = toAsciiNormalized(originalText != null ? originalText : "");
        if (lower.contains("hoan tien") || lower.contains("thanh toan") || lower.contains("chuyen khoan") || lower.contains("tru tien")) {
            return "Dạ em rất xin lỗi vì sự bất tiện liên quan đến giao dịch thanh toán ạ. Anh/chị vui lòng cung cấp mã đơn hàng để em kiểm tra đối soát và hỗ trợ mình ngay nhé!";
        }
        if (lower.contains("giao") || lower.contains("ship") || lower.contains("van chuyen") || lower.contains("cham") || lower.contains("tre")) {
            return "Dạ em xin lỗi anh/chị vì đơn hàng giao chậm hơn dự kiến ạ. Em sẽ kiểm tra hành trình vận chuyển và cập nhật lại ngay cho mình trong ít phút nhé!";
        }
        if (lower.contains("bao hanh") || lower.contains("doi") || lower.contains("loi") || lower.contains("hong")) {
            return "Dạ em rất tiếc về trải nghiệm chưa tốt với sản phẩm ạ. Anh/chị cho em xin thông tin đơn hàng để em hỗ trợ kiểm tra bảo hành/đổi mới cho mình ngay ạ!";
        }
        if (lower.contains("don hang") || lower.contains("hoa don") || lower.contains("vat")) {
            return "Dạ em đã tiếp nhận thông tin của anh/chị ạ. Để em kiểm tra chi tiết trên hệ thống và phản hồi chính xác ngay cho mình nhé!";
        }
        return "Dạ em rất xin lỗi vì trải nghiệm chưa mong muốn của anh/chị ạ. Để em kiểm tra kỹ lại và hỗ trợ xử lý nhanh nhất cho mình nhé!";
    }

    private String maskSevereProfanity(String content) {
        String result = content;
        for (String term : SEVERE_NFC_TERMS) {
            result = replaceWholeTerm(result, term);
        }
        for (String term : SEVERE_ASCII_TERMS) {
            result = replaceWholeTerm(result, term);
        }
        result = replaceObfuscatedSevere(result);
        return result;
    }

    private static String replaceObfuscatedSevere(String input) {
        Matcher m = SPACED_OBFUSCATION.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String segment = m.group();
            String joined = segment.replaceAll("[^\\p{L}\\p{N}]+", "");
            String joinedNfc = joined.toLowerCase(Locale.ROOT);
            String joinedAscii = toAsciiNormalized(joined).replaceAll("\\s+", "");
            boolean isSevere = SEVERE_NFC_TERMS.contains(joinedNfc) || SEVERE_ASCII_TERMS.contains(joinedAscii);
            m.appendReplacement(sb, isSevere ? "***" : Matcher.quoteReplacement(segment));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceWholeTerm(String text, String term) {
        String escaped = Pattern.quote(term);
        Pattern p = Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + escaped + "(?![\\p{L}\\p{N}])");
        return p.matcher(text).replaceAll("***");
    }

    private static boolean matchesAny(List<String> candidates, String term) {
        Pattern p = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(term) + "(?![\\p{L}\\p{N}])");
        for (String candidate : candidates) {
            if (!candidate.isBlank() && p.matcher(candidate).find()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> extractJoinedIsolatedRuns(String text) {
        List<String> runs = new ArrayList<>();
        Matcher m = SPACED_OBFUSCATION.matcher(text);
        while (m.find()) {
            String joined = m.group().replaceAll("[^\\p{L}\\p{N}]+", "");
            if (joined.length() >= 2) {
                runs.add(joined);
            }
        }
        return runs;
    }

    private static String toAsciiNormalized(String input) {
        if (input == null || input.isBlank()) return "";
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFD);
        String noMarks = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        return noMarks.replace('\u0111', 'd').replace('\u0110', 'd')
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
    }
}
