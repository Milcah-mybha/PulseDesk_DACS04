package com.pulsedesk.server.ai;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Bộ chấm điểm ngữ nghĩa kết hợp (Hybrid Semantic Scorer) cho tiếng Việt:
 * - Chuẩn hóa không dấu + ánh xạ từ đồng nghĩa nghiệp vụ CSKH SME thành Concept Tags
 * - Vector Cosine Similarity (Gemini Embedding) kết hợp Weighted Lexical/Concept/Char-3gram
 * - Tái xếp hạng theo độ uy tín nguồn (Official KB / 👍👎 / Tần suất tái sử dụng / Độ mới)
 */
public final class VietnameseSemanticScorer {

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            "toi", "em", "anh", "chi", "minh", "ban", "la", "cua", "cho", "thi", "bi",
            "duoc", "co", "khong", "lam", "sao", "nhu", "the", "nao", "voi", "va",
            "o", "trong", "khi", "da", "se", "nhung", "cac", "mot", "ve", "sau", "nay",
            "xin", "hoi", "giup", "nhe", "a", "ah", "vua", "roi",
            "ai", "dau", "may", "bo", "di", "ra", "vao",
            "khach", "hang", "san", "pham", "nguoi", "dung", "he", "thong"
    ));

    private static final Set<String> COVERAGE_STOP_WORDS = new HashSet<>(Arrays.asList(
            "toi", "em", "anh", "chi", "minh", "ban", "la", "cua", "cho", "thi",
            "voi", "va", "o", "trong", "khi", "da", "se", "nhung", "cac", "mot",
            "ve", "nay", "kia", "nhu", "the", "nao", "xin", "giup", "gium", "nhe",
            "nha", "a", "ah", "ha", "vay", "duoc", "kh", "ko", "co", "gi",
            "ai", "sao", "dau", "may", "bi", "bo", "di", "ra", "vao"
    ));

    private static final Set<String> GENERIC_FILLER_TOKENS = new HashSet<>(Arrays.asList(
            "san", "pham", "thong", "tin", "noi", "dung", "van", "de", "hoi", "khong", "shop", "ben"
    ));

    private static final Map<String, List<String>> CONCEPT_SYNONYMS = Map.ofEntries(
            Map.entry("c_refund", List.of("hoan tien", "tra lai tien", "hoan lai", "tra tien", "refund", "boi hoan", "hoan phi", "doi soat hoan")),
            Map.entry("c_warranty", List.of("bao hanh", "doi moi", "doi tra", "1 doi 1", "1 1", "doi may", "doi san pham", "tra hang", "sua chua", "warranty", "15 ngay")),
            Map.entry("c_invoice", List.of("hoa don", "vat", "xuat hoa don", "xuat vat", "hoa don do", "hoa don dien tu", "ma so thue", "mst", "chung tu", "bien lai", "invoice")),
            Map.entry("c_payment", List.of("tru tien", "2 lan", "hai lan", "thanh toan", "chuyen khoan", "qr", "vnpay", "momo", "the ngan hang", "loi cong", "payment", "hop dong", "tra gop", "0 lai suat", "the tin dung", "cccd")),
            Map.entry("c_hardware_defect", List.of("soc man hinh", "man hinh", "laptop", "may tinh", "may tinh xach tay", "ban phim", "phu kien", "loi phan cung", "hu hong", "khong len nguon", "vo", "nut", "chap chon", "pin", "sac")),
            Map.entry("c_shipping", List.of("giao hang", "van chuyen", "ship", "phi ship", "hoa toc", "ma van don", "cham", "tre", "chua nhan", "that lac", "buu cuc", "dong kiem", "kiem tra may")),
            Map.entry("c_auth", List.of("mat khau", "quen mat khau", "dang nhap", "dang ky", "2fa", "otp", "tai khoan", "tai khoan bi khoa", "khoa tai khoan", "xac thuc")),
            Map.entry("c_cancel", List.of("huy don", "huy giao dich", "bo don", "khong mua nua")),
            Map.entry("c_pricing", List.of("chiet khau", "giam gia", "khuyen mai", "bao gia", "voucher", "uu dai", "gia si", "gia bao nhieu")),
            Map.entry("c_installment", List.of("tra gop", "lai suat", "the tin dung", "tra truoc", "ky han")),
            Map.entry("c_outage", List.of("502", "mat ket noi", "timeout", "khong truy cap", "gian doan", "sap", "su co")),
            Map.entry("c_stock", List.of("con hang", "con khong", "het hang", "ton kho", "san hang", "san may", "co san", "san pham nay con", "may nay con", "con may")),
            Map.entry("c_laptop_consult", List.of("laptop", "may tinh xach tay", "sinh vien", "cntt", "lap trinh", "docker", "van phong", "ke toan", "do hoa", "gaming", "thinkpad", "macbook", "vivobook", "zenbook", "inspiron", "nitro", "loq", "tuf", "pavilion", "trieu", "ngan sach", "tam gia", "nen mua", "chon may", "tu van mua")),
            Map.entry("c_upgrade", List.of("nang cap", "them ram", "len ram", "thay ssd", "them ssd", "o cung", "ve sinh may", "keo tan nhiet", "mat bao hanh")),
            Map.entry("c_battery", List.of("pin laptop", "chai pin", "sac pin", "sac xa", "gioi han 80", "gioi han sac", "thoi luong pin", "pin lau", "pin ben", "type c", "sac nhanh")),
            Map.entry("c_screen", List.of("man hinh", "oled", "ips", "chong choi", "144hz", "srgb", "dci p3", "soc man hinh", "ho sang", "diem chet")),
            Map.entry("c_discount_policy", List.of("giam gia", "uu dai", "khuyen mai", "chiet khau", "qua tang", "balo", "chuot", "bao gia", "mua nhieu", "doanh nghiep"))
    );

    private static final Map<String, String> CONCEPT_READABLE_LABELS = Map.ofEntries(
            Map.entry("c_refund", "hoan-tien"),
            Map.entry("c_warranty", "bao-hanh-doi-tra"),
            Map.entry("c_invoice", "hoa-don-vat"),
            Map.entry("c_payment", "thanh-toan"),
            Map.entry("c_hardware_defect", "loi-phan-cung"),
            Map.entry("c_shipping", "giao-van-chuyen"),
            Map.entry("c_auth", "tai-khoan-bao-mat"),
            Map.entry("c_cancel", "huy-don-hang"),
            Map.entry("c_pricing", "gia-uu-dai"),
            Map.entry("c_installment", "tra-gop"),
            Map.entry("c_outage", "su-co-he-thong"),
            Map.entry("c_stock", "ton-kho-con-hang"),
            Map.entry("c_laptop_consult", "tu-van-laptop"),
            Map.entry("c_upgrade", "nang-cap-ram-ssd"),
            Map.entry("c_battery", "pin-sac-laptop"),
            Map.entry("c_screen", "man-hinh-laptop"),
            Map.entry("c_discount_policy", "uu-dai-chiet-khau")
    );

    private VietnameseSemanticScorer() {
    }

    public static String normalizeVietnamese(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFD);
        String withoutMarks = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        String replaced = withoutMarks
                .replace('\u0111', 'd')
                .replace('\u0110', 'd')
                .toLowerCase(Locale.ROOT);
        return NON_ALNUM.matcher(replaced).replaceAll(" ").trim();
    }

    public static Set<String> extractConceptTags(String text) {
        String norm = " " + normalizeVietnamese(text) + " ";
        Set<String> matched = new LinkedHashSet<>();
        if (norm.isBlank()) {
            return matched;
        }
        for (Map.Entry<String, List<String>> entry : CONCEPT_SYNONYMS.entrySet()) {
            for (String phrase : entry.getValue()) {
                if (norm.contains(" " + phrase + " ") || (phrase.length() >= 4 && norm.contains(phrase))) {
                    matched.add(entry.getKey());
                    break;
                }
            }
        }
        return matched;
    }

    public static List<String> extractReadableTags(String text) {
        List<String> readable = new ArrayList<>();
        for (String concept : extractConceptTags(text)) {
            readable.add(CONCEPT_READABLE_LABELS.getOrDefault(concept, concept.replace("c_", "")));
        }
        return readable;
    }

    public static double cosineSimilarity(List<Double> a, List<Double> b) {
        if (a == null || b == null || a.isEmpty() || a.size() != b.size()) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.size(); i++) {
            double va = a.get(i);
            double vb = b.get(i);
            dot += va * vb;
            normA += va * va;
            normB += vb * vb;
        }
        if (normA <= 1e-12 || normB <= 1e-12) {
            return 0.0;
        }
        double cos = dot / (Math.sqrt(normA) * Math.sqrt(normB));
        return Math.max(0.0, Math.min(1.0, cos));
    }

    public static double queryCoverageSimilarity(String query, String candidate) {
        String normQ = normalizeVietnamese(query);
        String normC = normalizeVietnamese(candidate);
        if (normQ.isEmpty() || normC.isEmpty()) {
            return 0.0;
        }
        List<String> qTokens = extractCoverageTokens(normQ);
        List<String> cTokens = extractCoverageTokens(normC);
        if (qTokens.isEmpty() || cTokens.isEmpty()) {
            return 0.0;
        }
        Set<String> cTokenSet = new HashSet<>(cTokens);
        Set<String> cBigrams = new HashSet<>();
        for (int i = 0; i < cTokens.size() - 1; i++) {
            cBigrams.add(cTokens.get(i) + "_" + cTokens.get(i + 1));
        }

        double totalTokenWeight = 0.0;
        double matchedTokenWeight = 0.0;
        int distinctSubstantiveMatches = 0;

        for (String qt : qTokens) {
            boolean isFiller = GENERIC_FILLER_TOKENS.contains(qt);
            double w = isFiller ? 0.35 : (qt.length() >= 4 ? 1.15 : 1.0);
            totalTokenWeight += w;
            if (cTokenSet.contains(qt)) {
                matchedTokenWeight += w;
                if (!isFiller) {
                    distinctSubstantiveMatches++;
                }
            }
        }

        Set<String> qConcepts = extractConceptTags(normQ);
        Set<String> cConcepts = extractConceptTags(normC);
        int conceptOverlap = 0;
        for (String qc : qConcepts) {
            if (cConcepts.contains(qc)) {
                conceptOverlap++;
            }
        }

        if (distinctSubstantiveMatches == 0 && conceptOverlap == 0) {
            return 0.0;
        }

        double tokenRecall = totalTokenWeight > 0.0 ? (matchedTokenWeight / totalTokenWeight) : 0.0;
        double bigramRecall = 0.0;
        if (qTokens.size() >= 2) {
            int biMatched = 0;
            int biTotal = qTokens.size() - 1;
            for (int i = 0; i < biTotal; i++) {
                if (cBigrams.contains(qTokens.get(i) + "_" + qTokens.get(i + 1))) {
                    biMatched++;
                }
            }
            bigramRecall = (double) biMatched / biTotal;
        }
        double conceptSupport = qConcepts.isEmpty() ? 0.0 : Math.min(1.0, (double) conceptOverlap / qConcepts.size());
        double combined = qTokens.size() >= 2
                ? (0.62 * tokenRecall) + (0.24 * bigramRecall) + (0.14 * conceptSupport)
                : (0.78 * tokenRecall) + (0.22 * conceptSupport);
        return Math.max(0.0, Math.min(1.0, combined));
    }

    private static List<String> extractCoverageTokens(String normText) {
        List<String> out = new ArrayList<>();
        for (String tok : normText.split("\\s+")) {
            if (tok.length() >= 2 && !COVERAGE_STOP_WORDS.contains(tok)) {
                out.add(tok);
            }
        }
        return out;
    }

    public static double lexicalConceptSimilarity(String query, String candidate) {
        String normQ = normalizeVietnamese(query);
        String normC = normalizeVietnamese(candidate);
        if (normQ.isEmpty() || normC.isEmpty()) {
            return 0.0;
        }

        Map<String, Double> vecQ = buildWeightedFeatureVector(normQ);
        Map<String, Double> vecC = buildWeightedFeatureVector(normC);

        double featureCos = sparseCosineSimilarity(vecQ, vecC);
        double trigramScore = charTrigramCosine(normQ, normC);

        Set<String> qConcepts = extractConceptTags(normQ);
        Set<String> cConcepts = extractConceptTags(normC);
        double conceptBonus = 0.0;
        if (!qConcepts.isEmpty() && !cConcepts.isEmpty()) {
            int overlap = 0;
            for (String c : qConcepts) {
                if (cConcepts.contains(c)) overlap++;
            }
            if (overlap > 0) {
                conceptBonus = Math.min(0.24, 0.14 * overlap);
            }
        }

        double classic = (0.72 * featureCos) + (0.28 * trigramScore) + conceptBonus;
        double coverage = queryCoverageSimilarity(normQ, normC);
        if (coverage >= 0.35) {
            double coverageBlend = (0.52 * coverage) + (0.28 * featureCos) + (0.12 * trigramScore) + conceptBonus;
            return Math.max(0.0, Math.min(1.0, Math.max(classic, coverageBlend)));
        }
        return Math.max(0.0, Math.min(1.0, classic));
    }

    public static double hybridScore(
            String query,
            List<Double> queryVector,
            String candidateText,
            List<Double> candidateVector
    ) {
        double lexicalScore = lexicalConceptSimilarity(query, candidateText);
        if (queryVector != null && candidateVector != null
                && !queryVector.isEmpty()
                && queryVector.size() == candidateVector.size()) {
            double vecScore = cosineSimilarity(queryVector, candidateVector);
            double blended = (0.62 * vecScore) + (0.38 * lexicalScore);
            return Math.max(0.0, Math.min(1.0, blended));
        }
        return lexicalScore;
    }

    public static double applyTrustAndRecencyAdjustment(
            double baseScore,
            boolean isOfficialKb,
            int helpfulCount,
            int unhelpfulCount,
            int reuseCount,
            Instant updatedAt
    ) {
        if (baseScore < 0.22) {
            return Math.max(0.0, Math.min(1.0, baseScore));
        }
        double score = baseScore;
        if (isOfficialKb) {
            score += 0.03;
        }
        double feedbackDelta = (helpfulCount * 0.015) - (unhelpfulCount * 0.04);
        score += Math.max(-0.14, Math.min(0.08, feedbackDelta));

        if (updatedAt != null) {
            long daysOld = Math.max(0L, Duration.between(updatedAt, Instant.now()).toDays());
            if (daysOld <= 30) {
                score += 0.03;
            }
        }
        if (reuseCount > 0) {
            score += Math.min(0.03, reuseCount * 0.005);
        }
        return Math.max(0.0, Math.min(1.0, score));
    }

    private static Map<String, Double> buildWeightedFeatureVector(String normalizedText) {
        Map<String, Double> vec = new HashMap<>();
        String[] tokens = normalizedText.split("\\s+");
        List<String> contentTokens = new ArrayList<>();
        for (String tok : tokens) {
            if (tok.isEmpty()) continue;
            double weight = STOP_WORDS.contains(tok) ? 0.15 : 1.0;
            vec.merge("w:" + tok, weight, Double::sum);
            if (!STOP_WORDS.contains(tok)) {
                contentTokens.add(tok);
            }
        }
        for (int i = 0; i < tokens.length - 1; i++) {
            String bg = "b:" + tokens[i] + "_" + tokens[i + 1];
            boolean bothStop = STOP_WORDS.contains(tokens[i]) && STOP_WORDS.contains(tokens[i + 1]);
            vec.merge(bg, bothStop ? 0.25 : 1.35, Double::sum);
        }
        for (int i = 0; i < contentTokens.size() - 1; i++) {
            vec.merge("cb:" + contentTokens.get(i) + "_" + contentTokens.get(i + 1), 1.45, Double::sum);
        }
        for (String concept : extractConceptTags(normalizedText)) {
            vec.merge("t:" + concept, 2.2, Double::sum);
        }
        return vec;
    }

    private static double sparseCosineSimilarity(Map<String, Double> a, Map<String, Double> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (double v : a.values()) normA += v * v;
        for (double v : b.values()) normB += v * v;
        for (Map.Entry<String, Double> e : a.entrySet()) {
            Double bv = b.get(e.getKey());
            if (bv != null) {
                dot += e.getValue() * bv;
            }
        }
        if (normA <= 1e-12 || normB <= 1e-12) return 0.0;
        return Math.max(0.0, Math.min(1.0, dot / (Math.sqrt(normA) * Math.sqrt(normB))));
    }

    private static double charTrigramCosine(String a, String b) {
        String compactA = " " + a.replaceAll("\\s+", " ") + " ";
        String compactB = " " + b.replaceAll("\\s+", " ") + " ";
        if (compactA.length() < 3 || compactB.length() < 3) return 0.0;
        Map<String, Double> mapA = new HashMap<>();
        Map<String, Double> mapB = new HashMap<>();
        for (int i = 0; i <= compactA.length() - 3; i++) {
            mapA.merge(compactA.substring(i, i + 3), 1.0, Double::sum);
        }
        for (int i = 0; i <= compactB.length() - 3; i++) {
            mapB.merge(compactB.substring(i, i + 3), 1.0, Double::sum);
        }
        return sparseCosineSimilarity(mapA, mapB);
    }
}
