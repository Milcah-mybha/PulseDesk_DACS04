package com.pulsedesk.server.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Servlet Filter bảo vệ tầng HTTP REST API (/api/**):
 * - Gắn các header bảo mật chuẩn và X-Request-Id cho mọi phản hồi /api/**.
 * - Giới hạn tần suất truy cập theo IP (chống Brute-force đăng nhập/đăng ký & HTTP flood).
 * - Tái sử dụng cùng bộ đếm RateLimiterFilter với tiền tố khóa riêng cho HTTP.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiRateLimitServletFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiRateLimitServletFilter.class);
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private static final String AUTH_RATE_LIMIT_BODY =
            "{\"status\":\"FAILED\",\"code\":\"RATE_LIMIT_EXCEEDED\",\"error\":\"Thao tác xác thực quá thường xuyên, vui lòng đợi 1 phút!\"}";
    private static final String GENERAL_RATE_LIMIT_BODY =
            "{\"status\":\"FAILED\",\"code\":\"RATE_LIMIT_EXCEEDED\",\"error\":\"Yêu cầu vượt quá ngưỡng tần suất an toàn, vui lòng thử lại sau.\"}";

    private final RateLimiterFilter rateLimiterFilter;

    @Value("${pulsedesk.security.http-rate-limit.enabled:true}")
    private boolean enabled = true;

    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong blockedRequests = new AtomicLong(0);

    public ApiRateLimitServletFilter(RateLimiterFilter rateLimiterFilter) {
        this.rateLimiterFilter = rateLimiterFilter;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getTotalRequests() {
        return totalRequests.get();
    }

    public long getBlockedRequests() {
        return blockedRequests.get();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = resolveRequestPath(request);
        return !path.startsWith("/api/");
    }

    // Kiểm soát tần suất gọi REST API theo IP (chống brute-force đăng nhập và spam yêu cầu HTTP)
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        totalRequests.incrementAndGet();

        String requestId = resolveRequestId(request.getHeader("X-Request-Id"));
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("X-PulseDesk-Filter", "ApiRateLimitServletFilter");
        response.setHeader("X-Request-Id", requestId);

        String path = resolveRequestPath(request);
        String method = request.getMethod() != null ? request.getMethod().toUpperCase() : "GET";

        if (!enabled || "OPTIONS".equals(method) || path.startsWith("/api/health")) {
            filterChain.doFilter(request, response);
            return;
        }

        String clientIp = resolveClientIp(request);
        boolean isAuthEndpoint = "POST".equals(method)
                && ("/api/auth/login".equals(path) || "/api/auth/register".equals(path));

        if (isAuthEndpoint) {
            if (!rateLimiterFilter.allowAuthRequest("http-auth:" + clientIp)) {
                blockedRequests.incrementAndGet();
                log.warn("🛡️ HTTP Brute-Force Shield [{}]: chặn {} {} từ IP {}", requestId, method, path, clientIp);
                writeRateLimitResponse(response, 60, AUTH_RATE_LIMIT_BODY);
                return;
            }
        } else if (!rateLimiterFilter.allowGeneralRequest("http:" + clientIp)) {
            blockedRequests.incrementAndGet();
            log.warn("🛡️ HTTP DoS Shield [{}]: chặn {} {} từ IP {}", requestId, method, path, clientIp);
            writeRateLimitResponse(response, 1, GENERAL_RATE_LIMIT_BODY);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private static void writeRateLimitResponse(HttpServletResponse response, int retryAfterSec, String jsonBody) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(retryAfterSec));
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(jsonBody);
        response.getWriter().flush();
    }

    private static String resolveRequestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri != null && !uri.isBlank()) {
            String ctx = request.getContextPath();
            if (ctx != null && !ctx.isEmpty() && uri.startsWith(ctx)) {
                return uri.substring(ctx.length());
            }
            return uri;
        }
        String servletPath = request.getServletPath();
        return servletPath != null ? servletPath : "";
    }

    private static String resolveRequestId(String incoming) {
        if (incoming != null) {
            String trimmed = incoming.trim();
            if (!trimmed.isEmpty() && SAFE_REQUEST_ID.matcher(trimmed).matches()) {
                return trimmed;
            }
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String first = xff.split(",", 2)[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        String remote = request.getRemoteAddr();
        return (remote == null || remote.isBlank()) ? "unknown" : remote.trim();
    }
}
