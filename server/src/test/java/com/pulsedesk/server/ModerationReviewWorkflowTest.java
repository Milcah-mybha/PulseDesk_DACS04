package com.pulsedesk.server;

import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.ModerationReviewDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ModerationReviewRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModerationReviewWorkflowTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsAndDecidesModerationReviewsAndEnforcesRbac() {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("mod_test.db").toString());
        ModerationReviewRepository repo = new ModerationReviewRepository(db);

        ModerationReviewDocument doc = repo.save(new ModerationReviewDocument(
                "msg_1", "support_c1", "cust@gmail.com",
                "Câu cần kiểm tra xác suất", "OFFENSIVE_SUSPECTED", 0.78, "ML_PYTHON_TFIDF"
        ));
        assertNotNull(doc.getId());
        assertEquals(1L, repo.countPending());

        PulseDeskApiController controller = new PulseDeskApiController(null, null, null, null, null, null, null);
        controller.setModerationReviewRepository(repo);
        controller.setMlClassifierClient(new MlClassifierClient(false, "http://127.0.0.1:59999", 200));

        String custToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("c1", "cust@gmail.com", "user_c1", "Khách", UserRole.CUSTOMER).token();
        String staffToken = "Bearer " + controller.getApiSessionManager()
                .issueSession("s1", "staff@pulsedesk.vn", "staff_1", "Tư vấn viên", UserRole.STAFF).token();

        // Customer blocked from moderation endpoints
        assertEquals(HttpStatus.FORBIDDEN, controller.listModerationReviews(custToken, "PENDING", 50).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.decideModerationReview(custToken, doc.getId(), Map.of("decision", "CONFIRM")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.analyzeModerationText(custToken, Map.of("text", "test")).getStatusCode());

        // Staff lists pending review and sees probabilistic disclaimer
        var listRes = controller.listModerationReviews(staffToken, "PENDING", 50);
        assertEquals(HttpStatus.OK, listRes.getStatusCode());
        assertEquals(1L, listRes.getBody().get("pendingCount"));
        assertTrue(String.valueOf(listRes.getBody().get("disclaimer")).contains("xác suất"));

        // Staff dismisses as false positive
        var dismissRes = controller.decideModerationReview(staffToken, doc.getId(), Map.of("decision", "DISMISS"));
        assertEquals(HttpStatus.OK, dismissRes.getStatusCode());
        assertEquals(0L, dismissRes.getBody().get("pendingCount"));
        assertEquals(ModerationReviewDocument.STATUS_DISMISSED, repo.findById(doc.getId()).orElseThrow().getReviewStatus());
        assertEquals("Tư vấn viên", repo.findById(doc.getId()).orElseThrow().getReviewedBy());

        // Offline ML fallback on /analyze still works gracefully
        var analyzeRes = controller.analyzeModerationText(staffToken, Map.of("text", "Bạn làm ăn ngu dốt quá"));
        assertEquals(HttpStatus.OK, analyzeRes.getStatusCode());
        assertEquals(Boolean.TRUE, analyzeRes.getBody().get("ruleBlocked"));
        assertEquals(Boolean.FALSE, analyzeRes.getBody().get("mlAvailable"));
    }

    @Test
    void mlClassifierClientParsesPredictToxicAndFallsBackWhenDown() throws Exception {
        HttpServer mockMl = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = mockMl.getAddress().getPort();
        mockMl.createContext("/predict-toxic", exchange -> {
            byte[] body = """
                    {"isToxic":true,"confidence":0.84,"toxicProbability":0.84,"label":"OFFENSIVE","reason":"Dự đoán xúc phạm","disclaimer":"Chỉ là dự đoán xác suất."}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        mockMl.start();
        try {
            MlClassifierClient client = new MlClassifierClient(true, "http://127.0.0.1:" + port, 1000);
            var predOpt = client.predictToxic("Nội dung xúc phạm");
            assertTrue(predOpt.isPresent());
            assertTrue(predOpt.get().isToxic());
            assertEquals("OFFENSIVE", predOpt.get().label());
            assertEquals(0.84, predOpt.get().toxicProbability(), 0.001);
            assertEquals("ML_PYTHON_TFIDF", predOpt.get().source());
        } finally {
            mockMl.stop(0);
        }

        MlClassifierClient offlineClient = new MlClassifierClient(true, "http://127.0.0.1:59998", 250);
        assertTrue(offlineClient.predictToxic("Xin chào").isEmpty());
    }
}
