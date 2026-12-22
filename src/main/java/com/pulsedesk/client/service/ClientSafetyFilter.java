package com.pulsedesk.client.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bộ lọc ngôn từ thiếu chuẩn mực & cảnh báo thông tin nhạy cảm phía Client (đồng bộ 0ms).
 * - Nhân viên / Quản trị: chặn gửi ngay nếu có từ ngữ thiếu chuẩn mực + gợi ý câu lịch sự.
 * - Khách hàng: không chặn gửi khiếu nại; chỉ cảnh báo nhẹ nếu có OTP/số thẻ nhạy cảm.
 */
public final class ClientSafetyFilter {

    public enum Severity { NONE, CAUTION, WARNING }

    public record Advisory(
            Severity severity,
            String headline,
            String suggestion,
            List<String> matchedKeywords,
            boolean shouldBlockSend
    ) {
        public static Advisory none() {
            return new Advisory(Severity.NONE, "", "", List.of(), false);
        }
    }

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern TRIPLE_REPEAT = Pattern.compile("(\\p{L})\\1{2,}");
    private static final Pattern SPACED_OBFUSCATION = Pattern.compile("(?<![\\p{L}\\p{N}])(?:\\p{L}[.\\s_\\-*]+){1,7}\\p{L}(?![\\p{L}\\p{N}])");
    private static final Pattern LONG_CARD_DIGITS = Pattern.compile("\\b(\\d{12,19})\\b");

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

    private static final List<String> SECRET_HINTS = List.of("mật khẩu", "password", "mã otp", "otp là", "cvv");

    private ClientSafetyFilter() {}

    // Lọc tức thì 0ms ngay khi người dùng gõ tin nhắn (chặn từ thô tục và nhắc cảnh báo OTP/số thẻ)
    public static Advisory evaluate(String text, boolean isCustomerRole, boolean isSupportChannel) {
        if (text == null || text.isBlank()) return Advisory.none();

        if (!isCustomerRole) {
            List<String> matched = detectOffensiveTerms(text);
            if (!matched.isEmpty()) {
                String scope = isSupportChannel ? "giao tiếp khách hàng" : "trao đổi nội bộ";
                return new Advisory(
                        Severity.WARNING,
                        "Đã chặn gửi: Phát hiện ngôn từ thiếu chuẩn mực trong " + scope,
                        suggestPoliteAlternative(text),
                        matched,
                        true
                );
            }
        }

        String lower = text.toLowerCase(Locale.ROOT).trim();
        boolean hasSecret = SECRET_HINTS.stream().anyMatch(lower::contains);
        boolean hasDigits = LONG_CARD_DIGITS.matcher(lower).find();
        if (hasSecret || hasDigits) {
            return new Advisory(
                    Severity.CAUTION,
                    "Lưu ý bảo mật: Tin nhắn có dấu hiệu chứa thông tin nhạy cảm",
                    "Vì an toàn tài khoản, vui lòng chỉ gửi mã đơn hàng và không gửi mật khẩu, mã OTP hay số thẻ qua chat.",
                    List.of(hasDigits ? "Số thẻ/tài khoản dài" : "OTP/Mật khẩu"),
                    false
            );
        }
        return Advisory.none();
    }

    // Chuẩn hóa tiếng Việt NFC, gom ký tự lặp và khử dấu để bắt các biến thể lách từ cấm
    public static List<String> detectOffensiveTerms(String text) {
        if (text == null || text.isBlank()) return List.of();
        String nfcLower = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).trim();
        String nfcCollapsed = TRIPLE_REPEAT.matcher(nfcLower).replaceAll("$1");

        String ascii = toAsciiNormalized(nfcLower);
        String asciiCollapsed = TRIPLE_REPEAT.matcher(ascii).replaceAll("$1");

        List<String> nfcCandidates = new ArrayList<>();
        nfcCandidates.add(nfcLower);
        if (!nfcCollapsed.equals(nfcLower)) nfcCandidates.add(nfcCollapsed);
        nfcCandidates.addAll(extractJoinedIsolatedRuns(nfcLower));

        List<String> asciiCandidates = new ArrayList<>();
        asciiCandidates.add(ascii);
        if (!asciiCollapsed.equals(ascii)) asciiCandidates.add(asciiCollapsed);
        asciiCandidates.addAll(extractJoinedIsolatedRuns(ascii));

        Set<String> matched = new LinkedHashSet<>();
        for (String term : SEVERE_NFC_TERMS) {
            if (matchesAny(nfcCandidates, term)) matched.add(term);
        }
        for (String term : INSULT_NFC_TERMS) {
            if (matchesAny(nfcCandidates, term)) matched.add(term);
        }
        for (String term : SEVERE_ASCII_TERMS) {
            if (matchesAny(asciiCandidates, term)) matched.add(term);
        }
        for (String term : INSULT_ASCII_PHRASES) {
            if (matchesAny(asciiCandidates, term)) matched.add(term);
        }
        return new ArrayList<>(matched);
    }

    public static String suggestPoliteAlternative(String originalText) {
        String lower = toAsciiNormalized(originalText);
        if (lower.contains("hoan tien") || lower.contains("thanh toan") || lower.contains("chuyen khoan") || lower.contains("tru tien")) {
            return "Dạ em rất xin lỗi vì sự bất tiện liên quan đến giao dịch thanh toán ạ. Anh/chị vui lòng cung cấp mã đơn hàng để em kiểm tra đối soát và hỗ trợ mình ngay nhé!";
        }
        if (lower.contains("giao") || lower.contains("ship") || lower.contains("van chuyen") || lower.contains("cham") || lower.contains("tre")) {
            return "Dạ em xin lỗi anh/chị vì đơn hàng giao chậm hơn dự kiến ạ. Em sẽ kiểm tra hành trình vận chuyển và cập nhật lại ngay cho mình trong ít phút nhé!";
        }
        if (lower.contains("bao hanh") || lower.contains("doi") || lower.contains("loi") || lower.contains("hong")) {
            return "Dạ em rất tiếc về trải nghiệm chưa tốt với sản phẩm ạ. Anh/chị cho em xin thông tin đơn hàng để em hỗ trợ kiểm tra bảo hành hoặc đổi mới ngay nhé!";
        }
        if (lower.contains("don hang") || lower.contains("hoa don") || lower.contains("vat")) {
            return "Dạ em đã tiếp nhận thông tin của anh/chị ạ. Để em kiểm tra chi tiết trên hệ thống và phản hồi chính xác ngay cho mình nhé!";
        }
        return "Dạ em rất xin lỗi vì trải nghiệm chưa mong muốn của anh/chị ạ. Để em kiểm tra kỹ lại và hỗ trợ xử lý nhanh nhất cho mình nhé!";
    }

    private static boolean matchesAny(List<String> candidates, String term) {
        Pattern p = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(term) + "(?![\\p{L}\\p{N}])");
        for (String c : candidates) {
            if (!c.isBlank() && p.matcher(c).find()) {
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
