package com.pulsedesk.server.rmi;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

/**
 * Khởi tạo RMI Registry trên cổng 1099 và đăng ký các dịch vụ Remote Services của PulseDesk:
 * - SecurityAuthRemoteService: Xác thực & Cấp Nonce chống Replay
 * - KnowledgeBaseRemoteService: Truy vấn tri thức AI RAG
 * - SecurityAuditRemoteService: Ghi nhật ký kiểm toán an ninh
 */
@Component
public class PulseRmiServerRegistry {

    private static final Logger log = LoggerFactory.getLogger(PulseRmiServerRegistry.class);

    @Value("${pulsedesk.rmi.port:1099}")
    private int rmiPort;

    private final SecurityAuthRemoteServiceImpl authRemoteService;
    private final KnowledgeBaseRemoteServiceImpl knowledgeBaseRemoteService;
    private final SecurityAuditRemoteServiceImpl auditRemoteService;

    private Registry registry;

    public PulseRmiServerRegistry(
            SecurityAuthRemoteServiceImpl authRemoteService,
            KnowledgeBaseRemoteServiceImpl knowledgeBaseRemoteService,
            SecurityAuditRemoteServiceImpl auditRemoteService
    ) {
        this.authRemoteService = authRemoteService;
        this.knowledgeBaseRemoteService = knowledgeBaseRemoteService;
        this.auditRemoteService = auditRemoteService;
    }

    @PostConstruct
    public void initRmiRegistry() {
        try {
            // Cấu hình môi trường bảo mật SSL/TLS Keystore & TrustStore
            RmiSslManager.configureRmiSslEnvironment();

            // Khởi tạo RMI Registry nội bộ
            try {
                registry = LocateRegistry.createRegistry(rmiPort);
            } catch (Exception e) {
                registry = LocateRegistry.getRegistry(rmiPort);
            }

            // Đăng ký tên dịch vụ vào Registry
            registry.rebind("PulseDeskSecurityAuthService", authRemoteService);
            registry.rebind("PulseDeskKnowledgeBaseService", knowledgeBaseRemoteService);
            registry.rebind("PulseDeskSecurityAuditService", auditRemoteService);

            log.info("⚡ PulseDesk Java RMI Registry started on PORT: {} [SSL/TLS Enabled]", rmiPort);
            log.info("   - Protocol: Java Remote Method Invocation over TLS 1.3");
            log.info("   - Keystore: PKCS12 RSA-2048 (server/resources/certs/pulsedesk-rmi.p12)");
            log.info("   - Service: rmi://localhost:{}/PulseDeskSecurityAuthService", rmiPort);
            log.info("   - Service: rmi://localhost:{}/PulseDeskKnowledgeBaseService", rmiPort);
            log.info("   - Service: rmi://localhost:{}/PulseDeskSecurityAuditService", rmiPort);
        } catch (Exception e) {
            log.warn("Lưu ý khi khởi động RMI Registry (có thể đang chạy trong test): {}", e.getMessage());
        }
    }

    @PreDestroy
    public void cleanupRmi() {
        try {
            if (registry != null) {
                registry.unbind("PulseDeskSecurityAuthService");
                registry.unbind("PulseDeskKnowledgeBaseService");
                registry.unbind("PulseDeskSecurityAuditService");
            }
            UnicastRemoteObject.unexportObject(authRemoteService, true);
            UnicastRemoteObject.unexportObject(knowledgeBaseRemoteService, true);
            UnicastRemoteObject.unexportObject(auditRemoteService, true);
            log.info("PulseDesk RMI Services đã hủy đăng ký an toàn.");
        } catch (Exception ignored) {}
    }
}
