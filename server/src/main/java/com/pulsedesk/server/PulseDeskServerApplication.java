package com.pulsedesk.server;

import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.security.SpamDetectionService;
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
        boolean packaged = "true".equalsIgnoreCase(System.getProperty("pulsedesk.packaged"));
        if (packaged) {
            java.util.List<String> args = new java.util.ArrayList<>();
            args.add("--pulsedesk.discovery.enabled=false");
            String home = System.getProperty("user.home", ".");
            java.io.File appDir = new java.io.File(home, ".pulsedesk");
            if (isBlank(System.getenv("SQLITE_DB_PATH"))) {
                args.add("--pulsedesk.sqlite.path=" + new java.io.File(appDir, "pulsedesk_server.db").getAbsolutePath());
            }
            if (isBlank(System.getenv("FILE_STORAGE_DIR"))) {
                args.add("--pulsedesk.file-server.storage-dir=" + new java.io.File(appDir, "storage").getAbsolutePath());
            }
            startEmbedded(args.toArray(String[]::new));
            return;
        }
        startEmbedded("--pulsedesk.discovery.enabled=false");
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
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
    public CommandLineRunner initDatabase(
            DatabaseService databaseService,
            ConversationRepository conversationRepository,
            SpamDetectionService spamDetectionService) {
        return args -> {
            databaseService.seedInitialDataIfEmptyAsync();
            try {
                spamDetectionService.hydrateFromUserSpamRows(conversationRepository.findAllUserSpams());
            } catch (Exception ignored) {
                // Fallback nếu SQLite chưa sẵn sàng
            }
        };
    }
}
