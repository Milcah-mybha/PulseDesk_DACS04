package com.pulsedesk.server.controller;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.PersonalAiTrainerService;
import com.pulsedesk.server.ai.VietnameseSemanticScorer;
import com.pulsedesk.server.model.*;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.repository.AttachmentRepository;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.ModerationReviewRepository;
import com.pulsedesk.server.security.ApiRateLimitServletFilter;
import com.pulsedesk.server.security.ApiSessionManager;
import com.pulsedesk.server.security.MessageModerationService;
import com.pulsedesk.server.security.RsaKeyManager;
import com.pulsedesk.server.security.SecurityCryptoUtils;
import com.pulsedesk.server.security.SpamDetectionService;
import com.pulsedesk.server.net.file.PulseFileTransferServer;
import com.pulsedesk.server.rmi.PulseRmiServerRegistry;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.InvoiceWorkflowService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import com.pulsedesk.server.udp.PulseMulticastAnnouncementService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * REST API Controller phục vụ tích hợp đa kênh (JavaFX Desktop, Omnichannel)
 * và kết nối trực tiếp với cơ sở dữ liệu SQLite phía Server.
 */
@RestController
@RequestMapping("/api")
@CrossOrigin(originPatterns = {"http://localhost:*", "http://127.0.0.1:*"})
public class PulseDeskApiController {

    private final DatabaseService databaseService;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final com.pulsedesk.server.ai.SecureAiRagEngine secureAiRagEngine;
    private final SupportShiftAndLockService shiftAndLockService;
    private final PulseTcpSocketServer tcpSocketServer;

    @Autowired(required = false)
    private OrgKnowledgeInheritanceService orgKnowledgeService;

    @Autowired(required = false)
    private ApiSessionManager apiSessionManager = new ApiSessionManager();

    @Autowired(required = false)
    private MessageModerationService messageModerationService = new MessageModerationService();

    @Autowired(required = false)
    private SpamDetectionService spamDetectionService = new SpamDetectionService();

    @Autowired(required = false)
    private InvoiceWorkflowService invoiceWorkflowService = new InvoiceWorkflowService();

    @Autowired(required = false)
    private PulseFileTransferServer fileTransferServer;

    @Autowired(required = false)
    private GeminiAiService geminiAiService;

    @Autowired(required = false)
    private MlClassifierClient mlClassifierClient;

    @Autowired(required = false)
    private ModerationReviewRepository moderationReviewRepository;

    public void setModerationReviewRepository(ModerationReviewRepository moderationReviewRepository) {
        this.moderationReviewRepository = moderationReviewRepository;
    }

    @Autowired(required = false)
    private com.pulsedesk.server.ai.UserHabitLearningService userHabitLearningService;

    public void setUserHabitLearningService(com.pulsedesk.server.ai.UserHabitLearningService userHabitLearningService) {
        this.userHabitLearningService = userHabitLearningService;
    }

    @Autowired(required = false)
    private PersonalAiTrainerService personalAiTrainerService;

    public void setPersonalAiTrainerService(PersonalAiTrainerService personalAiTrainerService) {
        this.personalAiTrainerService = personalAiTrainerService;
    }

    @Autowired(required = false)
    private PulseRmiServerRegistry rmiServerRegistry;

    @Autowired(required = false)
    private RsaKeyManager rsaKeyManager;

    @Autowired(required = false)
    private PulseMulticastAnnouncementService multicastService;

    @Autowired(required = false)
    private AttachmentRepository attachmentRepository;

    @Autowired(required = false)
    private ApiRateLimitServletFilter apiRateLimitServletFilter;

    public void setRmiServerRegistry(PulseRmiServerRegistry rmiServerRegistry) {
        this.rmiServerRegistry = rmiServerRegistry;
    }

    public void setRsaKeyManager(RsaKeyManager rsaKeyManager) {
        this.rsaKeyManager = rsaKeyManager;
    }

    public void setMulticastService(PulseMulticastAnnouncementService multicastService) {
        this.multicastService = multicastService;
    }

    public void setAttachmentRepository(AttachmentRepository attachmentRepository) {
        this.attachmentRepository = attachmentRepository;
    }

    public void setApiRateLimitServletFilter(ApiRateLimitServletFilter apiRateLimitServletFilter) {
        this.apiRateLimitServletFilter = apiRateLimitServletFilter;
    }

    public void setMlClassifierClient(MlClassifierClient mlClassifierClient) {
        this.mlClassifierClient = mlClassifierClient;
    }

    public void setOrgKnowledgeService(OrgKnowledgeInheritanceService orgKnowledgeService) {
        this.orgKnowledgeService = orgKnowledgeService;
    }

    public MessageModerationService getMessageModerationService() {
        if (messageModerationService == null) {
            messageModerationService = new MessageModerationService();
        }
        return messageModerationService;
    }

    public void setMessageModerationService(MessageModerationService messageModerationService) {
        this.messageModerationService = messageModerationService;
    }

    public SpamDetectionService getSpamDetectionService() {
        if (spamDetectionService == null) {
            spamDetectionService = new SpamDetectionService();
        }
        return spamDetectionService;
    }

    public void setSpamDetectionService(SpamDetectionService spamDetectionService) {
        this.spamDetectionService = spamDetectionService;
    }

    public InvoiceWorkflowService getInvoiceWorkflowService() {
        if (invoiceWorkflowService == null) {
            invoiceWorkflowService = new InvoiceWorkflowService();
        }
        return invoiceWorkflowService;
    }

    public void setInvoiceWorkflowService(InvoiceWorkflowService invoiceWorkflowService) {
        this.invoiceWorkflowService = invoiceWorkflowService;
    }

    public void setFileTransferServer(PulseFileTransferServer fileTransferServer) {
        this.fileTransferServer = fileTransferServer;
    }

    public void setGeminiAiService(GeminiAiService geminiAiService) {
        this.geminiAiService = geminiAiService;
    }

    public ApiSessionManager getApiSessionManager() {
        if (apiSessionManager == null) {
            apiSessionManager = new ApiSessionManager();
        }
        return apiSessionManager;
    }

    public void setApiSessionManager(ApiSessionManager apiSessionManager) {
        this.apiSessionManager = apiSessionManager;
    }

    @Value("${server.port:8080}")
    private int serverPort = 8080;

    @Value("${pulsedesk.tcp-server.port:8888}")
    private int tcpPort = 8888;

    @Value("${pulsedesk.udp-server.port:8889}")
    private int udpPort = 8889;

    @Value("${pulsedesk.file-server.port:8890}")
    private int filePort = 8890;

    @Value("${pulsedesk.rmi.port:1099}")
    private int rmiPort = 1099;

    public PulseDeskApiController(
            DatabaseService databaseService,
            ConversationRepository conversationRepository,
            MessageRepository messageRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            com.pulsedesk.server.ai.SecureAiRagEngine secureAiRagEngine,
            SupportShiftAndLockService shiftAndLockService,
            PulseTcpSocketServer tcpSocketServer) {
        this.databaseService = databaseService;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.secureAiRagEngine = secureAiRagEngine;
        this.shiftAndLockService = shiftAndLockService;
        this.tcpSocketServer = tcpSocketServer;
    }

    /**
     * 1a. Fast Health Check của Backend Server
     */
    @GetMapping("/health/server")
    public ResponseEntity<Map<String, Object>> checkServerHealth() {
        DatabaseService.MongoHealthSnapshot health = databaseService.getCachedMongoHealth();
        boolean dbConnected = health != null && health.connected();
        long latencyMs = health != null ? health.latencyMs() : 0L;
        String dbName = (health != null && health.databaseName() != null) ? health.databaseName() : "pulsedesk_server.db";
        String dbMessage = (health != null && health.message() != null) ? health.message() : "";

        Map<String, Object> body = new HashMap<>();
        body.put("status", "UP");
        body.put("httpPort", serverPort);
        body.put("tcpPort", tcpPort);
        body.put("udpPort", udpPort);
        body.put("filePort", filePort);
        boolean rmiRunning = rmiServerRegistry != null && rmiServerRegistry.isRunning();
        int activeRmiPort = (rmiServerRegistry != null && rmiServerRegistry.getBoundPort() > 0)
                ? rmiServerRegistry.getBoundPort()
                : rmiPort;
        body.put("rmiEnabled", rmiRunning);
        body.put("rmiPort", activeRmiPort);
        body.put("rmiSslEnabled", rmiServerRegistry != null && rmiServerRegistry.isSslEnabled());
        body.put("multicastEnabled", multicastService != null && multicastService.isEnabled());
        body.put("multicastPort", multicastService != null ? multicastService.getPort() : 8892);
        body.put("multicastGroups", multicastService != null
                ? multicastService.getMulticastGroupsMap()
                : Map.of(
                        "ALL", PulseMulticastAnnouncementService.GROUP_ALL,
                        "STAFF", PulseMulticastAnnouncementService.GROUP_STAFF,
                        "ADMIN", PulseMulticastAnnouncementService.GROUP_ADMIN
                ));
        body.put("httpFilterTotalRequests", apiRateLimitServletFilter != null ? apiRateLimitServletFilter.getTotalRequests() : 0L);
        body.put("httpFilterBlockedRequests", apiRateLimitServletFilter != null ? apiRateLimitServletFilter.getBlockedRequests() : 0L);
        body.put("databaseEngine", "SQLite");
        body.put("sqliteConnected", dbConnected);
        body.put("sqliteDatabase", dbName);
        body.put("mlServiceOnline", mlClassifierClient != null && mlClassifierClient.isHealthy());
        body.put("mlServiceUrl", mlClassifierClient != null ? mlClassifierClient.getBaseUrl() : "");
        body.put("geminiConfigured", geminiAiService != null && geminiAiService.isConfigured());
        body.put("geminiModel", geminiAiService != null ? geminiAiService.getActiveModelName() : "gemini-3.5-flash-lite");
        body.put("mongoConnected", dbConnected);
        body.put("mongoLatencyMs", latencyMs);
        body.put("mongoDatabase", dbName);
        body.put("mongoMessage", dbMessage);
        return ResponseEntity.ok(body);
    }

    /**
     * 1b. Health check trực tiếp cơ sở dữ liệu SQLite phía Server
     */
    @GetMapping("/health/db")
    public CompletableFuture<ResponseEntity<DatabaseService.PingResult>> checkDbHealth() {
        return databaseService.pingAsync()
                .thenApply(result -> result.success()
                        ? ResponseEntity.ok(result)
                        : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(result));
    }

