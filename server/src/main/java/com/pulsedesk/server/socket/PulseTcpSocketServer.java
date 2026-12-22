package com.pulsedesk.server.socket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsedesk.server.ai.MlClassifierClient;
import com.pulsedesk.server.ai.OrgKnowledgeInheritanceService;
import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.FileAttachmentInfo;
import com.pulsedesk.server.model.MessageDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.security.*;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * TCP Socket Server thời gian thực cho hệ thống PulseDesk (mặc định cổng 8888).
 * Tích hợp toàn diện các nguyên lý An Ninh Mạng:
 * 1. Confidentiality: Trao đổi khóa phiên AES-256 qua khóa công khai RSA 2048-bit (chống Sniffing/MITM).
 * 2. Authentication: Thách đố Nonce Challenge-Response (AP 3.1 / AP 4.0) chống Playback/Replay Attack.
 * 3. Integrity & Non-repudiation: SHA-256 Checksum cho tệp tin, chữ ký số RSA cho phản hồi AI RAG.
 * 4. Access Control & DoS Defense: Phân quyền vai trò RBAC và Bộ lọc Rate Limiter theo địa chỉ IP.
 */
@Component
public class PulseTcpSocketServer {

    private static final Logger log = LoggerFactory.getLogger(PulseTcpSocketServer.class);
    private static final Pattern AI_MENTION_PATTERN = Pattern.compile("(?i)(?:^|\\s)@ai(?=$|\\s|[,.:;!?])");

    public static boolean containsAiMention(String text) {
        return text != null && !text.isBlank() && AI_MENTION_PATTERN.matcher(text).find();
    }

    public static String extractAiMentionPrompt(String text) {
        if (text == null || text.isBlank()) return "";
        return AI_MENTION_PATTERN.matcher(text).replaceAll(" ").replaceAll("\\s+", " ").trim();
    }

    @Value("${pulsedesk.tcp-server.port:8888}")
    private int port;

    private final DatabaseService databaseService;
    private final NonceChallengeManager nonceChallengeManager;
    private final SecureAiRagEngine secureAiRagEngine;
    private final RsaKeyManager rsaKeyManager;
    private final SecuritySessionManager securitySessionManager;
    private final RateLimiterFilter rateLimiterFilter;
    private final SupportShiftAndLockService shiftAndLockService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OrgKnowledgeInheritanceService orgKnowledgeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ApiSessionManager apiSessionManager;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MessageModerationService messageModerationService = new MessageModerationService();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpamDetectionService spamDetectionService = new SpamDetectionService();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MlClassifierClient mlClassifierClient;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.pulsedesk.server.repository.ConversationRepository conversationRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.pulsedesk.server.repository.ModerationReviewRepository moderationReviewRepository;

    public void setModerationReviewRepository(com.pulsedesk.server.repository.ModerationReviewRepository moderationReviewRepository) {
        this.moderationReviewRepository = moderationReviewRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.pulsedesk.server.ai.UserHabitLearningService userHabitLearningService;

    public void setUserHabitLearningService(com.pulsedesk.server.ai.UserHabitLearningService userHabitLearningService) {
        this.userHabitLearningService = userHabitLearningService;
    }

    public void setConversationRepository(com.pulsedesk.server.repository.ConversationRepository conversationRepository) {
        this.conversationRepository = conversationRepository;
    }

    public void setMlClassifierClient(MlClassifierClient mlClassifierClient) {
        this.mlClassifierClient = mlClassifierClient;
    }

    public void setApiSessionManager(ApiSessionManager apiSessionManager) {
        this.apiSessionManager = apiSessionManager;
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

    public int getBoundPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    private void persistUserSpamBestEffort(SpamDetectionService.SpamRecord record) {
        if (record == null || record.conversationId() == null || record.conversationId().isBlank()) return;
        String ownerKey = record.ownerKey();
        if (ownerKey == null || ownerKey.isBlank()) return;
        if (conversationRepository != null) {
            try {
                if (record.spam()) {
                    conversationRepository.upsertUserSpam(
                            ownerKey,
                            record.conversationId(),
                            record.reason(),
                            record.spamScore(),
                            record.markedAtEpochMs(),
                            record.markedBy()
                    );
                } else {
                    conversationRepository.deleteUserSpam(ownerKey, record.conversationId());
                }
            } catch (Exception ignored) {
                // Không chặn luồng chính nếu SQLite tạm thời offline
            }
        } else if (databaseService != null) {
            if (record.spam()) {
                databaseService.upsertUserSpamBestEffort(
                        ownerKey,
                        record.conversationId(),
                        record.reason(),
                        record.spamScore(),
                        record.markedAtEpochMs(),
                        record.markedBy()
                );
            } else {
                databaseService.deleteUserSpamBestEffort(ownerKey, record.conversationId());
            }
        }
    }

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ServerSocket serverSocket;
    private volatile boolean isRunning = false;

    private final Set<ClientHandler> activeClients = ConcurrentHashMap.newKeySet();

    private final ExecutorService clientExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pulsedesk-socket-worker");
        t.setDaemon(true);
        return t;
    });

    private Thread serverAcceptThread;

    public PulseTcpSocketServer(
            DatabaseService databaseService,
            NonceChallengeManager nonceChallengeManager,
            SecureAiRagEngine secureAiRagEngine,
            RsaKeyManager rsaKeyManager,
            SecuritySessionManager securitySessionManager,
            RateLimiterFilter rateLimiterFilter,
            SupportShiftAndLockService shiftAndLockService
    ) {
        this.databaseService = databaseService;
        this.nonceChallengeManager = nonceChallengeManager;
        this.secureAiRagEngine = secureAiRagEngine;
        this.rsaKeyManager = rsaKeyManager;
        this.securitySessionManager = securitySessionManager;
        this.rateLimiterFilter = rateLimiterFilter;
        this.shiftAndLockService = shiftAndLockService;
    }

    @PostConstruct
    public void startServer() {
        serverAcceptThread = new Thread(this::listenForClients, "pulsedesk-tcp-acceptor");
        serverAcceptThread.setDaemon(true);
        serverAcceptThread.start();
    }

    private void listenForClients() {
        try {
            serverSocket = new ServerSocket(port);
            isRunning = true;
            log.info("⚡ PulseDesk Real-Time TCP Socket Server started on PORT: {}", port);
            log.info("   - Security Suites: RSA-2048 + AES-256-GCM + Nonce AP 4.0 + SHA-256 Signatures");
            log.info("   - Network Defense: Rate Limiter + Role-Based Access Control + SQLite WAL");

            while (isRunning && !serverSocket.isClosed()) {
                Socket clientSocket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(clientSocket);
                activeClients.add(handler);
                clientExecutor.submit(handler);
            }
        } catch (Exception ex) {
            if (isRunning) {
                log.error("Lỗi TCP Socket Server: {}", ex.getMessage());
            }
        }
    }

