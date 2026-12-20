package com.pulsedesk.server;

import com.pulsedesk.server.service.DatabaseService;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class PulseDeskServerApplication {

    private static volatile ConfigurableApplicationContext embeddedContext;

    public static void main(String[] args) {
        startEmbedded(args);
    }

    /**
     * Khởi chạy (hoặc tái sử dụng nếu đang hoạt động) Spring Boot Backend Server ở chế độ nhúng
     * để Desktop App có thể quản lý vòng đời đóng/mở an toàn.
     */
    public static synchronized ConfigurableApplicationContext startEmbedded(String... args) {
        if (embeddedContext != null && embeddedContext.isActive()) {
            return embeddedContext;
        }
        String[] safeArgs = args != null ? args : new String[0];
        embeddedContext = SpringApplication.run(PulseDeskServerApplication.class, safeArgs);
        return embeddedContext;
    }

    public static void ensureEmbeddedStarted() {
        startEmbedded("--pulsedesk.discovery.enabled=false");
    }

    public static synchronized void stopEmbedded() {
        ConfigurableApplicationContext ctx = embeddedContext;
        embeddedContext = null;
        if (ctx != null && ctx.isActive()) {
            try {
                ctx.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean isEmbeddedRunning() {
        ConfigurableApplicationContext ctx = embeddedContext;
        return ctx != null && ctx.isActive();
    }

    @Bean
    public CommandLineRunner initDatabase(DatabaseService databaseService) {
        return args -> databaseService.seedInitialDataIfEmptyAsync();
    }
}
