package com.pulsedesk.server;

import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.SpamDetectionService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class MlClassifierClientTest {

    @Test
    void callsLiveMlServiceAndIntegratesWithSpamDetection() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();

        server.createContext("/health", exchange -> {
            byte[] resp = "{\"status\":\"UP\",\"model\":\"TF-IDF + LogisticRegression\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.createContext("/predict-spam", exchange -> {
            byte[] resp = "{\"isSpam\":true,\"confidence\":0.92,\"reason\":\"TF-IDF spam\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.createContext("/classify-topic", exchange -> {
            byte[] resp = "{\"topic\":\"Hóa đơn VAT\",\"confidence\":0.88}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();

        try {
            MlClassifierClient client = new MlClassifierClient(true, "http://127.0.0.1:" + port, 1500);
            assertTrue(client.isHealthy());

            var spamOpt = client.predictSpam("Chuong trinh nhan loc uu dai dac biet");
            assertTrue(spamOpt.isPresent());
            assertTrue(spamOpt.get().isSpam());
            assertEquals("ML_PYTHON", spamOpt.get().source());
            assertEquals(0.92, spamOpt.get().confidence(), 0.001);

            SpamDetectionService spamService = new SpamDetectionService();
            spamService.setMlClassifierClient(client);
            var check = spamService.evaluateIncomingMessage(
                    "support_ml_test",
                    "cust_01",
                    UserRole.CUSTOMER,
                    "Co hoi kiem tien dac biet danh rieng cho ban"
            );
            assertTrue(check.blocked());
            assertTrue(check.newlyMovedToSpam());
            assertTrue(check.reason().startsWith("ML TF-IDF phát hiện tin rác"));

            var topic = client.classifyTopicWithFallback("Em can ho tro hoa don dien tu");
            assertEquals("Hóa đơn VAT", topic.topic());
            assertEquals("ML_PYTHON", topic.source());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fallsBackSafelyWhenMlServiceIsOffline() {
        MlClassifierClient offline = new MlClassifierClient(true, "http://127.0.0.1:1", 400);
        assertFalse(offline.isHealthy());
        assertTrue(offline.predictSpam("Xin chào shop, em cần hỏi sản phẩm").isEmpty());

        SpamDetectionService spamService = new SpamDetectionService();
        spamService.setMlClassifierClient(offline);
        var clean = spamService.evaluateIncomingMessage(
                "support_offline",
                "cust_02",
                UserRole.CUSTOMER,
                "Cho em hỏi giờ mở cửa của shop ạ"
        );
        assertFalse(clean.blocked());

        var inv = offline.classifyTopicWithFallback("Nhờ xuất hóa đơn VAT theo MST công ty");
        assertEquals(MlClassifierClient.TOPIC_INVOICE, inv.topic());
        assertEquals("JAVA_FALLBACK", inv.source());

        var war = offline.classifyTopicWithFallback("Laptop bị hỏng màn hình cần bảo hành");
        assertEquals(MlClassifierClient.TOPIC_WARRANTY, war.topic());
        assertEquals("JAVA_FALLBACK", war.source());

        var ship = offline.classifyTopicWithFallback("Mã vận đơn giao hàng chậm quá");
        assertEquals(MlClassifierClient.TOPIC_SHIPPING, ship.topic());
        assertEquals("JAVA_FALLBACK", ship.source());

        var comp = offline.classifyTopicWithFallback("Tôi rất bức xúc và muốn khiếu nại");
        assertEquals(MlClassifierClient.TOPIC_COMPLAINT, comp.topic());
        assertEquals("JAVA_FALLBACK", comp.source());

        var gen = offline.classifyTopicWithFallback("Cảm ơn shop nhiều ạ");
        assertEquals(MlClassifierClient.TOPIC_GENERAL, gen.topic());
        assertEquals("JAVA_FALLBACK", gen.source());
    }
}