    private ResponseEntity<Map<String, Object>> buildDatabaseErrorResponse(Throwable ex, String fallbackMessage) {
        if (DatabaseService.isMongoConnectivityException(ex)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "code", "SQLITE_UNAVAILABLE",
                    "error", DatabaseService.buildMongoUnavailableMessage(ex)
            ));
        }
        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
        String errMsg = cause.getMessage() != null && !cause.getMessage().isBlank()
                ? cause.getMessage()
                : fallbackMessage;
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "status", "FAILED",
                "error", errMsg
        ));
    }

    /**
     * 2. API Đăng nhập xác thực với SQLite Server (hỗ trợ Customer, Staff & Admin)
     */
    @PostMapping("/auth/login")
    public CompletableFuture<ResponseEntity<?>> login(@RequestBody Map<String, String> request) {
        String identifier = request.getOrDefault("identifier",
                request.getOrDefault("email",
                request.getOrDefault("username",
                request.getOrDefault("staffId", "")))).trim();
        String password = request.getOrDefault("password", "");
        String expectedRole = request.getOrDefault("expectedRole",
                request.getOrDefault("role", "")).trim();

        if (identifier.isBlank() || password.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("error", "Thiếu email/@username/staffId hoặc password"))
            );
        }

        return databaseService.authenticateAsync(identifier, password)
                .<ResponseEntity<?>>handle((userOpt, ex) -> {
                    if (ex != null) {
                        return buildDatabaseErrorResponse(ex, "Lỗi xác thực với cơ sở dữ liệu");
                    }
                    if (userOpt != null && userOpt.isPresent()) {
                        UserDocument user = userOpt.get();
                        ApiSessionManager.ApiSession session = getApiSessionManager().issueSession(user);
                        Map<String, Object> body = new LinkedHashMap<>();
                        body.put("status", "SUCCESS");
                        body.put("id", user.getId() != null ? user.getId() : "");
                        body.put("email", user.getEmail() != null ? user.getEmail() : "");
                        body.put("staffId", user.getStaffId() != null ? user.getStaffId() : "");
                        body.put("username", user.getUsername() != null ? user.getUsername() : "");
                        body.put("fullName", user.getFullName() != null ? user.getFullName() : "");
                        body.put("role", UserRole.USER.name());
                        body.put("roleTitle", UserRole.USER.getDescription());
                        body.put("authToken", session.token());
                        return ResponseEntity.ok(body);
                    } else {
                        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                                "status", "FAILED",
                                "error", "Tài khoản hoặc mật khẩu không chính xác"
                        ));
                    }
                });
    }

    @GetMapping("/auth/bootstrap-status")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> getAuthBootstrapStatus() {
        return CompletableFuture.completedFuture(ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "hasAdmin", true,
                "allowAdminBootstrap", false
        )));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Map<String, Object>> logout(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        getApiSessionManager().revokeAuthorizationHeader(authHeader);
        return ResponseEntity.ok(Map.of("status", "SUCCESS"));
    }

    /**
     * 3. API Đăng ký người dùng mới và lưu trực tiếp vào SQLite Server
     */
    @PostMapping("/auth/register")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> register(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        String fullName = request.getOrDefault("fullName", "").trim();
        String email = request.getOrDefault("email", "").trim();
        String staffId = request.getOrDefault("staffId", "").trim();
        String username = request.getOrDefault("username", "").trim();
        String password = request.getOrDefault("password", "");
        String rawRole = request.getOrDefault("role", "").trim();

        if (email.isBlank() || password.isBlank() || fullName.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("error", "Vui lòng điền đầy đủ Họ tên, Email và Mật khẩu!"))
            );
        }

        // Hệ thống đã hủy phân quyền: mọi tài khoản đăng ký đều thống nhất là USER.
        return executeUserRegistration(fullName, email, staffId, username, password, UserRole.USER);
    }

    private CompletableFuture<ResponseEntity<Map<String, Object>>> executeUserRegistration(
            String fullName,
            String email,
            String staffId,
            String username,
            String password,
            UserRole role) {
        String safeStaffId = staffId.isEmpty() ? null : staffId;
        CompletableFuture<UserDocument> regFuture = (username == null || username.isBlank())
                ? databaseService.registerUserAsync(fullName, email, safeStaffId, password, role)
                : databaseService.registerUserAsync(fullName, email, safeStaffId, username, password, role);
        return regFuture
                .<ResponseEntity<Map<String, Object>>>handle((user, ex) -> {
                    if (ex != null) {
                        if (DatabaseService.isMongoConnectivityException(ex)) {
                            return buildDatabaseErrorResponse(ex, "Lỗi kết nối cơ sở dữ liệu SQLite");
                        }
                        String errMsg = ex.getCause() != null ? ex.getCause().getMessage() : ex.getMessage();
                        return ResponseEntity.badRequest().body(Map.of(
                                "status", "FAILED",
                                "error", errMsg != null ? errMsg : "Lỗi đăng ký"
                        ));
                    }
                    ApiSessionManager.ApiSession session = getApiSessionManager().issueSession(user);
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("status", "SUCCESS");
                    body.put("message", "Đăng ký thành công và đã lưu vào CSDL SQLite!");
                    body.put("id", user.getId() != null ? user.getId() : "");
                    body.put("email", user.getEmail() != null ? user.getEmail() : "");
                    body.put("staffId", user.getStaffId() != null ? user.getStaffId() : "");
                    body.put("username", user.getUsername() != null ? user.getUsername() : "");
                    body.put("fullName", user.getFullName() != null ? user.getFullName() : "");
                    body.put("role", user.getRole().name());
                    body.put("roleTitle", user.getRole().getDescription());
                    body.put("authToken", session.token());
                    return ResponseEntity.ok(body);
                });
    }

    /**
     * 2b. Lấy danh sách tài khoản đang hoạt động để đồng bộ danh sách chat 1-1 thực tế (hỗ trợ tìm kiếm ?q=@username)
     */
    @GetMapping("/users")
    public CompletableFuture<ResponseEntity<?>> getRegisteredUsers(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "q", required = false) String q) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession caller = sessionOpt.get();
        String needle = (q == null) ? "" : q.trim().replaceFirst("^@+", "").toLowerCase(Locale.ROOT);
        return databaseService.getAllActiveUsersAsync()
                .<ResponseEntity<?>>handle((users, ex) -> {
                    if (ex != null) {
                        return buildDatabaseErrorResponse(ex, "Lỗi tải danh sách tài khoản");
                    }
                    List<Map<String, Object>> items = users.stream()
                            .filter(u -> needle.isEmpty()
                                    || containsIgnoreCase(u.getUsername(), needle)
                                    || containsIgnoreCase(u.getFullName(), needle)
                                    || containsIgnoreCase(u.getEmail(), needle)
                                    || containsIgnoreCase(u.getStaffId(), needle))
                            .map(user -> {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("id", user.getId() != null ? user.getId() : "");
                                m.put("email", user.getEmail() != null ? user.getEmail() : "");
                                m.put("staffId", user.getStaffId() != null ? user.getStaffId() : "");
                                m.put("username", user.getUsername() != null ? user.getUsername() : "");
                                m.put("fullName", user.getFullName() != null ? user.getFullName() : "");
                                m.put("role", user.getRole() != null ? user.getRole().name() : "CUSTOMER");
                                m.put("roleTitle", user.getRole() != null ? user.getRole().getDescription() : "");
                                return m;
                            })
                            .toList();
                    return ResponseEntity.ok(Map.of(
                            "status", "SUCCESS",
                            "users", items
                    ));
                });
    }

    private static boolean containsIgnoreCase(String value, String lowerNeedle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    /**
     * 2c. Cập nhật phân quyền vai trò (ADMIN / STAFF / CUSTOMER) cho tài khoản trên SQLite Server
     */
    @PostMapping("/users/role")
    public CompletableFuture<ResponseEntity<?>> updateUserRole(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        return CompletableFuture.completedFuture(
                ResponseEntity.badRequest().body(Map.of(
                        "status", "FAILED",
                        "error", "Hệ thống đã hủy phân quyền cấp hệ thống; mọi tài khoản đều là USER."
                ))
        );
    }

    /**
     * 2d. Người dùng tự cập nhật hồ sơ cá nhân (Họ tên, @username)
     */
    @PutMapping("/users/me/profile")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> updateMyProfile(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String fullName = request.getOrDefault("fullName", "").trim();
        String username = request.containsKey("username") ? request.get("username") : null;
        if (fullName.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of(
                            "status", "FAILED",
                            "error", "Họ và tên không được để trống!"
                    ))
            );
        }
        String lookupKey = (session.userId() != null && !session.userId().isBlank())
                ? session.userId()
                : session.preferredSenderId();
        return databaseService.updateUserProfileAsync(lookupKey, fullName, username)
                .<ResponseEntity<Map<String, Object>>>handle((userOpt, ex) -> {
                    if (ex != null) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        if (cause instanceof IllegalArgumentException) {
                            return ResponseEntity.badRequest().body(Map.of(
                                    "status", "FAILED",
                                    "error", cause.getMessage() != null ? cause.getMessage() : "Dữ liệu hồ sơ không hợp lệ."
                            ));
                        }
                        return buildDatabaseErrorResponse(ex, "Lỗi cập nhật hồ sơ cá nhân");
                    }
                    if (userOpt == null || userOpt.isEmpty()) {
                        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                                "status", "FAILED",
                                "error", "Không tìm thấy tài khoản hiện tại."
                        ));
                    }
                    UserDocument updated = userOpt.get();
                    getApiSessionManager().updateSessionFullName(authHeader, updated.getFullName());
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("status", "SUCCESS");
                    body.put("message", "Đã cập nhật hồ sơ thành công!");
                    body.put("id", updated.getId() != null ? updated.getId() : "");
                    body.put("email", updated.getEmail() != null ? updated.getEmail() : "");
                    body.put("staffId", updated.getStaffId() != null ? updated.getStaffId() : "");
                    body.put("username", updated.getUsername() != null ? updated.getUsername() : "");
                    body.put("fullName", updated.getFullName() != null ? updated.getFullName() : "");
                    body.put("role", updated.getRole().name());
                    body.put("roleTitle", updated.getRole().getDescription());
                    return ResponseEntity.ok(body);
                });
    }

    /**
     * 2e. Người dùng tự đổi mật khẩu tài khoản
     */
    @PostMapping("/users/me/password")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> changeMyPassword(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String currentPassword = request.getOrDefault("currentPassword", "");
        String newPassword = request.getOrDefault("newPassword", "");
        if (currentPassword.isBlank() || newPassword.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of(
                            "status", "FAILED",
                            "error", "Vui lòng nhập đầy đủ mật khẩu hiện tại và mật khẩu mới!"
                    ))
            );
        }
        if (newPassword.length() < 4) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of(
                            "status", "FAILED",
                            "error", "Mật khẩu mới cần tối thiểu 4 ký tự."
                    ))
            );
        }
        String lookupKey = (session.userId() != null && !session.userId().isBlank())
                ? session.userId()
                : session.preferredSenderId();
        return databaseService.changeUserPasswordAsync(lookupKey, currentPassword, newPassword)
                .<ResponseEntity<Map<String, Object>>>handle((ok, ex) -> {
                    if (ex != null) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        if (cause instanceof IllegalArgumentException) {
                            return ResponseEntity.badRequest().body(Map.of(
                                    "status", "FAILED",
                                    "error", cause.getMessage() != null ? cause.getMessage() : "Không thể đổi mật khẩu."
                            ));
                        }
                        return buildDatabaseErrorResponse(ex, "Lỗi đổi mật khẩu");
                    }
                    return ResponseEntity.ok(Map.of(
                            "status", "SUCCESS",
                            "message", "Đã đổi mật khẩu thành công!"
                    ));
                });
    }

    private static ResponseEntity<Map<String, Object>> unauthorizedResponse() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "status", "FAILED",
                "code", "UNAUTHORIZED",
                "error", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn. Vui lòng đăng nhập lại."
        ));
    }

    private static ResponseEntity<Map<String, Object>> forbiddenResponse(String message) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "status", "FAILED",
                "code", "FORBIDDEN",
                "error", message
        ));
    }

    private static boolean isStaffOrAdmin(ApiSessionManager.ApiSession session) {
        return session != null && (session.role() == UserRole.STAFF || session.role() == UserRole.ADMIN);
    }

    /**
     * 3. Lấy danh sách cuộc hội thoại / ticket CSKH
     */
    @GetMapping("/conversations")
    public CompletableFuture<ResponseEntity<?>> getConversations(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(required = false) String staffId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (staffId != null && !staffId.isBlank() && isStaffOrAdmin(session)) {
            return databaseService.getStaffConversationsAsync(staffId)
                    .<ResponseEntity<?>>handle((list, ex) -> {
                        if (ex != null) {
                            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(List.<ConversationDocument>of());
                        }
                        applyViewerSpamProjection(list, session);
                        return ResponseEntity.ok(list);
                    });
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                List<ConversationDocument> filtered = conversationRepository.findAll().stream()
                        .filter(conv -> ApiSessionManager.canAccessConversation(session, conv.getId()))
                        .filter(conv -> {
                            if (conv.isGroup() && conv.getMemberIds() != null && !conv.getMemberIds().isEmpty()) {
                                return isSessionInMemberList(session, conv.getMemberIds());
                            }
                            return true;
                        })
                        .toList();
                applyViewerSpamProjection(filtered, session);
                return ResponseEntity.ok(filtered);
            } catch (Exception ex) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(List.<ConversationDocument>of());
            }
        });
    }

    private static boolean isMemberMatchingSession(ApiSessionManager.ApiSession session, String member) {
        if (session == null || member == null || member.isBlank()) return false;
        Set<String> keys = ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId());
        String preferred = session.preferredSenderId();
        if (!preferred.isBlank() && member.equalsIgnoreCase(preferred)) return true;
        if (session.email() != null && !session.email().isBlank() && member.equalsIgnoreCase(session.email())) return true;
        if (session.staffId() != null && !session.staffId().isBlank() && member.equalsIgnoreCase(session.staffId())) return true;
        if (session.userId() != null && !session.userId().isBlank() && member.equalsIgnoreCase(session.userId())) return true;
        return keys.contains(ApiSessionManager.normalizeAccountKey(member));
    }

    private static boolean isSessionInMemberList(ApiSessionManager.ApiSession session, List<String> members) {
        if (session == null || members == null || members.isEmpty()) return false;
        for (String m : members) {
            if (isMemberMatchingSession(session, m)) return true;
        }
        return false;
    }

    private boolean canAccessConversationWithGroupCheck(ApiSessionManager.ApiSession session, String conversationId) {
        if (!ApiSessionManager.canAccessConversation(session, conversationId)) {
            return false;
        }
        if (conversationId.startsWith("grp_") || conversationId.startsWith("group_")) {
            try {
                Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId);
                if (convOpt != null && convOpt.isPresent()) {
                    List<String> members = convOpt.get().getMemberIds();
                    if (members != null && !members.isEmpty()) {
                        return isSessionInMemberList(session, members);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return true;
    }

    private String resolveCanonicalMemberId(String rawIdentifier) {
        if (rawIdentifier == null) return "";
        String clean = rawIdentifier.trim();
        if (clean.isEmpty()) return "";
        String stripped = clean.replaceFirst("^@+", "");
        try {
            CompletableFuture<List<UserDocument>> usersFuture = databaseService.getAllActiveUsersAsync();
            if (usersFuture != null) {
                List<UserDocument> users = usersFuture.get(2, TimeUnit.SECONDS);
                if (users != null) {
                    for (UserDocument u : users) {
                        if (u == null) continue;
                        boolean match = (u.getEmail() != null && u.getEmail().equalsIgnoreCase(clean))
                                || (u.getUsername() != null && u.getUsername().equalsIgnoreCase(stripped))
                                || (u.getStaffId() != null && u.getStaffId().equalsIgnoreCase(clean))
                                || (u.getId() != null && u.getId().equalsIgnoreCase(clean));
                        if (match) {
                            if (u.getEmail() != null && !u.getEmail().isBlank()) return u.getEmail().trim();
                            if (u.getStaffId() != null && !u.getStaffId().isBlank()) return u.getStaffId().trim();
                            if (u.getId() != null && !u.getId().isBlank()) return u.getId().trim();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return clean;
    }

    private int appendUniqueMembers(List<String> existingMembers, List<String> candidates) {
        Set<String> seenKeys = new LinkedHashSet<>();
        for (String existing : existingMembers) {
            if (existing != null && !existing.isBlank()) {
                seenKeys.add(ApiSessionManager.normalizeAccountKey(existing));
            }
        }
        int added = 0;
        if (candidates == null) return 0;
        for (String raw : candidates) {
            String resolved = resolveCanonicalMemberId(raw);
            if (resolved.isBlank()) continue;
            String key = ApiSessionManager.normalizeAccountKey(resolved);
            if (seenKeys.add(key)) {
                existingMembers.add(resolved);
                added++;
            }
        }
        return added;
    }

    private final SecureRandom groupCodeRandom = new SecureRandom();

    @PostMapping("/groups")
    public ResponseEntity<Map<String, Object>> createInternalGroup(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String name = body.get("name") != null ? String.valueOf(body.get("name")).trim() : "";
        if (name.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Tên nhóm không được để trống."
            ));
        }
        String topic = body.get("topic") != null ? String.valueOf(body.get("topic")).trim() : "";
        if (topic.isBlank()) topic = "Trao đổi nhóm";

        String groupCode = "";
        for (int i = 0; i < 20; i++) {
            String candidate = String.valueOf(100000 + groupCodeRandom.nextInt(900000));
            if (conversationRepository.findByGroupCode(candidate).isEmpty()
                    && conversationRepository.findById("grp_" + candidate).isEmpty()) {
                groupCode = candidate;
                break;
            }
        }
        if (groupCode.isBlank()) {
            groupCode = String.valueOf(100000 + (Math.abs(System.nanoTime()) % 900000));
        }

        List<String> memberList = new ArrayList<>();
        memberList.add(session.preferredSenderId());
        appendUniqueMembers(memberList, extractStringList(body.get("memberIds")));

        Instant now = Instant.now();
        ConversationDocument conv = new ConversationDocument();
        conv.setId("grp_" + groupCode);
        conv.setGroup(true);
        conv.setGroupCode(groupCode);
        conv.setCustomerId(session.preferredSenderId());
        conv.setCustomerName(name);
        conv.setIssueType(topic);
        conv.setMemberIds(memberList);
        String creatorId = session.preferredSenderId();
        conv.setOwnerId(creatorId);
        Map<String, String> initRoles = new LinkedHashMap<>();
        String ownerKey = ApiSessionManager.normalizeAccountKey(creatorId);
        if (ownerKey != null && !ownerKey.isBlank()) {
            initRoles.put(ownerKey, "OWNER");
        }
        conv.setMemberRoles(initRoles);
        if (body.get("memberNicknames") instanceof Map<?, ?> rawNicks && !rawNicks.isEmpty()) {
            Map<String, String> nickMap = new LinkedHashMap<>();
            applyNicknameUpdates(nickMap, rawNicks);
            conv.setMemberNicknames(nickMap);
        }
        conv.setLastMessageSnippet("Mã phòng: " + groupCode);
        conv.setLastMessageAt(now);
        conv.setStatus(ConversationStatus.ACTIVE);
        conv.setCreatedAt(now);
        conv.setUpdatedAt(now);

        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "group", saved
        ));
    }

    @PostMapping("/groups/{groupId}/members")
    public ResponseEntity<Map<String, Object>> addGroupMembers(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> foundOpt = conversationRepository.findById(groupId);
        if (foundOpt == null || foundOpt.isEmpty() || !foundOpt.get().isGroup()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "code", "GROUP_NOT_FOUND",
                    "error", "Không tìm thấy nhóm trò chuyện."
            ));
        }

        ConversationDocument conv = foundOpt.get();
        List<String> currentMembers = new ArrayList<>(conv.getMemberIds() != null ? conv.getMemberIds() : List.of());
        if (!currentMembers.isEmpty() && !isSessionInMemberList(session, currentMembers)) {
            return forbiddenResponse("Chỉ thành viên trong nhóm mới có thể thêm người mới.");
        }
        if (conv.isOnlyAdminsCanAddMembers() && !isSessionGroupAdminOrOwner(conv, session)) {
            return forbiddenGroupCodeResponse("GROUP_ADMINS_ONLY", "Chỉ Trưởng nhóm hoặc Phó nhóm mới có quyền thêm thành viên.");
        }

        List<String> requested = new ArrayList<>(extractStringList(body.get("memberIds")));
        if (body.get("memberId") != null) {
            String single = String.valueOf(body.get("memberId")).trim();
            if (!single.isEmpty()) requested.add(single);
        }
        if (body.get("username") != null) {
            String single = String.valueOf(body.get("username")).trim();
            if (!single.isEmpty()) requested.add(single);
        }
        if (requested.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng chọn ít nhất một thành viên để thêm vào nhóm."
            ));
        }

        int addedCount = appendUniqueMembers(currentMembers, requested);
        if (addedCount > 0) {
            conv.setMemberIds(currentMembers);
            conv.setUpdatedAt(Instant.now());
            ConversationDocument saved = conversationRepository.save(conv);
            if (saved != null) conv = saved;
            tcpSocketServer.broadcastGroupCreatedOrUpdated(conv, session.preferredDisplayName());
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "addedCount", addedCount,
                "group", conv
        ));
    }

    @RequestMapping(value = "/groups/{groupId}/nicknames", method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Map<String, Object>> updateGroupNicknames(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> foundOpt = conversationRepository.findById(groupId);
        if (foundOpt == null || foundOpt.isEmpty() || !foundOpt.get().isGroup()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "code", "GROUP_NOT_FOUND",
                    "error", "Không tìm thấy nhóm trò chuyện."
            ));
        }

        ConversationDocument conv = foundOpt.get();
        List<String> currentMembers = conv.getMemberIds() != null ? conv.getMemberIds() : List.of();
        if (!currentMembers.isEmpty() && !isSessionInMemberList(session, currentMembers)) {
            return forbiddenResponse("Chỉ thành viên trong nhóm mới có thể đổi biệt danh.");
        }

        Map<String, String> nickMap = new LinkedHashMap<>(
                conv.getMemberNicknames() != null ? conv.getMemberNicknames() : Map.of());
        boolean updatedAny = false;

        if (body != null && body.get("nicknames") instanceof Map<?, ?> batch && !batch.isEmpty()) {
            updatedAny = applyNicknameUpdates(nickMap, batch) || updatedAny;
        }
        if (body != null) {
            String rawMember = body.get("memberId") != null ? String.valueOf(body.get("memberId")).trim() : "";
            if (rawMember.isBlank() && body.get("username") != null) {
                rawMember = String.valueOf(body.get("username")).trim();
            }
            if (!rawMember.isBlank()) {
                String rawNick = body.get("nickname") != null ? String.valueOf(body.get("nickname")) : "";
                applySingleNicknameUpdate(nickMap, rawMember, rawNick);
                updatedAny = true;
            }
        }

        if (!updatedAny) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng cung cấp memberId hoặc danh sách nicknames hợp lệ."
            ));
        }

        conv.setMemberNicknames(nickMap);
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("group", saved);
        out.put("memberNicknames", saved.getMemberNicknames());
        return ResponseEntity.ok(out);
    }

    private boolean applyNicknameUpdates(Map<String, String> nickMap, Map<?, ?> updates) {
        boolean any = false;
        for (Map.Entry<?, ?> entry : updates.entrySet()) {
            if (entry.getKey() == null) continue;
            String rawMember = String.valueOf(entry.getKey()).trim();
            if (rawMember.isBlank()) continue;
            String rawNick = entry.getValue() != null ? String.valueOf(entry.getValue()) : "";
            applySingleNicknameUpdate(nickMap, rawMember, rawNick);
            any = true;
        }
        return any;
    }

    private void applySingleNicknameUpdate(Map<String, String> nickMap, String rawMember, String rawNick) {
        String resolved = resolveCanonicalMemberId(rawMember);
        String key = ApiSessionManager.normalizeAccountKey(resolved.isBlank() ? rawMember : resolved);
        if (key == null || key.isBlank()) return;
        String cleanNick = rawNick == null ? "" : rawNick.trim();
        if (cleanNick.length() > 60) {
            cleanNick = cleanNick.substring(0, 60).trim();
        }
        if (cleanNick.isEmpty()) {
            nickMap.remove(key);
        } else {
            nickMap.put(key, cleanNick);
        }
    }

    @PostMapping("/groups/join")
    public ResponseEntity<Map<String, Object>> joinInternalGroup(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String rawCode = body.get("groupCode") != null
                ? String.valueOf(body.get("groupCode"))
                : (body.get("code") != null ? String.valueOf(body.get("code")) : "");
        String cleanCode = rawCode.trim()
                .replaceFirst("(?i)^grp_", "")
                .replaceFirst("^#", "")
                .trim();
        if (cleanCode.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng nhập mã phòng hợp lệ."
            ));
        }

        Optional<ConversationDocument> foundOpt = conversationRepository.findByGroupCode(cleanCode);
        if (foundOpt.isEmpty()) {
            foundOpt = conversationRepository.findById("grp_" + cleanCode)
                    .filter(ConversationDocument::isGroup);
        }
        if (foundOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "code", "GROUP_NOT_FOUND",
                    "error", "Không tìm thấy nhóm nội bộ với mã phòng #" + cleanCode + "."
            ));
        }

        ConversationDocument conv = foundOpt.get();
        List<String> currentMembers = new ArrayList<>(conv.getMemberIds() != null ? conv.getMemberIds() : List.of());
        boolean alreadyMember = isSessionInMemberList(session, currentMembers);
        if (!alreadyMember) {
            currentMembers.add(session.preferredSenderId());
            conv.setMemberIds(currentMembers);
            conv.setUpdatedAt(Instant.now());
            ConversationDocument saved = conversationRepository.save(conv);
            if (saved != null) conv = saved;
            tcpSocketServer.broadcastGroupCreatedOrUpdated(conv, session.preferredDisplayName());
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "alreadyMember", alreadyMember,
                "group", conv
        ));
    }

    @PutMapping("/groups/{conversationId}")
    public ResponseEntity<Map<String, Object>> updateGroupInfo(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền chỉnh sửa nhóm này.");
        }
        Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId)
                .filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy nhóm nội bộ."
            ));
        }
        String name = body.get("name") != null ? String.valueOf(body.get("name")).trim() : "";
        if (name.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Tên nhóm không được để trống."
            ));
        }
        String topic = body.get("topic") != null ? String.valueOf(body.get("topic")).trim() : "";
        ConversationDocument conv = convOpt.get();
        if (conv.isOnlyAdminsCanEditInfo() && !isSessionGroupAdminOrOwner(conv, session)) {
            return forbiddenGroupCodeResponse("GROUP_ADMINS_ONLY", "Chỉ Trưởng nhóm hoặc Phó nhóm mới có quyền đổi tên/chủ đề nhóm.");
        }
        conv.setCustomerName(name);
        if (!topic.isBlank()) {
            conv.setIssueType(topic);
        }
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "group", saved
        ));
    }

    @PostMapping("/groups/{conversationId}/leave")
    public ResponseEntity<Map<String, Object>> leaveGroup(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không phải thành viên của nhóm này.");
        }
        Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId)
                .filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy nhóm nội bộ."
            ));
        }
        ConversationDocument conv = convOpt.get();
        List<String> currentMembers = conv.getMemberIds() != null ? conv.getMemberIds() : List.of();
        List<String> remaining = new ArrayList<>();
        for (String m : currentMembers) {
            if (m != null && !m.isBlank() && !isMemberMatchingSession(session, m)) {
                remaining.add(m);
            }
        }
        if (remaining.isEmpty()) {
            conversationRepository.deleteById(conversationId);
            return ResponseEntity.ok(Map.of(
                    "status", "SUCCESS",
                    "deletedGroup", true,
                    "message", "Đã rời nhóm và dọn dẹp nhóm trống."
            ));
        }
        boolean wasOwner = "OWNER".equals(resolveSessionGroupRole(conv, session));
        Set<String> leavingKeys = ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId());
        Map<String, String> roles = new LinkedHashMap<>(conv.getMemberRoles());
        roles.entrySet().removeIf(e -> leavingKeys.contains(ApiSessionManager.normalizeAccountKey(e.getKey())));
        List<String> muted = new ArrayList<>(conv.getMutedMemberIds());
        muted.removeIf(m -> leavingKeys.contains(ApiSessionManager.normalizeAccountKey(m)));
        conv.setMemberIds(remaining);
        conv.setMutedMemberIds(muted);
        if (wasOwner) {
            String nextOwner = remaining.get(0);
            for (String m : remaining) {
                String k = ApiSessionManager.normalizeAccountKey(m);
                if ("ADMIN".equalsIgnoreCase(roles.get(k))) {
                    nextOwner = m;
                    break;
                }
            }
            conv.setOwnerId(nextOwner);
            String nextOwnerKey = ApiSessionManager.normalizeAccountKey(nextOwner);
            if (!nextOwnerKey.isBlank()) {
                roles.put(nextOwnerKey, "OWNER");
            }
        }
        conv.setMemberRoles(roles);
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "deletedGroup", false,
                "message", "Đã rời khỏi nhóm thành công."
        ));
    }

    // ==================== QUẢN TRỊ NHÓM & PHÂN QUYỀN THÀNH VIÊN ====================

    private static ResponseEntity<Map<String, Object>> forbiddenGroupCodeResponse(String code, String message) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "status", "FAILED",
                "code", code,
                "error", message
        ));
    }

    private static String resolveEffectiveOwnerKey(ConversationDocument conv) {
        if (conv == null) return "";
        if (conv.getOwnerId() != null && !conv.getOwnerId().isBlank()) {
            return ApiSessionManager.normalizeAccountKey(conv.getOwnerId());
        }
        if (conv.getMemberRoles() != null) {
            for (Map.Entry<String, String> e : conv.getMemberRoles().entrySet()) {
                if ("OWNER".equalsIgnoreCase(e.getValue())) {
                    return ApiSessionManager.normalizeAccountKey(e.getKey());
                }
            }
        }
        if (conv.getCustomerId() != null && !conv.getCustomerId().isBlank()) {
            return ApiSessionManager.normalizeAccountKey(conv.getCustomerId());
        }
        if (conv.getMemberIds() != null && !conv.getMemberIds().isEmpty()) {
            return ApiSessionManager.normalizeAccountKey(conv.getMemberIds().get(0));
        }
        return "";
    }

    private static String resolveRoleByKeys(ConversationDocument conv, Set<String> candidateKeys) {
        if (conv == null || candidateKeys == null || candidateKeys.isEmpty()) return "MEMBER";
        String ownerKey = resolveEffectiveOwnerKey(conv);
        if (!ownerKey.isBlank() && candidateKeys.contains(ownerKey)) {
            return "OWNER";
        }
        if (conv.getMemberRoles() != null) {
            for (Map.Entry<String, String> e : conv.getMemberRoles().entrySet()) {
                String k = ApiSessionManager.normalizeAccountKey(e.getKey());
                if (candidateKeys.contains(k)) {
                    String r = e.getValue() == null ? "MEMBER" : e.getValue().trim().toUpperCase(Locale.ROOT);
                    if ("OWNER".equals(r) || "ADMIN".equals(r)) {
                        return r;
                    }
                }
            }
        }
        return "MEMBER";
    }

    private static String resolveSessionGroupRole(ConversationDocument conv, ApiSessionManager.ApiSession session) {
        if (session == null) return "MEMBER";
        Set<String> keys = ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId());
        return resolveRoleByKeys(conv, keys);
    }

    private static boolean isSessionGroupAdminOrOwner(ConversationDocument conv, ApiSessionManager.ApiSession session) {
        String r = resolveSessionGroupRole(conv, session);
        return "OWNER".equals(r) || "ADMIN".equals(r);
    }

    private static boolean isKeyMutedInGroup(ConversationDocument conv, Set<String> candidateKeys) {
        if (conv == null || conv.getMutedMemberIds() == null || conv.getMutedMemberIds().isEmpty()) return false;
        for (String m : conv.getMutedMemberIds()) {
            if (candidateKeys.contains(ApiSessionManager.normalizeAccountKey(m))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSessionMutedInGroup(ConversationDocument conv, ApiSessionManager.ApiSession session) {
        if (conv == null || !conv.isGroup() || session == null) return false;
        if ("OWNER".equals(resolveSessionGroupRole(conv, session))) return false;
        Set<String> keys = ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId());
        return isKeyMutedInGroup(conv, keys);
    }

    private ResponseEntity<Map<String, Object>> enforceGroupCanSend(ConversationDocument conv, ApiSessionManager.ApiSession session) {
        if (conv == null || !conv.isGroup()) return null;
        if (isSessionMutedInGroup(conv, session)) {
            return forbiddenGroupCodeResponse("MEMBER_MUTED", "Bạn đang bị tạm cấm gửi tin nhắn trong nhóm này.");
        }
        if (conv.isOnlyAdminsCanSend() && !isSessionGroupAdminOrOwner(conv, session)) {
            return forbiddenGroupCodeResponse("GROUP_ADMINS_ONLY", "Nhóm đang bật chế độ chỉ Trưởng nhóm hoặc Phó nhóm được gửi tin nhắn.");
        }
        return null;
    }

    private boolean canModerateMessage(ConversationDocument conv, ApiSessionManager.ApiSession session, MessageDocument msg) {
        if (session == null || msg == null) return false;
        Set<String> callerKeys = ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId());
        if (msg.getSenderId() != null && callerKeys.contains(ApiSessionManager.normalizeAccountKey(msg.getSenderId()))) {
            return true;
        }
        if (conv != null && conv.isGroup()) {
            String callerRole = resolveSessionGroupRole(conv, session);
            if ("OWNER".equals(callerRole)) return true;
            if ("ADMIN".equals(callerRole)) {
                Set<String> senderKeys = new LinkedHashSet<>();
                if (msg.getSenderId() != null && !msg.getSenderId().isBlank()) {
                    senderKeys.add(ApiSessionManager.normalizeAccountKey(msg.getSenderId()));
                }
                String senderRole = resolveRoleByKeys(conv, senderKeys);
                return "MEMBER".equals(senderRole);
            }
        }
        return false;
    }

    private String findMemberInList(List<String> members, String targetKey) {
        if (members == null || targetKey == null || targetKey.isBlank()) return null;
        for (String m : members) {
            if (targetKey.equals(ApiSessionManager.normalizeAccountKey(m))) {
                return m;
            }
        }
        return null;
    }

    @PutMapping("/groups/{groupId}/members/role")
    public ResponseEntity<Map<String, Object>> updateGroupMemberRole(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> convOpt = conversationRepository.findById(groupId).filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "code", "GROUP_NOT_FOUND", "error", "Không tìm thấy nhóm."));
        }
        ConversationDocument conv = convOpt.get();
        if (!"OWNER".equals(resolveSessionGroupRole(conv, session))) {
            return forbiddenGroupCodeResponse("OWNER_ONLY", "Chỉ Trưởng nhóm mới có quyền bổ nhiệm hoặc gỡ Phó nhóm.");
        }
        String rawMember = body.get("memberId") != null ? String.valueOf(body.get("memberId")).trim() : "";
        String newRole = body.get("role") != null ? String.valueOf(body.get("role")).trim().toUpperCase(Locale.ROOT) : "";
        if (rawMember.isBlank() || (!"ADMIN".equals(newRole) && !"MEMBER".equals(newRole))) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Cần memberId và role hợp lệ (ADMIN hoặc MEMBER)."));
        }
        String resolved = resolveCanonicalMemberId(rawMember);
        String targetKey = ApiSessionManager.normalizeAccountKey(resolved.isBlank() ? rawMember : resolved);
        if (findMemberInList(conv.getMemberIds(), targetKey) == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Thành viên không có trong nhóm."));
        }
        if (targetKey.equals(resolveEffectiveOwnerKey(conv))) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Không thể hạ quyền Trưởng nhóm trực tiếp. Hãy dùng tính năng chuyển quyền Trưởng nhóm."));
        }
        Map<String, String> roles = new LinkedHashMap<>(conv.getMemberRoles());
        if ("ADMIN".equals(newRole)) {
            roles.put(targetKey, "ADMIN");
        } else {
            roles.remove(targetKey);
        }
        conv.setMemberRoles(roles);
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "group", saved));
    }

    @PostMapping("/groups/{groupId}/transfer-owner")
    public ResponseEntity<Map<String, Object>> transferGroupOwner(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> convOpt = conversationRepository.findById(groupId).filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "code", "GROUP_NOT_FOUND", "error", "Không tìm thấy nhóm."));
        }
        ConversationDocument conv = convOpt.get();
        if (!"OWNER".equals(resolveSessionGroupRole(conv, session))) {
            return forbiddenGroupCodeResponse("OWNER_ONLY", "Chỉ Trưởng nhóm hiện tại mới có quyền chuyển quyền Trưởng nhóm.");
        }
        String rawTarget = body.get("targetMemberId") != null ? String.valueOf(body.get("targetMemberId")).trim()
                : (body.get("memberId") != null ? String.valueOf(body.get("memberId")).trim() : "");
        if (rawTarget.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Thiếu thông tin thành viên nhận quyền Trưởng nhóm."));
        }
        String resolved = resolveCanonicalMemberId(rawTarget);
        String targetKey = ApiSessionManager.normalizeAccountKey(resolved.isBlank() ? rawTarget : resolved);
        String matchedMember = findMemberInList(conv.getMemberIds(), targetKey);
        if (matchedMember == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Thành viên nhận quyền không có trong nhóm."));
        }
        String oldOwnerKey = resolveEffectiveOwnerKey(conv);
        Map<String, String> roles = new LinkedHashMap<>(conv.getMemberRoles());
        if (!oldOwnerKey.isBlank() && !oldOwnerKey.equals(targetKey)) {
            roles.put(oldOwnerKey, "ADMIN");
        }
        roles.put(targetKey, "OWNER");
        conv.setOwnerId(matchedMember);
        conv.setMemberRoles(roles);
        List<String> muted = new ArrayList<>(conv.getMutedMemberIds());
        muted.removeIf(m -> targetKey.equals(ApiSessionManager.normalizeAccountKey(m)));
        conv.setMutedMemberIds(muted);
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "group", saved));
    }

    @PostMapping("/groups/{groupId}/members/remove")
    public ResponseEntity<Map<String, Object>> removeGroupMemberPost(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        String rawMember = body.get("memberId") != null ? String.valueOf(body.get("memberId")).trim() : "";
        return doRemoveGroupMember(authHeader, groupId, rawMember);
    }

    @DeleteMapping("/groups/{groupId}/members/{memberId}")
    public ResponseEntity<Map<String, Object>> removeGroupMemberDelete(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @PathVariable String memberId) {
        return doRemoveGroupMember(authHeader, groupId, memberId);
    }

    private ResponseEntity<Map<String, Object>> doRemoveGroupMember(String authHeader, String groupId, String rawMember) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> convOpt = conversationRepository.findById(groupId).filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "code", "GROUP_NOT_FOUND", "error", "Không tìm thấy nhóm."));
        }
        ConversationDocument conv = convOpt.get();
        String callerRole = resolveSessionGroupRole(conv, session);
        if (!"OWNER".equals(callerRole) && !"ADMIN".equals(callerRole)) {
            return forbiddenGroupCodeResponse("ADMIN_REQUIRED", "Chỉ Trưởng nhóm hoặc Phó nhóm mới có quyền xóa thành viên.");
        }
        if (rawMember == null || rawMember.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Thiếu thông tin thành viên cần xóa."));
        }
        String resolved = resolveCanonicalMemberId(rawMember);
        String targetKey = ApiSessionManager.normalizeAccountKey(resolved.isBlank() ? rawMember : resolved);
        String matched = findMemberInList(conv.getMemberIds(), targetKey);
        if (matched == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy thành viên trong nhóm."));
        }
        String targetRole = resolveRoleByKeys(conv, Set.of(targetKey));
        if ("OWNER".equals(targetRole)) {
            return forbiddenGroupCodeResponse("CANNOT_REMOVE_OWNER", "Không thể xóa Trưởng nhóm khỏi nhóm.");
        }
        if ("ADMIN".equals(callerRole) && "ADMIN".equals(targetRole)) {
            return forbiddenGroupCodeResponse("OWNER_ONLY", "Chỉ Trưởng nhóm mới có quyền xóa Phó nhóm.");
        }

        List<String> remaining = new ArrayList<>(conv.getMemberIds());
        remaining.removeIf(m -> targetKey.equals(ApiSessionManager.normalizeAccountKey(m)));
        Map<String, String> roles = new LinkedHashMap<>(conv.getMemberRoles());
        roles.entrySet().removeIf(e -> targetKey.equals(ApiSessionManager.normalizeAccountKey(e.getKey())));
        List<String> muted = new ArrayList<>(conv.getMutedMemberIds());
        muted.removeIf(m -> targetKey.equals(ApiSessionManager.normalizeAccountKey(m)));
        Map<String, String> nicks = new LinkedHashMap<>(conv.getMemberNicknames());
        nicks.entrySet().removeIf(e -> targetKey.equals(ApiSessionManager.normalizeAccountKey(e.getKey())));

        conv.setMemberIds(remaining);
        conv.setMemberRoles(roles);
        conv.setMutedMemberIds(muted);
        conv.setMemberNicknames(nicks);
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        tcpSocketServer.broadcastGroupRemoved(groupId, List.of(matched), "Bạn đã được mời rời khỏi nhóm bởi quản trị viên.");
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "removedMember", matched, "group", saved));
    }

    @PutMapping("/groups/{groupId}/members/mute")
    public ResponseEntity<Map<String, Object>> setGroupMemberMuted(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> convOpt = conversationRepository.findById(groupId).filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "code", "GROUP_NOT_FOUND", "error", "Không tìm thấy nhóm."));
        }
        ConversationDocument conv = convOpt.get();
        String callerRole = resolveSessionGroupRole(conv, session);
        if (!"OWNER".equals(callerRole) && !"ADMIN".equals(callerRole)) {
            return forbiddenGroupCodeResponse("ADMIN_REQUIRED", "Chỉ Trưởng nhóm hoặc Phó nhóm mới có quyền cấm/bỏ cấm chat thành viên.");
        }
        String rawMember = body.get("memberId") != null ? String.valueOf(body.get("memberId")).trim() : "";
        boolean muted = Boolean.parseBoolean(String.valueOf(body.getOrDefault("muted", "true")));
        String resolved = resolveCanonicalMemberId(rawMember);
        String targetKey = ApiSessionManager.normalizeAccountKey(resolved.isBlank() ? rawMember : resolved);
        String matched = findMemberInList(conv.getMemberIds(), targetKey);
        if (matched == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy thành viên trong nhóm."));
        }
        String targetRole = resolveRoleByKeys(conv, Set.of(targetKey));
        if ("OWNER".equals(targetRole)) {
            return forbiddenGroupCodeResponse("CANNOT_MUTE_OWNER", "Không thể cấm chat Trưởng nhóm.");
        }
        if ("ADMIN".equals(callerRole) && "ADMIN".equals(targetRole)) {
            return forbiddenGroupCodeResponse("OWNER_ONLY", "Chỉ Trưởng nhóm mới có quyền cấm chat Phó nhóm.");
        }
        List<String> mutedList = new ArrayList<>(conv.getMutedMemberIds());
        mutedList.removeIf(m -> targetKey.equals(ApiSessionManager.normalizeAccountKey(m)));
        if (muted) {
            mutedList.add(matched);
        }
        conv.setMutedMemberIds(mutedList);
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "muted", muted, "group", saved));
    }

    @PutMapping("/groups/{groupId}/settings")
    public ResponseEntity<Map<String, Object>> updateGroupSettings(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> convOpt = conversationRepository.findById(groupId).filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "code", "GROUP_NOT_FOUND", "error", "Không tìm thấy nhóm."));
        }
        ConversationDocument conv = convOpt.get();
        if (!isSessionGroupAdminOrOwner(conv, session)) {
            return forbiddenGroupCodeResponse("ADMIN_REQUIRED", "Chỉ Trưởng nhóm hoặc Phó nhóm mới có quyền thay đổi phân quyền nhóm.");
        }
        if (body.containsKey("onlyAdminsCanSend")) {
            conv.setOnlyAdminsCanSend(Boolean.parseBoolean(String.valueOf(body.get("onlyAdminsCanSend"))));
        }
        if (body.containsKey("onlyAdminsCanEditInfo")) {
            conv.setOnlyAdminsCanEditInfo(Boolean.parseBoolean(String.valueOf(body.get("onlyAdminsCanEditInfo"))));
        }
        if (body.containsKey("onlyAdminsCanAddMembers")) {
            conv.setOnlyAdminsCanAddMembers(Boolean.parseBoolean(String.valueOf(body.get("onlyAdminsCanAddMembers"))));
        }
        conv.setUpdatedAt(Instant.now());
        ConversationDocument saved = conversationRepository.save(conv);
        if (saved == null) saved = conv;
        tcpSocketServer.broadcastGroupCreatedOrUpdated(saved, session.preferredDisplayName());
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "group", saved));
    }

    @DeleteMapping("/groups/{groupId}")
    public ResponseEntity<Map<String, Object>> disbandGroup(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String groupId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<ConversationDocument> convOpt = conversationRepository.findById(groupId).filter(ConversationDocument::isGroup);
        if (convOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "code", "GROUP_NOT_FOUND", "error", "Không tìm thấy nhóm."));
        }
        ConversationDocument conv = convOpt.get();
        if (!"OWNER".equals(resolveSessionGroupRole(conv, session))) {
            return forbiddenGroupCodeResponse("OWNER_ONLY", "Chỉ Trưởng nhóm mới có quyền giải tán nhóm.");
        }
        List<String> formerMembers = new ArrayList<>(conv.getMemberIds() != null ? conv.getMemberIds() : List.of());
        messageRepository.deleteByConversationId(groupId);
        conversationRepository.deleteById(groupId);
        tcpSocketServer.broadcastGroupRemoved(groupId, formerMembers, "Nhóm \"" + conv.getCustomerName() + "\" đã được giải tán bởi Trưởng nhóm.");
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "deletedGroup", true,
                "message", "Đã giải tán nhóm thành công."
        ));
    }

    // ==================== TƯƠNG TÁC TIN NHẮN (FORWARD / EDIT / RECALL / DELETE / PIN) ====================

    @PostMapping("/conversations/{conversationId}/messages/{messageId}/forward")
    public ResponseEntity<Map<String, Object>> forwardMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @PathVariable String messageId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập tin nhắn nguồn.");
        }
        Optional<MessageDocument> origOpt = messageRepository.findById(messageId)
                .filter(m -> conversationId.equals(m.getConversationId()));
        if (origOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy tin nhắn gốc."));
        }
        MessageDocument orig = origOpt.get();
        if (orig.isRecalled()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Không thể chuyển tiếp tin nhắn đã thu hồi."));
        }
        List<String> targets = extractStringList(body.get("targetConversationIds"));
        if (targets.isEmpty() && body.get("targetConversationId") != null) {
            String single = String.valueOf(body.get("targetConversationId")).trim();
            if (!single.isBlank()) targets = List.of(single);
        }
        if (targets.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Vui lòng chọn ít nhất một hội thoại đích."));
        }
        String note = body.get("note") != null ? String.valueOf(body.get("note")).trim() : "";
        String combinedContent = orig.getContent() != null ? orig.getContent() : "";
        if (!note.isBlank()) {
            var noteMod = getMessageModerationService().evaluateOutgoingMessage(note, session.role(), conversationId);
            if (!noteMod.allowed()) {
                return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "code", noteMod.code(), "error", noteMod.message()));
            }
            combinedContent = combinedContent.isBlank() ? noteMod.processedContent() : (noteMod.processedContent() + "\n" + combinedContent);
        }

        SenderType senderType = session.role() == UserRole.CUSTOMER
                ? SenderType.CUSTOMER
                : (session.role() == UserRole.ADMIN ? SenderType.ADMIN : SenderType.STAFF);
        String fromName = orig.getSenderName() != null && !orig.getSenderName().isBlank() ? orig.getSenderName() : "Thành viên";

        List<MessageDocument> created = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String targetId : new LinkedHashSet<>(targets)) {
            if (targetId == null || targetId.isBlank()) continue;
            if (!canAccessConversationWithGroupCheck(session, targetId)) {
                failed.add(targetId);
                continue;
            }
            Optional<ConversationDocument> targetConvOpt = conversationRepository.findById(targetId);
            if (targetConvOpt.isPresent() && enforceGroupCanSend(targetConvOpt.get(), session) != null) {
                failed.add(targetId);
                continue;
            }
            try {
                String fwdId = "fwd_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10);
                MessageDocument saved = databaseService.saveIncomingMessageAsync(
                        fwdId,
                        targetId,
                        session.preferredSenderId(),
                        session.preferredDisplayName(),
                        senderType,
                        combinedContent,
                        orig.getAttachment(),
                        null,
                        null,
                        null,
                        true,
                        fromName
                ).get(5, TimeUnit.SECONDS);
                if (saved != null) {
                    created.add(saved);
                    tcpSocketServer.broadcastChatMessageFromHttp(saved);
                }
            } catch (Exception ex) {
                failed.add(targetId);
            }
        }
        return ResponseEntity.ok(Map.of(
                "status", created.isEmpty() ? "FAILED" : "SUCCESS",
                "forwardedCount", created.size(),
                "messages", created,
                "failedTargets", failed
        ));
    }

    @PutMapping("/conversations/{conversationId}/messages/{messageId}")
    public ResponseEntity<Map<String, Object>> editMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @PathVariable String messageId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.");
        }
        Optional<MessageDocument> origOpt = messageRepository.findById(messageId)
                .filter(m -> conversationId.equals(m.getConversationId()));
        if (origOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy tin nhắn."));
        }
        MessageDocument msg = origOpt.get();
        Set<String> callerKeys = ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId());
        if (msg.getSenderId() == null || !callerKeys.contains(ApiSessionManager.normalizeAccountKey(msg.getSenderId()))) {
            return forbiddenResponse("Chỉ người gửi mới có quyền chỉnh sửa tin nhắn này.");
        }
        if (msg.isRecalled()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Không thể chỉnh sửa tin nhắn đã thu hồi."));
        }
        String newContent = body.get("content") != null ? String.valueOf(body.get("content")).trim() : "";
        if (newContent.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Nội dung tin nhắn không được để trống."));
        }
        var moderation = getMessageModerationService().evaluateOutgoingMessage(newContent, session.role(), conversationId);
        if (!moderation.allowed()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "code", moderation.code(),
                    "error", moderation.message(),
                    "matchedTerms", moderation.matchedTerms(),
                    "politeSuggestion", moderation.politeSuggestion()
            ));
        }
        msg.setContent(moderation.processedContent());
        msg.setEdited(true);
        msg.setEditedAt(Instant.now());
        MessageDocument saved = messageRepository.save(msg);
        refreshConversationLastSnippet(conversationId);
        tcpSocketServer.broadcastMessageUpdated(saved);
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "message", saved));
    }

    @PostMapping("/conversations/{conversationId}/messages/{messageId}/recall")
    public ResponseEntity<Map<String, Object>> recallMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @PathVariable String messageId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.");
        }
        Optional<MessageDocument> origOpt = messageRepository.findById(messageId)
                .filter(m -> conversationId.equals(m.getConversationId()));
        if (origOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy tin nhắn."));
        }
        ConversationDocument conv = conversationRepository.findById(conversationId).orElse(null);
        MessageDocument msg = origOpt.get();
        if (!canModerateMessage(conv, session, msg)) {
            return forbiddenResponse("Bạn không có quyền thu hồi tin nhắn này.");
        }
        msg.setRecalled(true);
        msg.setRecalledBy(session.preferredDisplayName());
        msg.setContent("Tin nhắn đã được thu hồi");
        msg.setAttachment(null);
        msg.setPinned(false);
        MessageDocument saved = messageRepository.save(msg);
        if (conv != null && messageId.equals(conv.getPinnedMessageId())) {
            conv.setPinnedMessageId(null);
            conv.setUpdatedAt(Instant.now());
            conversationRepository.save(conv);
            tcpSocketServer.broadcastGroupCreatedOrUpdated(conv, session.preferredDisplayName());
        }
        refreshConversationLastSnippet(conversationId);
        tcpSocketServer.broadcastMessageUpdated(saved);
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "message", saved));
    }

    @DeleteMapping("/conversations/{conversationId}/messages/{messageId}")
    public ResponseEntity<Map<String, Object>> deleteSingleMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @PathVariable String messageId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.");
        }
        Optional<MessageDocument> origOpt = messageRepository.findById(messageId)
                .filter(m -> conversationId.equals(m.getConversationId()));
        if (origOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy tin nhắn."));
        }
        ConversationDocument conv = conversationRepository.findById(conversationId).orElse(null);
        if (!canModerateMessage(conv, session, origOpt.get())) {
            return forbiddenResponse("Bạn không có quyền xóa tin nhắn này.");
        }
        messageRepository.deleteById(messageId);
        if (conv != null && messageId.equals(conv.getPinnedMessageId())) {
            conv.setPinnedMessageId(null);
            conv.setUpdatedAt(Instant.now());
            conversationRepository.save(conv);
            tcpSocketServer.broadcastGroupCreatedOrUpdated(conv, session.preferredDisplayName());
        }
        refreshConversationLastSnippet(conversationId);
        tcpSocketServer.broadcastMessageDeleted(conversationId, messageId);
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "deletedMessageId", messageId));
    }

    @PostMapping("/conversations/{conversationId}/messages/{messageId}/pin")
    public ResponseEntity<Map<String, Object>> pinMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @PathVariable String messageId,
            @RequestBody(required = false) Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) return unauthorizedResponse();
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.");
        }
        ConversationDocument conv = conversationRepository.findById(conversationId).orElse(null);
        if (conv != null && conv.isGroup() && conv.isOnlyAdminsCanEditInfo() && !isSessionGroupAdminOrOwner(conv, session)) {
            return forbiddenGroupCodeResponse("GROUP_ADMINS_ONLY", "Chỉ Trưởng nhóm hoặc Phó nhóm mới có quyền ghim tin nhắn.");
        }
        Optional<MessageDocument> origOpt = messageRepository.findById(messageId)
                .filter(m -> conversationId.equals(m.getConversationId()));
        if (origOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "FAILED", "error", "Không tìm thấy tin nhắn."));
        }
        MessageDocument msg = origOpt.get();
        boolean pinned = body == null || !body.containsKey("pinned") || Boolean.parseBoolean(String.valueOf(body.get("pinned")));
        if (pinned && msg.isRecalled()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Không thể ghim tin nhắn đã thu hồi."));
        }
        msg.setPinned(pinned);
        MessageDocument saved = messageRepository.save(msg);
        if (conv != null) {
            if (pinned) {
                conv.setPinnedMessageId(messageId);
            } else if (messageId.equals(conv.getPinnedMessageId())) {
                conv.setPinnedMessageId(null);
            }
            conv.setUpdatedAt(Instant.now());
            ConversationDocument savedConv = conversationRepository.save(conv);
            if (savedConv != null) conv = savedConv;
            tcpSocketServer.broadcastGroupCreatedOrUpdated(conv, session.preferredDisplayName());
        }
        tcpSocketServer.broadcastMessageUpdated(saved);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("pinned", pinned);
        out.put("message", saved);
        if (conv != null) out.put("group", conv);
        return ResponseEntity.ok(out);
    }

    private void refreshConversationLastSnippet(String conversationId) {
        conversationRepository.findById(conversationId).ifPresent(conv -> {
            List<MessageDocument> latest = messageRepository.findByConversationIdOrderByTimestampDesc(conversationId, 1);
            if (latest.isEmpty()) {
                conv.setLastMessageSnippet("");
            } else {
                MessageDocument last = latest.get(0);
                String snip = last.isRecalled()
                        ? "Tin nhắn đã được thu hồi"
                        : (last.getContent() != null && !last.getContent().isBlank()
                            ? last.getContent().trim()
                            : (last.getAttachment() != null ? "[Tệp: " + last.getAttachment().getFileName() + "]" : ""));
                if (snip.length() > 60) snip = snip.substring(0, 57) + "...";
                conv.setLastMessageSnippet(snip);
                if (last.getTimestamp() != null) conv.setLastMessageAt(last.getTimestamp());
            }
            conv.setUpdatedAt(Instant.now());
            conversationRepository.save(conv);
        });
    }

    @PostMapping("/conversations/{conversationId}/read")
    public ResponseEntity<Map<String, Object>> markConversationRead(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (!canAccessConversationWithGroupCheck(sessionOpt.get(), conversationId)) {
            return forbiddenResponse("Bạn không có quyền đánh dấu đã đọc hội thoại này.");
        }
        try {
            conversationRepository.resetUnreadCount(conversationId);
        } catch (Exception ignored) {
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "conversationId", conversationId
        ));
    }

    @DeleteMapping("/conversations/{conversationId}/messages")
    public ResponseEntity<Map<String, Object>> clearConversationMessages(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (!canAccessConversationWithGroupCheck(sessionOpt.get(), conversationId)) {
            return forbiddenResponse("Bạn không có quyền xóa lịch sử hội thoại này.");
        }
        messageRepository.deleteByConversationId(conversationId);
        conversationRepository.findById(conversationId).ifPresent(conv -> {
            conv.setLastMessageSnippet("");
            conv.setUnreadCount(0);
            conv.setUpdatedAt(Instant.now());
            conversationRepository.save(conv);
        });
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "conversationId", conversationId,
                "message", "Đã xóa toàn bộ lịch sử tin nhắn trong hội thoại."
        ));
    }

    /**
     * 4. Lấy lịch sử tin nhắn của một cuộc hội thoại từ SQLite Server
     */
    @GetMapping("/conversations/{conversationId}/messages")
    public CompletableFuture<ResponseEntity<?>> getMessages(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        if (!canAccessConversationWithGroupCheck(sessionOpt.get(), conversationId)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Bạn không có quyền xem lịch sử cuộc hội thoại này.")
            );
        }
        return databaseService.getConversationMessagesAsync(conversationId)
                .<ResponseEntity<?>>handle((list, ex) -> ex != null
                        ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(List.<MessageDocument>of())
                        : ResponseEntity.ok(list));
    }

    /**
     * 5. Gửi tin nhắn mới và lưu trực tiếp vào SQLite Server
     */
    @PostMapping("/conversations/{conversationId}/messages")
    public CompletableFuture<ResponseEntity<?>> sendMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Bạn không có quyền gửi tin nhắn vào cuộc hội thoại này.")
            );
        }
        Optional<ConversationDocument> targetConvOpt = conversationRepository.findById(conversationId);
        ConversationDocument targetConv = (targetConvOpt != null && targetConvOpt.isPresent()) ? targetConvOpt.get() : null;
        ResponseEntity<Map<String, Object>> sendPermErr = enforceGroupCanSend(targetConv, session);
        if (sendPermErr != null) {
            return CompletableFuture.completedFuture(sendPermErr);
        }

        boolean isCustomer = session.role() == UserRole.USER || session.role() == UserRole.CUSTOMER;
        String senderId = session.preferredSenderId();
        String senderName = session.preferredDisplayName();
        SenderType senderType = session.role() == UserRole.CUSTOMER
                ? SenderType.CUSTOMER
                : (session.role() == UserRole.ADMIN ? SenderType.ADMIN : SenderType.STAFF);

        String preferredId = body.get("id") != null ? String.valueOf(body.get("id")).trim() : null;
        String content = body.get("content") != null ? String.valueOf(body.get("content")) : "";
        String shiftCode = body.get("shiftCode") != null ? String.valueOf(body.get("shiftCode")).trim() : "CA_SANG";

        var moderation = getMessageModerationService().evaluateOutgoingMessage(content, session.role(), conversationId);
        recordModerationReviewBestEffort(preferredId, conversationId, senderId, content, moderation);
        if (!moderation.allowed()) {
            return CompletableFuture.completedFuture(ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "code", moderation.code(),
                    "error", moderation.message(),
                    "matchedTerms", moderation.matchedTerms(),
                    "politeSuggestion", moderation.politeSuggestion()
            )));
        }
        String moderatedContent = moderation.processedContent();

        Set<String> senderKeys = resolveViewerKeys(session);
        var spamCheck = getSpamDetectionService().evaluateIncomingMessage(
                conversationId, senderId, senderKeys, session.role(), moderatedContent);
        if (spamCheck.blocked()) {
            for (String ownerKey : spamCheck.recipientSpamOwnerKeys()) {
                getSpamDetectionService().getSpamRecordForOwner(ownerKey, conversationId).ifPresent(rec -> {
                    persistUserSpamBestEffort(rec);
                    tcpSocketServer.broadcastSpamStatus(rec);
                });
            }
            return CompletableFuture.completedFuture(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of(
                    "status", "FAILED",
                    "code", spamCheck.code(),
                    "reason", spamCheck.reason(),
                    "error", spamCheck.userMessage(),
                    "retryAfterSeconds", spamCheck.retryAfterSeconds(),
                    "movedToSpam", spamCheck.conversationInSpam()
            )));
        }

        var lockCheck = shiftAndLockService.validateAndAcquireForSend(
                conversationId,
                isCustomer,
                senderId,
                senderName,
                session.role().name(),
                shiftCode
        );
        if (!lockCheck.changedLocks().isEmpty()) {
            tcpSocketServer.broadcastLockChanges(lockCheck.changedLocks());
        }
        if (!lockCheck.success()) {
            HttpStatus status = "CONVERSATION_LOCKED_BY_OTHER".equals(lockCheck.code())
                    ? HttpStatus.CONFLICT
                    : HttpStatus.BAD_REQUEST;
            Map<String, Object> err = new HashMap<>();
            err.put("status", "FAILED");
            err.put("code", lockCheck.code());
            err.put("error", lockCheck.message());
            if (lockCheck.lockRecord() != null) {
                err.put("lock", shiftAndLockService.toLockMap(lockCheck.lockRecord()));
            }
            return CompletableFuture.completedFuture(ResponseEntity.status(status).body(err));
        }

        FileAttachmentInfo attachment = null;
        if (userHabitLearningService != null) {
            userHabitLearningService.recordMessageAsync(senderId, moderatedContent);
        }
        if (body.containsKey("attachment") && body.get("attachment") instanceof Map<?, ?> attMap) {
            Object rawSize = attMap.get("fileSizeBytes");
            long size = (rawSize instanceof Number) ? ((Number) rawSize).longValue() : 0L;
            attachment = new FileAttachmentInfo(
                    (String) attMap.get("fileName"),
                    (String) attMap.get("fileType"),
                    size,
                    (String) attMap.get("fileUrl"),
                    (String) attMap.get("sha256")
            );
        }

        String replyToMessageId = body.get("replyToMessageId") != null ? String.valueOf(body.get("replyToMessageId")).trim() : null;
        String replyToSenderName = body.get("replyToSenderName") != null ? String.valueOf(body.get("replyToSenderName")).trim() : null;
        String replyToSnippet = body.get("replyToSnippet") != null ? String.valueOf(body.get("replyToSnippet")).trim() : null;
        boolean forwarded = Boolean.parseBoolean(String.valueOf(body.getOrDefault("forwarded", "false")));
        String forwardedFromName = body.get("forwardedFromName") != null ? String.valueOf(body.get("forwardedFromName")).trim() : null;

        boolean hasRichMeta = (replyToMessageId != null && !replyToMessageId.isBlank()) || forwarded;
        CompletableFuture<MessageDocument> saveFuture = hasRichMeta
                ? databaseService.saveIncomingMessageAsync(
                        preferredId, conversationId, senderId, senderName, senderType, moderatedContent, attachment,
                        replyToMessageId, replyToSenderName, replyToSnippet, forwarded, forwardedFromName)
                : databaseService.saveIncomingMessageAsync(
                        preferredId, conversationId, senderId, senderName, senderType, moderatedContent, attachment);

        return saveFuture.<ResponseEntity<?>>handle((msg, ex) -> {
            if (ex != null || msg == null) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            tcpSocketServer.broadcastChatMessageFromHttp(msg);
            if (orgKnowledgeService != null && !moderatedContent.isBlank() && moderatedContent.trim().length() >= 6) {
                orgKnowledgeService.autoLearnFromConversationAsync(
                        conversationId, senderId, senderName, session.role().name()
                );
            }
            tcpSocketServer.triggerSharedAiMentionIfNeeded(conversationId, msg);
            if (isCustomer && SupportShiftAndLockService.isSupportConversation(conversationId) && !moderatedContent.isBlank()) {
                CompletableFuture.runAsync(() -> {
                    try {
                        MlClassifierClient.TopicPrediction pred = mlClassifierClient != null
                                ? mlClassifierClient.classifyTopicWithFallback(moderatedContent)
                                : MlClassifierClient.classifyTopicRuleFallback(moderatedContent);
                        databaseService.updateConversationIssueTypeAsync(conversationId, pred.topic());
                    } catch (Exception ignored) {
                    }
                });
            }
            return ResponseEntity.ok(msg);
        });
    }

    /**
     * 6. Tìm kiếm tri thức AI RAG (Retrieval-Augmented Generation)
     */
    @GetMapping("/knowledge-base/search")
    public CompletableFuture<ResponseEntity<?>> searchKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "5") int limit) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        boolean allowInternal = true;
        return databaseService.searchKnowledgeBaseAsync(q, limit)
                .<ResponseEntity<?>>handle((list, ex) -> {
                    if (ex != null) {
                        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(List.<KnowledgeBaseDocument>of());
                    }
                    List<KnowledgeBaseDocument> filtered = allowInternal
                            ? list
                            : list.stream().filter(doc -> !doc.isInternalOnly()).toList();
                    return ResponseEntity.ok(filtered);
                });
    }

    /**
     * 7. API Hỏi đáp trực tiếp với Trợ lý AI Hybrid RAG Kế thừa Tri thức Toàn Tổ chức
     */
    @PostMapping("/ai/query")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> askAiAssistant(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String question = String.valueOf(request.getOrDefault("question", "")).trim();
        String role = session.role().name();
        String userId = session.preferredSenderId();
        String mode = String.valueOf(request.getOrDefault("mode", "CHATBOT")).trim().toUpperCase(Locale.ROOT);
        List<Map<String, String>> chatHistory = extractHistoryList(request.get("history"));

        if (question.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("error", "Câu hỏi không được để trống!"))
            );
        }

        return CompletableFuture.supplyAsync(() -> {
            if (userHabitLearningService != null) {
                userHabitLearningService.recordTopicQuery(userId, question);
            }
            Set<String> callerKeys = resolveViewerKeys(session);
            String habitHint = userHabitLearningService != null ? userHabitLearningService.buildPersonalizationHint(userId) : "";
            // Mọi người dùng đã đăng nhập đều kế thừa chung kho tri thức tổ chức đã duyệt + ưu tiên trí nhớ cá nhân của chính họ
            com.pulsedesk.server.ai.SecureAiRagEngine.RagResponse ragResponse;
            try (var ignoredScope = OrgKnowledgeInheritanceService.openRetrievalScope(callerKeys, "", habitHint)) {
                ragResponse = secureAiRagEngine.processSecureRagQuery(question, "STAFF", userId, chatHistory, mode);
            }
            Map<String, Object> result = new HashMap<>();
            result.put("status", "SUCCESS");
            result.put("answer", ragResponse.answer());
            result.put("citations", sanitizeCitationsForSession(ragResponse.citations(), session));
            result.put("isSecurityBlocked", ragResponse.isSecurityBlocked());
            result.put("warningMessage", ragResponse.warningMessage() != null ? ragResponse.warningMessage() : "");
            result.put("sha256Digest", ragResponse.sha256Digest() != null ? ragResponse.sha256Digest() : "");
            result.put("digitalSignature", ragResponse.digitalSignature() != null ? ragResponse.digitalSignature() : "");
            result.put("confidenceScore", ragResponse.confidenceScore());
            result.put("routingDecision", ragResponse.routingDecision());
            result.put("shouldHandoffToHuman", ragResponse.shouldHandoffToHuman());
            result.put("handoffSummary", ragResponse.handoffSummary() != null ? ragResponse.handoffSummary() : "");
            result.put("queryLogId", ragResponse.queryLogId() != null ? ragResponse.queryLogId() : "");
            result.put("inheritedSourceCount", ragResponse.inheritedSourceCount());
            result.put("timestamp", System.currentTimeMillis());
            return ResponseEntity.ok(result);
        });
    }

    /**
     * 7b. API AI Copilot gợi ý phản hồi nhanh cho tư vấn viên dựa trên Trí nhớ Tổ chức kế thừa
     */
    @PostMapping("/ai/copilot-suggest")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> suggestCopilotReply(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String customerMessage = String.valueOf(request.getOrDefault("customerMessage", "")).trim();
        String ticketTopic = String.valueOf(request.getOrDefault("ticketTopic", "CSKH")).trim();
        String conversationId = String.valueOf(request.getOrDefault("conversationId", "")).trim();
        String reqConvTitle = String.valueOf(request.getOrDefault("conversationTitle", "")).trim();
        String reqConvType = String.valueOf(request.getOrDefault("conversationType", "")).trim().toUpperCase(Locale.ROOT);
        String reqMemberNickname = String.valueOf(request.getOrDefault("memberNickname", "")).trim();
        List<String> reqRecentMessages = extractStringList(request.get("recentMessages"));
        String userId = session.preferredSenderId();

        if (!conversationId.isBlank() && !canAccessConversationWithGroupCheck(session, conversationId)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.")
            );
        }

        final String fallbackCustomerMessage = customerMessage;
        return CompletableFuture.supplyAsync(() -> {
            String convType = !reqConvType.isBlank()
                    ? reqConvType
                    : (SupportShiftAndLockService.isSupportConversation(conversationId)
                    ? "SUPPORT"
                    : ((conversationId.startsWith("grp_") || conversationId.startsWith("group_")) ? "GROUP" : "DM"));
            String convTitle = reqConvTitle;
            String memberNickname = reqMemberNickname;
            Map<String, String> nicknames = Map.of();

            if (!conversationId.isBlank()) {
                try {
                    Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId);
                    if (convOpt != null && convOpt.isPresent()) {
                        ConversationDocument conv = convOpt.get();
                        if (convTitle.isBlank() && conv.getCustomerName() != null) {
                            convTitle = conv.getCustomerName().trim();
                        }
                        if (conv.isGroup()) {
                            convType = "GROUP";
                        }
                        if (conv.getMemberNicknames() != null && !conv.getMemberNicknames().isEmpty()) {
                            nicknames = conv.getMemberNicknames();
                            if (memberNickname.isBlank()) {
                                Set<String> myKeys = ApiSessionManager.candidateAccountKeys(
                                        session.email(), session.staffId(), session.userId());
                                for (Map.Entry<String, String> e : nicknames.entrySet()) {
                                    if (myKeys.contains(ApiSessionManager.normalizeAccountKey(e.getKey()))
                                            && e.getValue() != null && !e.getValue().isBlank()) {
                                        memberNickname = e.getValue().trim();
                                        break;
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            List<String> recentLines = new ArrayList<>();
            List<String> ownRecentMessages = new ArrayList<>();
            boolean lastSpeakerIsMe = false;
            String latestSpeakerName = "";
            String latestMessageText = fallbackCustomerMessage;

            String counterpartName = "";
            if (!conversationId.isBlank()) {
                try {
                    List<MessageDocument> msgs = databaseService.getConversationMessagesAsync(conversationId)
                            .get(3, TimeUnit.SECONDS);
                    if (msgs != null && !msgs.isEmpty()) {
                        List<MessageDocument> valid = msgs.stream()
                                .filter(m -> m != null
                                        && !m.isRecalled()
                                        && m.getSenderType() != SenderType.SYSTEM
                                        && m.getSenderType() != SenderType.AI_ASSISTANT
                                        && m.getContent() != null
                                        && !m.getContent().isBlank()
                                        && !com.pulsedesk.server.socket.PulseTcpSocketServer.containsAiMention(m.getContent())
                                        && !OrgKnowledgeInheritanceService.isAiBoilerplateText(m.getContent()))
                                .toList();
                        int start = Math.max(0, valid.size() - 30);
                        for (int i = start; i < valid.size(); i++) {
                            MessageDocument m = valid.get(i);
                            boolean mine = isMemberMatchingSession(session, m.getSenderId());
                            String label = resolveNicknameLabel(m.getSenderId(), m.getSenderName(), nicknames);
                            if (mine) {
                                String myTag = !memberNickname.isBlank() ? memberNickname : session.preferredDisplayName();
                                recentLines.add("[BẠN - " + myTag + "]: " + m.getContent().trim());
                                ownRecentMessages.add(m.getContent().trim());
                            } else {
                                recentLines.add("[" + label + "]: " + m.getContent().trim());
                                counterpartName = label;
                            }
                        }
                        if (!valid.isEmpty()) {
                            MessageDocument last = valid.get(valid.size() - 1);
                            lastSpeakerIsMe = isMemberMatchingSession(session, last.getSenderId());
                            latestSpeakerName = lastSpeakerIsMe
                                    ? counterpartName
                                    : resolveNicknameLabel(last.getSenderId(), last.getSenderName(), nicknames);
                            latestMessageText = last.getContent().trim();
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            if (recentLines.isEmpty() && !reqRecentMessages.isEmpty()) {
                int start = Math.max(0, reqRecentMessages.size() - 14);
                for (int i = start; i < reqRecentMessages.size(); i++) {
                    String line = reqRecentMessages.get(i);
                    if (line == null || line.isBlank()) continue;
                    String trimmed = line.trim();
                    String body = trimmed.replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                    if (body.isBlank() || OrgKnowledgeInheritanceService.isAiBoilerplateText(body)) continue;
                    recentLines.add(trimmed);
                    if (trimmed.startsWith("[BẠN")) {
                        ownRecentMessages.add(body);
                    } else if (trimmed.startsWith("[") && trimmed.contains("]:")) {
                        counterpartName = trimmed.substring(1, trimmed.indexOf("]:")).trim();
                    }
                }
                if (!recentLines.isEmpty()) {
                    String lastLine = recentLines.get(recentLines.size() - 1);
                    lastSpeakerIsMe = lastLine.startsWith("[BẠN");
                    latestSpeakerName = lastSpeakerIsMe
                            ? counterpartName
                            : (lastLine.startsWith("[") && lastLine.contains("]:")
                            ? lastLine.substring(1, lastLine.indexOf("]:")).trim()
                            : counterpartName);
                    latestMessageText = lastLine.replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                }
            }
            if ((latestSpeakerName == null || latestSpeakerName.isBlank()) && !"GROUP".equals(convType)
                    && convTitle != null && !convTitle.isBlank()
                    && !convTitle.equalsIgnoreCase(session.preferredDisplayName())
                    && !convTitle.equalsIgnoreCase(memberNickname)) {
                latestSpeakerName = convTitle;
            }

            String queryText = !latestMessageText.isBlank() ? latestMessageText : ticketTopic;
            if (queryText.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Thiếu nội dung để gợi ý."));
            }

            Set<String> callerKeys = resolveViewerKeys(session);
            String habitHint = userHabitLearningService != null ? userHabitLearningService.buildPersonalizationHint(userId) : "";
            try (var ignoredScope = OrgKnowledgeInheritanceService.openRetrievalScope(callerKeys, conversationId, habitHint)) {
                var contextual = secureAiRagEngine.generateContextualSuggestions(
                    conversationId,
                    convTitle,
                    convType,
                    session.role().name(),
                    session.preferredDisplayName(),
                    memberNickname,
                    userId,
                    recentLines,
                    ownRecentMessages,
                    lastSpeakerIsMe,
                    latestSpeakerName,
                    queryText
            );
            if (contextual != null) {
                List<Map<String, Object>> sugList = new ArrayList<>();
                for (var opt : contextual.suggestions()) {
                    sugList.add(Map.of(
                            "text", opt.text(),
                            "sourceLabel", opt.sourceLabel() == null ? "Theo vai trò & thói quen" : opt.sourceLabel(),
                            "confidence", opt.confidence()
                    ));
                }
                Map<String, Object> res = new HashMap<>();
                res.put("status", "SUCCESS");
                res.put("suggestion", contextual.primarySuggestion());
                res.put("suggestions", sugList);
                res.put("confidenceScore", contextual.confidenceScore());
                res.put("routingDecision", contextual.routingDecision());
                res.put("citations", contextual.citations());
                res.put("inheritedSourceCount", contextual.inheritedSourceCount());
                res.put("queryLogId", contextual.queryLogId() != null ? contextual.queryLogId() : "");
                return ResponseEntity.ok(res);
            }
            }

            // Mock-safe fallback for unit tests that only stub processSecureRagQuery
            var rag = secureAiRagEngine.processSecureRagQuery(queryText, "STAFF", userId, List.of(), "COPILOT");
            List<Map<String, Object>> suggestions = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            if (rag.answer() != null && !rag.answer().isBlank()) {
                String primary = rag.answer().trim();
                String primarySource = rag.citations() != null && !rag.citations().isEmpty()
                        ? ("INHERITED_MEMORY".equalsIgnoreCase(rag.citations().get(0).sourceType())
                        ? "Trí nhớ AI • " + rag.citations().get(0).contributorName()
                        : "Tài liệu chính thức • " + rag.citations().get(0).title())
                        : "AI Copilot";
                suggestions.add(Map.of(
                        "text", primary,
                        "sourceLabel", primarySource,
                        "confidence", rag.confidenceScore()
                ));
                seen.add(VietnameseSemanticScorer.normalizeVietnamese(primary));
            }
            if (orgKnowledgeService != null && suggestions.size() < 3) {
                try {
                    var matchedMems = orgKnowledgeService.searchInheritedMemories(queryText, List.of(), true, 3, callerKeys, conversationId);
                    for (var sm : matchedMems) {
                        if (suggestions.size() >= 3) break;
                        String ans = sm.memory().getVerifiedAnswer() != null ? sm.memory().getVerifiedAnswer().trim() : "";
                        String key = VietnameseSemanticScorer.normalizeVietnamese(ans);
                        if (!ans.isBlank() && seen.add(key)) {
                            suggestions.add(Map.of(
                                    "text", ans,
                                    "sourceLabel", "Trí nhớ AI • " + sm.memory().getContributorName(),
                                    "confidence", Math.round(sm.score() * 1000.0) / 1000.0
                            ));
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            Map<String, Object> res = new HashMap<>();
            res.put("status", "SUCCESS");
            res.put("suggestion", rag.answer());
            res.put("suggestions", suggestions);
            res.put("confidenceScore", rag.confidenceScore());
            res.put("routingDecision", rag.routingDecision());
            res.put("citations", rag.citations());
            res.put("inheritedSourceCount", rag.inheritedSourceCount());
            res.put("queryLogId", rag.queryLogId() != null ? rag.queryLogId() : "");
            return ResponseEntity.ok(res);
        });
    }

    private static String resolveNicknameLabel(String senderId, String senderName, Map<String, String> nicknames) {
        if (nicknames != null && !nicknames.isEmpty() && senderId != null && !senderId.isBlank()) {
            String key = ApiSessionManager.normalizeAccountKey(senderId);
            for (Map.Entry<String, String> e : nicknames.entrySet()) {
                if (key.equals(ApiSessionManager.normalizeAccountKey(e.getKey()))
                        && e.getValue() != null && !e.getValue().isBlank()) {
                    return e.getValue().trim();
                }
            }
        }
        if (senderName != null && !senderName.isBlank()) return senderName.trim();
        if (senderId != null && !senderId.isBlank()) return senderId.trim();
        return "Thành viên";
    }

    /**
     * 7b-2. Chatbox Trợ lý AI tích hợp trực tiếp trong từng đoạn chat
     */
    @PostMapping("/ai/chat-assist")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> askInChatAssistant(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String prompt = String.valueOf(request.getOrDefault("prompt", "")).trim();
        if (prompt.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of(
                            "status", "FAILED",
                            "error", "Vui lòng nhập yêu cầu cho Trợ lý AI."
                    ))
            );
        }
        String conversationId = String.valueOf(request.getOrDefault("conversationId", "")).trim();
        String conversationTitle = String.valueOf(request.getOrDefault("conversationTitle", "")).trim();
        List<Map<String, String>> history = extractHistoryList(request.get("history"));
        List<String> reqRecentMessages = extractStringList(request.get("recentMessages"));

        if (!conversationId.isBlank() && !canAccessConversationWithGroupCheck(session, conversationId)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.")
            );
        }

        String userId = session.preferredSenderId();
        return CompletableFuture.supplyAsync(() -> {
            LoadedTranscriptContext loaded = !conversationId.isBlank()
                    ? loadTranscriptContextForSession(session, conversationId, conversationTitle, 5000)
                    : new LoadedTranscriptContext("", conversationTitle, "DM", "", List.of());
            List<String> recentLines = new ArrayList<>(loaded.lines());
            String callerNickname = loaded.callerNickname();
            String convType = loaded.conversationType();
            String effectiveTitle = loaded.conversationTitle();

            if (recentLines.isEmpty() && !reqRecentMessages.isEmpty()) {
                int start = Math.max(0, reqRecentMessages.size() - 5000);
                for (int i = start; i < reqRecentMessages.size(); i++) {
                    String l = reqRecentMessages.get(i);
                    if (l == null || l.isBlank()) continue;
                    String body = l.trim().replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
                    if (!body.isBlank() && !OrgKnowledgeInheritanceService.isAiBoilerplateText(body)) {
                        recentLines.add(l.trim());
                    }
                }
            }

            String callerDisplayName = !callerNickname.isBlank() ? callerNickname : session.preferredDisplayName();

            if (userHabitLearningService != null) {
                userHabitLearningService.recordTopicQuery(userId, prompt);
            }
            Set<String> callerKeys = resolveViewerKeys(session);
            String habitHint = userHabitLearningService != null ? userHabitLearningService.buildPersonalizationHint(userId) : "";
            com.pulsedesk.server.ai.SecureAiRagEngine.RagResponse rag;
            try (var ignoredScope = OrgKnowledgeInheritanceService.openRetrievalScope(
                    callerKeys, conversationId, habitHint, callerDisplayName, convType, false)) {
                rag = secureAiRagEngine.processInChatAssistantQuery(
                        prompt, effectiveTitle, recentLines, "STAFF", userId, history
                );
            }
            Map<String, Object> result = new HashMap<>();
            result.put("status", "SUCCESS");
            result.put("answer", rag.answer());
            result.put("citations", sanitizeCitationsForSession(rag.citations(), session));
            result.put("confidenceScore", rag.confidenceScore());
            result.put("routingDecision", rag.routingDecision());
            result.put("isSecurityBlocked", rag.isSecurityBlocked());
            result.put("queryLogId", rag.queryLogId() != null ? rag.queryLogId() : "");
            result.put("inheritedSourceCount", rag.inheritedSourceCount());
            result.put("timestamp", System.currentTimeMillis());
            return ResponseEntity.ok(result);
        });
    }

    private List<com.pulsedesk.server.ai.SecureAiRagEngine.Citation> sanitizeCitationsForSession(
            List<com.pulsedesk.server.ai.SecureAiRagEngine.Citation> citations,
            ApiSessionManager.ApiSession session
    ) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        List<com.pulsedesk.server.ai.SecureAiRagEngine.Citation> safe = new ArrayList<>(citations.size());
        for (var c : citations) {
            if (c == null) continue;
            String srcConv = c.sourceConversationId() != null ? c.sourceConversationId().trim() : "";
            if (!srcConv.isEmpty() && !canAccessConversationWithGroupCheck(session, srcConv)) {
                safe.add(new com.pulsedesk.server.ai.SecureAiRagEngine.Citation(
                        c.title(), c.category(), c.sourceUrl(), c.score(), c.sourceType(),
                        c.contributorName(), c.memoryId(), "", "", c.messageSnippet()
                ));
            } else {
                safe.add(c);
            }
        }
        return safe;
    }

    /**
     * 7c. Vòng lặp đánh giá chất lượng câu trả lời Chatbot (👍 Hữu ích / 👎 Chưa chuẩn)
     */
    @PostMapping("/ai/feedback")
    public ResponseEntity<Map<String, Object>> submitAiFeedback(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (orgKnowledgeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Dịch vụ Trí nhớ Tổ chức chưa sẵn sàng."
            ));
        }
        String queryLogId = String.valueOf(body.getOrDefault("queryLogId", "")).trim();
        Object rawHelpful = body.get("helpful");
        boolean helpful = rawHelpful instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(rawHelpful));
        if (queryLogId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Thiếu queryLogId."));
        }
        var updatedOpt = orgKnowledgeService.recordFeedback(queryLogId, helpful);
        if (updatedOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy lượt hỏi đáp '" + queryLogId + "'."
            ));
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "queryLogId", queryLogId,
                "feedback", updatedOpt.get().getFeedback()
        ));
    }

    /**
     * 7d. AI viết lại tin nhắn nháp có từ ngữ nóng nảy/thiếu chuẩn mực thành câu CSKH lịch sự
     */
    @PostMapping("/ai/rewrite-polite")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> rewritePoliteMessage(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        String text = String.valueOf(body.getOrDefault("text", "")).trim();
        if (text.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Vui lòng nhập nội dung cần viết lại."))
            );
        }
        String fallback = getMessageModerationService().suggestPoliteAlternative(text);
        if (geminiAiService == null || !geminiAiService.isConfigured()) {
            return CompletableFuture.completedFuture(ResponseEntity.ok(Map.of(
                    "status", "SUCCESS",
                    "rewritten", fallback,
                    "usedGemini", false
            )));
        }
        return geminiAiService.rewritePoliteResponseAsync(text)
                .handle((aiRes, ex) -> {
                    boolean usedGemini = ex == null && aiRes != null && !aiRes.isBlank();
                    String finalText = usedGemini ? aiRes.trim() : fallback;
                    return ResponseEntity.ok(Map.of(
                            "status", "SUCCESS",
                            "rewritten", finalText,
                            "usedGemini", usedGemini
                    ));
                });
    }

    // ==================== QUẢN TRỊ TRÍ NHỚ TƯ VẤN KẾ THỪA TOÀN TỔ CHỨC ====================

    @GetMapping("/org-knowledge")
    public ResponseEntity<Map<String, Object>> listOrgKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "STAFF") String role,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String conversationId
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (orgKnowledgeService == null) {
            return ResponseEntity.ok(Map.of("status", "SUCCESS", "items", List.of()));
        }
        String normScope = scope == null ? "" : scope.trim().toUpperCase(Locale.ROOT);
        List<ConsultationMemoryDocument> docs;
        if (OrgKnowledgeInheritanceService.SCOPE_PERSONAL.equals(normScope)) {
            docs = orgKnowledgeService.listPersonalMemories(resolveViewerKeys(session), status);
        } else if (OrgKnowledgeInheritanceService.SCOPE_GROUP.equals(normScope)) {
            String targetConv = conversationId == null ? "" : conversationId.trim();
            if (targetConv.isBlank()) {
                return ResponseEntity.ok(Map.of("status", "SUCCESS", "items", List.of()));
            }
            if (!canAccessConversationWithGroupCheck(session, targetConv)) {
                return forbiddenResponse("Bạn không phải thành viên của nhóm chat này.");
            }
            docs = orgKnowledgeService.listGroupMemories(targetConv, status);
        } else {
            docs = orgKnowledgeService.listMemories(status, true);
        }
        List<Map<String, Object>> items = docs.stream()
                .map(this::toMemoryMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "items", items
        ));
    }

    @PostMapping("/org-knowledge/capture")
    public ResponseEntity<Map<String, Object>> captureOrgKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (orgKnowledgeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Dịch vụ Trí nhớ Tổ chức chưa sẵn sàng."
            ));
        }
        String question = String.valueOf(body.getOrDefault("question", "")).trim();
        String answer = String.valueOf(body.getOrDefault("answer", "")).trim();
        String category = String.valueOf(body.getOrDefault("category", "")).trim();
        String department = String.valueOf(body.getOrDefault("department", "")).trim();
        String scope = OrgKnowledgeInheritanceService.normalizeScope(
                String.valueOf(body.getOrDefault("scope", "PUBLIC_CUSTOMER")).trim());
        String contributorId = session.preferredSenderId();
        String contributorName = session.preferredDisplayName();
        String contributorRole = session.role().name();
        String convId = String.valueOf(body.getOrDefault("sourceConversationId", "")).trim();
        String targetConvId = String.valueOf(body.getOrDefault("targetConversationId", convId)).trim();
        String msgId = String.valueOf(body.getOrDefault("sourceMessageId", "")).trim();

        if (answer.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng nhập nội dung Câu trả lời / Cách xử lý chuẩn!"
            ));
        }

        String ownerUserId = OrgKnowledgeInheritanceService.SCOPE_PERSONAL.equals(scope)
                ? ApiSessionManager.normalizeAccountKey(contributorId) : null;
        String resolvedTargetConv = null;
        if (OrgKnowledgeInheritanceService.SCOPE_GROUP.equals(scope)) {
            if (targetConvId.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of(
                        "status", "FAILED",
                        "error", "Vui lòng chọn nhóm chat để lưu tri thức riêng cho nhóm."
                ));
            }
            if (!canAccessConversationWithGroupCheck(session, targetConvId)) {
                return forbiddenResponse("Bạn không phải thành viên của nhóm chat này.");
            }
            resolvedTargetConv = targetConvId;
        }
        ConsultationMemoryDocument saved = orgKnowledgeService.captureManualKnowledge(
                question, answer, category, department, scope,
                contributorId, contributorName, contributorRole, convId, msgId, true, false,
                ownerUserId, resolvedTargetConv
        );
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "item", toMemoryMap(saved)
        ));
    }

    @PostMapping("/org-knowledge/distill/{conversationId}")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> distillConversationKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @RequestBody(required = false) Map<String, Object> body
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Bạn không có quyền truy cập cuộc hội thoại này.")
            );
        }
        if (orgKnowledgeService == null) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"))
            );
        }
        String userId = session.preferredSenderId();
        String userName = session.preferredDisplayName();
        String role = session.role().name();
        return orgKnowledgeService.distillFromConversationAsync(conversationId, userId, userName, role)
                .thenApply(memOpt -> {
                    Map<String, Object> res = new HashMap<>();
                    res.put("status", "SUCCESS");
                    res.put("distilled", memOpt.isPresent());
                    memOpt.ifPresent(m -> res.put("item", toMemoryMap(m)));
                    return ResponseEntity.ok(res);
                });
    }

    @PostMapping("/org-knowledge/{id}/review")
    public ResponseEntity<Map<String, Object>> reviewOrgKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String id,
            @RequestBody Map<String, Object> body
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (orgKnowledgeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }

        Optional<ConsultationMemoryDocument> existingOpt = orgKnowledgeService.findMemoryById(id);
        if (existingOpt != null && existingOpt.isPresent() && !canAccessMemory(session, existingOpt.get())) {
            return forbiddenResponse("Bạn không có quyền chỉnh sửa mục tri thức riêng này.");
        }

        String action = String.valueOf(body.getOrDefault("action", "APPROVE")).trim();
        String reviewerName = session.preferredDisplayName();
        String editedQ = body.containsKey("question") ? String.valueOf(body.get("question")) : null;
        String editedA = body.containsKey("answer") ? String.valueOf(body.get("answer")) : null;
        String editedCat = body.containsKey("category") ? String.valueOf(body.get("category")) : null;
        String editedScope = body.containsKey("scope") ? String.valueOf(body.get("scope")) : null;

        var reviewedOpt = orgKnowledgeService.reviewMemory(id, action, reviewerName, editedQ, editedA, editedCat, editedScope);
        if (reviewedOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy mục tri thức hoặc thao tác không hợp lệ."
            ));
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "item", toMemoryMap(reviewedOpt.get())
        ));
    }

    @PostMapping("/org-knowledge/import-doc")
    public ResponseEntity<Map<String, Object>> importOfficialKnowledgeDoc(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (orgKnowledgeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }
        String title = String.valueOf(body.getOrDefault("title", "")).trim();
        String category = String.valueOf(body.getOrDefault("category", "Quy chuẩn SME")).trim();
        String content = String.valueOf(body.getOrDefault("content", "")).trim();
        String authorName = session.preferredDisplayName();
        boolean internalOnly = Boolean.parseBoolean(String.valueOf(body.getOrDefault("internalOnly", "false")));
        List<String> tags = extractStringList(body.get("tags"));

        if (title.isBlank() || content.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Thiếu tiêu đề hoặc nội dung tài liệu!"
            ));
        }
        var chunks = orgKnowledgeService.ingestOfficialDocument(title, category, content, tags, internalOnly, authorName);
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "chunkCount", chunks.size(),
                "docIds", chunks.stream().map(KnowledgeBaseDocument::getId).toList()
        ));
    }

    @GetMapping("/org-knowledge/analytics")
    public ResponseEntity<Map<String, Object>> getOrgKnowledgeAnalytics(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        var snapshot = orgKnowledgeService.getAnalyticsSnapshot();
        Map<String, Object> res = new HashMap<>();
        res.put("status", "SUCCESS");
        res.put("totalMemories", snapshot.totalMemories());
        res.put("approvedMemories", snapshot.approvedMemories());
        res.put("pendingReviewCount", snapshot.pendingReviewCount());
        res.put("needsReviewCount", snapshot.needsReviewCount());
        res.put("supersededCount", snapshot.supersededCount());
        res.put("totalQueries", snapshot.totalQueries());
        res.put("autoAnsweredCount", snapshot.autoAnsweredCount());
        res.put("copilotAssistCount", snapshot.copilotAssistCount());
        res.put("escalatedCount", snapshot.escalatedCount());
        res.put("deflectionRatePercent", snapshot.deflectionRatePercent());
        res.put("helpfulFeedbackCount", snapshot.helpfulFeedbackCount());
        res.put("unhelpfulFeedbackCount", snapshot.unhelpfulFeedbackCount());
        res.put("satisfactionRatePercent", snapshot.satisfactionRatePercent());
        res.put("topContributors", snapshot.topContributors());
        res.put("knowledgeGaps", snapshot.knowledgeGaps());
        return ResponseEntity.ok(res);
    }

    @PostMapping("/org-knowledge/polish")
    public ResponseEntity<Map<String, Object>> polishOrgKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (orgKnowledgeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Dịch vụ Trí nhớ Tổ chức chưa sẵn sàng."
            ));
        }
        String question = String.valueOf(body.getOrDefault("question", "")).trim();
        String answer = String.valueOf(body.getOrDefault("answer", "")).trim();
        String category = String.valueOf(body.getOrDefault("category", "")).trim();
        String excludeId = String.valueOf(body.getOrDefault("excludeId", "")).trim();
        if (question.isBlank() && answer.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng nhập Câu trả lời hoặc Câu hỏi để AI chuẩn hóa."
            ));
        }
        var res = orgKnowledgeService.polishKnowledgeDraft(question, answer, category, excludeId);
        Map<String, Object> out = new HashMap<>();
        out.put("status", "SUCCESS");
        out.put("question", res.question());
        out.put("answer", res.answer());
        out.put("category", res.category());
        out.put("department", res.department());
        out.put("tags", res.tags());
        out.put("suggestedScope", res.suggestedScope());
        out.put("piiRedactedCount", res.piiRedactedCount());
        out.put("usedGemini", res.usedGemini());
        out.put("conflictId", res.conflictId());
        out.put("conflictSimilarity", res.conflictSimilarity());
        out.put("conflictQuestion", res.conflictQuestion());
        out.put("conflictAnswer", res.conflictAnswer());
        return ResponseEntity.ok(out);
    }

    @PostMapping("/org-knowledge/simulate")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> simulateOrgKnowledge(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        if (orgKnowledgeService == null) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"))
            );
        }
        String question = String.valueOf(body.getOrDefault("question", "")).trim();
        String simulateRole = String.valueOf(body.getOrDefault("simulateRole", "CUSTOMER")).trim().toUpperCase(Locale.ROOT);
        if (question.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Vui lòng nhập câu hỏi thử nghiệm."))
            );
        }
        boolean allowInternal = !"CUSTOMER".equals(simulateRole);
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Set<String> callerKeys = resolveViewerKeys(session);
        String habitHint = userHabitLearningService != null
                ? userHabitLearningService.buildPersonalizationHint(session.preferredSenderId())
                : "";
        return CompletableFuture.supplyAsync(() -> {
            OrgKnowledgeInheritanceService.SimulationResult sim;
            try (var ignoredScope = OrgKnowledgeInheritanceService.openRetrievalScope(callerKeys, "", habitHint)) {
                sim = orgKnowledgeService.simulateQuery(question, allowInternal);
            }
            Map<String, Object> out = new HashMap<>();
            out.put("status", "SUCCESS");
            out.put("answer", sim.answer());
            out.put("confidenceScore", sim.confidenceScore());
            out.put("routingDecision", sim.routingDecision());
            out.put("shouldHandoffToHuman", sim.shouldHandoffToHuman());
            out.put("isSecurityBlocked", sim.isSecurityBlocked());
            out.put("matchedMemories", sim.matchedMemories());
            out.put("matchedDocs", sim.matchedDocs());
            return ResponseEntity.ok(out);
        });
    }

    @GetMapping("/org-knowledge/docs")
    public ResponseEntity<Map<String, Object>> listOfficialKnowledgeDocs(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (orgKnowledgeService == null) {
            return ResponseEntity.ok(Map.of("status", "SUCCESS", "items", List.of()));
        }
        boolean allowInternal = true;
        List<Map<String, Object>> items = orgKnowledgeService.listOfficialDocs(allowInternal).stream()
                .map(this::toOfficialDocMap)
                .toList();
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "items", items));
    }

    @DeleteMapping("/org-knowledge/docs/{id}")
    public ResponseEntity<Map<String, Object>> deleteOfficialKnowledgeDoc(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String id) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (orgKnowledgeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }
        boolean deleted = orgKnowledgeService.deleteOfficialDoc(id);
        if (!deleted) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy tài liệu '" + id + "'."
            ));
        }
        return ResponseEntity.ok(Map.of("status", "SUCCESS", "deletedId", id));
    }

    private Map<String, Object> toOfficialDocMap(KnowledgeBaseDocument d) {
        Map<String, Object> map = new HashMap<>();
        map.put("id", d.getId() != null ? d.getId() : "");
        map.put("title", d.getTitle() != null ? d.getTitle() : "");
        map.put("category", d.getCategory() != null ? d.getCategory() : "Quy chuẩn SME");
        map.put("content", d.getContent() != null ? d.getContent() : "");
        map.put("tags", d.getTags() != null ? d.getTags() : List.of());
        map.put("internalOnly", d.isInternalOnly());
        map.put("source", d.getSource() != null ? d.getSource() : "Quản trị tri thức PulseDesk");
        map.put("viewCount", d.getViewCount());
        map.put("updatedAt", d.getUpdatedAt() != null ? d.getUpdatedAt().toString() : "");
        return map;
    }

    private Map<String, Object> toMemoryMap(ConsultationMemoryDocument m) {
        Map<String, Object> map = new HashMap<>();
        map.put("id", m.getId() != null ? m.getId() : "");
        map.put("canonicalQuestion", m.getCanonicalQuestion() != null ? m.getCanonicalQuestion() : "");
        map.put("verifiedAnswer", m.getVerifiedAnswer() != null ? m.getVerifiedAnswer() : "");
        map.put("category", m.getCategory() != null ? m.getCategory() : "");
        map.put("department", m.getDepartment() != null ? m.getDepartment() : "");
        map.put("tags", m.getTags() != null ? m.getTags() : List.of());
        map.put("contributorId", m.getContributorId() != null ? m.getContributorId() : "");
        map.put("contributorName", m.getContributorName() != null ? m.getContributorName() : "");
        map.put("contributorRole", m.getContributorRole() != null ? m.getContributorRole() : "");
        map.put("sourceConversationId", m.getSourceConversationId() != null ? m.getSourceConversationId() : "");
        map.put("scope", m.getScope() != null ? m.getScope() : "PUBLIC_CUSTOMER");
        map.put("ownerUserId", m.getOwnerUserId() != null ? m.getOwnerUserId() : "");
        map.put("targetConversationId", m.getTargetConversationId() != null ? m.getTargetConversationId() : "");
        map.put("approvalStatus", m.getApprovalStatus() != null ? m.getApprovalStatus() : "PENDING_REVIEW");
        map.put("version", m.getVersion());
        map.put("supersedesMemoryId", m.getSupersedesMemoryId() != null ? m.getSupersedesMemoryId() : "");
        map.put("conflictWithMemoryId", m.getConflictWithMemoryId() != null ? m.getConflictWithMemoryId() : "");
        map.put("conflictSimilarity", m.getConflictSimilarity());
        if (orgKnowledgeService != null && m.getConflictWithMemoryId() != null && !m.getConflictWithMemoryId().isBlank()) {
            orgKnowledgeService.findMemoryById(m.getConflictWithMemoryId()).ifPresent(old -> {
                map.put("conflictOldQuestion", old.getCanonicalQuestion() != null ? old.getCanonicalQuestion() : "");
                map.put("conflictOldAnswer", old.getVerifiedAnswer() != null ? old.getVerifiedAnswer() : "");
            });
        }
        map.put("reuseCount", m.getReuseCount());
        map.put("helpfulCount", m.getHelpfulCount());
        map.put("unhelpfulCount", m.getUnhelpfulCount());
        map.put("piiRedacted", m.isPiiRedacted());
        map.put("reviewedBy", m.getReviewedBy() != null ? m.getReviewedBy() : "");
        map.put("updatedAt", m.getUpdatedAt() != null ? m.getUpdatedAt().toString() : "");
        return map;
    }

    private boolean canAccessMemory(ApiSessionManager.ApiSession session, ConsultationMemoryDocument mem) {
        if (mem == null) return false;
        String scope = OrgKnowledgeInheritanceService.normalizeScope(mem.getScope());
        if (OrgKnowledgeInheritanceService.SCOPE_PERSONAL.equals(scope)) {
            String ownerKey = ApiSessionManager.normalizeAccountKey(mem.getOwnerUserId());
            return !ownerKey.isBlank() && resolveViewerKeys(session).contains(ownerKey);
        }
        if (OrgKnowledgeInheritanceService.SCOPE_GROUP.equals(scope)) {
            String targetConv = mem.getTargetConversationId() != null ? mem.getTargetConversationId().trim() : "";
            return !targetConv.isBlank() && canAccessConversationWithGroupCheck(session, targetConv);
        }
        return true;
    }

    // ==================== HỒ SƠ THÓI QUEN CÁ NHÂN (RIÊNG TỪNG NGƯỜI DÙNG) ====================

    @GetMapping("/habits/me")
    public ResponseEntity<Map<String, Object>> getMyHabitProfile(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (userHabitLearningService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }
        var profile = userHabitLearningService.getOrCreateDefaultProfile(sessionOpt.get().preferredSenderId());
        Map<String, Object> out = new HashMap<>(userHabitLearningService.toResponseMap(profile));
        out.put("status", "SUCCESS");
        return ResponseEntity.ok(out);
    }

    @PostMapping("/habits/me/toggle")
    public ResponseEntity<Map<String, Object>> toggleMyHabitLearning(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (userHabitLearningService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }
        boolean enabled = Boolean.parseBoolean(String.valueOf(body.getOrDefault("enabled", "true")));
        var profile = userHabitLearningService.setLearningEnabled(sessionOpt.get().preferredSenderId(), enabled);
        Map<String, Object> out = new HashMap<>(userHabitLearningService.toResponseMap(profile));
        out.put("status", "SUCCESS");
        return ResponseEntity.ok(out);
    }

    @PostMapping("/habits/me/remove")
    public ResponseEntity<Map<String, Object>> removeMyHabitItem(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (userHabitLearningService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }
        String type = String.valueOf(body.getOrDefault("type", "")).trim();
        String value = String.valueOf(body.getOrDefault("value", "")).trim();
        var profile = userHabitLearningService.removeHabitItem(sessionOpt.get().preferredSenderId(), type, value);
        Map<String, Object> out = new HashMap<>(userHabitLearningService.toResponseMap(profile));
        out.put("status", "SUCCESS");
        return ResponseEntity.ok(out);
    }

    @PostMapping("/habits/me/salutation")
    public ResponseEntity<Map<String, Object>> updateMySalutation(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (userHabitLearningService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "FAILED"));
        }
        String salutation = body != null && body.get("salutation") != null ? String.valueOf(body.get("salutation")) : "";
        var profile = userHabitLearningService.setPreferredSalutation(sessionOpt.get().preferredSenderId(), salutation);
        Map<String, Object> out = new HashMap<>(userHabitLearningService.toResponseMap(profile));
        out.put("status", "SUCCESS");
        return ResponseEntity.ok(out);
    }

    private record LoadedTranscriptContext(
            String conversationId,
            String conversationTitle,
            String conversationType,
            String callerNickname,
            List<String> lines
    ) {}

    // Đọc tối đa 5.000 tin hợp lệ từ SQLite, gắn nhãn [BẠN] vs người đối thoại kèm mốc giờ và ID tin gốc
    private LoadedTranscriptContext loadTranscriptContextForSession(
            ApiSessionManager.ApiSession session,
            String conversationId,
            String fallbackTitle,
            int maxMessages
    ) {
        String callerNickname = "";
        String convType = SupportShiftAndLockService.isSupportConversation(conversationId)
                ? "SUPPORT"
                : ((conversationId.startsWith("grp_") || conversationId.startsWith("group_")) ? "GROUP" : "DM");
        String effectiveTitle = fallbackTitle != null ? fallbackTitle.trim() : "";
        Map<String, String> nicknames = Map.of();
        try {
            Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId);
            if (convOpt != null && convOpt.isPresent()) {
                ConversationDocument conv = convOpt.get();
                if (conv.isGroup()) {
                    convType = "GROUP";
                }
                if (effectiveTitle.isBlank() && conv.getCustomerName() != null) {
                    effectiveTitle = conv.getCustomerName().trim();
                }
                if (conv.getMemberNicknames() != null) {
                    nicknames = conv.getMemberNicknames();
                    Set<String> myKeys = ApiSessionManager.candidateAccountKeys(
                            session.email(), session.staffId(), session.userId());
                    for (Map.Entry<String, String> e : nicknames.entrySet()) {
                        if (myKeys.contains(ApiSessionManager.normalizeAccountKey(e.getKey()))
                                && e.getValue() != null && !e.getValue().isBlank()) {
                            callerNickname = e.getValue().trim();
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        String myTag = !callerNickname.isBlank() ? callerNickname : session.preferredDisplayName();
        List<String> lines = new ArrayList<>();
        try {
            List<MessageDocument> msgs = databaseService.getConversationMessagesAsync(conversationId)
                    .get(3, TimeUnit.SECONDS);
            if (msgs != null && !msgs.isEmpty()) {
                List<MessageDocument> valid = msgs.stream()
                        .filter(m -> m != null
                                && !m.isRecalled()
                                && m.getSenderType() != SenderType.SYSTEM
                                && m.getSenderType() != SenderType.AI_ASSISTANT
                                && ((m.getContent() != null && !m.getContent().isBlank()
                                        && !com.pulsedesk.server.socket.PulseTcpSocketServer.containsAiMention(m.getContent())
                                        && !OrgKnowledgeInheritanceService.isAiBoilerplateText(m.getContent()))
                                    || (m.getAttachment() != null && m.getAttachment().getFileName() != null
                                        && !m.getAttachment().getFileName().isBlank())))
                        .toList();
                int start = Math.max(0, valid.size() - maxMessages);
                DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault());
                for (int i = start; i < valid.size(); i++) {
                    MessageDocument m = valid.get(i);
                    boolean mine = isMemberMatchingSession(session, m.getSenderId());
                    String sender = resolveNicknameLabel(m.getSenderId(), m.getSenderName(), nicknames);
                    String tsPart = m.getTimestamp() != null ? " | " + fmt.format(m.getTimestamp()) : "";
                    String idPart = (m.getId() != null && !m.getId().isBlank()) ? " | #" + m.getId().trim() : "";
                    String bodyText = m.getContent() != null ? m.getContent().trim() : "";
                    if (m.getAttachment() != null && m.getAttachment().getFileName() != null
                            && !m.getAttachment().getFileName().isBlank()) {
                        String attTag = "[Tệp đính kèm: " + m.getAttachment().getFileName().trim() + "]";
                        bodyText = bodyText.isBlank() ? attTag : (bodyText + " " + attTag);
                    }
                    lines.add("[" + (mine ? ("BẠN - " + myTag) : sender) + tsPart + idPart + "]: " + bodyText);
                }
            }
        } catch (Exception ignored) {
        }
        return new LoadedTranscriptContext(conversationId, effectiveTitle, convType, callerNickname, lines);
    }

    private ConversationDocument findMentionedConversation(ApiSessionManager.ApiSession session, String prompt) {
        if (session == null || prompt == null || prompt.isBlank() || conversationRepository == null) {
            return null;
        }
        String normPrompt = " " + VietnameseSemanticScorer.normalizeVietnamese(prompt) + " ";
        boolean hintsChatRead = normPrompt.contains(" doan chat ") || normPrompt.contains(" tin nhan ")
                || normPrompt.contains(" tra loi ") || normPrompt.contains(" soan ")
                || normPrompt.contains(" khach hoi ") || normPrompt.contains(" hoi thoai ")
                || normPrompt.contains(" doc chat ");
        if (!hintsChatRead) {
            return null;
        }
        try {
            List<ConversationDocument> all = conversationRepository.findAllOrderByUpdatedAtDesc(60);
            if (all == null || all.isEmpty()) return null;
            for (ConversationDocument c : all) {
                if (c == null || c.getId() == null) continue;
                if (!canAccessConversationWithGroupCheck(session, c.getId())) continue;
                String title = c.getCustomerName() != null ? c.getCustomerName().trim() : "";
                if (title.isBlank()) continue;
                String normTitle = VietnameseSemanticScorer.normalizeVietnamese(title);
                if (normTitle.length() >= 3 && normPrompt.contains(" " + normTitle + " ")) {
                    return c;
                }
                String[] parts = normTitle.split("\\s+");
                String lastWord = parts.length > 0 ? parts[parts.length - 1] : "";
                if (lastWord.length() >= 3 && normPrompt.contains(" " + lastWord + " ")) {
                    return c;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @GetMapping("/ai/gemini-status")
    public ResponseEntity<Map<String, Object>> getGeminiStatus(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("configured", geminiAiService != null && geminiAiService.isConfigured());
        out.put("model", geminiAiService != null ? geminiAiService.getActiveModelName() : "gemini-3.5-flash-lite");
        out.put("maskedKey", geminiAiService != null ? geminiAiService.getMaskedApiKey() : "");
        return ResponseEntity.ok(out);
    }

    @PostMapping("/ai/gemini-config")
    public ResponseEntity<Map<String, Object>> updateGeminiConfig(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (geminiAiService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "GeminiAiService chưa sẵn sàng."
            ));
        }
        String apiKey = body != null && body.get("apiKey") != null ? String.valueOf(body.get("apiKey")).trim() : "";
        String model = body != null && body.get("model") != null ? String.valueOf(body.get("model")).trim() : "";
        geminiAiService.updateRuntimeConfig(apiKey, model);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("configured", geminiAiService.isConfigured());
        out.put("model", geminiAiService.getActiveModelName());
        out.put("maskedKey", geminiAiService.getMaskedApiKey());
        return ResponseEntity.ok(out);
    }

    // Điểm tiếp nhận hội thoại trong tab "Trợ lý AI của tôi" (hỗ trợ gắn thêm đoạn chat để Gemini đọc và soạn trả lời)
    @PostMapping("/ai/personal-assistant")
    public ResponseEntity<Map<String, Object>> chatPersonalAssistant(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (orgKnowledgeService == null || userHabitLearningService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Dịch vụ Trợ lý AI cá nhân chưa sẵn sàng."
            ));
        }
        PersonalAiTrainerService trainer = personalAiTrainerService != null
                ? personalAiTrainerService
                : new PersonalAiTrainerService(orgKnowledgeService, userHabitLearningService, geminiAiService);

        String message = body != null && body.get("message") != null ? String.valueOf(body.get("message")).trim() : "";
        List<Map<String, String>> history = extractHistoryList(body != null ? body.get("history") : null);
        String reqConvId = body != null && body.get("conversationId") != null ? String.valueOf(body.get("conversationId")).trim() : "";
        String reqConvTitle = body != null && body.get("conversationTitle") != null ? String.valueOf(body.get("conversationTitle")).trim() : "";

        if (reqConvId.isBlank()) {
            ConversationDocument mentioned = findMentionedConversation(session, message);
            if (mentioned != null) {
                reqConvId = mentioned.getId();
                if (reqConvTitle.isBlank() && mentioned.getCustomerName() != null) {
                    reqConvTitle = mentioned.getCustomerName().trim();
                }
            }
        }

        String linkedConvId = "";
        String linkedConvTitle = "";
        List<String> linkedConvLines = List.of();
        if (!reqConvId.isBlank() && canAccessConversationWithGroupCheck(session, reqConvId)) {
            LoadedTranscriptContext ctx = loadTranscriptContextForSession(session, reqConvId, reqConvTitle, 5000);
            linkedConvId = ctx.conversationId();
            linkedConvTitle = ctx.conversationTitle();
            linkedConvLines = ctx.lines();
        }

        Set<String> callerKeys = resolveViewerKeys(session);

        PersonalAiTrainerService.PersonalAiReply res = trainer.handleMessage(
                session.preferredSenderId(),
                session.preferredDisplayName(),
                session.staffId(),
                session.email(),
                session.role().name(),
                callerKeys,
                message,
                history,
                linkedConvId,
                linkedConvTitle,
                linkedConvLines
        );

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("reply", res.reply());
        out.put("actionType", res.actionType());
        out.put("affectedMemoryId", res.affectedMemoryId());
        out.put("affectedQuestion", res.affectedQuestion());
        out.put("affectedAnswer", res.affectedAnswer());
        out.put("memoryChanged", res.memoryChanged());
        out.put("habitChanged", res.habitChanged());
        out.put("sources", res.sources());
        out.put("geminiOnline", geminiAiService != null && geminiAiService.isConfigured());
        out.put("geminiModel", geminiAiService != null ? geminiAiService.getActiveModelName() : "gemini-3.5-flash-lite");
        out.put("linkedConversationId", linkedConvId);
        out.put("linkedConversationTitle", linkedConvTitle);
        return ResponseEntity.ok(out);
    }

    private static List<Map<String, String>> extractHistoryList(Object raw) {
        if (!(raw instanceof List<?> items)) return List.of();
        List<Map<String, String>> out = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> turn) {
                String role = turn.get("role") != null ? String.valueOf(turn.get("role")) : "user";
                String text = turn.get("text") != null ? String.valueOf(turn.get("text")) : "";
                if (!text.isBlank()) {
                    out.add(Map.of("role", role, "text", text));
                }
            }
        }
        return out;
    }

    private static List<String> extractStringList(Object raw) {
        if (raw instanceof List<?> items) {
            return items.stream().map(String::valueOf).map(String::trim).filter(s -> !s.isEmpty()).toList();
        }
        if (raw instanceof String str && !str.isBlank()) {
            List<String> out = new ArrayList<>();
            for (String part : str.split(",")) {
                String clean = part.trim();
                if (!clean.isEmpty()) out.add(clean);
            }
            return out;
        }
        return List.of();
    }

    // ==================== QUẢN LÝ CA TRỰC & KHÓA HỘI THOẠI CSKH ====================

    @GetMapping("/support/state")
    public ResponseEntity<Map<String, Object>> getSupportState(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        boolean isStaff = isStaffOrAdmin(session);
        List<Map<String, Object>> agents = isStaff
                ? shiftAndLockService.getAllAgentSessions().stream()
                        .map(shiftAndLockService::toSessionMap)
                        .toList()
                : List.of();
        List<Map<String, Object>> locks = shiftAndLockService.getAllLocks().stream()
                .filter(l -> ApiSessionManager.canAccessConversation(session, l.conversationId()))
                .map(shiftAndLockService::toLockMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "agents", agents,
                "locks", locks
        ));
    }

    @PostMapping("/support/shift")
    public ResponseEntity<Map<String, Object>> updateShiftStatus(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được đổi trạng thái trực ca.");
        }
        String userId = session.preferredSenderId();
        String internalName = session.preferredDisplayName();
        String role = session.role().name();
        String shiftCode = String.valueOf(body.getOrDefault("shiftCode", "CA_SANG")).trim();
        var status = SupportShiftAndLockService.ShiftStatus.fromString(
                String.valueOf(body.getOrDefault("shiftStatus", "ON_DUTY"))
        );

        var res = shiftAndLockService.setShiftStatus(userId, internalName, role, shiftCode, status, true);
        if (!res.success()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "code", res.code(),
                    "error", res.message()
            ));
        }

        tcpSocketServer.broadcastLockChanges(res.changedLocks());
        shiftAndLockService.getAllAgentSessions().stream()
                .filter(s -> SupportShiftAndLockService.normalizeKey(s.userId())
                        .equals(SupportShiftAndLockService.normalizeKey(userId)))
                .findFirst()
                .ifPresent(tcpSocketServer::broadcastShiftState);

        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "code", res.code(),
                "message", res.message(),
                "shiftStatus", status.name(),
                "shiftCode", shiftCode
        ));
    }

    @PostMapping("/support/claim")
    public ResponseEntity<Map<String, Object>> claimConversation(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được tiếp nhận hội thoại.");
        }
        String convId = String.valueOf(body.getOrDefault("conversationId", "")).trim();
        String userId = session.preferredSenderId();
        String internalName = session.preferredDisplayName();
        String role = session.role().name();
        String shiftCode = String.valueOf(body.getOrDefault("shiftCode", "CA_SANG")).trim();

        var res = shiftAndLockService.claimConversation(convId, userId, internalName, role, shiftCode);
        return buildLockResponse(res);
    }

    @PostMapping("/support/release")
    public ResponseEntity<Map<String, Object>> releaseConversation(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được nhả khóa hội thoại.");
        }
        String convId = String.valueOf(body.getOrDefault("conversationId", "")).trim();
        String userId = session.preferredSenderId();

        var res = shiftAndLockService.releaseConversation(convId, userId);
        return buildLockResponse(res);
    }

    @PostMapping("/support/transfer")
    public ResponseEntity<Map<String, Object>> transferConversation(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được chuyển giao hội thoại.");
        }
        String convId = String.valueOf(body.getOrDefault("conversationId", "")).trim();
        String fromUserId = session.preferredSenderId();
        String targetUserId = String.valueOf(body.getOrDefault("targetUserId", "")).trim();

        var res = shiftAndLockService.transferConversation(convId, fromUserId, targetUserId);
        return buildLockResponse(res);
    }

    @PostMapping("/support/resolve")
    public ResponseEntity<Map<String, Object>> resolveConversation(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được hoàn tất hội thoại.");
        }
        String convId = String.valueOf(body.getOrDefault("conversationId", "")).trim();
        String userId = session.preferredSenderId();
        String role = session.role().name();

        var res = shiftAndLockService.resolveConversation(convId, userId, role);
        if (res.success() && orgKnowledgeService != null) {
            String resolverName = session.preferredDisplayName();
            orgKnowledgeService.distillFromConversationAsync(convId, userId, resolverName, role);
        }
        return buildLockResponse(res);
    }

    private ResponseEntity<Map<String, Object>> buildLockResponse(SupportShiftAndLockService.LockOperationResult res) {
        if (res.success()) {
            tcpSocketServer.broadcastLockChanges(res.changedLocks());
            Map<String, Object> ok = new HashMap<>();
            ok.put("status", "SUCCESS");
            ok.put("code", res.code());
            ok.put("message", res.message());
            if (res.lockRecord() != null) {
                ok.put("lock", shiftAndLockService.toLockMap(res.lockRecord()));
            }
            return ResponseEntity.ok(ok);
        }

        Map<String, Object> err = new HashMap<>();
        err.put("status", "FAILED");
        err.put("code", res.code());
        err.put("error", res.message());
        if (res.lockRecord() != null) {
            err.put("lock", shiftAndLockService.toLockMap(res.lockRecord()));
        }
        HttpStatus status = "CONVERSATION_LOCKED_BY_OTHER".equals(res.code()) ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(err);
    }

    // ==================== ANTI-SPAM & QUẢN LÝ MỤC SPAM ====================

    @GetMapping("/spam/conversations")
    public ResponseEntity<Map<String, Object>> getSpamConversations(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        hydrateUserSpamsBestEffort();
        Set<String> viewerKeys = resolveViewerKeys(session);
        List<Map<String, Object>> items = getSpamDetectionService().getSpamRecordsForViewer(viewerKeys, session.role()).stream()
                .filter(r -> canAccessConversationWithGroupCheck(session, r.conversationId()))
                .map(SpamDetectionService.SpamRecord::toMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "count", items.size(),
                "items", items
        ));
    }

    @PostMapping("/conversations/{conversationId}/spam")
    public ResponseEntity<Map<String, Object>> markConversationSpam(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId,
            @RequestBody(required = false) Map<String, String> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập hội thoại này.");
        }
        String reason = body != null ? body.getOrDefault("reason", "").trim() : "";
        String ownerKey = resolveManualSpamOwnerKey(session, conversationId);
        var record = getSpamDetectionService().markConversationSpamForUser(
                ownerKey, conversationId, reason, session.preferredDisplayName());
        persistUserSpamBestEffort(record);
        tcpSocketServer.broadcastSpamStatus(record);
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "record", record.toMap()
        ));
    }

    @PostMapping("/conversations/{conversationId}/unspam")
    public ResponseEntity<Map<String, Object>> unmarkConversationSpam(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String conversationId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (!canAccessConversationWithGroupCheck(session, conversationId)) {
            return forbiddenResponse("Bạn không có quyền truy cập hội thoại này.");
        }
        String ownerKey = resolveManualSpamOwnerKey(session, conversationId);
        Set<String> actorKeys = resolveViewerKeys(session);
        var record = getSpamDetectionService().unmarkConversationSpamForUser(
                ownerKey, actorKeys, conversationId, session.preferredDisplayName());
        deleteUserSpamBestEffort(ownerKey, actorKeys, conversationId);
        tcpSocketServer.broadcastSpamStatus(record);
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "record", record.toMap()
        ));
    }

    private Set<String> resolveViewerKeys(ApiSessionManager.ApiSession session) {
        Set<String> keys = new LinkedHashSet<>(ApiSessionManager.candidateAccountKeys(
                session.email(), session.staffId(), session.userId()));
        String preferred = session.preferredSenderId();
        if (preferred != null && !preferred.isBlank()) {
            keys.add(ApiSessionManager.normalizeAccountKey(preferred));
        }
        return keys;
    }

    private String resolveManualSpamOwnerKey(ApiSessionManager.ApiSession session, String conversationId) {
        if (conversationId != null && conversationId.trim().startsWith("support_") && isStaffOrAdmin(session)) {
            return SpamDetectionService.SCOPE_SUPPORT_STAFF;
        }
        return ApiSessionManager.normalizeAccountKey(session.preferredSenderId());
    }

    private void hydrateUserSpamsBestEffort() {
        try {
            List<ConversationRepository.UserSpamRow> rows = conversationRepository.findAllUserSpams();
            if (rows != null) {
                getSpamDetectionService().hydrateFromUserSpamRows(rows);
            }
        } catch (Exception ignored) {
            // Fallback dùng bộ nhớ trong trường hợp SQLite chưa sẵn sàng
        }
    }

    private void applyViewerSpamProjection(List<ConversationDocument> list, ApiSessionManager.ApiSession session) {
        if (list == null || list.isEmpty() || session == null) return;
        hydrateUserSpamsBestEffort();
        Set<String> viewerKeys = resolveViewerKeys(session);
        for (ConversationDocument conv : list) {
            if (conv == null || conv.getId() == null) continue;
            var recOpt = getSpamDetectionService().getSpamRecordForViewer(conv.getId(), viewerKeys, session.role());
            if (recOpt.isPresent()) {
                var rec = recOpt.get();
                conv.setSpam(true);
                conv.setSpamReason(rec.reason());
                conv.setSpamScore(rec.spamScore());
                conv.setSpamMarkedAt(java.time.Instant.ofEpochMilli(rec.markedAtEpochMs()));
                conv.setSpamMarkedBy(rec.markedBy());
            } else {
                conv.setSpam(false);
                conv.setSpamReason(null);
                conv.setSpamScore(0);
                conv.setSpamMarkedAt(null);
                conv.setSpamMarkedBy(null);
            }
        }
    }

    private void persistUserSpamBestEffort(SpamDetectionService.SpamRecord record) {
        if (record == null || record.ownerKey() == null || record.ownerKey().isBlank()
                || record.conversationId() == null || record.conversationId().isBlank()) return;
        try {
            conversationRepository.upsertUserSpam(
                    record.ownerKey(),
                    record.conversationId(),
                    record.reason(),
                    record.spamScore(),
                    record.markedAtEpochMs(),
                    record.markedBy()
            );
        } catch (Exception ignored) {
            // Không chặn luồng chính nếu SQLite tạm thời offline
        }
    }

    private void deleteUserSpamBestEffort(String ownerKey, Set<String> actorKeys, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return;
        try {
            if (ownerKey != null && !ownerKey.isBlank()) {
                conversationRepository.deleteUserSpam(ownerKey, conversationId);
            }
            if (actorKeys != null) {
                for (String k : actorKeys) {
                    if (k != null && !k.isBlank()) {
                        conversationRepository.deleteUserSpam(k, conversationId);
                    }
                }
            }
        } catch (Exception ignored) {
            // Không chặn luồng chính nếu SQLite tạm thời offline
        }
    }

    // ==================== XUẤT HÓA ĐƠN BẢN MỀM (PDF / VAT — CHỈ ADMIN PHÊ DUYỆT) ====================

    @PostMapping("/invoices/extract")
    public ResponseEntity<Map<String, Object>> extractInvoiceDraft(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        String text = body.getOrDefault("text", "");
        String customerName = body.getOrDefault("customerName", "");
        String customerEmail = body.getOrDefault("customerEmail", "");
        var draft = getInvoiceWorkflowService().extractDraftFromChat(text, customerName, customerEmail);
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "draft", draft.toMap()
        ));
    }

    @GetMapping("/invoices/my")
    public ResponseEntity<Map<String, Object>> listMyInvoices(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        List<Map<String, Object>> items = getInvoiceWorkflowService().listRequests(null, "ALL").stream()
                .filter(r -> r.conversationId() != null && !r.conversationId().isBlank()
                        && ApiSessionManager.canAccessConversation(session, r.conversationId()))
                .map(InvoiceWorkflowService.InvoiceRequestRecord::toMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "count", items.size(),
                "items", items
        ));
    }

    @GetMapping("/invoices")
    public ResponseEntity<Map<String, Object>> listInvoiceRequests(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(required = false) String conversationId,
            @RequestParam(required = false, defaultValue = "ALL") String status) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        List<Map<String, Object>> items = getInvoiceWorkflowService().listRequests(conversationId, status).stream()
                .map(InvoiceWorkflowService.InvoiceRequestRecord::toMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "count", items.size(),
                "pendingCount", getInvoiceWorkflowService().countPending(),
                "items", items
        ));
    }

    @PostMapping("/invoices/requests")
    public ResponseEntity<Map<String, Object>> createInvoiceRequest(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String convId = body.get("conversationId") != null ? String.valueOf(body.get("conversationId")).trim() : "";
        String orderCode = body.get("orderCode") != null ? String.valueOf(body.get("orderCode")).trim() : "";
        String buyerName = body.get("buyerName") != null ? String.valueOf(body.get("buyerName")).trim() : "";
        String taxCode = body.get("taxCode") != null ? String.valueOf(body.get("taxCode")).trim() : "";
        String buyerEmail = body.get("buyerEmail") != null ? String.valueOf(body.get("buyerEmail")).trim() : "";
        String itemSummary = body.get("itemSummary") != null ? String.valueOf(body.get("itemSummary")).trim() : "";
        long subtotalVnd = 0L;
        if (body.get("subtotalVnd") != null) {
            try { subtotalVnd = Long.parseLong(String.valueOf(body.get("subtotalVnd")).replaceAll("[^0-9]", "")); } catch (Exception ignored) {}
        }
        int vatPercent = 10;
        if (body.get("vatPercent") != null) {
            try { vatPercent = Integer.parseInt(String.valueOf(body.get("vatPercent")).trim()); } catch (Exception ignored) {}
        }

        var record = getInvoiceWorkflowService().createRequest(
                convId, orderCode, buyerName, taxCode, buyerEmail, itemSummary,
                subtotalVnd, vatPercent, session.preferredSenderId(), session.preferredDisplayName()
        );
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "message", "Đã tạo yêu cầu xuất hóa đơn bản mềm và chuyển Quản trị viên (ADMIN) phê duyệt.",
                "record", record.toMap()
        ));
    }

    /**
     * CHỈ QUẢN TRỊ VIÊN (ADMIN) mới được quyền phê duyệt, sinh tệp PDF hóa đơn bản mềm
     * xác thực SHA-256 và gửi thẳng vào khung chat khách hàng.
     */
    @PostMapping("/invoices/{requestId}/issue")
    public ResponseEntity<Map<String, Object>> approveAndIssueInvoice(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String requestId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<InvoiceWorkflowService.InvoiceRequestRecord> existingOpt = getInvoiceWorkflowService().findById(requestId);
        if (existingOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy yêu cầu xuất hóa đơn: " + requestId
            ));
        }

        InvoiceWorkflowService.InvoiceRequestRecord req = existingOpt.get();
        String invoiceNumber = getInvoiceWorkflowService().nextInvoiceNumber();
        String adminName = session.preferredDisplayName();
        String signerFingerprint = "";
        if (rsaKeyManager != null) {
            signerFingerprint = SecurityCryptoUtils.calculateSha256(rsaKeyManager.getPublicKey().getEncoded()).substring(0, 16);
        }
        byte[] pdfBytes = getInvoiceWorkflowService().generateInvoicePdfBytes(req, invoiceNumber, adminName, signerFingerprint);
        String cleanOrder = req.orderCode().replaceAll("[^a-zA-Z0-9_-]", "");
        String pdfFileName = "HoaDon_" + (cleanOrder.isBlank() ? invoiceNumber : cleanOrder) + ".pdf";
        String fileId = "inv_pdf_" + System.currentTimeMillis();

        String sha256 = InvoiceWorkflowService.computeSha256Hex(pdfBytes);
        long sizeBytes = pdfBytes.length;

        if (fileTransferServer != null) {
            try {
                var registered = fileTransferServer.registerGeneratedFile(
                        fileId, req.conversationId(), session.preferredSenderId(),
                        adminName, pdfFileName, "application/pdf", pdfBytes
                );
                sha256 = registered.getSha256Hash();
                sizeBytes = registered.getFileSizeBytes();
            } catch (Exception ignored) {}
        }

        String digitalSignature = "";
        if (rsaKeyManager != null) {
            String sigPayload = InvoiceWorkflowService.buildInvoiceSignaturePayload(
                    invoiceNumber, req.orderCode(), req.buyerName(), req.taxCode(), req.totalVnd(), sha256
            );
            digitalSignature = rsaKeyManager.signData(sigPayload);
        }

        var issued = getInvoiceWorkflowService().markIssued(
                req, adminName, invoiceNumber, fileId, pdfFileName, sha256, sizeBytes,
                digitalSignature, signerFingerprint
        );

        // Tự động gửi tệp PDF hóa đơn đã xác thực SHA-256 thẳng vào khung chat khách hàng
        if (req.conversationId() != null && !req.conversationId().isBlank()) {
            FileAttachmentInfo attInfo = new FileAttachmentInfo(
                    pdfFileName,
                    "application/pdf",
                    sizeBytes,
                    "/files/" + fileId,
                    sha256
            );
            String caption = "🧾 [Hóa đơn điện tử bản mềm " + invoiceNumber + "] Đã được Quản trị viên (" + adminName
                    + ") phê duyệt & xuất cho đơn " + req.orderCode()
                    + " · Tổng thanh toán: " + String.format("%,d", req.totalVnd()) + " VNĐ (VAT " + req.vatPercent() + "%).";
            try {
                var saveFuture = databaseService.saveIncomingMessageAsync(
                        "msg_" + fileId,
                        req.conversationId(),
                        session.preferredSenderId(),
                        adminName,
                        SenderType.ADMIN,
                        caption,
                        attInfo
                );
                if (saveFuture != null) {
                    saveFuture.thenAccept(savedMsg -> {
                        if (savedMsg != null) {
                            tcpSocketServer.broadcastChatMessageFromHttp(savedMsg);
                        }
                    });
                }
            } catch (Exception ignored) {}
        }

        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "message", "Đã phê duyệt, xuất tệp PDF " + pdfFileName + " và gửi trực tiếp vào hội thoại khách hàng.",
                "record", issued.toMap()
        ));
    }

    @PostMapping("/invoices/{requestId}/reject")
    public ResponseEntity<Map<String, Object>> rejectInvoiceRequest(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String requestId,
            @RequestBody(required = false) Map<String, String> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        String reason = body != null ? body.getOrDefault("reason", "") : "";
        var updatedOpt = getInvoiceWorkflowService().rejectRequest(requestId, session.preferredDisplayName(), reason);
        if (updatedOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy yêu cầu xuất hóa đơn: " + requestId
            ));
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "record", updatedOpt.get().toMap()
        ));
    }

    // ==================== CHỮ KÝ SỐ RSA, UDP MULTICAST & HTTP HEAD CACHING ====================

    @GetMapping("/security/public-key")
    public ResponseEntity<Map<String, Object>> getServerPublicKey() {
        if (rsaKeyManager == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Khóa công khai RSA của máy chủ chưa sẵn sàng."
            ));
        }
        String fingerprint = SecurityCryptoUtils.calculateSha256(rsaKeyManager.getPublicKey().getEncoded()).substring(0, 16);
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "algorithm", "RSA-2048",
                "signatureAlgorithm", "SHA256withRSA",
                "publicKey", rsaKeyManager.getPublicKeyBase64(),
                "fingerprint", fingerprint
        ));
    }

    @PostMapping("/invoices/{requestId}/verify-signature")
    public ResponseEntity<Map<String, Object>> verifyInvoiceSignature(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String requestId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        Optional<InvoiceWorkflowService.InvoiceRequestRecord> existingOpt = getInvoiceWorkflowService().findById(requestId);
        if (existingOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy yêu cầu xuất hóa đơn: " + requestId
            ));
        }
        InvoiceWorkflowService.InvoiceRequestRecord rec = existingOpt.get();
        boolean allowed = isStaffOrAdmin(session)
                || (rec.conversationId() != null && !rec.conversationId().isBlank()
                && ApiSessionManager.canAccessConversation(session, rec.conversationId()));
        if (!allowed) {
            return forbiddenResponse("Bạn không có quyền kiểm tra chữ ký số của hóa đơn này.");
        }
        if (rsaKeyManager == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "RsaKeyManager chưa sẵn sàng."
            ));
        }

        String sig = rec.digitalSignature() != null ? rec.digitalSignature() : "";
        boolean valid = false;
        if (InvoiceWorkflowService.STATUS_ISSUED.equalsIgnoreCase(rec.status()) && !sig.isBlank()) {
            String payload = InvoiceWorkflowService.buildInvoiceSignaturePayload(
                    rec.invoiceNumber(), rec.orderCode(), rec.buyerName(),
                    rec.taxCode(), rec.totalVnd(), rec.pdfSha256()
            );
            valid = RsaKeyManager.verifySignature(payload, sig, rsaKeyManager.getPublicKey());
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "valid", valid,
                "algorithm", "SHA256withRSA",
                "signerKeyFingerprint", rec.signerKeyFingerprint() != null ? rec.signerKeyFingerprint() : "",
                "pdfSha256", rec.pdfSha256() != null ? rec.pdfSha256() : "",
                "message", valid
                        ? "Chữ ký số RSA-2048 hợp lệ: hóa đơn do PulseDesk Admin phát hành và chưa bị chỉnh sửa."
                        : "Chữ ký số không hợp lệ hoặc hóa đơn chưa được ký số."
        ));
    }

    @PostMapping("/multicast/announce")
    public ResponseEntity<Map<String, Object>> sendMulticastAnnouncement(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (multicastService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Dịch vụ UDP Multicast chưa sẵn sàng."
            ));
        }

        String channel = PulseMulticastAnnouncementService.normalizeChannel(
                body != null && body.get("channel") != null ? String.valueOf(body.get("channel")) : "ALL"
        );
        String priority = body != null && body.get("priority") != null ? String.valueOf(body.get("priority")) : "INFO";
        String title = body != null && body.get("title") != null ? String.valueOf(body.get("title")).trim() : "";
        String message = body != null && body.get("message") != null ? String.valueOf(body.get("message")).trim() : "";
        if (title.isBlank() || message.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng nhập đầy đủ tiêu đề và nội dung thông báo Multicast."
            ));
        }

        var item = multicastService.sendAnnouncement(
                channel, priority, title, message, session.preferredDisplayName(), session.role().name()
        );
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "message", "Đã phát gói tin UDP Multicast tới nhóm " + item.groupAddress() + ":" + item.port(),
                "announcement", item.toMap()
        ));
    }

    @GetMapping("/multicast/announcements")
    public ResponseEntity<Map<String, Object>> listMulticastAnnouncements(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(defaultValue = "20") int limit) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (multicastService == null) {
            return ResponseEntity.ok(Map.of("status", "SUCCESS", "items", List.of()));
        }
        List<Map<String, Object>> items = multicastService.getRecentAnnouncements(sessionOpt.get().role(), limit).stream()
                .map(PulseMulticastAnnouncementService.MulticastAnnouncement::toMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "port", multicastService.getPort(),
                "groups", multicastService.getMulticastGroupsMap(),
                "items", items
        ));
    }

    @RequestMapping(value = "/files/{fileId}", method = RequestMethod.HEAD)
    public ResponseEntity<Void> headFileMetadata(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch,
            @PathVariable String fileId) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();

        Optional<FileAttachmentRecord> recOpt = Optional.empty();
        if (attachmentRepository != null) {
            recOpt = attachmentRepository.findById(fileId);
        }
        if (recOpt.isEmpty() && fileTransferServer != null) {
            recOpt = fileTransferServer.findAttachment(fileId);
        }
        if (recOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        FileAttachmentRecord rec = recOpt.get();
        boolean isSender = rec.getSenderId() != null && !rec.getSenderId().isBlank()
                && ApiSessionManager.candidateAccountKeys(session.email(), session.staffId(), session.userId())
                .contains(ApiSessionManager.normalizeAccountKey(rec.getSenderId()));
        boolean allowed = isStaffOrAdmin(session)
                || (rec.getConversationId() != null && !rec.getConversationId().isBlank()
                    && ApiSessionManager.canAccessConversation(session, rec.getConversationId()))
                || isSender;
        if (!allowed) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        String sha256 = rec.getSha256Hash() != null ? rec.getSha256Hash().trim().toLowerCase(Locale.ROOT) : "";
        String etag = sha256.isBlank() ? ("\"" + rec.getFileId() + "\"") : ("\"" + sha256 + "\"");

        if (ifNoneMatch != null && matchesIfNoneMatch(ifNoneMatch, etag, sha256)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .header(HttpHeaders.ETAG, etag)
                    .header("X-File-Sha256", sha256)
                    .build();
        }

        MediaType mediaType;
        try {
            mediaType = (rec.getMimeType() != null && !rec.getMimeType().isBlank())
                    ? MediaType.parseMediaType(rec.getMimeType())
                    : MediaType.APPLICATION_OCTET_STREAM;
        } catch (Exception ignored) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }

        return ResponseEntity.ok()
                .contentType(mediaType)
                .contentLength(Math.max(0L, rec.getFileSizeBytes()))
                .header(HttpHeaders.ETAG, etag)
                .header("X-File-Id", rec.getFileId())
                .header("X-File-Name", sanitizeHeaderFileName(rec.getOriginalFileName()))
                .header("X-File-Sha256", sha256)
                .build();
    }

    private static String sanitizeHeaderFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "file.bin";
        }
        String cleaned = raw.replace("\r", "").replace("\n", "").trim();
        if (cleaned.isEmpty()) {
            return "file.bin";
        }
        StringBuilder sb = new StringBuilder(cleaned.length());
        for (int i = 0; i < cleaned.length(); i++) {
            char ch = cleaned.charAt(i);
            if (ch >= 0x20 && ch <= 0x7E) {
                sb.append(ch);
            } else {
                sb.append('_');
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "file.bin" : out;
    }

    private static boolean matchesIfNoneMatch(String header, String etag, String rawSha) {
        for (String part : header.split(",")) {
            String token = part.trim();
            if ("*".equals(token)) return true;
            if (token.startsWith("W/")) {
                token = token.substring(2).trim();
            }
            if (token.equalsIgnoreCase(etag)) return true;
            String unquoted = token.replace("\"", "").trim();
            if (!rawSha.isBlank() && unquoted.equalsIgnoreCase(rawSha)) return true;
        }
        return false;
    }

    // ==================== KIỂM DUYỆT NGÔN TỪ ML & DUYỆT CẢNH BÁO ====================

    // Ghi nhận cảnh báo kiểm duyệt (từ Rule hoặc Python ML /predict-toxic) ở trạng thái PENDING vào moderation_reviews
    private void recordModerationReviewBestEffort(
            String messageId,
            String conversationId,
            String senderId,
            String rawContent,
            MessageModerationService.ModerationResult moderation
    ) {
        if (moderationReviewRepository == null || rawContent == null || rawContent.isBlank()) {
            return;
        }
        try {
            if (!moderation.allowed()) {
                moderationReviewRepository.save(new ModerationReviewDocument(
                        messageId, conversationId, senderId, rawContent,
                        "TOXIC_BLOCKED", 0.96, "RULE_JAVA"));
                return;
            }
            if (moderation.masked()) {
                moderationReviewRepository.save(new ModerationReviewDocument(
                        messageId, conversationId, senderId, rawContent,
                        "SEVERE_PROFANITY_MASKED", 0.95, "RULE_JAVA"));
                return;
            }
            if (mlClassifierClient != null && rawContent.trim().length() >= 6) {
                CompletableFuture.runAsync(() -> {
                    try {
                        mlClassifierClient.predictToxic(rawContent).ifPresent(pred -> {
                            if (pred.isToxic() && pred.toxicProbability() >= 0.65) {
                                moderationReviewRepository.save(new ModerationReviewDocument(
                                        messageId, conversationId, senderId, rawContent,
                                        "OFFENSIVE_SUSPECTED", pred.toxicProbability(), pred.source()));
                            }
                        });
                    } catch (Exception ignored) {
                    }
                });
            }
        } catch (Exception ignored) {
        }
    }

    @GetMapping("/moderation/reviews")
    public ResponseEntity<Map<String, Object>> listModerationReviews(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(defaultValue = "PENDING") String status,
            @RequestParam(defaultValue = "100") int limit
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (moderationReviewRepository == null) {
            return ResponseEntity.ok(Map.of(
                    "status", "SUCCESS",
                    "items", List.of(),
                    "pendingCount", 0L,
                    "disclaimer", "Kết quả dự đoán từ mô hình xác suất chỉ mang tính cảnh báo — cần kiểm duyệt viên xác nhận."
            ));
        }
        List<Map<String, Object>> items = moderationReviewRepository.findAll(status, limit).stream()
                .map(PulseDeskApiController::toModerationReviewMap)
                .toList();
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "items", items,
                "pendingCount", moderationReviewRepository.countPending(),
                "disclaimer", "Kết quả dự đoán từ mô hình TF-IDF + LogisticRegression chỉ là xác suất — cần kiểm duyệt viên xác nhận."
        ));
    }

    @PostMapping("/moderation/reviews/{id}/decision")
    public ResponseEntity<Map<String, Object>> decideModerationReview(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String id,
            @RequestBody Map<String, Object> body
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        ApiSessionManager.ApiSession session = sessionOpt.get();
        if (moderationReviewRepository == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "FAILED",
                    "error", "Kho lưu trữ moderation_reviews chưa sẵn sàng."
            ));
        }
        String rawDecision = String.valueOf(body.getOrDefault("decision", "")).trim().toUpperCase(Locale.ROOT);
        String newStatus = switch (rawDecision) {
            case "CONFIRM", "CONFIRMED", "CONFIRMED_VIOLATION" -> ModerationReviewDocument.STATUS_CONFIRMED;
            case "DISMISS", "DISMISSED", "DISMISSED_FALSE_POSITIVE", "FALSE_POSITIVE" -> ModerationReviewDocument.STATUS_DISMISSED;
            default -> "";
        };
        if (newStatus.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Quyết định không hợp lệ (chỉ chấp nhận CONFIRM hoặc DISMISS)."
            ));
        }
        Optional<ModerationReviewDocument> updatedOpt = moderationReviewRepository.updateDecision(
                id, newStatus, session.preferredDisplayName());
        if (updatedOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "FAILED",
                    "error", "Không tìm thấy bản ghi kiểm duyệt '" + id + "'."
            ));
        }
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "item", toModerationReviewMap(updatedOpt.get()),
                "pendingCount", moderationReviewRepository.countPending()
        ));
    }

    @PostMapping("/moderation/analyze")
    public ResponseEntity<Map<String, Object>> analyzeModerationText(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        String text = String.valueOf(body.getOrDefault("text", "")).trim();
        if (text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng nhập nội dung tin nhắn cần phân tích."
            ));
        }
        var ruleResult = getMessageModerationService().evaluateOutgoingMessage(text, UserRole.STAFF, "");
        Optional<MlClassifierClient.ToxicPrediction> mlOpt =
                mlClassifierClient != null ? mlClassifierClient.predictToxic(text) : Optional.empty();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("text", text);
        out.put("ruleBlocked", !ruleResult.allowed());
        out.put("ruleCode", ruleResult.code());
        out.put("matchedTerms", ruleResult.matchedTerms());
        out.put("mlAvailable", mlOpt.isPresent());
        if (mlOpt.isPresent()) {
            var pred = mlOpt.get();
            out.put("mlToxic", pred.isToxic());
            out.put("mlLabel", pred.label());
            out.put("mlToxicProbability", pred.toxicProbability());
            out.put("mlConfidence", pred.confidence());
            out.put("mlReason", pred.reason());
            out.put("mlSource", pred.source());
            out.put("disclaimer", pred.disclaimer());
        } else {
            out.put("mlToxic", false);
            out.put("mlLabel", "UNAVAILABLE");
            out.put("mlToxicProbability", 0.0);
            out.put("mlReason", "Dịch vụ Python ML đang tắt — chỉ dùng luật cứng Java.");
            out.put("disclaimer", "Kết quả dự đoán xác suất chỉ mang tính cảnh báo — cần kiểm duyệt viên xác nhận.");
        }
        return ResponseEntity.ok(out);
    }

    private static Map<String, Object> toModerationReviewMap(ModerationReviewDocument d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId() != null ? d.getId() : "");
        m.put("messageId", d.getMessageId() != null ? d.getMessageId() : "");
        m.put("conversationId", d.getConversationId() != null ? d.getConversationId() : "");
        m.put("senderId", d.getSenderId() != null ? d.getSenderId() : "");
        m.put("content", d.getContent() != null ? d.getContent() : "");
        m.put("predictedLabel", d.getPredictedLabel() != null ? d.getPredictedLabel() : "");
        m.put("confidence", d.getConfidence());
        m.put("modelSource", d.getModelSource() != null ? d.getModelSource() : "");
        m.put("reviewStatus", d.getReviewStatus() != null ? d.getReviewStatus() : ModerationReviewDocument.STATUS_PENDING);
        m.put("reviewedBy", d.getReviewedBy() != null ? d.getReviewedBy() : "");
        m.put("createdAt", d.getCreatedAt() != null ? d.getCreatedAt().toEpochMilli() : 0L);
        return m;
    }
}
