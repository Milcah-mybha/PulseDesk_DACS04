package com.pulsedesk.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Client HTTP nội bộ gọi sang microservice Python (TF-IDF + Logistic Regression).
 * Mặc định gọi http://127.0.0.1:5001 với timeout ngắn (1.5s) và tự fallback an toàn
 * về bộ luật Java khi dịch vụ Python chưa bật hoặc gặp sự cố mạng.
 */
@Service
public class MlClassifierClient {

    private static final Logger log = LoggerFactory.getLogger(MlClassifierClient.class);
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final long HEALTH_CACHE_MS = 5_000L;

    public static final String TOPIC_INVOICE = "Hóa đơn VAT";
    public static final String TOPIC_WARRANTY = "Bảo hành & Kỹ thuật";
    public static final String TOPIC_SHIPPING = "Giao nhận";
    public static final String TOPIC_COMPLAINT = "Khiếu nại";
    public static final String TOPIC_GENERAL = "Tư vấn chung";

    public record SpamPrediction(boolean isSpam, double confidence, String reason, String source) {}
    public record TopicPrediction(String topic, double confidence, String source) {}
    public record ToxicPrediction(
            boolean isToxic,
            double confidence,
            double toxicProbability,
            String label,
            String reason,
            String disclaimer,
            String source
    ) {}

    private final boolean enabled;
    private final String baseUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile long lastHealthCheckMs = 0L;
    private volatile boolean lastHealthStatus = false;

    @Autowired
    public MlClassifierClient(
            @Value("${pulsedesk.ml-service.enabled:true}") boolean enabled,
            @Value("${pulsedesk.ml-service.url:http://127.0.0.1:5001}") String baseUrl,
            @Value("${pulsedesk.ml-service.timeout-ms:1500}") long timeoutMs
    ) {
        this.enabled = enabled;
        String trimmed = baseUrl == null ? "" : baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        this.baseUrl = trimmed;
        this.timeoutMs = Math.max(200L, timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(this.timeoutMs, 1000L)))
                .build();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public boolean isHealthy() {
        if (!enabled || baseUrl.isBlank()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastHealthCheckMs < HEALTH_CACHE_MS) {
            return lastHealthStatus;
        }
        boolean healthy = false;
        try {
            long healthTimeout = Math.min(timeoutMs, 500L);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/health"))
                    .timeout(Duration.ofMillis(healthTimeout))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 200 && response.body() != null) {
                JsonNode root = objectMapper.readTree(response.body());
                healthy = "UP".equalsIgnoreCase(root.path("status").asText(""));
            }
        } catch (Exception ignored) {
            healthy = false;
        }
        lastHealthStatus = healthy;
        lastHealthCheckMs = now;
        return healthy;
    }

    public Optional<SpamPrediction> predictSpam(String text) {
        if (!enabled || baseUrl.isBlank() || text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = postText("/predict-spam", text);
            if (root == null) {
                return Optional.empty();
            }
            boolean isSpam = root.path("isSpam").asBoolean(false);
            double confidence = root.path("confidence").asDouble(0.0);
            String reason = root.path("reason").asText("");
            return Optional.of(new SpamPrediction(isSpam, confidence, reason, "ML_PYTHON"));
        } catch (Exception ex) {
            log.debug("ML service /predict-spam không khả dụng, fallback luật Java: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public Optional<ToxicPrediction> predictToxic(String text) {
        if (!enabled || baseUrl.isBlank() || text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = postText("/predict-toxic", text);
            if (root == null) {
                return Optional.empty();
            }
            boolean isToxic = root.path("isToxic").asBoolean(false);
            double confidence = root.path("confidence").asDouble(0.0);
            double toxicProb = root.path("toxicProbability").asDouble(isToxic ? confidence : (1.0 - confidence));
            String label = root.path("label").asText(isToxic ? "OFFENSIVE" : "CLEAN");
            String reason = root.path("reason").asText("");
            String disclaimer = root.path("disclaimer").asText(
                    "Kết quả dự đoán xác suất từ mô hình TF-IDF + LogisticRegression, cần kiểm duyệt viên xác nhận.");
            return Optional.of(new ToxicPrediction(isToxic, confidence, toxicProb, label, reason, disclaimer, "ML_PYTHON_TFIDF"));
        } catch (Exception ex) {
            log.debug("ML service /predict-toxic không khả dụng, bỏ qua cảnh báo xác suất ML: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public Optional<TopicPrediction> classifyTopic(String text) {
        if (!enabled || baseUrl.isBlank() || text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = postText("/classify-topic", text);
            if (root == null) {
                return Optional.empty();
            }
            String topic = root.path("topic").asText("").trim();
            if (topic.isBlank()) {
                return Optional.empty();
            }
            double confidence = root.path("confidence").asDouble(0.0);
            return Optional.of(new TopicPrediction(topic, confidence, "ML_PYTHON"));
        } catch (Exception ex) {
            log.debug("ML service /classify-topic không khả dụng, fallback luật Java: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public TopicPrediction classifyTopicWithFallback(String text) {
        Optional<TopicPrediction> mlResult = classifyTopic(text);
        if (mlResult.isPresent()) {
            return mlResult.get();
        }
        return classifyTopicRuleFallback(text);
    }

    public static TopicPrediction classifyTopicRuleFallback(String text) {
        String norm = normalize(text);
        if (containsAny(norm, "hoa don", "vat", "ma so thue", "mst", "bien lai", "chung tu", "xuat hd", "thanh toan")) {
            return new TopicPrediction(TOPIC_INVOICE, 0.72, "JAVA_FALLBACK");
        }
        if (containsAny(norm, "bao hanh", "sua chua", "loi ky thuat", "khong len nguon", "hong", "pin", "man hinh", "doi tra loi", "firmware")) {
            return new TopicPrediction(TOPIC_WARRANTY, 0.72, "JAVA_FALLBACK");
        }
        if (containsAny(norm, "giao hang", "van chuyen", "shipper", "ma van don", "giao cham", "chua nhan duoc", "nhan hang", "dia chi giao")) {
            return new TopicPrediction(TOPIC_SHIPPING, 0.72, "JAVA_FALLBACK");
        }
        if (containsAny(norm, "khieu nai", "buc xuc", "thai do", "qua te", "hoan tien", "den bu", "lua dao", "that vong", "bao cao quan ly")) {
            return new TopicPrediction(TOPIC_COMPLAINT, 0.70, "JAVA_FALLBACK");
        }
        return new TopicPrediction(TOPIC_GENERAL, 0.55, "JAVA_FALLBACK");
    }

    private JsonNode postText(String route, String text) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("text", text));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + route))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200 || response.body() == null || response.body().isBlank()) {
            return null;
        }
        lastHealthStatus = true;
        lastHealthCheckMs = System.currentTimeMillis();
        return objectMapper.readTree(response.body());
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replace('đ', 'd')
                .replace('Đ', 'd');
        return COMBINING_MARKS.matcher(decomposed).replaceAll("")
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }
}
