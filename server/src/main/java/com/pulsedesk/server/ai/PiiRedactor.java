package com.pulsedesk.server.ai;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bộ lọc ẩn danh dữ liệu nhạy cảm cá nhân (PII Redaction) trước khi đưa lịch sử tư vấn
 * vào Trí nhớ Tổ chức dùng chung.
 */
public final class PiiRedactor {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+?84|0)(?:[\\s.-]?\\d){8,10}(?!\\d)");

    private static final Pattern ACCOUNT_PATTERN =
            Pattern.compile("(?<!\\d)\\d{10,19}(?!\\d)");

    private static final Pattern ORDER_CODE_PATTERN =
            Pattern.compile("#[A-Za-z0-9_-]{3,20}");

    private static final Set<String> GENERIC_CUSTOMER_NAMES = Set.of(
            "khách hàng", "khach hang", "customer", "khách", "khach", "bạn", "ban",
            "anh/chị", "anh chi", "quý khách", "quy khach", "khách hàng mới", "khach hang moi"
    );

    public record RedactionResult(String redactedText, int redactedCount, List<String> redactedTypes) {}

    private PiiRedactor() {
    }

    public static RedactionResult redact(String rawText, String optionalCustomerName) {
        if (rawText == null || rawText.isBlank()) {
            return new RedactionResult("", 0, List.of());
        }

        String result = rawText;
        int totalCount = 0;
        Set<String> types = new LinkedHashSet<>();

        ReplacementOutcome emailOut = replacePattern(result, EMAIL_PATTERN, "<EMAIL>");
        if (emailOut.count > 0) {
            result = emailOut.text;
            totalCount += emailOut.count;
            types.add("EMAIL");
        }

        ReplacementOutcome phoneOut = replacePattern(result, PHONE_PATTERN, "<SĐT>");
        if (phoneOut.count > 0) {
            result = phoneOut.text;
            totalCount += phoneOut.count;
            types.add("PHONE");
        }

        ReplacementOutcome accountOut = replacePattern(result, ACCOUNT_PATTERN, "<SỐ_TÀI_KHOẢN>");
        if (accountOut.count > 0) {
            result = accountOut.text;
            totalCount += accountOut.count;
            types.add("BANK_ACCOUNT");
        }

        ReplacementOutcome orderOut = replacePattern(result, ORDER_CODE_PATTERN, "<MÃ_ĐƠN>");
        if (orderOut.count > 0) {
            result = orderOut.text;
            totalCount += orderOut.count;
            types.add("ORDER_ID");
        }

        if (optionalCustomerName != null) {
            String cleanName = optionalCustomerName.trim();
            if (cleanName.length() >= 4 && !GENERIC_CUSTOMER_NAMES.contains(cleanName.toLowerCase())) {
                Pattern namePattern = Pattern.compile(
                        Pattern.quote(cleanName),
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                );
                ReplacementOutcome nameOut = replacePattern(result, namePattern, "<KHÁCH_HÀNG>");
                if (nameOut.count > 0) {
                    result = nameOut.text;
                    totalCount += nameOut.count;
                    types.add("CUSTOMER_NAME");
                }
            }
        }

        return new RedactionResult(result.trim(), totalCount, new ArrayList<>(types));
    }

    private record ReplacementOutcome(String text, int count) {}

    private static ReplacementOutcome replacePattern(String input, Pattern pattern, String token) {
        Matcher matcher = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        int count = 0;
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement(token));
            count++;
        }
        matcher.appendTail(sb);
        return new ReplacementOutcome(sb.toString(), count);
    }
}
