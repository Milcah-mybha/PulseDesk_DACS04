package com.pulsedesk.client.service;

import com.pulsedesk.client.model.*;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * REST API Client (java.net.http.HttpClient) kết nối tới PulseDesk Spring Boot Server.
 */
public class PulseApiClient {

    public record AuthResponse(boolean success, UserSession session, String errorMessage) {}
    public record ActionResponse(boolean success, String code, String message, SupportLockDto lock) {}
    public record SupportSnapshot(List<AgentRow> agents, List<SupportLockDto> locks) {}
    public record AgentRow(String userId, String internalName, String role, String shiftCode, String shiftStatus, boolean online) {}
    public record SpamEntry(String conversationId, boolean spam, String reason, int spamScore) {}
    public record PolishResult(String question, String answer, String category, String department, List<String> tags, String suggestedScope, int piiRedactedCount) {}
    public record SimulationResult(String answer, double confidence, String routingDecision, int matchedMemoryCount, int matchedDocCount) {}

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .build();
    private volatile String authToken;

    public void setAuthToken(String token) {
        this.authToken = (token == null || token.isBlank()) ? null : token.trim();
    }

    public String getAuthToken() {
        return authToken;
    }

    private String api(String path) {
        return ServerEndpointConfig.apiRoot() + path;
    }

