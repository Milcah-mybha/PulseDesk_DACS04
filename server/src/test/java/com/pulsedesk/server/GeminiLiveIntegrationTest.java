package com.pulsedesk.server;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.model.KnowledgeBaseDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class GeminiLiveIntegrationTest {

    @Autowired
    private GeminiAiService geminiAiService;

    @Test
    @DisplayName("Kiểm tra Google Gemini Flash RAG phản hồi tiếng Việt trực tiếp")
    void testGeminiRagLive() throws Exception {
        assertTrue(geminiAiService.isConfigured(), "Gemini API Key phải được cấu hình!");

        KnowledgeBaseDocument sampleDoc = new KnowledgeBaseDocument();
        sampleDoc.setTitle("Chính sách hoàn tiền PulseDesk");
        sampleDoc.setCategory("Chính sách");
        sampleDoc.setContent("Khách hàng được quyền yêu cầu hoàn tiền 100% trong vòng 14 ngày kể từ khi thanh toán gói dịch vụ nếu phát hiện lỗi phần mềm không thể khắc phục.");

        String question = "Tôi mua gói dịch vụ được 5 ngày nhưng muốn hủy thì có được hoàn tiền không?";
        String answer = geminiAiService.generateRagResponseAsync(question, List.of(sampleDoc)).get();

        assertNotNull(answer);
        assertFalse(answer.isBlank());
        System.out.println("=================================================================");
        System.out.println("🤖 GOOGLE GEMINI FLASH RAG PHẢN HỒI:");
        System.out.println(answer);
        System.out.println("=================================================================");
    }

    @Test
    @DisplayName("Kiểm tra Google Gemini Embedding sinh Vector thành công")
    void testGeminiEmbeddingLive() throws Exception {
        String sampleText = "Hệ thống chăm sóc khách hàng PulseDesk AI";
        List<Double> vector = geminiAiService.generateEmbeddingAsync(sampleText).get();

        assertNotNull(vector);
        assertFalse(vector.isEmpty(), "Vector embedding không được rỗng!");
        System.out.println("✅ Gemini Embedding sinh vector thành công: " + vector.size() + " chiều.");
    }
}
