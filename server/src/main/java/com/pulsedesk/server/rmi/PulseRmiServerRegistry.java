package com.pulsedesk.server.rmi;

import com.pulsedesk.rmi.RmiSslManager;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.ServerSocket;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;

/**
 * Khởi tạo RMI Registry trên cổng cấu hình (mặc định 1099) và đăng ký 3 Remote Services của PulseDesk:
 * - PulseDeskSecurityAuthService
 * - PulseDeskKnowledgeBaseService
 * - PulseDeskSecurityAuditService
 */
@Component
public class PulseRmiServerRegistry {

    private static final Logger log = LoggerFactory.getLogger(PulseRmiServerRegistry.class);

    public static final String AUTH_SERVICE_NAME = "PulseDeskSecurityAuthService";
    public static final String KB_SERVICE_NAME = "PulseDeskKnowledgeBaseService";
    public static final String AUDIT_SERVICE_NAME = "PulseDeskSecurityAuditService";

    @Value("${pulsedesk.rmi.enabled:true}")
    private boolean enabled;

    @Value("${pulsedesk.rmi.port:1099}")
    private int configuredPort;

    @Value("${pulsedesk.rmi.hostname:}")
    private String configuredHostname;

    private final SecurityAuthRemoteServiceImpl authRemoteService;
    private final KnowledgeBaseRemoteServiceImpl knowledgeBaseRemoteService;
    private final SecurityAuditRemoteServiceImpl auditRemoteService;

    private volatile Registry registry;
    private volatile boolean running = false;
    private volatile int boundPort = 0;
    private volatile boolean sslEnabled = false;

    public PulseRmiServerRegistry(
            SecurityAuthRemoteServiceImpl authRemoteService,
            KnowledgeBaseRemoteServiceImpl knowledgeBaseRemoteService,
            SecurityAuditRemoteServiceImpl auditRemoteService
    ) {
        this.authRemoteService = authRemoteService;
        this.knowledgeBaseRemoteService = knowledgeBaseRemoteService;
        this.auditRemoteService = auditRemoteService;
    }

    // Khởi tạo Java RMI Registry cổng 1099 bọc SSL/TLS và đăng ký 3 dịch vụ quản trị từ xa
    @PostConstruct
    public void initRmiRegistry() {
        if (!enabled) {
            log.info("Java RMI Registry đã tắt theo cấu hình (pulsedesk.rmi.enabled=false).");
            return;
        }
        try {
            if (configuredHostname != null && !configuredHostname.isBlank()) {
                System.setProperty("java.rmi.server.hostname", configuredHostname.trim());
            }

            RmiSslManager.configureRmiSslEnvironment();
            boolean useSsl = RmiSslManager.isServerSslAvailable();

            int targetPort = configuredPort;
            if (targetPort <= 0) {
                try (ServerSocket ss = new ServerSocket(0)) {
                    targetPort = ss.getLocalPort();
                }
            }

            Registry created = useSsl
                    ? LocateRegistry.createRegistry(
                            targetPort,
                            RmiSslManager.createClientSocketFactory(),
                            RmiSslManager.createServerSocketFactory()
                    )
                    : LocateRegistry.createRegistry(targetPort);

            created.rebind(AUTH_SERVICE_NAME, authRemoteService);
            created.rebind(KB_SERVICE_NAME, knowledgeBaseRemoteService);
            created.rebind(AUDIT_SERVICE_NAME, auditRemoteService);

            this.registry = created;
            this.boundPort = targetPort;
            this.sslEnabled = useSsl;
            this.running = true;

            log.info("⚡ PulseDesk Java RMI Registry started on PORT: {} [{}]",
                    targetPort, useSsl ? "SSL/TLS Enabled" : "Plain TCP");
            log.info("   - Service: rmi://localhost:{}/{}", targetPort, AUTH_SERVICE_NAME);
            log.info("   - Service: rmi://localhost:{}/{}", targetPort, KB_SERVICE_NAME);
            log.info("   - Service: rmi://localhost:{}/{}", targetPort, AUDIT_SERVICE_NAME);
        } catch (Exception ex) {
            this.running = false;
            log.warn("Không thể khởi động Java RMI Registry trên cổng {}: {}", configuredPort, ex.getMessage());
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getBoundPort() {
        return boundPort;
    }

    public boolean isSslEnabled() {
        return sslEnabled;
    }

    public List<String> getRegisteredServices() {
        return running ? List.of(AUTH_SERVICE_NAME, KB_SERVICE_NAME, AUDIT_SERVICE_NAME) : List.of();
    }

    @PreDestroy
    public void cleanupRmi() {
        running = false;
        Registry reg = this.registry;
        this.registry = null;

        if (reg != null) {
            for (String name : List.of(AUTH_SERVICE_NAME, KB_SERVICE_NAME, AUDIT_SERVICE_NAME)) {
                try {
                    reg.unbind(name);
                } catch (Exception ignored) {
                }
            }
        }
        for (Object service : List.of(authRemoteService, knowledgeBaseRemoteService, auditRemoteService)) {
            try {
                UnicastRemoteObject.unexportObject((java.rmi.Remote) service, true);
            } catch (Exception ignored) {
            }
        }
        if (reg != null) {
            try {
                UnicastRemoteObject.unexportObject(reg, true);
            } catch (Exception ignored) {
            }
        }
        log.info("PulseDesk RMI Services đã hủy đăng ký an toàn.");
    }
}
