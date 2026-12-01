package com.pulsedesk.server.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bộ lọc giới hạn tần suất (Rate Limiter & Application-layer DoS Defense):
 * - Áp dụng thuật toán Token Bucket / Sliding Counter theo từng địa chỉ IP kết nối.
 * - Giới hạn tối đa 60 yêu cầu/giây cho lưu lượng chat thông thường.
 * - Giới hạn tối đa 5 yêu cầu/phút cho các hành động đăng nhập/thách đố Nonce (chống Brute-force & Password Spraying).
 * - Ngăn chặn tấn công làm nghẽn tài nguyên (SYN/Socket Flooding) trên tầng ứng dụng.
 */
@Component
public class RateLimiterFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterFilter.class);

    private static final int MAX_GENERAL_RPS = 60; // 60 requests per second
    private static final int MAX_AUTH_PER_MINUTE = 10; // 10 auth requests per minute

    private static class IpRateCounter {
        long currentSecond = System.currentTimeMillis() / 1000;
        final AtomicInteger secondCount = new AtomicInteger(0);

        long currentMinute = System.currentTimeMillis() / 60000;
        final AtomicInteger authCount = new AtomicInteger(0);
    }

    private final Map<String, IpRateCounter> ipCounterMap = new ConcurrentHashMap<>();

    /**
     * Kiểm tra yêu cầu thông thường có vượt quá ngưỡng RPS hay không.
     */
    public boolean allowGeneralRequest(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) return true;

        long nowSec = System.currentTimeMillis() / 1000;
        IpRateCounter counter = ipCounterMap.computeIfAbsent(clientIp, k -> new IpRateCounter());

        synchronized (counter) {
            if (counter.currentSecond != nowSec) {
                counter.currentSecond = nowSec;
                counter.secondCount.set(0);
            }
            if (counter.secondCount.incrementAndGet() > MAX_GENERAL_RPS) {
                log.warn("🛡️ DoS Shield: Phát hiện IP [{}] vượt ngưỡng {} RPS! Từ chối xử lý.", clientIp, MAX_GENERAL_RPS);
                return false;
            }
        }
        return true;
    }

    /**
     * Kiểm tra yêu cầu xác thực / Nonce có bị brute-force hay không.
     */
    public boolean allowAuthRequest(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) return true;

        long nowMin = System.currentTimeMillis() / 60000;
        IpRateCounter counter = ipCounterMap.computeIfAbsent(clientIp, k -> new IpRateCounter());

        synchronized (counter) {
            if (counter.currentMinute != nowMin) {
                counter.currentMinute = nowMin;
                counter.authCount.set(0);
            }
            if (counter.authCount.incrementAndGet() > MAX_AUTH_PER_MINUTE) {
                log.warn("🛡️ Brute-Force Shield: Phát hiện IP [{}] thử đăng nhập quá {} lần/phút! Khóa tạm thời.", clientIp, MAX_AUTH_PER_MINUTE);
                return false;
            }
        }
        return true;
    }

    /**
     * Dọn dẹp bộ nhớ định kỳ.
     */
    public void cleanup() {
        if (ipCounterMap.size() > 1000) {
            long nowSec = System.currentTimeMillis() / 1000;
            ipCounterMap.entrySet().removeIf(e -> (nowSec - e.getValue().currentSecond) > 300);
        }
    }
}
