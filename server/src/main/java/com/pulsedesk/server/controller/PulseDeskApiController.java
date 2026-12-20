package com.pulsedesk.server.controller;

import com.pulsedesk.server.ai.GeminiAiService;
import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.model.*;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.security.ApiSessionManager;
import com.pulsedesk.server.security.MessageModerationService;
import com.pulsedesk.server.security.SpamDetectionService;
import com.pulsedesk.server.net.file.PulseFileTransferServer;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.InvoiceWorkflowService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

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
        body.put("databaseEngine", "SQLite");
        body.put("sqliteConnected", dbConnected);
        body.put("sqliteDatabase", dbName);
        body.put("mlServiceOnline", mlClassifierClient != null && mlClassifierClient.isHealthy());
        body.put("mlServiceUrl", mlClassifierClient != null ? mlClassifierClient.getBaseUrl() : "");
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
                request.getOrDefault("staffId", ""))).trim();
        String password = request.getOrDefault("password", "");
        String expectedRole = request.getOrDefault("expectedRole",
                request.getOrDefault("role", "")).trim();

        if (identifier.isBlank() || password.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("error", "Thiếu email/staffId hoặc password"))
            );
        }

        return databaseService.authenticateAsync(identifier, password)
                .<ResponseEntity<?>>handle((userOpt, ex) -> {
                    if (ex != null) {
                        return buildDatabaseErrorResponse(ex, "Lỗi xác thực với cơ sở dữ liệu");
                    }
                    if (userOpt != null && userOpt.isPresent()) {
                        UserDocument user = userOpt.get();
                        String roleMismatchError = UserRole.validateExpectedRole(
                                user.getRole(),
                                user.getEmail(),
                                expectedRole
                        );
                        if (roleMismatchError != null) {
                            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                                    "status", "FAILED",
                                    "code", "ROLE_MISMATCH",
                                    "error", roleMismatchError
                            ));
                        }
                        ApiSessionManager.ApiSession session = getApiSessionManager().issueSession(user);
                        return ResponseEntity.ok(Map.of(
                                "status", "SUCCESS",
                                "id", user.getId() != null ? user.getId() : "",
                                "email", user.getEmail() != null ? user.getEmail() : "",
                                "staffId", user.getStaffId() != null ? user.getStaffId() : "",
                                "fullName", user.getFullName() != null ? user.getFullName() : "",
                                "role", user.getRole().name(),
                                "roleTitle", user.getRole().getDescription(),
                                "authToken", session.token()
                        ));
                    } else {
                        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                                "status", "FAILED",
                                "error", "Email hoặc mật khẩu không chính xác"
                        ));
                    }
                });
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
        String password = request.getOrDefault("password", "");
        String rawRole = request.getOrDefault("role", "").trim();

        if (email.isBlank() || password.isBlank() || fullName.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("error", "Vui lòng điền đầy đủ Họ tên, Email và Mật khẩu!"))
            );
        }

        UserRole requestedRole;
        if (rawRole.isBlank()) {
            requestedRole = UserRole.CUSTOMER;
        } else {
            Optional<UserRole> parsed = UserRole.parseRole(rawRole);
            if (parsed.isEmpty()) {
                return CompletableFuture.completedFuture(
                        ResponseEntity.badRequest().body(Map.of(
                                "status", "FAILED",
                                "error", "Vai trò không hợp lệ (chỉ chấp nhận CUSTOMER, STAFF, ADMIN)."
                        ))
                );
            }
            requestedRole = parsed.get();
        }

        Optional<ApiSessionManager.ApiSession> callerOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (requestedRole != UserRole.CUSTOMER) {
            if (callerOpt.isPresent()) {
                if (callerOpt.get().role() != UserRole.ADMIN) {
                    return CompletableFuture.completedFuture(
                            forbiddenResponse("Chỉ Quản trị viên (ADMIN) mới có quyền cấp tài khoản Nhân viên hoặc Quản trị!")
                    );
                }
            } else {
                CompletableFuture<Boolean> hasAdminFuture = databaseService.hasAnyAdminUserAsync();
                CompletableFuture<Boolean> checkAdmin = hasAdminFuture != null
                        ? hasAdminFuture
                        : CompletableFuture.completedFuture(true);
                return checkAdmin.thenCompose(hasAdmin -> {
                    boolean allowBootstrapAdmin = !Boolean.TRUE.equals(hasAdmin) && requestedRole == UserRole.ADMIN;
                    if (!allowBootstrapAdmin) {
                        return CompletableFuture.completedFuture(
                                forbiddenResponse("Chỉ Quản trị viên (ADMIN) đang đăng nhập mới được tạo tài khoản Nhân viên/Quản trị.")
                        );
                    }
                    return executeUserRegistration(fullName, email, staffId, password, requestedRole);
                });
            }
        }

        return executeUserRegistration(fullName, email, staffId, password, requestedRole);
    }

    private CompletableFuture<ResponseEntity<Map<String, Object>>> executeUserRegistration(
            String fullName,
            String email,
            String staffId,
            String password,
            UserRole role) {
        return databaseService.registerUserAsync(fullName, email, staffId.isEmpty() ? null : staffId, password, role)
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
                    return ResponseEntity.ok(Map.of(
                            "status", "SUCCESS",
                            "message", "Đăng ký thành công và đã lưu vào CSDL SQLite!",
                            "id", user.getId() != null ? user.getId() : "",
                            "email", user.getEmail() != null ? user.getEmail() : "",
                            "staffId", user.getStaffId() != null ? user.getStaffId() : "",
                            "fullName", user.getFullName() != null ? user.getFullName() : "",
                            "role", user.getRole().name(),
                            "roleTitle", user.getRole().getDescription(),
                            "authToken", session.token()
                    ));
                });
    }

    /**
     * 2b. Lấy danh sách tài khoản đang hoạt động để đồng bộ danh sách chat 1-1 thực tế
     */
    @GetMapping("/users")
    public CompletableFuture<ResponseEntity<?>> getRegisteredUsers(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return CompletableFuture.completedFuture(unauthorizedResponse());
        }
        ApiSessionManager.ApiSession caller = sessionOpt.get();
        return databaseService.getAllActiveUsersAsync()
                .<ResponseEntity<?>>handle((users, ex) -> {
                    if (ex != null) {
                        return buildDatabaseErrorResponse(ex, "Lỗi tải danh sách tài khoản");
                    }
                    List<Map<String, Object>> items = users.stream()
                            .filter(u -> {
                                if (caller.role() != UserRole.CUSTOMER) return true;
                                UserRole uRole = u.getRole() != null ? u.getRole() : UserRole.CUSTOMER;
                                if (uRole == UserRole.STAFF || uRole == UserRole.ADMIN) return true;
                                return u.getEmail() != null && u.getEmail().equalsIgnoreCase(caller.email());
                            })
                            .map(user -> Map.<String, Object>of(
                                    "id", user.getId() != null ? user.getId() : "",
                                    "email", user.getEmail() != null ? user.getEmail() : "",
                                    "staffId", user.getStaffId() != null ? user.getStaffId() : "",
                                    "fullName", user.getFullName() != null ? user.getFullName() : "",
                                    "role", user.getRole() != null ? user.getRole().name() : "CUSTOMER",
                                    "roleTitle", user.getRole() != null ? user.getRole().getDescription() : ""
                            ))
                            .toList();
                    return ResponseEntity.ok(Map.of(
                            "status", "SUCCESS",
                            "users", items
                    ));
                });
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
        if (sessionOpt.get().role() != UserRole.ADMIN) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Chỉ Quản trị viên (ADMIN) mới được thay đổi vai trò tài khoản!")
            );
        }
        String identifier = request.getOrDefault("identifier",
                request.getOrDefault("email", "")).trim();
        String roleRaw = request.getOrDefault("role", "").trim();
        Optional<UserRole> parsedRole = UserRole.parseRole(roleRaw);

        if (identifier.isBlank() || parsedRole.isEmpty()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of(
                            "status", "FAILED",
                            "error", "Thiếu identifier/email hoặc vai trò hợp lệ (STAFF, ADMIN, CUSTOMER)."
                    ))
            );
        }

        return databaseService.updateUserRoleAsync(identifier, parsedRole.get())
                .<ResponseEntity<?>>handle((userOpt, ex) -> {
                    if (ex != null) {
                        return buildDatabaseErrorResponse(ex, "Lỗi cập nhật phân quyền");
                    }
                    if (userOpt == null || userOpt.isEmpty()) {
                        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                                "status", "FAILED",
                                "error", "Không tìm thấy tài khoản '" + identifier + "'."
                        ));
                    }
                    UserDocument updated = userOpt.get();
                    return ResponseEntity.ok(Map.of(
                            "status", "SUCCESS",
                            "id", updated.getId() != null ? updated.getId() : "",
                            "email", updated.getEmail() != null ? updated.getEmail() : "",
                            "staffId", updated.getStaffId() != null ? updated.getStaffId() : "",
                            "fullName", updated.getFullName() != null ? updated.getFullName() : "",
                            "role", updated.getRole().name(),
                            "roleTitle", updated.getRole().getDescription()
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
                    .<ResponseEntity<?>>handle((list, ex) -> ex != null
                            ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(List.<ConversationDocument>of())
                            : ResponseEntity.ok(list));
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                List<ConversationDocument> filtered = conversationRepository.findAll().stream()
                        .filter(conv -> ApiSessionManager.canAccessConversation(session, conv.getId()))
                        .toList();
                return ResponseEntity.ok(filtered);
            } catch (Exception ex) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(List.<ConversationDocument>of());
            }
        });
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
        if (!ApiSessionManager.canAccessConversation(sessionOpt.get(), conversationId)) {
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
        if (!ApiSessionManager.canAccessConversation(session, conversationId)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Bạn không có quyền gửi tin nhắn vào cuộc hội thoại này.")
            );
        }

        boolean isCustomer = session.role() == UserRole.CUSTOMER;
        String senderId = session.preferredSenderId();
        String requestedName = body.get("senderName") != null ? String.valueOf(body.get("senderName")).trim() : "";
        String senderName = (!isCustomer && !requestedName.isBlank())
                ? requestedName
                : session.preferredDisplayName();
        SenderType senderType = isCustomer
                ? SenderType.CUSTOMER
                : (session.role() == UserRole.ADMIN ? SenderType.ADMIN : SenderType.STAFF);

        String preferredId = body.get("id") != null ? String.valueOf(body.get("id")).trim() : null;
        String content = body.get("content") != null ? String.valueOf(body.get("content")) : "";
        String shiftCode = body.get("shiftCode") != null ? String.valueOf(body.get("shiftCode")).trim() : "CA_SANG";

        var moderation = getMessageModerationService().evaluateOutgoingMessage(content, session.role(), conversationId);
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

        var spamCheck = getSpamDetectionService().evaluateIncomingMessage(
                conversationId, senderId, session.role(), moderatedContent);
        if (spamCheck.blocked()) {
            persistSpamStateBestEffort(conversationId, true, spamCheck.reason(), spamCheck.spamScore(), "SYSTEM_ANTI_SPAM");
            getSpamDetectionService().getSpamRecord(conversationId).ifPresent(tcpSocketServer::broadcastSpamStatus);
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

        return databaseService.saveIncomingMessageAsync(
                preferredId, conversationId, senderId, senderName, senderType, moderatedContent, attachment
        ).<ResponseEntity<?>>handle((msg, ex) -> {
            if (ex != null || msg == null) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            tcpSocketServer.broadcastChatMessageFromHttp(msg);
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
        boolean allowInternal = isStaffOrAdmin(sessionOpt.get());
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
            var ragResponse = secureAiRagEngine.processSecureRagQuery(question, role, userId, chatHistory, mode);
            Map<String, Object> result = new HashMap<>();
            result.put("status", "SUCCESS");
            result.put("answer", ragResponse.answer());
            result.put("citations", ragResponse.citations());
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
        if (!isStaffOrAdmin(session)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được dùng AI Copilot nội bộ.")
            );
        }
        String customerMessage = String.valueOf(request.getOrDefault("customerMessage", "")).trim();
        String ticketTopic = String.valueOf(request.getOrDefault("ticketTopic", "CSKH")).trim();
        String role = session.role().name();
        String userId = session.preferredSenderId();
        String queryText = customerMessage.isBlank() ? ticketTopic : customerMessage;

        if (queryText.isBlank()) {
            return CompletableFuture.completedFuture(
                    ResponseEntity.badRequest().body(Map.of("status", "FAILED", "error", "Thiếu nội dung để gợi ý."))
            );
        }

        return CompletableFuture.supplyAsync(() -> {
            var rag = secureAiRagEngine.processSecureRagQuery(queryText, role, userId, List.of(), "COPILOT");
            Map<String, Object> res = new HashMap<>();
            res.put("status", "SUCCESS");
            res.put("suggestion", rag.answer());
            res.put("confidenceScore", rag.confidenceScore());
            res.put("routingDecision", rag.routingDecision());
            res.put("citations", rag.citations());
            res.put("inheritedSourceCount", rag.inheritedSourceCount());
            res.put("queryLogId", rag.queryLogId() != null ? rag.queryLogId() : "");
            return ResponseEntity.ok(res);
        });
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
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được dùng tính năng viết lại lịch sự.")
            );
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
            @RequestParam(defaultValue = "STAFF") String role
    ) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (orgKnowledgeService == null) {
            return ResponseEntity.ok(Map.of("status", "SUCCESS", "items", List.of()));
        }
        boolean allowInternal = isStaffOrAdmin(sessionOpt.get());
        String effectiveStatus = allowInternal ? status : "APPROVED";
        List<Map<String, Object>> items = orgKnowledgeService.listMemories(effectiveStatus, allowInternal).stream()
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
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được đóng góp tri thức tổ chức!");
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
        String department = String.valueOf(body.getOrDefault("department", "")).trim();
        String scope = String.valueOf(body.getOrDefault("scope", "PUBLIC_CUSTOMER")).trim();
        String contributorId = session.preferredSenderId();
        String contributorName = session.preferredDisplayName();
        String contributorRole = session.role().name();
        String convId = String.valueOf(body.getOrDefault("sourceConversationId", "")).trim();
        String msgId = String.valueOf(body.getOrDefault("sourceMessageId", "")).trim();

        if (answer.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "FAILED",
                    "error", "Vui lòng nhập nội dung Câu trả lời / Cách xử lý chuẩn!"
            ));
        }

        var saved = orgKnowledgeService.captureManualKnowledge(
                question, answer, category, department, scope,
                contributorId, contributorName, contributorRole, convId, msgId, true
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
        if (!isStaffOrAdmin(session)) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được chắt lọc tri thức hội thoại!")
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
        if (session.role() != UserRole.ADMIN) {
            return forbiddenResponse("Chỉ Quản trị viên (Admin) mới có quyền duyệt hoặc thay đổi phiên bản tri thức công ty!");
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
        if (session.role() != UserRole.ADMIN) {
            return forbiddenResponse("Chỉ Quản trị viên (Admin) mới được nạp tài liệu chính thức!");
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
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được xem thống kê tri thức tổ chức.");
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
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được dùng tính năng AI chuẩn hóa tri thức.");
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
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return CompletableFuture.completedFuture(
                    forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được thử nghiệm bộ não AI nội bộ.")
            );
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
        return CompletableFuture.supplyAsync(() -> {
            var sim = orgKnowledgeService.simulateQuery(question, allowInternal);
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
        boolean allowInternal = isStaffOrAdmin(sessionOpt.get());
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
        if (sessionOpt.get().role() != UserRole.ADMIN) {
            return forbiddenResponse("Chỉ Quản trị viên (Admin) mới có quyền xóa tài liệu chính thức!");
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
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được xem mục Spam.");
        }
        try {
            List<ConversationDocument> allConvs = conversationRepository.findAll();
            getSpamDetectionService().hydrateFromConversations(allConvs);
        } catch (Exception ignored) {
            // Fallback dùng bộ nhớ trong trường hợp SQLite chưa sẵn sàng
        }
        List<Map<String, Object>> items = getSpamDetectionService().getAllSpamRecords().stream()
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
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được chuyển hội thoại vào mục Spam.");
        }
        String reason = body != null ? body.getOrDefault("reason", "").trim() : "";
        var record = getSpamDetectionService().markConversationSpam(
                conversationId, reason, session.preferredDisplayName());
        persistSpamStateBestEffort(conversationId, true, record.reason(), record.spamScore(), record.markedBy());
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
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được khôi phục hội thoại khỏi mục Spam.");
        }
        var record = getSpamDetectionService().unmarkConversationSpam(
                conversationId, session.preferredDisplayName());
        persistSpamStateBestEffort(conversationId, false, "", 0, record.markedBy());
        tcpSocketServer.broadcastSpamStatus(record);
        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "record", record.toMap()
        ));
    }

    private void persistSpamStateBestEffort(String conversationId, boolean isSpam, String reason, int score, String actor) {
        if (conversationId == null || conversationId.isBlank()) return;
        try {
            conversationRepository.findById(conversationId).ifPresent(conv -> {
                conv.setSpam(isSpam);
                conv.setSpamReason(isSpam ? reason : null);
                conv.setSpamScore(isSpam ? score : 0);
                conv.setSpamMarkedAt(isSpam ? java.time.Instant.now() : null);
                conv.setSpamMarkedBy(isSpam ? actor : null);
                conversationRepository.save(conv);
            });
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
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được dùng AI bóc tách thông tin hóa đơn.");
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

    @GetMapping("/invoices")
    public ResponseEntity<Map<String, Object>> listInvoiceRequests(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(required = false) String conversationId,
            @RequestParam(required = false, defaultValue = "ALL") String status) {
        Optional<ApiSessionManager.ApiSession> sessionOpt = getApiSessionManager().resolveAuthorizationHeader(authHeader);
        if (sessionOpt.isEmpty()) {
            return unauthorizedResponse();
        }
        if (!isStaffOrAdmin(sessionOpt.get())) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được xem danh sách yêu cầu hóa đơn.");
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
        if (!isStaffOrAdmin(session)) {
            return forbiddenResponse("Chỉ Nhân viên CSKH hoặc Quản trị viên mới được tạo yêu cầu xuất hóa đơn.");
        }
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
        if (session.role() != UserRole.ADMIN) {
            return forbiddenResponse("Chỉ Quản trị viên (ADMIN) mới có quyền phê duyệt và xuất hóa đơn bản mềm PDF.");
        }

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
        byte[] pdfBytes = getInvoiceWorkflowService().generateInvoicePdfBytes(req, invoiceNumber, adminName);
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

        var issued = getInvoiceWorkflowService().markIssued(
                req, adminName, invoiceNumber, fileId, pdfFileName, sha256, sizeBytes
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
        if (session.role() != UserRole.ADMIN) {
            return forbiddenResponse("Chỉ Quản trị viên (ADMIN) mới có quyền từ chối yêu cầu xuất hóa đơn.");
        }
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
}