    @PreDestroy
    public void stopServer() {
        isRunning = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
            for (ClientHandler client : activeClients) {
                client.closeConnection();
            }
            activeClients.clear();
            clientExecutor.shutdown();
            log.info("PulseDesk TCP Socket Server đã dừng an toàn.");
        } catch (Exception e) {
            log.error("Lỗi dừng TCP Socket Server: {}", e.getMessage());
        }
    }

    public void broadcastJson(String json, ClientHandler sender) {
        for (ClientHandler client : activeClients) {
            if (client != sender) {
                client.sendRaw(json);
            }
        }
    }

    public void broadcastChatMessage(String json, String conversationId, ClientHandler sender) {
        for (ClientHandler client : activeClients) {
            if (client != sender && canClientReceiveConversation(client, conversationId)) {
                client.sendRaw(json);
            }
        }
    }

    public void broadcastChatMessageFromHttp(MessageDocument savedMsg) {
        if (savedMsg == null || savedMsg.getConversationId() == null) return;
        try {
            String convId = savedMsg.getConversationId();
            boolean isCustomer = savedMsg.getSenderType() == SenderType.CUSTOMER;
            String senderStr = switch (savedMsg.getSenderType()) {
                case CUSTOMER -> "CUSTOMER";
                case ADMIN -> "ADMIN";
                case AI_ASSISTANT -> "AI_ASSISTANT";
                case SYSTEM -> "SYSTEM";
                default -> "AGENT";
            };
            String senderName = savedMsg.getSenderName() != null && !savedMsg.getSenderName().isBlank()
                    ? savedMsg.getSenderName()
                    : (savedMsg.getSenderType() == SenderType.AI_ASSISTANT
                    ? "Trợ lý AI"
                    : (isCustomer ? "Khách hàng" : "Nhân viên CSKH"));
            boolean maskSupportAgent = !isCustomer
                    && savedMsg.getSenderType() != SenderType.AI_ASSISTANT
                    && savedMsg.getSenderType() != SenderType.SYSTEM
                    && SupportShiftAndLockService.isSupportConversation(convId);
            String customerFacingName = maskSupportAgent
                    ? SupportShiftAndLockService.CUSTOMER_FACING_SUPPORT_NAME
                    : senderName;
            Map<String, Object> outbound = new HashMap<>();
            outbound.put("type", "CHAT_MESSAGE");
            outbound.put("id", savedMsg.getId());
            outbound.put("conversationId", convId);
            outbound.put("senderId", savedMsg.getSenderId() != null ? savedMsg.getSenderId() : "");
            outbound.put("senderName", senderName);
            outbound.put("customerFacingName", customerFacingName);
            outbound.put("internalSenderId", savedMsg.getSenderId() != null ? savedMsg.getSenderId() : "");
            outbound.put("internalSenderName", senderName);
            outbound.put("sender", senderStr);
            outbound.put("message", savedMsg.getContent() != null ? savedMsg.getContent() : "");
            putRichMessageFields(outbound, savedMsg);
            outbound.put("timestamp", System.currentTimeMillis());
            if (savedMsg.getAttachment() != null) {
                var att = savedMsg.getAttachment();
                Map<String, Object> attMap = new HashMap<>();
                attMap.put("fileName", att.getFileName());
                attMap.put("fileSizeBytes", att.getFileSizeBytes());
                attMap.put("verificationHash", att.getSha256());
                attMap.put("isVerified", true);
                outbound.put("attachment", attMap);
            }
            broadcastChatMessage(objectMapper.writeValueAsString(outbound), convId, null);
        } catch (Exception e) {
            log.warn("Lỗi broadcast HTTP message qua TCP: {}", e.getMessage());
        }
    }

    /**
     * Khi thành viên nhắc @AI trong đoạn chat (nhóm / DM / CSKH), tự động trả lời công khai
     * bằng tin nhắn SenderType.AI_ASSISTANT để toàn bộ thành viên cùng thấy.
     */
    public void triggerSharedAiMentionIfNeeded(String conversationId, MessageDocument userMessage) {
        if (conversationId == null || conversationId.isBlank()
                || userMessage == null
                || userMessage.getSenderType() == SenderType.AI_ASSISTANT
                || userMessage.getSenderType() == SenderType.SYSTEM
                || secureAiRagEngine == null
                || databaseService == null
                || !containsAiMention(userMessage.getContent())) {
            return;
        }

        CompletableFuture.runAsync(() -> {
            try {
                String extracted = extractAiMentionPrompt(userMessage.getContent());
                String prompt = extracted.isBlank()
                        ? "Hãy hỗ trợ trả lời và tóm tắt nhanh tình huống hiện tại cho mọi người trong đoạn chat."
                        : extracted;

                boolean isGroup = conversationId.startsWith("grp_") || conversationId.startsWith("group_");
                String title = isGroup ? "Nhóm trao đổi" : "Đoạn chat";
                Map<String, String> nicknames = Map.of();
                if (conversationRepository != null) {
                    try {
                        Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId);
                        if (convOpt != null && convOpt.isPresent()) {
                            ConversationDocument conv = convOpt.get();
                            if (conv.getCustomerName() != null && !conv.getCustomerName().isBlank()) {
                                title = conv.getCustomerName().trim();
                            }
                            if (conv.getMemberNicknames() != null) {
                                nicknames = conv.getMemberNicknames();
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }

                String askerId = userMessage.getSenderId() != null ? userMessage.getSenderId() : "";
                String askerKey = ApiSessionManager.normalizeAccountKey(askerId);
                String askerDisplay = resolveDisplayWithNickname(askerId, userMessage.getSenderName(), nicknames);
                String convType = isGroup ? "GROUP" : (SupportShiftAndLockService.isSupportConversation(conversationId) ? "SUPPORT" : "DM");

                List<String> recentLines = new ArrayList<>();
                try {
                    List<MessageDocument> msgs = databaseService.getConversationMessagesAsync(conversationId)
                            .get(3, TimeUnit.SECONDS);
                    if (msgs != null && !msgs.isEmpty()) {
                        List<MessageDocument> valid = msgs.stream()
                                .filter(m -> m != null
                                        && !m.isRecalled()
                                        && m.getSenderType() != SenderType.SYSTEM
                                        && m.getSenderType() != SenderType.AI_ASSISTANT
                                        && (userMessage.getId() == null || !userMessage.getId().equals(m.getId()))
                                        && ((m.getContent() != null && !m.getContent().isBlank()
                                                && !containsAiMention(m.getContent())
                                                && !OrgKnowledgeInheritanceService.isAiBoilerplateText(m.getContent()))
                                            || (m.getAttachment() != null && m.getAttachment().getFileName() != null
                                                && !m.getAttachment().getFileName().isBlank())))
                                .toList();
                        int start = Math.max(0, valid.size() - 5000);
                        DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                                .withZone(ZoneId.systemDefault());
                        for (int i = start; i < valid.size(); i++) {
                            MessageDocument m = valid.get(i);
                            boolean mine = !askerKey.isBlank()
                                    && askerKey.equals(ApiSessionManager.normalizeAccountKey(m.getSenderId()));
                            String label = resolveDisplayWithNickname(m.getSenderId(), m.getSenderName(), nicknames);
                            String tsPart = m.getTimestamp() != null ? " | " + tsFmt.format(m.getTimestamp()) : "";
                            String idPart = (m.getId() != null && !m.getId().isBlank()) ? " | #" + m.getId().trim() : "";
                            String bodyText = m.getContent() != null ? m.getContent().trim() : "";
                            if (m.getAttachment() != null && m.getAttachment().getFileName() != null
                                    && !m.getAttachment().getFileName().isBlank()) {
                                String attTag = "[Tệp đính kèm: " + m.getAttachment().getFileName().trim() + "]";
                                bodyText = bodyText.isBlank() ? attTag : (bodyText + " " + attTag);
                            }
                            recentLines.add("[" + (mine ? ("BẠN - " + askerDisplay) : label) + tsPart + idPart + "]: " + bodyText);
                        }
                    }
                } catch (Exception ignored) {
                }
                if (recentLines.isEmpty() && userMessage.getContent() != null && !userMessage.getContent().isBlank()) {
                    Instant ts = userMessage.getTimestamp() != null ? userMessage.getTimestamp() : Instant.now();
                    String tsNow = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                            .withZone(ZoneId.systemDefault()).format(ts);
                    String idNow = (userMessage.getId() != null && !userMessage.getId().isBlank()) ? " | #" + userMessage.getId().trim() : "";
                    recentLines.add("[BẠN - " + askerDisplay + " | " + tsNow + idNow + "]: " + userMessage.getContent().trim());
                }

                com.pulsedesk.server.ai.SecureAiRagEngine.RagResponse rag;
                // Công khai trong nhóm: CHỈ dùng tri thức của đúng nhóm + tổ chức, KHÔNG lộ trí nhớ cá nhân của người gọi
                try (var ignoredScope = OrgKnowledgeInheritanceService.openRetrievalScope(
                        Set.of(), conversationId, "", askerDisplay, convType, true)) {
                    rag = secureAiRagEngine.processInChatAssistantQuery(
                            prompt, title, recentLines, "STAFF", askerId, List.of()
                    );
                }
                if (rag == null || rag.answer() == null || rag.answer().isBlank()) {
                    return;
                }
                String aiMsgId = "ai_" + UUID.randomUUID().toString().substring(0, 10);
                databaseService.saveIncomingMessageAsync(
                        aiMsgId,
                        conversationId,
                        "ai_pulsedesk",
                        "Trợ lý AI",
                        SenderType.AI_ASSISTANT,
                        rag.answer().trim(),
                        null
                ).thenAccept(this::broadcastChatMessageFromHttp);
            } catch (Exception ex) {
                log.warn("Không thể xử lý @AI chung trong hội thoại {}: {}", conversationId, ex.getMessage());
            }
        });
    }

    private static String resolveDisplayWithNickname(String senderId, String senderName, Map<String, String> nicknames) {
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

    private boolean canClientReceiveConversation(ClientHandler client, String conversationId) {
        if (client == null || conversationId == null || conversationId.isBlank()) {
            return false;
        }
        String rawRole = (!"GUEST".equalsIgnoreCase(client.authenticatedRole) && client.authenticatedRole != null)
                ? client.authenticatedRole
                : client.boundUserRole;
        Optional<UserRole> roleOpt = UserRole.parseRole(rawRole);
        if (roleOpt.isEmpty()) {
            return false;
        }
        boolean baseAllowed = ApiSessionManager.canAccessConversation(
                roleOpt.get(),
                client.authenticatedEmail,
                client.boundUserKey,
                client.authenticatedUserId,
                conversationId
        );
        if (!baseAllowed) {
            return false;
        }
        if ((conversationId.startsWith("grp_") || conversationId.startsWith("group_")) && conversationRepository != null) {
            try {
                Optional<ConversationDocument> convOpt = conversationRepository.findById(conversationId);
                if (convOpt != null && convOpt.isPresent()) {
                    List<String> members = convOpt.get().getMemberIds();
                    if (members != null && !members.isEmpty()) {
                        return clientMatchesAnyMember(client, members);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return true;
    }

    private boolean isStaffOrAdminClient(ClientHandler client) {
        if (client == null) return false;
        Optional<UserRole> roleOpt = UserRole.parseRole(client.authenticatedRole);
        return roleOpt.map(r -> r == UserRole.STAFF || r == UserRole.ADMIN).orElse(false);
    }

    public void broadcastJsonAll(String json) {
        for (ClientHandler client : activeClients) {
            client.sendRaw(json);
        }
    }

    public void broadcastConversationState(SupportShiftAndLockService.ConversationLockRecord lock) {
        if (lock == null) return;
        try {
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "CONVERSATION_STATE_CHANGED");
            packet.put("conversationId", lock.conversationId());
            packet.put("lock", shiftAndLockService.toLockMap(lock));
            packet.put("timestamp", System.currentTimeMillis());
            String payload = objectMapper.writeValueAsString(packet);
            for (ClientHandler client : activeClients) {
                if (canClientReceiveConversation(client, lock.conversationId())) {
                    client.sendRaw(payload);
                }
            }
        } catch (Exception e) {
            log.warn("Lỗi broadcast CONVERSATION_STATE_CHANGED: {}", e.getMessage());
        }
    }

    public void broadcastLockChanges(List<SupportShiftAndLockService.ConversationLockRecord> locks) {
        if (locks == null) return;
        for (var lock : locks) {
            broadcastConversationState(lock);
        }
    }

    public void broadcastShiftState(SupportShiftAndLockService.AgentShiftSession session) {
        if (session == null) return;
        try {
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "SHIFT_STATE_CHANGED");
            packet.put("agent", shiftAndLockService.toSessionMap(session));
            packet.put("timestamp", System.currentTimeMillis());
            String payload = objectMapper.writeValueAsString(packet);
            for (ClientHandler client : activeClients) {
                if (isStaffOrAdminClient(client)) {
                    client.sendRaw(payload);
                }
            }
        } catch (Exception e) {
            log.warn("Lỗi broadcast SHIFT_STATE_CHANGED: {}", e.getMessage());
        }
    }

    private boolean clientMatchesSpamOwner(ClientHandler client, String ownerKey) {
        if (client == null) return false;
        if (SpamDetectionService.SCOPE_SUPPORT_STAFF.equals(ownerKey)) {
            return isStaffOrAdminClient(client);
        }
        if (ownerKey == null || ownerKey.isBlank()) {
            return true;
        }
        String normOwner = ApiSessionManager.normalizeAccountKey(ownerKey);
        Set<String> keys = ApiSessionManager.candidateAccountKeys(
                client.authenticatedEmail, client.boundUserKey, client.authenticatedUserId);
        return keys.contains(normOwner);
    }

    public void broadcastSpamStatus(SpamDetectionService.SpamRecord record) {
        if (record == null) return;
        try {
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "SPAM_STATUS_UPDATE");
            packet.put("conversationId", record.conversationId());
            packet.put("ownerKey", record.ownerKey() != null ? record.ownerKey() : "");
            packet.put("spam", record.spam());
            packet.put("reason", record.reason());
            packet.put("spamScore", record.spamScore());
            packet.put("markedBy", record.markedBy());
            packet.put("timestamp", System.currentTimeMillis());
            String payload = objectMapper.writeValueAsString(packet);
            for (ClientHandler client : activeClients) {
                if (clientMatchesSpamOwner(client, record.ownerKey())
                        && canClientReceiveConversation(client, record.conversationId())) {
                    client.sendRaw(payload);
                }
            }
        } catch (Exception e) {
            log.warn("Lỗi broadcast SPAM_STATUS_UPDATE: {}", e.getMessage());
        }
    }

    public void broadcastGroupCreatedOrUpdated(ConversationDocument group, String actorName) {
        if (group == null || group.getId() == null || group.getId().isBlank()) return;
        try {
            List<String> members = group.getMemberIds() != null ? group.getMemberIds() : List.of();
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "GROUP_SYNC");
            packet.put("id", group.getId());
            packet.put("customerName", group.getCustomerName() != null ? group.getCustomerName() : "Nhóm nội bộ");
            packet.put("topic", group.getIssueType() != null ? group.getIssueType() : "Trao đổi nội bộ");
            packet.put("groupCode", group.getGroupCode() != null ? group.getGroupCode() : "");
            packet.put("memberCount", Math.max(1, members.size()));
            packet.put("members", members);
            packet.put("memberNicknames", group.getMemberNicknames() != null ? group.getMemberNicknames() : Map.of());
            packet.put("ownerId", group.getOwnerId() != null ? group.getOwnerId() : "");
            packet.put("memberRoles", group.getMemberRoles() != null ? group.getMemberRoles() : Map.of());
            packet.put("mutedMemberIds", group.getMutedMemberIds() != null ? group.getMutedMemberIds() : List.of());
            packet.put("onlyAdminsCanSend", group.isOnlyAdminsCanSend());
            packet.put("onlyAdminsCanEditInfo", group.isOnlyAdminsCanEditInfo());
            packet.put("onlyAdminsCanAddMembers", group.isOnlyAdminsCanAddMembers());
            packet.put("pinnedMessageId", group.getPinnedMessageId() != null ? group.getPinnedMessageId() : "");
            packet.put("senderName", actorName != null && !actorName.isBlank() ? actorName : "Đồng nghiệp");
            packet.put("timestamp", System.currentTimeMillis());
            String payload = objectMapper.writeValueAsString(packet);
            for (ClientHandler client : activeClients) {
                if (members.isEmpty() || clientMatchesAnyMember(client, members)) {
                    client.sendRaw(payload);
                }
            }
        } catch (Exception e) {
            log.warn("Lỗi broadcast GROUP_SYNC: {}", e.getMessage());
        }
    }

    public void broadcastMessageUpdated(MessageDocument savedMsg) {
        if (savedMsg == null || savedMsg.getConversationId() == null) return;
        try {
            String convId = savedMsg.getConversationId();
            boolean isCustomer = savedMsg.getSenderType() == SenderType.CUSTOMER;
            String senderStr = switch (savedMsg.getSenderType() != null ? savedMsg.getSenderType() : SenderType.CUSTOMER) {
                case CUSTOMER -> "CUSTOMER";
                case ADMIN -> "ADMIN";
                default -> "AGENT";
            };
            String senderName = savedMsg.getSenderName() != null ? savedMsg.getSenderName() : "Thành viên";
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "MESSAGE_UPDATED");
            packet.put("id", savedMsg.getId());
            packet.put("conversationId", convId);
            packet.put("senderId", savedMsg.getSenderId() != null ? savedMsg.getSenderId() : "");
            packet.put("senderName", senderName);
            packet.put("customerFacingName", (!isCustomer && SupportShiftAndLockService.isSupportConversation(convId))
                    ? SupportShiftAndLockService.CUSTOMER_FACING_SUPPORT_NAME : senderName);
            packet.put("sender", senderStr);
            packet.put("message", savedMsg.getContent() != null ? savedMsg.getContent() : "");
            putRichMessageFields(packet, savedMsg);
            packet.put("timestamp", savedMsg.getTimestamp() != null ? savedMsg.getTimestamp().toEpochMilli() : System.currentTimeMillis());
            if (savedMsg.getAttachment() != null) {
                var att = savedMsg.getAttachment();
                Map<String, Object> attMap = new HashMap<>();
                attMap.put("fileName", att.getFileName());
                attMap.put("fileSizeBytes", att.getFileSizeBytes());
                attMap.put("verificationHash", att.getSha256());
                attMap.put("isVerified", true);
                packet.put("attachment", attMap);
            }
            broadcastChatMessage(objectMapper.writeValueAsString(packet), convId, null);
        } catch (Exception e) {
            log.warn("Lỗi broadcast MESSAGE_UPDATED: {}", e.getMessage());
        }
    }

    public void broadcastMessageDeleted(String conversationId, String messageId) {
        if (conversationId == null || conversationId.isBlank() || messageId == null || messageId.isBlank()) return;
        try {
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "MESSAGE_DELETED");
            packet.put("conversationId", conversationId);
            packet.put("messageId", messageId);
            packet.put("timestamp", System.currentTimeMillis());
            broadcastChatMessage(objectMapper.writeValueAsString(packet), conversationId, null);
        } catch (Exception e) {
            log.warn("Lỗi broadcast MESSAGE_DELETED: {}", e.getMessage());
        }
    }

    public void broadcastGroupRemoved(String conversationId, List<String> targetMembers, String reason) {
        if (conversationId == null || conversationId.isBlank() || targetMembers == null || targetMembers.isEmpty()) return;
        try {
            Map<String, Object> packet = new HashMap<>();
            packet.put("type", "GROUP_REMOVED");
            packet.put("conversationId", conversationId);
            packet.put("reason", reason != null ? reason : "Bạn không còn trong nhóm này.");
            packet.put("timestamp", System.currentTimeMillis());
            String payload = objectMapper.writeValueAsString(packet);
            for (ClientHandler client : activeClients) {
                if (clientMatchesAnyMember(client, targetMembers)) {
                    client.sendRaw(payload);
                }
            }
        } catch (Exception e) {
            log.warn("Lỗi broadcast GROUP_REMOVED: {}", e.getMessage());
        }
    }

    private static void putRichMessageFields(Map<String, Object> map, MessageDocument msg) {
        if (msg == null) return;
        map.put("replyToMessageId", msg.getReplyToMessageId() != null ? msg.getReplyToMessageId() : "");
        map.put("replyToSenderName", msg.getReplyToSenderName() != null ? msg.getReplyToSenderName() : "");
        map.put("replyToSnippet", msg.getReplyToSnippet() != null ? msg.getReplyToSnippet() : "");
        map.put("forwarded", msg.isForwarded());
        map.put("forwardedFromName", msg.getForwardedFromName() != null ? msg.getForwardedFromName() : "");
        map.put("edited", msg.isEdited());
        map.put("recalled", msg.isRecalled());
        map.put("recalledBy", msg.getRecalledBy() != null ? msg.getRecalledBy() : "");
        map.put("pinned", msg.isPinned());
    }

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
                moderationReviewRepository.save(new com.pulsedesk.server.model.ModerationReviewDocument(
                        messageId, conversationId, senderId, rawContent,
                        "TOXIC_BLOCKED", 0.96, "RULE_JAVA"));
                return;
            }
            if (moderation.masked()) {
                moderationReviewRepository.save(new com.pulsedesk.server.model.ModerationReviewDocument(
                        messageId, conversationId, senderId, rawContent,
                        "SEVERE_PROFANITY_MASKED", 0.95, "RULE_JAVA"));
                return;
            }
            if (mlClassifierClient != null && rawContent.trim().length() >= 6) {
                CompletableFuture.runAsync(() -> {
                    try {
                        mlClassifierClient.predictToxic(rawContent).ifPresent(pred -> {
                            if (pred.isToxic() && pred.toxicProbability() >= 0.65) {
                                moderationReviewRepository.save(new com.pulsedesk.server.model.ModerationReviewDocument(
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

    private boolean clientMatchesAnyMember(ClientHandler client, List<String> members) {
        if (client == null || members == null || members.isEmpty()) return false;
        Set<String> keys = ApiSessionManager.candidateAccountKeys(
                client.authenticatedEmail,
                client.boundUserKey,
                client.authenticatedUserId
        );
        for (String m : members) {
            if (m == null || m.isBlank()) continue;
            if (client.authenticatedEmail != null && m.equalsIgnoreCase(client.authenticatedEmail)) return true;
            if (client.boundUserKey != null && m.equalsIgnoreCase(client.boundUserKey)) return true;
            if (client.authenticatedUserId != null && m.equalsIgnoreCase(client.authenticatedUserId)) return true;
            if (keys.contains(ApiSessionManager.normalizeAccountKey(m))) return true;
        }
        return false;
    }

    /**
     * Đại diện phiên kết nối TCP của từng Client.
     */
    public class ClientHandler implements Runnable {
        private final Socket socket;
        private BufferedReader reader;
        private PrintWriter writer;
        private String clientIp;
        private String activeSessionId;
        private volatile boolean secureChannelEnabled = false;
        private volatile String authenticatedUserId;
        private volatile String authenticatedEmail;
        private volatile String authenticatedRole = "GUEST";
        private volatile String boundUserKey;
        private volatile String boundUserName;
        private volatile String boundUserRole;

        public ClientHandler(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            try {
                clientIp = socket.getRemoteSocketAddress().toString();
                log.info("🟢 TCP Client kết nối: {}", clientIp);

                reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                writer = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);

                // Gửi bản tin chào mừng & Đặc tả các cơ chế an ninh hỗ trợ
                Map<String, Object> welcome = Map.of(
                        "type", "SYSTEM",
                        "sender", "SYSTEM",
                        "message", "Connected to PulseDesk Server (Network Security Architecture Active)",
                        "securitySuites", List.of("RSA_2048_EXCHANGE", "AES_256_GCM", "NONCE_AP4", "SHA256_DIGEST_SIGNATURE"),
                        "serverRsaPublicKey", rsaKeyManager.getPublicKeyBase64(),
                        "timestamp", System.currentTimeMillis()
                );
                sendRaw(objectMapper.writeValueAsString(welcome));

                String line;
                while (isRunning && (line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    handleIncomingPacket(line);
                }
            } catch (Exception ex) {
                log.debug("Client {} ngắt kết nối: {}", clientIp, ex.getMessage());
            } finally {
                closeConnection();
                activeClients.remove(this);
                if (activeSessionId != null) {
                    securitySessionManager.removeSession(activeSessionId);
                }
                if (boundUserKey != null && !"CUSTOMER".equalsIgnoreCase(boundUserRole)) {
                    var offlineSession = shiftAndLockService.markAgentSocketClosed(boundUserKey);
                    broadcastShiftState(offlineSession);
                }
                log.info("🔴 Client đã thoát: {} (Còn lại: {} clients)", clientIp, activeClients.size());
            }
        }

        // Điểm tiếp nhận gói tin TCP từ Client: lọc DoS theo IP, giải mã SECURE_PAYLOAD rồi định tuyến theo action
        private void handleIncomingPacket(String rawJson) {
            try {
                // 1. Kiểm tra phòng vệ DoS (Rate Limiting Filter)
                if (!rateLimiterFilter.allowGeneralRequest(clientIp)) {
                    sendJson(Map.of("type", "RATE_LIMIT_EXCEEDED", "error", "Yêu cầu vượt quá ngưỡng lưu lượng an toàn!"));
                    return;
                }

                JsonNode root = objectMapper.readTree(rawJson);
                String action = root.path("action").asText("MESSAGE").toUpperCase();

                // 2. Hỗ trợ bóc gỡ gói tin đã mã hóa phiên (Confidentiality / AES-256-GCM)
                if ("SECURE_PAYLOAD".equals(action)) {
                    String cipherText = root.path("cipherText").asText("");
                    SecuritySessionManager.SecureSession session = securitySessionManager.getSession(activeSessionId);
                    if (session == null) {
                        sendJson(Map.of("type", "SECURITY_ERROR", "error", "Phiên bảo mật chưa được thiết lập khóa!"));
                        return;
                    }
                    String decryptedJson = securitySessionManager.decryptPayload(session, cipherText);
                    root = objectMapper.readTree(decryptedJson);
                    action = root.path("action").asText("MESSAGE").toUpperCase();
                }

                switch (action) {
                    case "GET_PUBLIC_KEY" -> handleGetPublicKey();
                    case "EXCHANGE_SESSION_KEY" -> handleExchangeSessionKey(root);
                    case "REQUEST_NONCE" -> handleNonceRequest(root);
                    case "AUTH_LOGIN" -> handleTcpLogin(root);
                    case "AUTH_TOKEN" -> handleAuthToken(root);
                    case "FILE_TRANSFER" -> handleFileTransfer(root);
                    case "AI_QUERY" -> handleAiQuery(root);
                    case "GROUP_SYNC" -> handleGroupSync(root);
                    case "SET_SHIFT_STATUS" -> handleSetShiftStatus(root);
                    case "CLAIM_CONVERSATION" -> handleClaimConversation(root);
                    case "RELEASE_CONVERSATION" -> handleReleaseConversation(root);
                    case "TRANSFER_CONVERSATION" -> handleTransferConversation(root);
                    case "RESOLVE_CONVERSATION" -> handleResolveConversation(root);
                    case "CHAT_SEND", "MESSAGE" -> handleChatMessage(root);
                    default -> handleChatMessage(root);
                }
            } catch (Exception ex) {
                log.warn("Lỗi phân tích gói tin từ client {}: {} - Raw: {}", clientIp, ex.getMessage(), rawJson);
            }
        }

        // A. Cung cấp Public Key của Server (Bảo đảm tin cậy / KDC-CA model)
        private void handleGetPublicKey() {
            sendJson(Map.of(
                    "type", "PUBLIC_KEY_RESPONSE",
                    "publicKey", rsaKeyManager.getPublicKeyBase64(),
                    "algorithm", "RSA-2048",
                    "timestamp", System.currentTimeMillis()
            ));
        }

        // B. Trao đổi khóa phiên đối xứng (Confidentiality: RSA Decrypt AES Key)
        private void handleExchangeSessionKey(JsonNode root) {
            try {
                String encryptedAesKey = root.path("encryptedAesKey").asText("");
                byte[] rawAesKey = rsaKeyManager.decryptWithPrivateKey(encryptedAesKey);

                if (rawAesKey.length != 32) {
                    sendJson(Map.of("type", "KEY_EXCHANGE_ERROR", "error", "Khóa AES-256 không hợp lệ (yêu cầu đúng 256 bits)!"));
                    return;
                }

                var session = securitySessionManager.registerSession(clientIp, rawAesKey);
                this.activeSessionId = session.sessionId();

                sendJson(Map.of(
                        "type", "SESSION_KEY_ACK",
                        "status", "ESTABLISHED",
                        "sessionId", activeSessionId,
                        "cipherSuite", "AES-256-GCM",
                        "timestamp", System.currentTimeMillis()
                ));
                this.secureChannelEnabled = true;
                log.info("🔑 Trao đổi khóa phiên thành công cho Client [{}]. SessionId: {} (AES-256-GCM hai chiều)", clientIp, activeSessionId);
            } catch (Exception e) {
                log.error("Lỗi trao đổi khóa phiên: {}", e.getMessage());
                sendJson(Map.of("type", "KEY_EXCHANGE_ERROR", "error", "Giải mã khóa phiên thất bại!"));
            }
        }

        // C. Cấp phát Nonce Challenge (Chống Replay Attack / AP 3.1 & AP 4.0)
        private void handleNonceRequest(JsonNode root) {
            if (!rateLimiterFilter.allowAuthRequest(clientIp)) {
                sendJson(Map.of("type", "AUTH_ERROR", "error", "Thao tác xác thực quá thường xuyên, vui lòng đợi 1 phút!"));
                return;
            }

            String identifier = root.path("identifier").asText("").trim();
            String nonce = nonceChallengeManager.issueNonce(identifier.isEmpty() ? clientIp : identifier);
            sendJson(Map.of(
                    "type", "NONCE_CHALLENGE",
                    "nonce", nonce,
                    "ttlSeconds", 60,
                    "timestamp", System.currentTimeMillis()
            ));
        }

        // D. Xác thực định danh có kèm Nonce và phân quyền vai trò (RBAC)
        private void handleTcpLogin(JsonNode root) {
            String identifier = root.path("identifier").asText("").trim();
            String password = root.path("password").asText("");
            String nonce = root.path("nonce").asText("");
            String expectedRole = root.path("expectedRole").asText(root.path("role").asText("")).trim();

            // 1. Kiểm tra và hủy Nonce ngay lập tức (Single-use)
            if (!nonceChallengeManager.validateAndConsumeNonce(nonce, identifier.isEmpty() ? clientIp : identifier)) {
                sendJson(Map.of("type", "AUTH_RESPONSE", "status", "FAILED", "error", "Nonce không hợp lệ hoặc đã bị replay!"));
                return;
            }

            // 2. Xác thực với SQLite Server (mật khẩu đã băm BCrypt + Salt)
            databaseService.authenticateAsync(identifier, password).thenAccept(userOpt -> {
                if (userOpt.isPresent()) {
                    UserDocument user = userOpt.get();
                    authenticatedUserId = user.getId();
                    authenticatedEmail = user.getEmail();
                    authenticatedRole = UserRole.USER.name();
                    String canonicalId = (user.getEmail() != null && !user.getEmail().isBlank())
                            ? user.getEmail()
                            : user.getId();
                    bindSessionIdentity(canonicalId, user.getFullName(), authenticatedRole);

                    if (activeSessionId != null) {
                        securitySessionManager.bindUserToSession(activeSessionId, user.getId(), user.getEmail(), authenticatedRole);
                    }

                    sendJson(Map.of(
                            "type", "AUTH_RESPONSE",
                            "status", "SUCCESS",
                            "userId", user.getId(),
                            "email", user.getEmail(),
                            "fullName", user.getFullName(),
                            "role", authenticatedRole,
                            "sessionId", activeSessionId != null ? activeSessionId : ""
                    ));
                } else {
                    sendJson(Map.of("type", "AUTH_RESPONSE", "status", "FAILED", "error", "Email hoặc mật khẩu không chính xác!"));
                }
            });
        }

        private void handleAuthToken(JsonNode root) {
            if (apiSessionManager == null) {
                sendJson(Map.of("type", "AUTH_ERROR", "error", "Dịch vụ xác thực token chưa sẵn sàng."));
                return;
            }
            String token = root.path("token").asText("").trim();
            var sessionOpt = apiSessionManager.resolveToken(token);
            if (sessionOpt.isEmpty()) {
                sendJson(Map.of("type", "AUTH_ERROR", "code", "UNAUTHORIZED", "error", "Token Socket không hợp lệ hoặc đã hết hạn."));
                return;
            }
            var session = sessionOpt.get();
            authenticatedUserId = session.userId();
            authenticatedEmail = session.email();
            authenticatedRole = UserRole.USER.name();
            bindSessionIdentity(session.preferredSenderId(), session.preferredDisplayName(), authenticatedRole);
            sendJson(Map.of(
                    "type", "AUTH_TOKEN_OK",
                    "status", "SUCCESS",
                    "email", authenticatedEmail != null ? authenticatedEmail : "",
                    "role", authenticatedRole
            ));
        }

        private boolean requireAuthenticatedSocket() {
            if (authenticatedRole == null || "GUEST".equalsIgnoreCase(authenticatedRole)) {
                sendJson(Map.of(
                        "type", "SECURITY_ERROR",
                        "code", "UNAUTHORIZED",
                        "error", "Phiên Socket chưa xác thực (cần AUTH_TOKEN hoặc AUTH_LOGIN)."
                ));
                return false;
            }
            return true;
        }

        private boolean requireStaffSocketRole() {
            if (!requireAuthenticatedSocket()) return false;
            if (!isStaffOrAdminClient(this)) {
                sendJson(Map.of(
                        "type", "SECURITY_ERROR",
                        "code", "FORBIDDEN",
                        "error", "Chỉ Nhân viên CSKH hoặc Quản trị viên mới được phép thực hiện thao tác này."
                ));
                return false;
            }
            return true;
        }

        private String resolvedSocketUserId() {
            if (authenticatedEmail != null && !authenticatedEmail.isBlank()) return authenticatedEmail;
            if (boundUserKey != null && !boundUserKey.isBlank()) return boundUserKey;
            return authenticatedUserId != null ? authenticatedUserId : "";
        }

        // E. Truyền tệp tin kèm kiểm tra toàn vẹn SHA-256 (Message Integrity)
        private void handleFileTransfer(JsonNode root) {
            if (!requireAuthenticatedSocket()) return;
            String convId = root.path("conversationId").asText("");
            if (!canClientReceiveConversation(this, convId)) {
                sendJson(Map.of("type", "SECURITY_ERROR", "code", "FORBIDDEN", "error", "Không có quyền gửi tệp vào hội thoại này."));
                return;
            }
            String fileName = root.path("fileName").asText("file.bin");
            String fileType = root.path("fileType").asText("application/octet-stream");
            String expectedSha256 = root.path("sha256").asText("").toLowerCase();
            String base64Content = root.path("content").asText("");

            try {
                byte[] fileBytes = Base64.getDecoder().decode(base64Content);
                String actualSha256 = SecurityCryptoUtils.calculateSha256(fileBytes).toLowerCase();

                if (!actualSha256.equals(expectedSha256)) {
                    log.warn("🛡️ Integrity Breach: Tệp tin bị sai lệch SHA-256! Expected: {}, Actual: {}", expectedSha256, actualSha256);
                    sendJson(Map.of(
                            "type", "FILE_ERROR",
                            "error", "Toàn vẹn tệp tin bị vi phạm! SHA-256 không khớp.",
                            "expectedSha256", expectedSha256,
                            "actualSha256", actualSha256
                    ));
                    return;
                }

                FileAttachmentInfo attachment = new FileAttachmentInfo(
                        fileName,
                        fileType,
                        fileBytes.length,
                        "/uploads/" + actualSha256 + "_" + fileName,
                        actualSha256
                );

                SenderType senderType = "CUSTOMER".equalsIgnoreCase(authenticatedRole)
                        ? SenderType.CUSTOMER
                        : ("ADMIN".equalsIgnoreCase(authenticatedRole) ? SenderType.ADMIN : SenderType.STAFF);
                String senderName = (boundUserName != null && !boundUserName.isBlank()) ? boundUserName : authenticatedRole;

                databaseService.saveIncomingMessageAsync(
                        convId,
                        resolvedSocketUserId(),
                        senderName,
                        senderType,
                        "[Đính kèm tệp tin: " + fileName + " (SHA-256 Checksum Verified)]",
                        attachment
                ).thenAccept(saved -> {
                    sendJson(Map.of("type", "FILE_SUCCESS", "messageId", saved.getId(), "sha256", actualSha256));
                    broadcastChatMessage(createJsonString(Map.of(
                            "type", "FILE_ATTACHMENT",
                            "conversationId", convId,
                            "fileName", fileName,
                            "sha256", actualSha256,
                            "sizeBytes", fileBytes.length
                    )), convId, this);
                });

            } catch (Exception e) {
                sendJson(Map.of("type", "FILE_ERROR", "error", "Lỗi giải mã tệp tin: " + e.getMessage()));
            }
        }

        // F. Luồng Chat AI RAG Bảo Mật: Prompt Injection Shield + Trích dẫn + Ký số Non-repudiation
        private void handleAiQuery(JsonNode root) {
            if (!requireAuthenticatedSocket()) return;
            String question = root.path("question").asText("").trim();
            String convId = root.path("conversationId").asText("conv_1");

            Set<String> callerKeys = new LinkedHashSet<>(ApiSessionManager.candidateAccountKeys(
                    authenticatedEmail, boundUserKey, authenticatedUserId));
            String verifiedConvId = convId;
            if ((convId.startsWith("grp_") || convId.startsWith("group_")) && conversationRepository != null) {
                verifiedConvId = "";
                try {
                    var convOpt = conversationRepository.findById(convId);
                    if (convOpt != null && convOpt.isPresent()) {
                        List<String> members = convOpt.get().getMemberIds();
                        if (members != null && members.stream()
                                .map(ApiSessionManager::normalizeAccountKey)
                                .anyMatch(callerKeys::contains)) {
                            verifiedConvId = convId;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            String habitHint = userHabitLearningService != null ? userHabitLearningService.buildPersonalizationHint(authenticatedEmail) : "";
            if (userHabitLearningService != null) {
                userHabitLearningService.recordTopicQuery(authenticatedEmail, question);
            }
            com.pulsedesk.server.ai.SecureAiRagEngine.RagResponse ragResult;
            try (var ignoredScope = OrgKnowledgeInheritanceService.openRetrievalScope(callerKeys, verifiedConvId, habitHint)) {
                ragResult = secureAiRagEngine.processSecureRagQuery(question, authenticatedRole, authenticatedUserId);
            }

            Map<String, Object> aiPacket = new HashMap<>();
            aiPacket.put("type", "AI_RESPONSE");
            aiPacket.put("conversationId", convId);
            aiPacket.put("answer", ragResult.answer());
            aiPacket.put("citations", ragResult.citations());
            aiPacket.put("isSecurityBlocked", ragResult.isSecurityBlocked());
            aiPacket.put("sha256Digest", ragResult.sha256Digest());
            aiPacket.put("digitalSignature", ragResult.digitalSignature());
            aiPacket.put("timestamp", System.currentTimeMillis());

            sendJson(aiPacket);
        }

        // G. Đồng bộ nhóm chat mới tạo giữa các Client đang trực tuyến
        private void handleGroupSync(JsonNode root) {
            if (!requireAuthenticatedSocket()) return;
            try {
                String groupId = root.path("id").asText("grp_" + System.currentTimeMillis());
                Map<String, Object> outbound = new HashMap<>();
                outbound.put("type", "GROUP_SYNC");
                outbound.put("id", groupId);
                outbound.put("customerName", root.path("customerName").asText("Nhóm mới"));
                outbound.put("topic", root.path("topic").asText("Thảo luận nội bộ"));
                outbound.put("groupCode", root.path("groupCode").asText(""));
                outbound.put("memberCount", root.path("memberCount").asInt(2));
                outbound.put("members", objectMapper.convertValue(root.path("members"), List.class));
                outbound.put("senderId", resolvedSocketUserId());
                outbound.put("senderName", (boundUserName != null && !boundUserName.isBlank()) ? boundUserName : root.path("senderName").asText("Quản trị viên"));
                outbound.put("timestamp", System.currentTimeMillis());
                broadcastChatMessage(objectMapper.writeValueAsString(outbound), groupId, this);
            } catch (Exception e) {
                log.warn("Lỗi đồng bộ nhóm: {}", e.getMessage());
            }
        }

        // G2. Quản lý ca trực (Shift & On-Duty) và khóa hội thoại (Claim / Release / Transfer / Resolve)
        private void bindSessionIdentity(String userId, String userName, String role) {
            if (userId != null && !userId.isBlank()) {
                this.boundUserKey = userId.trim();
            }
            if (userName != null && !userName.isBlank()) {
                this.boundUserName = userName.trim();
            }
            if (role != null && !role.isBlank()) {
                this.boundUserRole = role.trim().toUpperCase();
            }
        }

        private void handleSetShiftStatus(JsonNode root) {
            if (!requireStaffSocketRole()) return;
            String userId = resolvedSocketUserId();
            String internalName = (boundUserName != null && !boundUserName.isBlank()) ? boundUserName : userId;
            String role = authenticatedRole;
            String shiftCode = root.path("shiftCode").asText("CA_SANG");
            var shiftStatus = SupportShiftAndLockService.ShiftStatus.fromString(root.path("shiftStatus").asText("ON_DUTY"));

            var result = shiftAndLockService.setShiftStatus(userId, internalName, role, shiftCode, shiftStatus, true);
            broadcastLockChanges(result.changedLocks());
            shiftAndLockService.getAllAgentSessions().stream()
                    .filter(s -> SupportShiftAndLockService.normalizeKey(s.userId())
                            .equals(SupportShiftAndLockService.normalizeKey(userId)))
                    .findFirst()
                    .ifPresent(PulseTcpSocketServer.this::broadcastShiftState);
        }

        private void handleClaimConversation(JsonNode root) {
            if (!requireStaffSocketRole()) return;
            String convId = root.path("conversationId").asText("");
            String userId = resolvedSocketUserId();
            String internalName = (boundUserName != null && !boundUserName.isBlank()) ? boundUserName : userId;
            String role = authenticatedRole;
            String shiftCode = root.path("shiftCode").asText("CA_SANG");

            var res = shiftAndLockService.claimConversation(convId, userId, internalName, role, shiftCode);
            if (!res.success()) {
                Map<String, Object> err = new HashMap<>();
                err.put("type", "CONVERSATION_LOCKED_BY_OTHER");
                err.put("code", res.code());
                err.put("conversationId", convId);
                err.put("message", res.message());
                if (res.lockRecord() != null) {
                    err.put("lock", shiftAndLockService.toLockMap(res.lockRecord()));
                }
                sendJson(err);
                return;
            }
            broadcastLockChanges(res.changedLocks());
        }

        private void handleReleaseConversation(JsonNode root) {
            if (!requireStaffSocketRole()) return;
            String convId = root.path("conversationId").asText("");
            String userId = resolvedSocketUserId();
            var res = shiftAndLockService.releaseConversation(convId, userId);
            if (!res.success()) {
                Map<String, Object> err = new HashMap<>();
                err.put("type", "CONVERSATION_LOCKED_BY_OTHER");
                err.put("code", res.code());
                err.put("conversationId", convId);
                err.put("message", res.message());
                if (res.lockRecord() != null) {
                    err.put("lock", shiftAndLockService.toLockMap(res.lockRecord()));
                }
                sendJson(err);
                return;
            }
            broadcastLockChanges(res.changedLocks());
        }

        private void handleTransferConversation(JsonNode root) {
            if (!requireStaffSocketRole()) return;
            String convId = root.path("conversationId").asText("");
            String fromUserId = resolvedSocketUserId();
            String targetUserId = root.path("targetUserId").asText("");
            var res = shiftAndLockService.transferConversation(convId, fromUserId, targetUserId);
            if (!res.success()) {
                Map<String, Object> err = new HashMap<>();
                err.put("type", "CONVERSATION_LOCKED_BY_OTHER");
                err.put("code", res.code());
                err.put("conversationId", convId);
                err.put("message", res.message());
                if (res.lockRecord() != null) {
                    err.put("lock", shiftAndLockService.toLockMap(res.lockRecord()));
                }
                sendJson(err);
                return;
            }
            broadcastLockChanges(res.changedLocks());
        }

        private void handleResolveConversation(JsonNode root) {
            if (!requireStaffSocketRole()) return;
            String convId = root.path("conversationId").asText("");
            String userId = resolvedSocketUserId();
            String role = authenticatedRole;
            var res = shiftAndLockService.resolveConversation(convId, userId, role);
            if (!res.success()) {
                Map<String, Object> err = new HashMap<>();
                err.put("type", "CONVERSATION_LOCKED_BY_OTHER");
                err.put("code", res.code());
                err.put("conversationId", convId);
                err.put("message", res.message());
                sendJson(err);
                return;
            }
            broadcastLockChanges(res.changedLocks());
            if (orgKnowledgeService != null) {
                String resolverName = boundUserName != null && !boundUserName.isBlank() ? boundUserName : userId;
                orgKnowledgeService.distillFromConversationAsync(convId, userId, resolverName, role);
            }
        }

        // H. Tin nhắn trao đổi chat & tệp đính kèm thực tế giữa nhiều người dùng (kèm kiểm tra khóa hội thoại)
        private void handleChatMessage(JsonNode root) {
            if (!requireAuthenticatedSocket()) return;
            String convId = root.path("conversationId").asText("");
            String clientMessageId = root.path("id").asText("").trim();
            if (!canClientReceiveConversation(this, convId)) {
                sendJson(Map.of(
                        "type", "SECURITY_ERROR",
                        "code", "FORBIDDEN",
                        "conversationId", convId,
                        "messageId", clientMessageId,
                        "error", "Bạn không có quyền gửi tin nhắn vào cuộc hội thoại này."
                ));
                return;
            }
            if ((convId.startsWith("grp_") || convId.startsWith("group_")) && conversationRepository != null) {
                try {
                    Optional<ConversationDocument> grpOpt = conversationRepository.findById(convId);
                    if (grpOpt != null && grpOpt.isPresent() && grpOpt.get().isGroup()) {
                        ConversationDocument grp = grpOpt.get();
                        Set<String> cKeys = ApiSessionManager.candidateAccountKeys(
                                this.authenticatedEmail, this.boundUserKey, this.authenticatedUserId);
                        String ownerKey = (grp.getOwnerId() != null && !grp.getOwnerId().isBlank())
                                ? ApiSessionManager.normalizeAccountKey(grp.getOwnerId())
                                : ((grp.getCustomerId() != null && !grp.getCustomerId().isBlank())
                                    ? ApiSessionManager.normalizeAccountKey(grp.getCustomerId()) : "");
                        boolean isOwner = !ownerKey.isBlank() && cKeys.contains(ownerKey);
                        boolean isAdmin = isOwner;
                        if (!isAdmin && grp.getMemberRoles() != null) {
                            for (Map.Entry<String, String> e : grp.getMemberRoles().entrySet()) {
                                if (cKeys.contains(ApiSessionManager.normalizeAccountKey(e.getKey()))
                                        && ("OWNER".equalsIgnoreCase(e.getValue()) || "ADMIN".equalsIgnoreCase(e.getValue()))) {
                                    isAdmin = true;
                                    break;
                                }
                            }
                        }
                        boolean isMuted = false;
                        if (!isOwner && grp.getMutedMemberIds() != null) {
                            for (String m : grp.getMutedMemberIds()) {
                                if (cKeys.contains(ApiSessionManager.normalizeAccountKey(m))) {
                                    isMuted = true;
                                    break;
                                }
                            }
                        }
                        if (isMuted) {
                            sendJson(Map.of(
                                    "type", "SECURITY_ERROR",
                                    "code", "MEMBER_MUTED",
                                    "conversationId", convId,
                                    "messageId", clientMessageId,
                                    "error", "Bạn đang bị tạm cấm gửi tin nhắn trong nhóm này."
                            ));
                            return;
                        }
                        if (grp.isOnlyAdminsCanSend() && !isAdmin) {
                            sendJson(Map.of(
                                    "type", "SECURITY_ERROR",
                                    "code", "GROUP_ADMINS_ONLY",
                                    "conversationId", convId,
                                    "messageId", clientMessageId,
                                    "error", "Nhóm đang bật chế độ chỉ Trưởng nhóm hoặc Phó nhóm được gửi tin nhắn."
                            ));
                            return;
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            boolean isCustomerSender = "CUSTOMER".equalsIgnoreCase(authenticatedRole)
                    || "USER".equalsIgnoreCase(authenticatedRole);
            boolean isSupportChannel = SupportShiftAndLockService.isSupportConversation(convId);
            String senderId = resolvedSocketUserId();
            String requestedName = root.path("senderName").asText("").trim();
            String senderName;
            if (!isSupportChannel) {
                senderName = (boundUserName != null && !boundUserName.isBlank())
                        ? boundUserName
                        : (!requestedName.isBlank() ? requestedName : "Thành viên");
            } else {
                senderName = (!isCustomerSender && !requestedName.isBlank())
                        ? requestedName
                        : ((boundUserName != null && !boundUserName.isBlank())
                        ? boundUserName
                        : (isCustomerSender ? "Khách hàng" : "Nhân viên CSKH"));
            }
            String senderStr = isCustomerSender
                    ? "CUSTOMER"
                    : ("ADMIN".equalsIgnoreCase(authenticatedRole) ? "ADMIN" : "AGENT");
            String senderAvatar = root.path("senderAvatar").asText("");
            String shiftCode = root.path("shiftCode").asText("CA_SANG");
            String rawText = root.path("message").asText("");
            String text = rawText.isBlank() ? "" : rawText.trim();

            UserRole socketUserRole = UserRole.parseRole(authenticatedRole).orElse(UserRole.CUSTOMER);
            var moderation = getMessageModerationService().evaluateOutgoingMessage(text, socketUserRole, convId);
            recordModerationReviewBestEffort(clientMessageId, convId, senderId, text, moderation);
            if (!moderation.allowed()) {
                log.warn("🛡️ Chặn tin nhắn thiếu chuẩn mực từ [{}] tại [{}]: {}", senderId, convId, moderation.matchedTerms());
                Map<String, Object> blocked = new HashMap<>();
                blocked.put("type", "MESSAGE_MODERATION_BLOCKED");
                blocked.put("code", moderation.code());
                blocked.put("conversationId", convId);
                blocked.put("messageId", clientMessageId);
                blocked.put("message", moderation.message());
                blocked.put("matchedTerms", moderation.matchedTerms());
                blocked.put("politeSuggestion", moderation.politeSuggestion());
                sendJson(blocked);
                return;
            }
            text = moderation.processedContent();

            Set<String> senderKeys = new LinkedHashSet<>(ApiSessionManager.candidateAccountKeys(
                    authenticatedEmail, boundUserKey, authenticatedUserId));
            if (senderId != null && !senderId.isBlank()) {
                senderKeys.add(ApiSessionManager.normalizeAccountKey(senderId));
            }
            var spamCheck = getSpamDetectionService().evaluateIncomingMessage(
                    convId, senderId, senderKeys, socketUserRole, text);
            if (spamCheck.blocked()) {
                log.warn("🚫 Chặn tin nhắn Spam từ [{}] tại [{}]: {}", senderId, convId, spamCheck.reason());
                List<SpamDetectionService.SpamRecord> recipientRecords = new ArrayList<>();
                for (String ownerKey : spamCheck.recipientSpamOwnerKeys()) {
                    getSpamDetectionService().getSpamRecordForOwner(ownerKey, convId).ifPresent(rec -> {
                        persistUserSpamBestEffort(rec);
                        recipientRecords.add(rec);
                    });
                }
                Map<String, Object> spamBlocked = new HashMap<>();
                spamBlocked.put("type", "SPAM_BLOCKED");
                spamBlocked.put("code", spamCheck.code());
                spamBlocked.put("conversationId", convId);
                spamBlocked.put("messageId", clientMessageId);
                spamBlocked.put("reason", spamCheck.reason());
                spamBlocked.put("message", spamCheck.userMessage());
                spamBlocked.put("retryAfterSeconds", spamCheck.retryAfterSeconds());
                spamBlocked.put("movedToSpam", spamCheck.conversationInSpam());
                sendJson(spamBlocked);
                for (SpamDetectionService.SpamRecord rec : recipientRecords) {
                    PulseTcpSocketServer.this.broadcastSpamStatus(rec);
                }
                return;
            }

            var lockCheck = shiftAndLockService.validateAndAcquireForSend(
                    convId,
                    isCustomerSender,
                    senderId,
                    senderName,
                    authenticatedRole,
                    shiftCode
            );
            if (!lockCheck.success()) {
                Map<String, Object> err = new HashMap<>();
                err.put("type", "CONVERSATION_LOCKED_BY_OTHER");
                err.put("code", lockCheck.code());
                err.put("conversationId", convId);
                err.put("messageId", clientMessageId);
                err.put("message", lockCheck.message());
                if (lockCheck.lockRecord() != null) {
                    err.put("lock", shiftAndLockService.toLockMap(lockCheck.lockRecord()));
                }
                sendJson(err);
                return;
            }
            broadcastLockChanges(lockCheck.changedLocks());
            if (userHabitLearningService != null && !text.isBlank()) {
                userHabitLearningService.recordMessageAsync(senderId, text);
            }

            SenderType senderType = isCustomerSender
                    ? SenderType.CUSTOMER
                    : ("ADMIN".equalsIgnoreCase(authenticatedRole) ? SenderType.ADMIN : SenderType.STAFF);

            String customerFacingName = (!isCustomerSender && SupportShiftAndLockService.isSupportConversation(convId))
                    ? SupportShiftAndLockService.CUSTOMER_FACING_SUPPORT_NAME
                    : senderName;

            FileAttachmentInfo attachmentInfo = null;
            JsonNode attNode = root.path("attachment");
            Map<String, Object> attachmentMap = null;
            if (!attNode.isMissingNode() && !attNode.isNull()) {
                String fileId = attNode.path("fileId").asText("");
                String fileName = attNode.path("fileName").asText("file.bin");
                String fileSize = attNode.path("fileSize").asText("0 B");
                long fileSizeBytes = attNode.path("fileSizeBytes").asLong(0L);
                String hash = attNode.path("verificationHash").asText("");
                boolean isVerified = attNode.path("isVerified").asBoolean(true);
                attachmentInfo = new FileAttachmentInfo(
                        fileName,
                        "application/octet-stream",
                        fileSizeBytes,
                        "/files/" + fileId,
                        hash
                );
                attachmentMap = new HashMap<>();
                attachmentMap.put("fileId", fileId);
                attachmentMap.put("fileName", fileName);
                attachmentMap.put("fileSize", fileSize);
                attachmentMap.put("fileSizeBytes", fileSizeBytes);
                attachmentMap.put("verificationHash", hash);
                attachmentMap.put("isVerified", isVerified);
            }

            final Map<String, Object> finalAttachmentMap = attachmentMap;
            final String finalText = text;
            final String replyToId = root.path("replyToMessageId").asText("").trim();
            final String replyToSender = root.path("replyToSenderName").asText("").trim();
            final String replyToSnippet = root.path("replyToSnippet").asText("").trim();
            final boolean isForwarded = root.path("forwarded").asBoolean(false);
            final String forwardedFrom = root.path("forwardedFromName").asText("").trim();
            databaseService.saveIncomingMessageAsync(
                    clientMessageId,
                    convId,
                    senderId,
                    senderName,
                    senderType,
                    finalText,
                    attachmentInfo,
                    replyToId.isEmpty() ? null : replyToId,
                    replyToSender.isEmpty() ? null : replyToSender,
                    replyToSnippet.isEmpty() ? null : replyToSnippet,
                    isForwarded,
                    forwardedFrom.isEmpty() ? null : forwardedFrom
            ).thenAccept(savedMsg -> {
                try {
                    Map<String, Object> outbound = new HashMap<>();
                    outbound.put("type", "CHAT_MESSAGE");
                    outbound.put("id", savedMsg.getId());
                    outbound.put("conversationId", convId);
                    outbound.put("senderId", senderId);
                    outbound.put("senderName", senderName);
                    outbound.put("customerFacingName", customerFacingName);
                    outbound.put("internalSenderId", senderId);
                    outbound.put("internalSenderName", senderName);
                    outbound.put("shiftCode", shiftCode);
                    outbound.put("senderAvatar", senderAvatar);
                    outbound.put("sender", senderStr);
                    outbound.put("message", finalText);
                    putRichMessageFields(outbound, savedMsg);
                    outbound.put("timestamp", System.currentTimeMillis());
                    if (finalAttachmentMap != null) {
                        outbound.put("attachment", finalAttachmentMap);
                    }
                    broadcastChatMessage(objectMapper.writeValueAsString(outbound), convId, this);
                } catch (Exception e) {
                    log.error("Lỗi serialize broadcast: {}", e.getMessage());
                }
                if (orgKnowledgeService != null && finalText != null && finalText.trim().length() >= 6) {
                    orgKnowledgeService.autoLearnFromConversationAsync(
                            convId, senderId, senderName, senderType.name()
                    );
                }
                triggerSharedAiMentionIfNeeded(convId, savedMsg);
                if (isCustomerSender && SupportShiftAndLockService.isSupportConversation(convId) && !finalText.isBlank()) {
                    CompletableFuture.runAsync(() -> {
                        try {
                            MlClassifierClient.TopicPrediction pred = mlClassifierClient != null
                                    ? mlClassifierClient.classifyTopicWithFallback(finalText)
                                    : MlClassifierClient.classifyTopicRuleFallback(finalText);
                            databaseService.updateConversationIssueTypeAsync(convId, pred.topic());
                        } catch (Exception ex) {
                            log.debug("Không thể gắn chủ đề hội thoại {}: {}", convId, ex.getMessage());
                        }
                    });
                }
            });
        }

        // Gửi gói JSON xuống Client (tự động mã hóa AES-256-GCM nếu phiên bảo mật đã bật)
        private void sendJson(Map<String, Object> data) {
            try {
                sendRaw(objectMapper.writeValueAsString(data));
            } catch (Exception e) {
                log.error("Lỗi ghi JSON ra socket: {}", e.getMessage());
            }
        }

        public synchronized void sendRaw(String raw) {
            if (writer == null) return;
            if (secureChannelEnabled && activeSessionId != null) {
                SecuritySessionManager.SecureSession session = securitySessionManager.getSession(activeSessionId);
                if (session != null && session.aesSessionKey() != null) {
                    try {
                        String cipherText = securitySessionManager.encryptPayload(session, raw);
                        writer.println(objectMapper.writeValueAsString(Map.of(
                                "type", "SECURE_PAYLOAD",
                                "cipherText", cipherText
                        )));
                        return;
                    } catch (Exception e) {
                        log.warn("Lỗi mã hóa AES-256-GCM gửi xuống client {}: {}", clientIp, e.getMessage());
                    }
                }
            }
            writer.println(raw);
        }

        private String createJsonString(Map<String, Object> map) {
            try {
                return objectMapper.writeValueAsString(map);
            } catch (Exception e) {
                return "{}";
            }
        }

        public void closeConnection() {
            secureChannelEnabled = false;
            try {
                if (socket != null && !socket.isClosed()) socket.close();
                if (reader != null) reader.close();
                if (writer != null) writer.close();
            } catch (Exception ignored) {}
        }
    }
}
