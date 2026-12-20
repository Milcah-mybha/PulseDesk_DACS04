package com.pulsedesk.server.security;

import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ApiRateLimitServletFilterTest {

    @Test
    void addsSecurityHeadersAndSkipsNonApiPaths() throws Exception {
        RateLimiterFilter limiter = new RateLimiterFilter();
        ApiRateLimitServletFilter filter = new ApiRateLimitServletFilter(limiter);

        MockHttpServletRequest nonApi = new MockHttpServletRequest("GET", "/index.html");
        assertTrue(filter.shouldNotFilter(nonApi));

        MockHttpServletRequest apiReq = new MockHttpServletRequest("GET", "/api/health/server");
        apiReq.addHeader("X-Request-Id", "req-test-123");
        MockHttpServletResponse apiResp = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(apiReq, apiResp, chain);

        assertEquals(200, apiResp.getStatus());
        assertEquals("nosniff", apiResp.getHeader("X-Content-Type-Options"));
        assertEquals("DENY", apiResp.getHeader("X-Frame-Options"));
        assertEquals("ApiRateLimitServletFilter", apiResp.getHeader("X-PulseDesk-Filter"));
        assertEquals("req-test-123", apiResp.getHeader("X-Request-Id"));
        assertEquals(1L, filter.getTotalRequests());
        assertEquals(0L, filter.getBlockedRequests());
    }

    @Test
    void enforcesAuthRateLimitPerClientIpAndReturns429() throws Exception {
        RateLimiterFilter limiter = new RateLimiterFilter();
        ApiRateLimitServletFilter filter = new ApiRateLimitServletFilter(limiter);

        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
            req.setRemoteAddr("10.10.0.5");
            MockHttpServletResponse resp = new MockHttpServletResponse();
            filter.doFilter(req, resp, new MockFilterChain());
            assertEquals(200, resp.getStatus(), "Request " + (i + 1) + " should pass");
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/auth/login");
        blockedReq.setRemoteAddr("10.10.0.5");
        MockHttpServletResponse blockedResp = new MockHttpServletResponse();
        filter.doFilter(blockedReq, blockedResp, new MockFilterChain());

        assertEquals(429, blockedResp.getStatus());
        assertEquals("60", blockedResp.getHeader("Retry-After"));
        assertTrue(blockedResp.getContentAsString().contains("RATE_LIMIT_EXCEEDED"));
        assertEquals(1L, filter.getBlockedRequests());

        // Different IP via X-Forwarded-For should still be allowed
        MockHttpServletRequest otherIpReq = new MockHttpServletRequest("POST", "/api/auth/register");
        otherIpReq.setRemoteAddr("10.10.0.5");
        otherIpReq.addHeader("X-Forwarded-For", "192.168.1.99, 10.10.0.1");
        MockHttpServletResponse otherIpResp = new MockHttpServletResponse();
        filter.doFilter(otherIpReq, otherIpResp, new MockFilterChain());
        assertEquals(200, otherIpResp.getStatus());
    }

    @Test
    void enforcesGeneralApiRateLimitWhileBypassingHealthChecks() throws Exception {
        RateLimiterFilter limiter = new RateLimiterFilter();
        ApiRateLimitServletFilter filter = new ApiRateLimitServletFilter(limiter);

        for (int i = 0; i < 60; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/conversations");
            req.setRemoteAddr("172.16.0.22");
            MockHttpServletResponse resp = new MockHttpServletResponse();
            filter.doFilter(req, resp, new MockFilterChain());
            assertEquals(200, resp.getStatus());
        }

        MockHttpServletRequest overLimit = new MockHttpServletRequest("GET", "/api/conversations");
        overLimit.setRemoteAddr("172.16.0.22");
        MockHttpServletResponse overResp = new MockHttpServletResponse();
        filter.doFilter(overLimit, overResp, new MockFilterChain());
        assertEquals(429, overResp.getStatus());
        assertEquals("1", overResp.getHeader("Retry-After"));
        assertTrue(overResp.getContentAsString().contains("RATE_LIMIT_EXCEEDED"));

        // Health endpoint and OPTIONS bypass throttling
        MockHttpServletRequest healthReq = new MockHttpServletRequest("GET", "/api/health/server");
        healthReq.setRemoteAddr("172.16.0.22");
        MockHttpServletResponse healthResp = new MockHttpServletResponse();
        filter.doFilter(healthReq, healthResp, new MockFilterChain());
        assertEquals(200, healthResp.getStatus());

        MockHttpServletRequest optionsReq = new MockHttpServletRequest("OPTIONS", "/api/conversations");
        optionsReq.setRemoteAddr("172.16.0.22");
        MockHttpServletResponse optionsResp = new MockHttpServletResponse();
        filter.doFilter(optionsReq, optionsResp, new MockFilterChain());
        assertEquals(200, optionsResp.getStatus());
    }

    @Test
    void integratesWithMockMvcAndReportsCountsOnHealthEndpoint() throws Exception {
        DatabaseService db = mock(DatabaseService.class);
        whenHealthDefaults(db);
        PulseDeskApiController controller = new PulseDeskApiController(
                db,
                mock(ConversationRepository.class),
                mock(MessageRepository.class),
                mock(KnowledgeBaseRepository.class),
                mock(SecureAiRagEngine.class),
                new SupportShiftAndLockService(),
                mock(PulseTcpSocketServer.class)
        );
        ApiRateLimitServletFilter filter = new ApiRateLimitServletFilter(new RateLimiterFilter());
        controller.setApiRateLimitServletFilter(filter);

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).addFilters(filter).build();
        mockMvc.perform(get("/api/health/server"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-PulseDesk-Filter", "ApiRateLimitServletFilter"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.httpFilterTotalRequests").value(1))
                .andExpect(jsonPath("$.httpFilterBlockedRequests").value(0));
    }

    private static void whenHealthDefaults(DatabaseService db) {
        org.mockito.Mockito.when(db.getCachedMongoHealth())
                .thenReturn(new DatabaseService.MongoHealthSnapshot(true, 1L, "test.db", "OK", System.currentTimeMillis()));
    }
}
