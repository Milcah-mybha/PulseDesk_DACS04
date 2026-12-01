package com.pulsedesk.server.config;

import com.pulsedesk.server.service.DatabaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.convert.DbRefResolver;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.DefaultMongoTypeMapper;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.concurrent.TimeUnit;

/**
 * Cấu hình kết nối cơ sở dữ liệu MongoDB và kiểm tra sức khỏe hệ thống (Health Check)
 * khi khởi động ứng dụng PulseDesk Server.
 */
@Configuration
public class MongoConnectionConfig {

    private static final Logger log = LoggerFactory.getLogger(MongoConnectionConfig.class);

    @Value("${pulsedesk.mongodb.min-pool-size:10}")
    private int minPoolSize;

    @Value("${pulsedesk.mongodb.max-pool-size:100}")
    private int maxPoolSize;

    @Value("${pulsedesk.mongodb.max-wait-time-ms:2000}")
    private long maxWaitTimeMs;

    @Value("${pulsedesk.mongodb.connect-timeout-ms:3000}")
    private long connectTimeoutMs;

    @Value("${pulsedesk.mongodb.socket-timeout-ms:5000}")
    private long socketTimeoutMs;

    @Value("${pulsedesk.mongodb.server-selection-timeout-ms:3000}")
    private long serverSelectionTimeoutMs;

    /**
     * Tùy chỉnh Connection Pool & Timeout cho MongoDB Driver,
     * đảm bảo luồng TCP Socket Server không bị nghẽn (connection starvation).
     */
    @Bean
    public MongoClientSettingsBuilderCustomizer mongoClientSettingsCustomizer() {
        return builder -> {
            builder.applyToConnectionPoolSettings(pool ->
                    pool.minSize(minPoolSize)
                        .maxSize(maxPoolSize)
                        .maxWaitTime(maxWaitTimeMs, TimeUnit.MILLISECONDS)
            );
            builder.applyToSocketSettings(socket ->
                    socket.connectTimeout((int) connectTimeoutMs, TimeUnit.MILLISECONDS)
                          .readTimeout((int) socketTimeoutMs, TimeUnit.MILLISECONDS)
            );
            builder.applyToClusterSettings(cluster ->
                    cluster.serverSelectionTimeout(serverSelectionTimeoutMs, TimeUnit.MILLISECONDS)
            );
            log.info("MongoDB Connection Pool configured: minSize={}, maxSize={}, maxWaitMs={}",
                    minPoolSize, maxPoolSize, maxWaitTimeMs);
        };
    }

    /**
     * Loại bỏ trường '_class' tự sinh của Spring Data MongoDB để tối ưu dung lượng lưu trữ
     * và tương thích dữ liệu JSON thuần khi tích hợp với các hệ thống AI/RAG bên ngoài.
     */
    @Bean
    public MappingMongoConverter mappingMongoConverter(
            MongoDatabaseFactory databaseFactory,
            MongoMappingContext mappingContext) {
        DbRefResolver dbRefResolver = new DefaultDbRefResolver(databaseFactory);
        MappingMongoConverter converter = new MappingMongoConverter(dbRefResolver, mappingContext);
        converter.setTypeMapper(new DefaultMongoTypeMapper(null));
        return converter;
    }

    /**
     * PasswordEncoder chuẩn mã hóa bảo mật BCrypt với salt factor 12 (chống brute-force).
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /**
     * Startup Check (Non-blocking): Ping bất đồng bộ đến MongoDB Atlas sau khi các cổng REST/TCP/UDP/RMI đã khởi động,
     * đảm bảo ứng dụng không bị treo hoặc sập nếu Atlas tạm thời chặn IP hoặc mất mạng.
     */
    @Bean
    public ApplicationRunner mongoStartupCheck(DatabaseService databaseService) {
        return args -> {
            log.info("=================================================================");
            log.info("🚀 PulseDesk Backend Services Ready! Verifying MongoDB Atlas async...");
            databaseService.pingAsync().whenComplete((result, ex) -> {
                if (ex == null && result != null && result.success()) {
                    log.info("✅ KẾT NỐI MONGODB ATLAS THÀNH CÔNG!");
                    log.info("   - Database: {} | Latency: {} ms | Status: {}",
                            result.databaseName(), result.latencyMs(), result.message());
                    log.info("=================================================================");
                } else {
                    String reason = result != null ? result.message()
                            : (ex != null ? ex.getMessage() : "Unknown error");
                    log.warn("⚠️ MONGODB ATLAS TẠM CHƯA KẾT NỐI ĐƯỢC (Backend 8080/8888 vẫn đang chạy): {}", reason);
                    log.warn("   -> Khắc phục: Thêm IP public hiện tại (hoặc 0.0.0.0/0 khi test) vào MongoDB Atlas > Network Access.");
                    log.warn("   -> Có thể kiểm tra chuỗi kết nối MONGODB_URI trong 'server/src/main/resources/application.yml'.");
                    log.info("=================================================================");
                }
            });
        };
    }
}