    private HttpRequest.Builder req(String path, int timeoutSec) {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(api(path)))
                .timeout(Duration.ofSeconds(timeoutSec));
        if (authToken != null) {
            b.header("Authorization", "Bearer " + authToken);
        }
        return b;
    }

    private static String enc(String val) {
        return URLEncoder.encode(val == null ? "" : val, StandardCharsets.UTF_8);
    }

    private JSONObject parseJsonObj(String body) {
        if (body == null || body.isBlank()) return new JSONObject();
        try {
            return new JSONObject(body);
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    // ================= AUTH =================

    public AuthResponse login(String identifier, String password, String expectedRole) {
        try {
            JSONObject body = new JSONObject()
                    .put("identifier", identifier.trim())
                    .put("password", password);
            if (expectedRole != null && !expectedRole.isBlank()) {
                body.put("expectedRole", expectedRole.trim().toUpperCase());
            }
            HttpResponse<String> resp = http.send(req("/auth/login", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                String token = json.optString("authToken", "");
                this.authToken = token;
                UserSession session = new UserSession(
                        json.optString("id", ""),
                        json.optString("email", identifier.trim()),
                        json.optString("staffId", ""),
                        json.optString("fullName", ""),
                        json.optString("role", expectedRole),
                        json.optString("roleTitle", ""),
                        token,
                        "ON_DUTY",
                        "CA_SANG"
                );
                return new AuthResponse(true, session, "");
            }
            return new AuthResponse(false, null, json.optString("error", "Thông tin đăng nhập không chính xác."));
        } catch (Exception ex) {
            return new AuthResponse(false, null, "Không thể kết nối máy chủ: " + ex.getMessage());
        }
    }

    public AuthResponse register(String fullName, String email, String staffId, String password, String role, boolean adoptSession) {
        try {
            JSONObject body = new JSONObject()
                    .put("fullName", fullName.trim())
                    .put("email", email.trim())
                    .put("staffId", staffId.trim())
                    .put("password", password)
                    .put("role", role.trim().toUpperCase());
            HttpResponse<String> resp = http.send(req("/auth/register", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                String token = json.optString("authToken", "");
                if (adoptSession && !token.isBlank()) {
                    this.authToken = token;
                }
                UserSession session = new UserSession(
                        json.optString("id", ""),
                        json.optString("email", email.trim()),
                        json.optString("staffId", staffId.trim()),
                        json.optString("fullName", fullName.trim()),
                        json.optString("role", role),
                        json.optString("roleTitle", ""),
                        adoptSession ? token : this.authToken,
                        "ON_DUTY",
                        "CA_SANG"
                );
                return new AuthResponse(true, session, "");
            }
            return new AuthResponse(false, null, json.optString("error", "Đăng ký tài khoản thất bại."));
        } catch (Exception ex) {
            return new AuthResponse(false, null, "Không thể kết nối máy chủ: " + ex.getMessage());
        }
    }

    public void logout() {
        try {
            http.send(req("/auth/logout", 4).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        } finally {
            this.authToken = null;
        }
    }

    // ================= USERS & CONVERSATIONS =================

    public List<RegisteredUserDto> fetchUsers() {
        List<RegisteredUserDto> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/users", 6).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonArray(resp.body());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new RegisteredUserDto(
                        o.optString("id", ""),
                        o.optString("email", ""),
                        o.optString("staffId", ""),
                        o.optString("fullName", ""),
                        o.optString("role", "CUSTOMER"),
                        o.optString("roleTitle", "")
                ));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public List<ConversationItem> fetchConversations() {
        List<ConversationItem> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/conversations", 6).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = new JSONArray(resp.body());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isBlank()) continue;
                List<String> members = new ArrayList<>();
                JSONArray mArr = o.optJSONArray("memberIds");
                if (mArr != null) {
                    for (int j = 0; j < mArr.length(); j++) members.add(mArr.optString(j));
                }
                boolean isGroup = o.optBoolean("group", o.optBoolean("isGroup", false));
                String custName = o.optString("customerName", id);
                String issueType = o.optString("issueType", isGroup ? "Nhóm nội bộ" : "Tư vấn chung");
                String lastMsg = o.optString("lastMessageSnippet", "");
                String lastTs = formatTime(o.optString("lastMessageAt", ""));
                SupportLockDto lock = new SupportLockDto(
                        id,
                        o.optString("lockState", "WAITING"),
                        o.optString("assignedStaffId", ""),
                        o.optString("assignedStaffName", ""),
                        o.optString("assignedRole", ""),
                        o.optString("assignedShiftCode", ""),
                        o.optLong("lockVersion", 0L),
                        0L
                );
                list.add(new ConversationItem(
                        id,
                        custName,
                        issueType,
                        o.optString("customerId", ""),
                        custName,
                        isGroup,
                        o.optString("groupCode", ""),
                        members,
                        issueType,
                        o.optBoolean("spam", false),
                        o.optString("spamReason", ""),
                        o.optInt("spamScore", 0),
                        o.optInt("unreadCount", 0),
                        lastMsg,
                        lastTs,
                        lock
                ));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public List<ChatMessageItem> fetchMessages(String conversationId) {
        List<ChatMessageItem> list = new ArrayList<>();
        if (conversationId == null || conversationId.isBlank()) return list;
        try {
            HttpResponse<String> resp = http.send(req("/conversations/" + enc(conversationId) + "/messages", 6).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = new JSONArray(resp.body());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                ChatMessageItem.AttachmentItem att = null;
                JSONObject a = o.optJSONObject("attachment");
                if (a != null && !a.isEmpty()) {
                    String fileUrl = a.optString("fileUrl", "");
                    String fileId = fileUrl.startsWith("/files/") ? fileUrl.substring(7) : a.optString("fileId", "");
                    long bytes = a.optLong("fileSizeBytes", 0L);
                    att = new ChatMessageItem.AttachmentItem(
                            fileId,
                            a.optString("fileName", "file.bin"),
                            FileTransferClient.formatFileSize(bytes),
                            bytes,
                            a.optString("sha256", a.optString("verificationHash", "")),
                            true,
                            ""
                    );
                }
                String senderName = o.optString("senderName", "");
                String senderType = o.optString("senderType", "CUSTOMER");
                String customerFacing = (!"CUSTOMER".equalsIgnoreCase(senderType) && ConversationItem.isSupportConversation(conversationId))
                        ? "Nhân viên tư vấn khách hàng"
                        : senderName;
                list.add(new ChatMessageItem(
                        o.optString("id", ""),
                        conversationId,
                        o.optString("senderId", ""),
                        senderName,
                        customerFacing,
                        senderType,
                        o.optString("content", ""),
                        formatTime(o.optString("timestamp", "")),
                        att
                ));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public ActionResponse sendMessageHttp(String conversationId, String messageId, UserSession sender, String content, ChatMessageItem.AttachmentItem att) {
        try {
            JSONObject body = new JSONObject()
                    .put("id", messageId)
                    .put("senderName", sender.bestDisplayName())
                    .put("senderType", sender.isCustomer() ? "CUSTOMER" : (sender.isAdmin() ? "ADMIN" : "STAFF"))
                    .put("content", content == null ? "" : content)
                    .put("shiftCode", sender.shiftCode() == null ? "CA_SANG" : sender.shiftCode());
            if (att != null) {
                body.put("attachment", new JSONObject()
                        .put("fileName", att.fileName())
                        .put("fileType", "application/octet-stream")
                        .put("fileSizeBytes", att.fileSizeBytes())
                        .put("fileUrl", "/files/" + att.fileId())
                        .put("sha256", att.sha256()));
            }
            HttpResponse<String> resp = http.send(req("/conversations/" + enc(conversationId) + "/messages", 8)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 200) {
                return new ActionResponse(true, "SENT", "OK", null);
            }
            JSONObject json = parseJsonObj(resp.body());
            return new ActionResponse(false, json.optString("code", "HTTP_" + resp.statusCode()),
                    json.optString("error", "Không thể gửi tin nhắn."),
                    json.optJSONObject("lock") != null ? SupportLockDto.fromJson(json.optJSONObject("lock")) : null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi gửi tin nhắn: " + ex.getMessage(), null);
        }
    }

    // ================= SHIFT & LOCK =================

    public SupportSnapshot fetchSupportState() {
        List<AgentRow> agents = new ArrayList<>();
        List<SupportLockDto> locks = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/support/state", 5).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return new SupportSnapshot(agents, locks);
            JSONObject json = parseJsonObj(resp.body());
            JSONArray aArr = json.optJSONArray("agents");
            if (aArr != null) {
                for (int i = 0; i < aArr.length(); i++) {
                    JSONObject o = aArr.optJSONObject(i);
                    if (o == null) continue;
                    agents.add(new AgentRow(o.optString("userId", ""), o.optString("internalName", ""),
                            o.optString("role", "STAFF"), o.optString("shiftCode", "CA_SANG"),
                            o.optString("shiftStatus", "OFF_DUTY"), o.optBoolean("online", false)));
                }
            }
            JSONArray lArr = json.optJSONArray("locks");
            if (lArr != null) {
                for (int i = 0; i < lArr.length(); i++) {
                    JSONObject o = lArr.optJSONObject(i);
                    if (o != null) locks.add(SupportLockDto.fromJson(o));
                }
            }
        } catch (Exception ignored) {
        }
        return new SupportSnapshot(agents, locks);
    }

    public ActionResponse updateShift(UserSession user, String shiftStatus, String shiftCode) {
        return postSupport("/support/shift", new JSONObject()
                .put("userId", user.canonicalKey())
                .put("internalName", user.bestDisplayName())
                .put("role", user.role())
                .put("shiftCode", shiftCode)
                .put("shiftStatus", shiftStatus));
    }

    public ActionResponse claimConversation(String convId, UserSession user) {
        return postSupport("/support/claim", new JSONObject()
                .put("conversationId", convId)
                .put("userId", user.canonicalKey())
                .put("internalName", user.bestDisplayName())
                .put("role", user.role())
                .put("shiftCode", user.shiftCode()));
    }

    public ActionResponse releaseConversation(String convId, UserSession user) {
        return postSupport("/support/release", new JSONObject()
                .put("conversationId", convId)
                .put("userId", user.canonicalKey()));
    }

    public ActionResponse transferConversation(String convId, UserSession fromUser, String targetUserId) {
        return postSupport("/support/transfer", new JSONObject()
                .put("conversationId", convId)
                .put("fromUserId", fromUser.canonicalKey())
                .put("targetUserId", targetUserId));
    }

    public ActionResponse resolveConversation(String convId, UserSession user) {
        return postSupport("/support/resolve", new JSONObject()
                .put("conversationId", convId)
                .put("userId", user.canonicalKey())
                .put("role", user.role()));
    }

    private ActionResponse postSupport(String path, JSONObject body) {
        try {
            HttpResponse<String> resp = http.send(req(path, 5)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            SupportLockDto lock = json.optJSONObject("lock") != null ? SupportLockDto.fromJson(json.optJSONObject("lock")) : null;
            return new ActionResponse(ok, json.optString("code", ""), json.optString("message", json.optString("error", "")), lock);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối máy chủ: " + ex.getMessage(), null);
        }
    }

    // ================= SPAM =================

    public List<SpamEntry> fetchSpamConversations() {
        List<SpamEntry> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/spam/conversations", 5).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonObj(resp.body()).optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    list.add(new SpamEntry(o.optString("conversationId", ""), o.optBoolean("spam", true),
                            o.optString("reason", ""), o.optInt("spamScore", 0)));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public boolean markSpam(String convId, String reason) {
        try {
            HttpResponse<Void> resp = http.send(req("/conversations/" + enc(convId) + "/spam", 5)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JSONObject().put("reason", reason == null ? "" : reason).toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (Exception ignored) {
            return false;
        }
    }

    public boolean unmarkSpam(String convId) {
        try {
            HttpResponse<Void> resp = http.send(req("/conversations/" + enc(convId) + "/unspam", 5)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (Exception ignored) {
            return false;
        }
    }

    // ================= AI & KNOWLEDGE =================

    public AiAnswerDto queryAi(String question, UserSession user, List<String[]> history) {
        try {
            JSONArray hArr = new JSONArray();
            if (history != null) {
                int start = Math.max(0, history.size() - 6);
                for (int i = start; i < history.size(); i++) {
                    String[] pair = history.get(i);
                    hArr.put(new JSONObject().put("role", pair[0]).put("text", pair[1]));
                }
            }
            JSONObject body = new JSONObject()
                    .put("question", question)
                    .put("role", user.role())
                    .put("userId", user.canonicalKey())
                    .put("mode", "CHATBOT")
                    .put("history", hArr);
            HttpResponse<String> resp = http.send(req("/ai/query", 15)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200) {
                return new AiAnswerDto(
                        true,
                        json.optString("answer", ""),
                        parseCitations(json.optJSONArray("citations")),
                        json.optDouble("confidenceScore", 0.0),
                        json.optString("queryLogId", ""),
                        json.optString("routingDecision", "AUTO_ANSWERED"),
                        json.optBoolean("isSecurityBlocked", false),
                        json.optBoolean("shouldHandoffToHuman", false),
                        json.optInt("inheritedSourceCount", 0)
                );
            }
            return new AiAnswerDto(false, json.optString("error", "Trợ lý AI tạm thời bận."), List.of(), 0.0, "", "ERROR", false, true, 0);
        } catch (Exception ex) {
            return new AiAnswerDto(false, "Không thể kết nối Trợ lý AI: " + ex.getMessage(), List.of(), 0.0, "", "ERROR", false, true, 0);
        }
    }

    public CopilotSuggestionDto copilotSuggest(String convId, String customerMsg, String topic, UserSession user) {
        try {
            JSONObject body = new JSONObject()
                    .put("conversationId", convId)
                    .put("customerMessage", customerMsg)
                    .put("ticketTopic", topic == null ? "CSKH" : topic)
                    .put("role", user.role())
                    .put("userId", user.canonicalKey());
            HttpResponse<String> resp = http.send(req("/ai/copilot-suggest", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 200) {
                JSONObject json = parseJsonObj(resp.body());
                List<AiAnswerDto.Citation> cits = parseCitations(json.optJSONArray("citations"));
                String label = cits.isEmpty() ? "Gợi ý tự động" : "Nguồn: " + cits.get(0).title();
                return new CopilotSuggestionDto(
                        json.optString("suggestion", ""),
                        json.optDouble("confidenceScore", 0.0),
                        json.optString("routingDecision", ""),
                        label,
                        cits
                );
            }
        } catch (Exception ignored) {
        }
        return new CopilotSuggestionDto("Dạ em đã tiếp nhận thông tin và đang kiểm tra ngay cho anh/chị ạ!", 0.0, "", "", List.of());
    }

    public boolean submitAiFeedback(String queryLogId, boolean helpful) {
        if (queryLogId == null || queryLogId.isBlank()) return false;
        try {
            HttpResponse<Void> resp = http.send(req("/ai/feedback", 5)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JSONObject().put("queryLogId", queryLogId).put("helpful", helpful).toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (Exception ignored) {
            return false;
        }
    }

    public String rewritePolite(String text) {
        try {
            HttpResponse<String> resp = http.send(req("/ai/rewrite-polite", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JSONObject().put("text", text).toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 200) {
                String rewritten = parseJsonObj(resp.body()).optString("rewritten", "").trim();
                if (!rewritten.isEmpty()) return rewritten;
            }
        } catch (Exception ignored) {
        }
        return ClientSafetyFilter.suggestPoliteAlternative(text);
    }

    public List<OfficialDocDto> searchKnowledgeBase(String query, int limit) {
        List<OfficialDocDto> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/knowledge-base/search?q=" + enc(query) + "&limit=" + limit, 6).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = new JSONArray(resp.body());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(parseOfficialDoc(o));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public List<OrgMemoryDto> fetchOrgMemories(String status, String role) {
        List<OrgMemoryDto> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/org-knowledge?status=" + enc(status) + "&role=" + enc(role), 6).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonObj(resp.body()).optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) list.add(parseMemory(o));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public ActionResponse captureOrgMemory(String question, String answer, String category, String scope, UserSession user) {
        try {
            JSONObject body = new JSONObject()
                    .put("question", question)
                    .put("answer", answer)
                    .put("category", category)
                    .put("department", "Bộ phận CSKH")
                    .put("scope", scope)
                    .put("contributorId", user.canonicalKey())
                    .put("contributorName", user.bestDisplayName())
                    .put("contributorRole", user.role());
            HttpResponse<String> resp = http.send(req("/org-knowledge/capture", 8)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, json.optString("status", ""), ok ? "Đã lưu tri thức (tự ẩn danh thông tin cá nhân)." : json.optString("error", "Lưu thất bại."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ActionResponse reviewOrgMemory(String id, String action, UserSession reviewer) {
        try {
            JSONObject body = new JSONObject()
                    .put("action", action)
                    .put("reviewerRole", reviewer.role())
                    .put("reviewerName", reviewer.bestDisplayName());
            HttpResponse<String> resp = http.send(req("/org-knowledge/" + enc(id) + "/review", 8)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, json.optString("status", ""), ok ? "Đã cập nhật trạng thái tri thức." : json.optString("error", "Thao tác thất bại."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public PolishResult polishMemory(String question, String answer, String category) {
        try {
            JSONObject body = new JSONObject().put("question", question).put("answer", answer).put("category", category);
            HttpResponse<String> resp = http.send(req("/org-knowledge/polish", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            JSONObject json = parseJsonObj(resp.body());
            return new PolishResult(json.optString("question", question), json.optString("answer", answer),
                    json.optString("category", category), json.optString("department", "Bộ phận CSKH"),
                    parseStringList(json.optJSONArray("tags")), json.optString("suggestedScope", "PUBLIC_CUSTOMER"),
                    json.optInt("piiRedactedCount", 0));
        } catch (Exception ignored) {
            return null;
        }
    }

    public SimulationResult simulateKnowledge(String question, boolean asCustomer) {
        try {
            JSONObject body = new JSONObject().put("question", question).put("simulateRole", asCustomer ? "CUSTOMER" : "STAFF");
            HttpResponse<String> resp = http.send(req("/org-knowledge/simulate", 14)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            JSONObject json = parseJsonObj(resp.body());
            JSONArray mArr = json.optJSONArray("matchedMemories");
            JSONArray dArr = json.optJSONArray("matchedDocs");
            return new SimulationResult(json.optString("answer", ""), json.optDouble("confidenceScore", 0.0),
                    json.optString("routingDecision", ""), mArr == null ? 0 : mArr.length(), dArr == null ? 0 : dArr.length());
        } catch (Exception ignored) {
            return null;
        }
    }

    public List<OfficialDocDto> fetchOfficialDocs() {
        List<OfficialDocDto> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/org-knowledge/docs", 6).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonObj(resp.body()).optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) list.add(parseOfficialDoc(o));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public boolean importOfficialDoc(String title, String category, String content, boolean internalOnly, UserSession user) {
        try {
            JSONObject body = new JSONObject()
                    .put("title", title)
                    .put("category", category)
                    .put("content", content)
                    .put("tags", new JSONArray())
                    .put("internalOnly", internalOnly)
                    .put("role", user.role())
                    .put("authorName", user.bestDisplayName());
            HttpResponse<Void> resp = http.send(req("/org-knowledge/import-doc", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (Exception ignored) {
            return false;
        }
    }

    public boolean deleteOfficialDoc(String id) {
        try {
            HttpResponse<Void> resp = http.send(req("/org-knowledge/docs/" + enc(id), 5).DELETE().build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (Exception ignored) {
            return false;
        }
    }

    public KnowledgeAnalyticsDto fetchAnalytics() {
        try {
            HttpResponse<String> resp = http.send(req("/org-knowledge/analytics", 6).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            JSONObject j = parseJsonObj(resp.body());
            List<KnowledgeAnalyticsDto.ContributorStat> contribs = new ArrayList<>();
            JSONArray cArr = j.optJSONArray("topContributors");
            if (cArr != null) {
                for (int i = 0; i < cArr.length(); i++) {
                    JSONObject o = cArr.optJSONObject(i);
                    if (o != null) contribs.add(new KnowledgeAnalyticsDto.ContributorStat(
                            o.optString("contributorName", ""), o.optString("role", "STAFF"),
                            o.optInt("approvedCount", 0), o.optInt("totalReuses", 0), o.optInt("helpfulCount", 0)));
                }
            }
            List<KnowledgeAnalyticsDto.GapStat> gaps = new ArrayList<>();
            JSONArray gArr = j.optJSONArray("knowledgeGaps");
            if (gArr != null) {
                for (int i = 0; i < gArr.length(); i++) {
                    JSONObject o = gArr.optJSONObject(i);
                    if (o != null) gaps.add(new KnowledgeAnalyticsDto.GapStat(
                            o.optString("question", ""), o.optInt("askCount", 0),
                            o.optDouble("avgConfidence", 0.0), o.optString("lastAskedAt", "")));
                }
            }
            return new KnowledgeAnalyticsDto(
                    j.optInt("totalMemories", 0), j.optInt("approvedMemories", 0),
                    j.optInt("pendingReviewCount", 0), j.optInt("needsReviewCount", 0),
                    j.optInt("supersededCount", 0), j.optInt("totalQueries", 0),
                    j.optInt("autoAnsweredCount", 0), j.optInt("copilotAssistCount", 0),
                    j.optInt("escalatedCount", 0), j.optDouble("deflectionRatePercent", 0.0),
                    j.optInt("helpfulFeedbackCount", 0), j.optInt("unhelpfulFeedbackCount", 0),
                    j.optDouble("satisfactionRatePercent", 100.0), contribs, gaps
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    // ================= INVOICES =================

    public InvoiceDraftDto extractInvoiceDraft(String text, String customerName, String customerEmail) {
        try {
            JSONObject body = new JSONObject()
                    .put("text", text == null ? "" : text)
                    .put("customerName", customerName == null ? "" : customerName)
                    .put("customerEmail", customerEmail == null ? "" : customerEmail);
            HttpResponse<String> resp = http.send(req("/invoices/extract", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            JSONObject d = parseJsonObj(resp.body()).optJSONObject("draft");
            if (d == null) return null;
            return new InvoiceDraftDto(d.optString("orderCode", ""), d.optString("buyerName", ""),
                    d.optString("taxCode", ""), d.optString("buyerEmail", ""), d.optString("itemSummary", ""),
                    d.optLong("subtotalVnd", 0L), d.optInt("vatPercent", 10), d.optLong("totalVnd", 0L), d.optString("aiNote", ""));
        } catch (Exception ignored) {
            return null;
        }
    }

    public List<InvoiceRequestDto> fetchInvoices(String conversationId, String status) {
        List<InvoiceRequestDto> list = new ArrayList<>();
        try {
            String qs = "?status=" + enc(status == null ? "ALL" : status);
            if (conversationId != null && !conversationId.isBlank()) qs += "&conversationId=" + enc(conversationId);
            HttpResponse<String> resp = http.send(req("/invoices" + qs, 5).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonObj(resp.body()).optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    list.add(new InvoiceRequestDto(
                            o.optString("id", ""), o.optString("conversationId", ""), o.optString("orderCode", ""),
                            o.optString("buyerName", ""), o.optString("taxCode", ""), o.optString("buyerEmail", ""),
                            o.optString("itemSummary", ""), o.optLong("subtotalVnd", 0L), o.optInt("vatPercent", 10),
                            o.optLong("vatAmountVnd", 0L), o.optLong("totalVnd", 0L), o.optString("status", ""),
                            o.optString("requestedByName", ""), o.optString("reviewedByName", ""),
                            o.optString("rejectReason", ""), o.optString("invoiceNumber", ""), o.optString("pdfFileName", "")
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public ActionResponse createInvoiceRequest(String convId, String orderCode, String buyerName, String taxCode,
                                               String buyerEmail, String itemSummary, long subtotalVnd, int vatPercent) {
        try {
            JSONObject body = new JSONObject()
                    .put("conversationId", convId).put("orderCode", orderCode).put("buyerName", buyerName)
                    .put("taxCode", taxCode).put("buyerEmail", buyerEmail).put("itemSummary", itemSummary)
                    .put("subtotalVnd", subtotalVnd).put("vatPercent", vatPercent);
            HttpResponse<String> resp = http.send(req("/invoices/requests", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200;
            return new ActionResponse(ok, ok ? "CREATED" : "ERROR",
                    json.optString(ok ? "message" : "error", ok ? "Đã gửi yêu cầu xuất hóa đơn." : "Không thể gửi yêu cầu."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ActionResponse approveInvoice(String requestId) {
        try {
            HttpResponse<String> resp = http.send(req("/invoices/" + enc(requestId) + "/issue", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200;
            return new ActionResponse(ok, ok ? "ISSUED" : "ERROR",
                    json.optString(ok ? "message" : "error", ok ? "Đã duyệt và xuất hóa đơn PDF gửi vào chat." : "Không thể duyệt hóa đơn."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ActionResponse rejectInvoice(String requestId, String reason) {
        try {
            HttpResponse<String> resp = http.send(req("/invoices/" + enc(requestId) + "/reject", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JSONObject().put("reason", reason == null ? "" : reason).toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200;
            return new ActionResponse(ok, ok ? "REJECTED" : "ERROR",
                    ok ? "Đã từ chối yêu cầu hóa đơn." : json.optString("error", "Không thể từ chối yêu cầu."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    // ================= HELPERS =================

    private static JSONArray parseJsonArray(String body) {
        try {
            if (body != null && body.trim().startsWith("[")) return new JSONArray(body);
            JSONObject o = new JSONObject(body);
            JSONArray arr = o.optJSONArray("users");
            return arr != null ? arr : new JSONArray();
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }

    private static List<String> parseStringList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static List<AiAnswerDto.Citation> parseCitations(JSONArray arr) {
        List<AiAnswerDto.Citation> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(new AiAnswerDto.Citation(
                    o.optString("title", "Tài liệu quy chuẩn"),
                    o.optString("category", "Chính sách"),
                    o.optDouble("score", 0.0),
                    o.optString("sourceType", "OFFICIAL_KB"),
                    o.optString("contributorName", "")
            ));
        }
        return out;
    }

    private static OfficialDocDto parseOfficialDoc(JSONObject o) {
        return new OfficialDocDto(
                o.optString("id", ""), o.optString("title", ""), o.optString("category", "Chính sách"),
                o.optString("content", ""), parseStringList(o.optJSONArray("tags")),
                o.optBoolean("internalOnly", false), o.optString("source", "Tài liệu chuẩn"),
                o.optInt("viewCount", 0), o.optString("updatedAt", "")
        );
    }

    private static OrgMemoryDto parseMemory(JSONObject o) {
        return new OrgMemoryDto(
                o.optString("id", ""), o.optString("canonicalQuestion", ""), o.optString("verifiedAnswer", ""),
                o.optString("category", "Tư vấn CSKH"), o.optString("department", "Bộ phận CSKH"),
                parseStringList(o.optJSONArray("tags")), o.optString("contributorId", ""),
                o.optString("contributorName", "Tư vấn viên"), o.optString("contributorRole", "STAFF"),
                o.optString("scope", "PUBLIC_CUSTOMER"), o.optString("approvalStatus", "PENDING_REVIEW"),
                o.optInt("version", 1), o.optInt("reuseCount", 0), o.optInt("helpfulCount", 0),
                o.optInt("unhelpfulCount", 0), o.optBoolean("piiRedacted", true),
                o.optString("conflictWithMemoryId", ""), o.optString("conflictOldAnswer", ""),
                o.optString("reviewedBy", ""), o.optString("updatedAt", "")
        );
    }

    private static String formatTime(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            return TIME_FMT.format(Instant.parse(raw));
        } catch (Exception ignored) {
            return raw.length() >= 5 ? raw.substring(0, 5) : raw;
        }
    }
}
