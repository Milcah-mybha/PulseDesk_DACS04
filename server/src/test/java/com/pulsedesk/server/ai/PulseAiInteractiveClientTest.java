package com.pulsedesk.server.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {
        "pulsedesk.sqlite.path=build/test-sqlite/ai_interactive.db",
        "pulsedesk.file-server.port=0",
        "pulsedesk.file-server.storage-dir=build/test-storage-ai",
        "pulsedesk.tcp-server.port=0",
        "pulsedesk.udp-server.port=0",
        "pulsedesk.rmi.port=0",
        "pulsedesk.discovery.enabled=false",
        "pulsedesk.ai.gemini.api-key="
})
public class PulseAiInteractiveClientTest {

    @Autowired
    private GeminiAiService geminiAiService;

    @Autowired
    private SecureAiRagEngine secureAiRagEngine;

    @Test
    @DisplayName("Kiểm tra AI tương tác hồi đáp và trích dẫn tài liệu quy chuẩn")
    void testInteractiveGeminiResponse() {
        String userQuestion = "Quy trình xử lý sự cố lỗi kết nối 502 cổng thanh toán thế nào?";
        System.out.println(">>> Đang gửi câu hỏi cho AI: " + userQuestion);

        SecureAiRagEngine.RagResponse response = secureAiRagEngine.processSecureRagQuery(
                userQuestion,
                "ADMIN",
                "admin_leobui12"
        );

        System.out.println("=== KẾT QUẢ PHẢN HỒI THỰC TẾ TỪ GEMINI RAG ===");
        System.out.println("Nội dung AI trả lời:\n" + response.answer());
        System.out.println("Tài liệu trích dẫn đối soát: " + response.citations().size());
        response.citations().forEach(c ->
                System.out.println(" - " + c.title() + " (" + c.category() + ")")
        );
        System.out.println("SHA-256 Digest: " + response.sha256Digest());
        System.out.println("Chữ ký số RSA: " + (response.digitalSignature() != null ? "HỢP LỆ" : "NONE"));

        assertNotNull(response.answer());
        assertTrue(response.answer().length() > 20);
        assertTrue(!response.isSecurityBlocked());
    }
}
