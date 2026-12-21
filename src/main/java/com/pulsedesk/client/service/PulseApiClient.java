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
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * REST API Client (java.net.http.HttpClient) kết nối tới PulseDesk Spring Boot Server.
 */
public class PulseApiClient {

    public record AuthResponse(boolean success, UserSession session, String errorMessage) {}
    public record ActionResponse(boolean success, String code, String message, SupportLockDto lock) {}
    public record GroupResponse(boolean success, ConversationItem group, boolean alreadyMember, String errorMessage) {}
    public record SupportSnapshot(List<AgentRow> agents, List<SupportLockDto> locks) {}
    public record AgentRow(String userId, String internalName, String role, String shiftCode, String shiftStatus, boolean online) {}
    public record SpamEntry(String conversationId, boolean spam, String reason, int spamScore) {}
    public record PolishResult(String question, String answer, String category, String department, List<String> tags, String suggestedScope, int piiRedactedCount) {}
    public record SimulationResult(String answer, double confidence, String routingDecision, int matchedMemoryCount, int matchedDocCount) {}
    public record PublicKeyInfo(boolean success, String publicKeyBase64, String fingerprint, String algorithm, String errorMessage) {}
    public record FileHeadInfo(int statusCode, boolean unmodified, String fileName, String mimeType, long contentLength, String sha256) {}

    public static String defaultShiftCodeByHour() {
        int hour = LocalTime.now().getHour();
        if (hour >= 6 && hour < 12) return "CA_SANG";
        if (hour >= 12 && hour < 18) return "CA_CHIEU";
        return "CA_TOI";
    }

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
                        "OFF_DUTY",
                        defaultShiftCodeByHour(),
                        json.optString("username", "")
                );
                return new AuthResponse(true, session, "");
            }
            return new AuthResponse(false, null, json.optString("error", "Thông tin đăng nhập không chính xác."));
        } catch (Exception ex) {
            return new AuthResponse(false, null, "Không thể kết nối máy chủ: " + ex.getMessage());
        }
    }

    public AuthResponse register(String fullName, String email, String staffId, String password, String role, boolean adoptSession) {
        return register(fullName, email, staffId, "", password, role, adoptSession);
    }

    public AuthResponse register(String fullName, String email, String staffId, String username, String password, String role, boolean adoptSession) {
        try {
            JSONObject body = new JSONObject()
                    .put("fullName", fullName.trim())
                    .put("email", email.trim())
                    .put("staffId", staffId.trim())
                    .put("password", password)
                    .put("role", role.trim().toUpperCase());
            if (username != null && !username.isBlank()) {
                body.put("username", username.trim());
            }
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
                        "OFF_DUTY",
                        defaultShiftCodeByHour(),
                        json.optString("username", username == null ? "" : username.trim())
                );
                return new AuthResponse(true, session, "");
            }
            return new AuthResponse(false, null, json.optString("error", "Đăng ký tài khoản thất bại."));
        } catch (Exception ex) {
            return new AuthResponse(false, null, "Không thể kết nối máy chủ: " + ex.getMessage());
        }
    }

    public boolean fetchAllowAdminBootstrap() {
        try {
            HttpResponse<String> resp = http.send(req("/auth/bootstrap-status", 4).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return false;
            return parseJsonObj(resp.body()).optBoolean("allowAdminBootstrap", false);
        } catch (Exception ignored) {
            return false;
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
        return searchUsers("");
    }

    public List<RegisteredUserDto> searchUsers(String query) {
        List<RegisteredUserDto> list = new ArrayList<>();
        try {
            String path = (query == null || query.isBlank()) ? "/users" : "/users?q=" + enc(query.trim());
            HttpResponse<String> resp = http.send(req(path, 6).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonArray(resp.body());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new RegisteredUserDto(
                        o.optString("id", ""),
                        o.optString("email", ""),
                        o.optString("staffId", ""),
                        o.optString("username", ""),
                        o.optString("fullName", ""),
                        o.optString("role", "USER"),
                        o.optString("roleTitle", "")
                ));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public ActionResponse updateUserRole(String identifier, String newRole) {
        try {
            JSONObject body = new JSONObject()
                    .put("identifier", identifier == null ? "" : identifier.trim())
                    .put("role", newRole == null ? "" : newRole.trim().toUpperCase());
            HttpResponse<String> resp = http.send(req("/users/role", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "UPDATED" : "ERROR",
                    ok ? "Đã cập nhật vai trò thành " + json.optString("role", newRole) + "."
                            : json.optString("error", "Không thể cập nhật vai trò."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public AuthResponse updateMyProfile(String fullName, String username, UserSession currentSession) {
        try {
            JSONObject body = new JSONObject()
                    .put("fullName", fullName == null ? "" : fullName.trim());
            if (username != null) {
                body.put("username", username.trim());
            }
            HttpResponse<String> resp = http.send(req("/users/me/profile", 8)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                String updatedName = json.optString("fullName", fullName == null ? "" : fullName.trim());
                String updatedUsername = json.optString("username", currentSession != null ? currentSession.username() : "");
                UserSession updatedSession = currentSession != null
                        ? currentSession.withProfile(updatedName, updatedUsername)
                        : new UserSession(
                                json.optString("id", ""),
                                json.optString("email", ""),
                                json.optString("staffId", ""),
                                updatedName,
                                json.optString("role", "USER"),
                                json.optString("roleTitle", ""),
                                this.authToken,
                                "OFF_DUTY",
                                defaultShiftCodeByHour(),
                                updatedUsername
                        );
                return new AuthResponse(true, updatedSession, "");
            }
            return new AuthResponse(false, null, json.optString("error", "Không thể cập nhật hồ sơ."));
        } catch (Exception ex) {
            return new AuthResponse(false, null, "Lỗi kết nối máy chủ: " + ex.getMessage());
        }
    }

    public ActionResponse changeMyPassword(String currentPassword, String newPassword) {
        try {
            JSONObject body = new JSONObject()
                    .put("currentPassword", currentPassword == null ? "" : currentPassword)
                    .put("newPassword", newPassword == null ? "" : newPassword);
            HttpResponse<String> resp = http.send(req("/users/me/password", 8)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "UPDATED" : "ERROR",
                    json.optString(ok ? "message" : "error",
                            ok ? "Đã đổi mật khẩu thành công!" : "Không thể đổi mật khẩu."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public List<ConversationItem> fetchConversations() {
        List<ConversationItem> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/conversations", 6).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = new JSONArray(resp.body());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                ConversationItem item = parseConversationItem(o);
                if (item != null) list.add(item);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public GroupResponse createGroup(String name, String topic) {
        return createGroup(name, topic, List.of());
    }

    public GroupResponse createGroup(String name, String topic, List<String> memberIds) {
        try {
            JSONObject body = new JSONObject()
                    .put("name", name == null ? "" : name.trim())
                    .put("topic", topic == null ? "" : topic.trim());
            if (memberIds != null && !memberIds.isEmpty()) {
                JSONArray membersArr = new JSONArray();
                for (String m : memberIds) {
                    if (m != null && !m.isBlank()) membersArr.put(m.trim());
                }
                body.put("memberIds", membersArr);
            }
            HttpResponse<String> resp = http.send(req("/groups", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                ConversationItem group = parseConversationItem(json.optJSONObject("group"));
                return new GroupResponse(group != null, group, false, group != null ? "" : "Dữ liệu nhóm không hợp lệ.");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể tạo nhóm mới."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối máy chủ: " + ex.getMessage());
        }
    }

    public GroupResponse joinGroup(String groupCode) {
        try {
            JSONObject body = new JSONObject()
                    .put("groupCode", groupCode == null ? "" : groupCode.trim());
            HttpResponse<String> resp = http.send(req("/groups/join", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                ConversationItem group = parseConversationItem(json.optJSONObject("group"));
                return new GroupResponse(group != null, group, json.optBoolean("alreadyMember", false), "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không tìm thấy nhóm với mã phòng này."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối máy chủ: " + ex.getMessage());
        }
    }

    public GroupResponse addGroupMembers(String groupId, List<String> memberIds) {
        if (groupId == null || groupId.isBlank()) {
            return new GroupResponse(false, null, false, "Thiếu mã nhóm.");
        }
        try {
            JSONArray membersArr = new JSONArray();
            if (memberIds != null) {
                for (String m : memberIds) {
                    if (m != null && !m.isBlank()) membersArr.put(m.trim());
                }
            }
            JSONObject body = new JSONObject().put("memberIds", membersArr);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/members", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                ConversationItem group = parseConversationItem(json.optJSONObject("group"));
                int added = json.optInt("addedCount", 0);
                return new GroupResponse(group != null, group, added == 0, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể thêm thành viên vào nhóm."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối máy chủ: " + ex.getMessage());
        }
    }

    public GroupResponse updateGroupNickname(String groupId, String memberId, String nickname) {
        if (memberId == null || memberId.isBlank()) {
            return new GroupResponse(false, null, false, "Thiếu thông tin thành viên.");
        }
        Map<String, String> map = new LinkedHashMap<>();
        map.put(memberId.trim(), nickname == null ? "" : nickname.trim());
        return updateGroupNicknames(groupId, map);
    }

    public GroupResponse updateGroupNicknames(String groupId, Map<String, String> nicknames) {
        if (groupId == null || groupId.isBlank()) {
            return new GroupResponse(false, null, false, "Thiếu mã nhóm.");
        }
        if (nicknames == null || nicknames.isEmpty()) {
            return new GroupResponse(false, null, false, "Không có thay đổi biệt danh nào.");
        }
        try {
            JSONObject nickObj = new JSONObject();
            for (Map.Entry<String, String> e : nicknames.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank()) {
                    nickObj.put(e.getKey().trim(), e.getValue() == null ? "" : e.getValue().trim());
                }
            }
            JSONObject body = new JSONObject().put("nicknames", nickObj);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/nicknames", 6)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                ConversationItem group = parseConversationItem(json.optJSONObject("group"));
                return new GroupResponse(group != null, group, false, group != null ? "" : "Dữ liệu nhóm không hợp lệ.");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể cập nhật biệt danh nhóm."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối máy chủ: " + ex.getMessage());
        }
    }

    public boolean markConversationRead(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return false;
        try {
            HttpResponse<Void> resp = http.send(req("/conversations/" + enc(conversationId) + "/read", 4)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (Exception ignored) {
            return false;
        }
    }

    public GroupResponse updateGroupInfo(String conversationId, String name, String topic) {
        if (conversationId == null || conversationId.isBlank()) {
            return new GroupResponse(false, null, false, "Thiếu mã nhóm.");
        }
        try {
            JSONObject body = new JSONObject()
                    .put("name", name == null ? "" : name.trim())
                    .put("topic", topic == null ? "" : topic.trim());
            HttpResponse<String> resp = http.send(req("/groups/" + enc(conversationId), 6)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                ConversationItem group = parseConversationItem(json.optJSONObject("group"));
                return new GroupResponse(group != null, group, false, group != null ? "" : "Dữ liệu nhóm không hợp lệ.");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể cập nhật thông tin nhóm."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối máy chủ: " + ex.getMessage());
        }
    }

    public ActionResponse leaveGroup(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return new ActionResponse(false, "INVALID", "Thiếu mã nhóm.", null);
        }
        try {
            HttpResponse<String> resp = http.send(req("/groups/" + enc(conversationId) + "/leave", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? (json.optBoolean("deletedGroup", false) ? "DELETED" : "LEFT") : "ERROR",
                    json.optString(ok ? "message" : "error",
                            ok ? "Đã rời khỏi nhóm thành công." : "Không thể rời khỏi nhóm."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ActionResponse clearConversationMessages(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return new ActionResponse(false, "INVALID", "Thiếu mã hội thoại.", null);
        }
        try {
            HttpResponse<String> resp = http.send(req("/conversations/" + enc(conversationId) + "/messages", 8)
                    .DELETE()
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "CLEARED" : "ERROR",
                    json.optString(ok ? "message" : "error",
                            ok ? "Đã xóa lịch sử tin nhắn." : "Không thể xóa lịch sử tin nhắn."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ActionResponse distillConversation(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return new ActionResponse(false, "INVALID", "Thiếu mã hội thoại.", null);
        }
        try {
            HttpResponse<String> resp = http.send(req("/org-knowledge/distill/" + enc(conversationId), 15)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                boolean distilled = json.optBoolean("distilled", false);
                return new ActionResponse(true, distilled ? "DISTILLED" : "NO_NEW_KNOWLEDGE",
                        distilled ? "Đã lưu kinh nghiệm từ hội thoại này vào Trí nhớ AI chung!"
                                : "Chưa trích xuất được nội dung mới đủ dài từ hội thoại này.", null);
            }
            return new ActionResponse(false, "ERROR", json.optString("error", "Không thể chắt lọc tri thức từ hội thoại."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    private ConversationItem parseConversationItem(JSONObject o) {
        if (o == null) return null;
        String id = o.optString("id", "");
        if (id.isBlank()) return null;
        List<String> members = new ArrayList<>();
        JSONArray mArr = o.optJSONArray("memberIds");
        if (mArr != null) {
            for (int j = 0; j < mArr.length(); j++) members.add(mArr.optString(j));
        }
        Map<String, String> nicknames = new LinkedHashMap<>();
        JSONObject nickObj = o.optJSONObject("memberNicknames");
        if (nickObj != null) {
            for (String key : nickObj.keySet()) {
                String val = nickObj.optString(key, "").trim();
                if (!key.isBlank() && !val.isEmpty()) {
                    nicknames.put(key, val);
                }
            }
        }
        Map<String, String> memberRoles = new LinkedHashMap<>();
        JSONObject roleObj = o.optJSONObject("memberRoles");
        if (roleObj != null) {
            for (String key : roleObj.keySet()) {
                String val = roleObj.optString(key, "").trim().toUpperCase();
                if (!key.isBlank() && !val.isEmpty()) {
                    memberRoles.put(key, val);
                }
            }
        }
        List<String> mutedMembers = new ArrayList<>();
        JSONArray mutedArr = o.optJSONArray("mutedMemberIds");
        if (mutedArr != null) {
            for (int j = 0; j < mutedArr.length(); j++) {
                String m = mutedArr.optString(j, "").trim();
                if (!m.isEmpty()) mutedMembers.add(m);
            }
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
        return new ConversationItem(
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
                lock,
                nicknames,
                o.optString("ownerId", ""),
                memberRoles,
                mutedMembers,
                o.optBoolean("onlyAdminsCanSend", false),
                o.optBoolean("onlyAdminsCanEditInfo", false),
                o.optBoolean("onlyAdminsCanAddMembers", false),
                o.optString("pinnedMessageId", "")
        );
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
                boolean maskSupportAgent = ("STAFF".equalsIgnoreCase(senderType) || "ADMIN".equalsIgnoreCase(senderType))
                        && ConversationItem.isSupportConversation(conversationId);
                String customerFacing = maskSupportAgent
                        ? "Nhân viên tư vấn khách hàng"
                        : senderName;
                list.add(parseMessageJson(conversationId, o, att, senderName, customerFacing, senderType));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private ChatMessageItem parseMessageJson(
            String conversationId,
            JSONObject o,
            ChatMessageItem.AttachmentItem att,
            String senderName,
            String customerFacing,
            String senderType
    ) {
        return new ChatMessageItem(
                o.optString("id", ""),
                conversationId,
                o.optString("senderId", ""),
                senderName,
                customerFacing,
                senderType,
                o.optString("content", o.optString("message", "")),
                formatTime(o.optString("timestamp", "")),
                att,
                o.optString("replyToMessageId", ""),
                o.optString("replyToSenderName", ""),
                o.optString("replyToSnippet", ""),
                o.optBoolean("forwarded", false),
                o.optString("forwardedFromName", ""),
                o.optBoolean("edited", false),
                o.optBoolean("recalled", false),
                o.optString("recalledBy", ""),
                o.optBoolean("pinned", false)
        );
    }

    public ActionResponse sendMessageHttp(String conversationId, String messageId, UserSession sender, String content, ChatMessageItem.AttachmentItem att) {
        return sendMessageHttp(conversationId, messageId, sender, content, att, null, null, null);
    }

    public ActionResponse sendMessageHttp(
            String conversationId,
            String messageId,
            UserSession sender,
            String content,
            ChatMessageItem.AttachmentItem att,
            String replyToMessageId,
            String replyToSenderName,
            String replyToSnippet
    ) {
        try {
            JSONObject body = new JSONObject()
                    .put("id", messageId)
                    .put("senderName", sender.bestDisplayName())
                    .put("senderType", "USER")
                    .put("content", content == null ? "" : content)
                    .put("shiftCode", sender.shiftCode() == null ? "CA_SANG" : sender.shiftCode());
            if (replyToMessageId != null && !replyToMessageId.isBlank()) {
                body.put("replyToMessageId", replyToMessageId.trim());
                body.put("replyToSenderName", replyToSenderName == null ? "" : replyToSenderName.trim());
                body.put("replyToSnippet", replyToSnippet == null ? "" : replyToSnippet.trim());
            }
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

    // ================= MESSAGE OPTIONS & GROUP ADMIN =================

    public ActionResponse forwardMessage(String sourceConvId, String messageId, List<String> targetConvIds, String note) {
        try {
            JSONObject body = new JSONObject()
                    .put("targetConversationIds", new JSONArray(targetConvIds != null ? targetConvIds : List.of()))
                    .put("note", note == null ? "" : note.trim());
            HttpResponse<String> resp = http.send(
                    req("/conversations/" + enc(sourceConvId) + "/messages/" + enc(messageId) + "/forward", 10)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            int count = json.optInt("forwardedCount", 0);
            return new ActionResponse(ok, ok ? "FORWARDED" : "ERROR",
                    ok ? ("Đã chuyển tiếp tới " + count + " hội thoại.")
                            : json.optString("error", "Không thể chuyển tiếp tin nhắn."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi chuyển tiếp: " + ex.getMessage(), null);
        }
    }

    public ActionResponse editMessage(String convId, String messageId, String newContent) {
        try {
            JSONObject body = new JSONObject().put("content", newContent == null ? "" : newContent.trim());
            HttpResponse<String> resp = http.send(
                    req("/conversations/" + enc(convId) + "/messages/" + enc(messageId), 8)
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "EDITED" : json.optString("code", "ERROR"),
                    ok ? "Đã chỉnh sửa tin nhắn." : json.optString("error", "Không thể chỉnh sửa tin nhắn."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi chỉnh sửa: " + ex.getMessage(), null);
        }
    }

    public ActionResponse recallMessage(String convId, String messageId) {
        try {
            HttpResponse<String> resp = http.send(
                    req("/conversations/" + enc(convId) + "/messages/" + enc(messageId) + "/recall", 8)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "RECALLED" : "ERROR",
                    ok ? "Đã thu hồi tin nhắn." : json.optString("error", "Không thể thu hồi tin nhắn."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi thu hồi: " + ex.getMessage(), null);
        }
    }

    public ActionResponse deleteMessage(String convId, String messageId) {
        try {
            HttpResponse<String> resp = http.send(
                    req("/conversations/" + enc(convId) + "/messages/" + enc(messageId), 8)
                            .DELETE()
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "DELETED" : "ERROR",
                    ok ? "Đã xóa tin nhắn." : json.optString("error", "Không thể xóa tin nhắn."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi xóa tin nhắn: " + ex.getMessage(), null);
        }
    }

    public GroupResponse pinMessage(String convId, String messageId, boolean pinned) {
        try {
            JSONObject body = new JSONObject().put("pinned", pinned);
            HttpResponse<String> resp = http.send(
                    req("/conversations/" + enc(convId) + "/messages/" + enc(messageId) + "/pin", 6)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                ConversationItem grp = parseConversationItem(json.optJSONObject("group"));
                return new GroupResponse(true, grp, false, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể ghim/bỏ ghim tin nhắn."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi ghim tin nhắn: " + ex.getMessage());
        }
    }

    public GroupResponse updateGroupMemberRole(String groupId, String memberId, String role) {
        try {
            JSONObject body = new JSONObject().put("memberId", memberId).put("role", role);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/members/role", 6)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                return new GroupResponse(true, parseConversationItem(json.optJSONObject("group")), false, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể cập nhật vai trò."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối: " + ex.getMessage());
        }
    }

    public GroupResponse transferGroupOwner(String groupId, String targetMemberId) {
        try {
            JSONObject body = new JSONObject().put("targetMemberId", targetMemberId);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/transfer-owner", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                return new GroupResponse(true, parseConversationItem(json.optJSONObject("group")), false, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể chuyển quyền Trưởng nhóm."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối: " + ex.getMessage());
        }
    }

    public GroupResponse removeGroupMember(String groupId, String memberId) {
        try {
            JSONObject body = new JSONObject().put("memberId", memberId);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/members/remove", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                return new GroupResponse(true, parseConversationItem(json.optJSONObject("group")), false, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể xóa thành viên."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối: " + ex.getMessage());
        }
    }

    public GroupResponse setGroupMemberMuted(String groupId, String memberId, boolean muted) {
        try {
            JSONObject body = new JSONObject().put("memberId", memberId).put("muted", muted);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/members/mute", 6)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                return new GroupResponse(true, parseConversationItem(json.optJSONObject("group")), false, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể cập nhật quyền nhắn tin."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối: " + ex.getMessage());
        }
    }

    public GroupResponse updateGroupSettings(String groupId, boolean onlyAdminsCanSend, boolean onlyAdminsCanEditInfo, boolean onlyAdminsCanAddMembers) {
        try {
            JSONObject body = new JSONObject()
                    .put("onlyAdminsCanSend", onlyAdminsCanSend)
                    .put("onlyAdminsCanEditInfo", onlyAdminsCanEditInfo)
                    .put("onlyAdminsCanAddMembers", onlyAdminsCanAddMembers);
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId) + "/settings", 6)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                return new GroupResponse(true, parseConversationItem(json.optJSONObject("group")), false, "");
            }
            return new GroupResponse(false, null, false, json.optString("error", "Không thể cập nhật cài đặt nhóm."));
        } catch (Exception ex) {
            return new GroupResponse(false, null, false, "Lỗi kết nối: " + ex.getMessage());
        }
    }

    public ActionResponse disbandGroup(String groupId) {
        try {
            HttpResponse<String> resp = http.send(req("/groups/" + enc(groupId), 8).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "DISBANDED" : "ERROR",
                    json.optString(ok ? "message" : "error",
                            ok ? "Đã giải tán nhóm." : "Không thể giải tán nhóm."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "NETWORK_ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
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
                .put("userId", user.serverUserId())
                .put("internalName", user.bestDisplayName())
                .put("role", user.role())
                .put("shiftCode", shiftCode)
                .put("shiftStatus", shiftStatus));
    }

    public ActionResponse claimConversation(String convId, UserSession user) {
        return postSupport("/support/claim", new JSONObject()
                .put("conversationId", convId)
                .put("userId", user.serverUserId())
                .put("internalName", user.bestDisplayName())
                .put("role", user.role())
                .put("shiftCode", user.shiftCode()));
    }

    public ActionResponse releaseConversation(String convId, UserSession user) {
        return postSupport("/support/release", new JSONObject()
                .put("conversationId", convId)
                .put("userId", user.serverUserId()));
    }

    public ActionResponse transferConversation(String convId, UserSession fromUser, String targetUserId) {
        return postSupport("/support/transfer", new JSONObject()
                .put("conversationId", convId)
                .put("fromUserId", fromUser.serverUserId())
                .put("targetUserId", targetUserId));
    }

    public ActionResponse resolveConversation(String convId, UserSession user) {
        return postSupport("/support/resolve", new JSONObject()
                .put("conversationId", convId)
                .put("userId", user.serverUserId())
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
                    .put("userId", user.serverUserId())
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
        return copilotSuggest(convId, "", "", "", customerMsg, topic, List.of(), user);
    }

    public CopilotSuggestionDto copilotSuggest(
            String convId,
            String convTitle,
            String convType,
            String memberNickname,
            String customerMsg,
            String topic,
            List<String> recentMessages,
            UserSession user
    ) {
        try {
            JSONArray recentArr = new JSONArray();
            if (recentMessages != null) {
                int start = Math.max(0, recentMessages.size() - 14);
                for (int i = start; i < recentMessages.size(); i++) {
                    String line = recentMessages.get(i);
                    if (line != null && !line.isBlank()) recentArr.put(line.trim());
                }
            }
            JSONObject body = new JSONObject()
                    .put("conversationId", convId == null ? "" : convId)
                    .put("conversationTitle", convTitle == null ? "" : convTitle)
                    .put("conversationType", convType == null ? "" : convType)
                    .put("memberNickname", memberNickname == null ? "" : memberNickname)
                    .put("customerMessage", customerMsg == null ? "" : customerMsg)
                    .put("ticketTopic", topic == null ? "CSKH" : topic)
                    .put("recentMessages", recentArr)
                    .put("role", user.role())
                    .put("userId", user.serverUserId());
            HttpResponse<String> resp = http.send(req("/ai/copilot-suggest", 10)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 200) {
                JSONObject json = parseJsonObj(resp.body());
                List<AiAnswerDto.Citation> cits = parseCitations(json.optJSONArray("citations"));
                String label = cits.isEmpty() ? "Theo vai trò & thói quen" : "Nguồn: " + cits.get(0).title();
                String primary = json.optString("suggestion", "");
                double conf = json.optDouble("confidenceScore", 0.0);

                List<CopilotSuggestionDto.SuggestionItem> items = new ArrayList<>();
                JSONArray sugArr = json.optJSONArray("suggestions");
                if (sugArr != null) {
                    for (int i = 0; i < sugArr.length(); i++) {
                        JSONObject sObj = sugArr.optJSONObject(i);
                        if (sObj == null) continue;
                        String sText = sObj.optString("text", "").trim();
                        if (!sText.isEmpty()) {
                            items.add(new CopilotSuggestionDto.SuggestionItem(
                                    sText,
                                    sObj.optString("sourceLabel", label),
                                    sObj.optDouble("confidence", conf)
                            ));
                        }
                    }
                }
                if (items.isEmpty() && !primary.isBlank()) {
                    items.add(new CopilotSuggestionDto.SuggestionItem(primary, label, conf));
                }
                return new CopilotSuggestionDto(
                        primary,
                        conf,
                        json.optString("routingDecision", ""),
                        label,
                        cits,
                        items
                );
            }
        } catch (Exception ignored) {
        }
        String fallback = "Ok mình nắm được thông tin rồi, để mình xem lại và phản hồi sớm nhé.";
        return new CopilotSuggestionDto(
                fallback, 0.0, "", "Gợi ý mặc định", List.of(),
                List.of(new CopilotSuggestionDto.SuggestionItem(fallback, "Gợi ý mặc định", 0.0))
        );
    }

    public AiAnswerDto queryInChatAssistant(String conversationId, String conversationTitle, String prompt, List<String[]> history) {
        return queryInChatAssistant(conversationId, conversationTitle, prompt, history, List.of());
    }

    public AiAnswerDto queryInChatAssistant(
            String conversationId,
            String conversationTitle,
            String prompt,
            List<String[]> history,
            List<String> recentMessages
    ) {
        try {
            JSONArray hArr = new JSONArray();
            if (history != null) {
                int start = Math.max(0, history.size() - 6);
                for (int i = start; i < history.size(); i++) {
                    String[] pair = history.get(i);
                    hArr.put(new JSONObject().put("role", pair[0]).put("text", pair[1]));
                }
            }
            JSONArray recentArr = new JSONArray();
            if (recentMessages != null) {
                int start = Math.max(0, recentMessages.size() - 16);
                for (int i = start; i < recentMessages.size(); i++) {
                    String line = recentMessages.get(i);
                    if (line != null && !line.isBlank()) recentArr.put(line.trim());
                }
            }
            JSONObject body = new JSONObject()
                    .put("conversationId", conversationId == null ? "" : conversationId)
                    .put("conversationTitle", conversationTitle == null ? "" : conversationTitle)
                    .put("prompt", prompt == null ? "" : prompt)
                    .put("history", hArr)
                    .put("recentMessages", recentArr);
            HttpResponse<String> resp = http.send(req("/ai/chat-assist", 15)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 404) {
                return fallbackInChatAssistantOn404(conversationTitle, prompt, history, recentMessages);
            }
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200) {
                return new AiAnswerDto(
                        true,
                        json.optString("answer", ""),
                        parseCitations(json.optJSONArray("citations")),
                        json.optDouble("confidenceScore", 0.0),
                        json.optString("queryLogId", ""),
                        json.optString("routingDecision", "IN_CHAT_ASSISTANT"),
                        json.optBoolean("isSecurityBlocked", false),
                        false,
                        json.optInt("inheritedSourceCount", 0)
                );
            }
            return new AiAnswerDto(false, json.optString("error", "Trợ lý AI tạm thời bận."), List.of(), 0.0, "", "ERROR", false, false, 0);
        } catch (Exception ex) {
            return new AiAnswerDto(false, "Không thể kết nối Trợ lý AI: " + ex.getMessage(), List.of(), 0.0, "", "ERROR", false, false, 0);
        }
    }

    private AiAnswerDto fallbackInChatAssistantOn404(
            String conversationTitle,
            String prompt,
            List<String[]> history,
            List<String> recentMessages
    ) {
        String p = prompt == null ? "" : prompt.trim();
        String lower = p.toLowerCase(Locale.ROOT);
        boolean isLocalTask = lower.contains("tóm tắt") || lower.contains("tom tat") || lower.contains("summary")
                || lower.contains("đầu việc") || lower.contains("dau viec") || lower.contains("todo")
                || lower.contains("viết lại lịch sự") || lower.contains("viet lai lich su") || lower.contains("soạn lịch sự");

        List<String> lines = new ArrayList<>();
        if (recentMessages != null) {
            for (String l : recentMessages) {
                if (l != null && !l.isBlank()) lines.add(l.trim());
            }
        }

        if (!isLocalTask) {
            try {
                JSONArray hArr = new JSONArray();
                if (history != null) {
                    int start = Math.max(0, history.size() - 6);
                    for (int i = start; i < history.size(); i++) {
                        String[] pair = history.get(i);
                        hArr.put(new JSONObject().put("role", pair[0]).put("text", pair[1]));
                    }
                }
                StringBuilder packed = new StringBuilder();
                if (conversationTitle != null && !conversationTitle.isBlank()) {
                    packed.append("Ngữ cảnh đoạn chat \"").append(conversationTitle.trim()).append("\":\n");
                }
                int rStart = Math.max(0, lines.size() - 8);
                for (int i = rStart; i < lines.size(); i++) {
                    packed.append(lines.get(i)).append("\n");
                }
                packed.append("\nYêu cầu: ").append(p);
                JSONObject qBody = new JSONObject()
                        .put("question", packed.toString())
                        .put("mode", "CHATBOT")
                        .put("history", hArr);
                HttpResponse<String> qResp = http.send(req("/ai/query", 15)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(qBody.toString(), StandardCharsets.UTF_8))
                        .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (qResp.statusCode() == 200) {
                    JSONObject qJson = parseJsonObj(qResp.body());
                    String ans = qJson.optString("answer", "").trim();
                    boolean handoff = qJson.optBoolean("shouldHandoffToHuman", false);
                    if (!ans.isBlank() && !handoff) {
                        return new AiAnswerDto(
                                true,
                                ans + "\n\n(Lưu ý: Máy chủ đang chạy bản cũ — hãy khởi động lại Server để bật đầy đủ Trợ lý AI trong đoạn chat.)",
                                parseCitations(qJson.optJSONArray("citations")),
                                qJson.optDouble("confidenceScore", 0.0),
                                qJson.optString("queryLogId", ""),
                                "FALLBACK_AI_QUERY",
                                qJson.optBoolean("isSecurityBlocked", false),
                                false,
                                qJson.optInt("inheritedSourceCount", 0)
                        );
                    }
                }
            } catch (Exception ignored) {
            }
        }

        String synthesized = synthesizeLocalAssistantFallback(conversationTitle, p, lines);
        return new AiAnswerDto(true, synthesized, List.of(), 0.0, "", "LOCAL_FALLBACK", false, false, 0);
    }

    private static String synthesizeLocalAssistantFallback(String convTitle, String prompt, List<String> lines) {
        String lower = prompt.toLowerCase(Locale.ROOT);
        String note = "\n\n(Chế độ tương thích — khởi động lại Backend Server để kích hoạt đầy đủ /api/ai/chat-assist & @AI chung.)";
        if (lower.contains("tóm tắt") || lower.contains("tom tat") || lower.contains("summary")) {
            if (lines.isEmpty()) {
                return "Chưa có đủ tin nhắn gần đây để tóm tắt đoạn chat này." + note;
            }
            StringBuilder sb = new StringBuilder("Tóm tắt nhanh");
            if (convTitle != null && !convTitle.isBlank()) {
                sb.append(" \"").append(convTitle.trim()).append("\"");
            }
            sb.append(" (").append(lines.size()).append(" tin nhắn gần nhất):\n");
            int start = Math.max(0, lines.size() - 5);
            for (int i = start; i < lines.size(); i++) {
                String l = lines.get(i);
                sb.append("• ").append(l.length() > 130 ? l.substring(0, 127) + "..." : l).append("\n");
            }
            return sb.toString().trim() + note;
        }
        if (lower.contains("đầu việc") || lower.contains("dau viec") || lower.contains("todo")) {
            if (lines.isEmpty()) {
                return "Chưa có tin nhắn gần đây để rút trích đầu việc." + note;
            }
            StringBuilder sb = new StringBuilder("Đầu việc gợi ý từ đoạn chat:\n");
            int start = Math.max(0, lines.size() - 4);
            for (int i = start; i < lines.size(); i++) {
                String l = lines.get(i);
                sb.append("• Theo dõi: ").append(l.length() > 110 ? l.substring(0, 107) + "..." : l).append("\n");
            }
            return sb.toString().trim() + note;
        }
        if (lower.contains("viết lại lịch sự") || lower.contains("viet lai lich su") || lower.contains("soạn lịch sự")) {
            String afterColon = prompt.contains(":") ? prompt.substring(prompt.indexOf(':') + 1).trim() : "";
            String base = !afterColon.isBlank()
                    ? afterColon
                    : (lines.isEmpty() ? "" : lines.get(lines.size() - 1).replaceFirst("^\\[[^\\]]+]:\\s*", "").trim());
            if (base.isBlank()) {
                return "Mình đã nắm thông tin và sẽ kiểm tra, phản hồi sớm nhé." + note;
            }
            return "Cảm ơn bạn đã trao đổi. Về nội dung \"" + base + "\", mình xin phép kiểm tra kỹ và phản hồi lại sớm nhất nhé." + note;
        }
        if (!lines.isEmpty()) {
            String latest = lines.get(lines.size() - 1).replaceFirst("^\\[[^\\]]+]:\\s*", "").trim();
            return "Mình đã đọc tin nhắn gần nhất (\"" + (latest.length() > 90 ? latest.substring(0, 87) + "..." : latest)
                    + "\"). Bạn có thể nhờ mình tóm tắt hoặc liệt kê đầu việc trong đoạn chat này nhé." + note;
        }
        return "Mình sẵn sàng hỗ trợ trong đoạn chat này! Bạn hãy gửi thêm nội dung hoặc nhờ tóm tắt, rút trích đầu việc." + note;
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
        return fetchScopedMemories(status, role, "ORG", "");
    }

    public List<OrgMemoryDto> fetchScopedMemories(String status, String role, String scope, String conversationId) {
        List<OrgMemoryDto> list = new ArrayList<>();
        try {
            StringBuilder q = new StringBuilder("/org-knowledge?status=").append(enc(status))
                    .append("&role=").append(enc(role));
            if (scope != null && !scope.isBlank()) {
                q.append("&scope=").append(enc(scope.trim().toUpperCase(Locale.ROOT)));
            }
            if (conversationId != null && !conversationId.isBlank()) {
                q.append("&conversationId=").append(enc(conversationId.trim()));
            }
            HttpResponse<String> resp = http.send(req(q.toString(), 6).GET().build(),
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
        return captureScopedMemory(question, answer, category, scope, "", user);
    }

    public ActionResponse captureScopedMemory(
            String question,
            String answer,
            String category,
            String scope,
            String targetConversationId,
            UserSession user
    ) {
        try {
            JSONObject body = new JSONObject()
                    .put("question", question)
                    .put("answer", answer)
                    .put("category", category)
                    .put("department", "Bộ phận CSKH")
                    .put("scope", scope)
                    .put("contributorId", user.serverUserId())
                    .put("contributorName", user.bestDisplayName())
                    .put("contributorRole", user.role());
            if (targetConversationId != null && !targetConversationId.isBlank()) {
                body.put("targetConversationId", targetConversationId.trim());
                body.put("sourceConversationId", targetConversationId.trim());
            }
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

    public UserHabitProfileDto fetchMyHabits() {
        try {
            HttpResponse<String> resp = http.send(req("/habits/me", 6).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            return parseHabitProfile(parseJsonObj(resp.body()));
        } catch (Exception ignored) {
            return null;
        }
    }

    public UserHabitProfileDto toggleMyHabits(boolean enabled) {
        try {
            JSONObject body = new JSONObject().put("enabled", enabled);
            HttpResponse<String> resp = http.send(req("/habits/me/toggle", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            return parseHabitProfile(parseJsonObj(resp.body()));
        } catch (Exception ignored) {
            return null;
        }
    }

    public UserHabitProfileDto removeMyHabitItem(String type, String value) {
        try {
            JSONObject body = new JSONObject()
                    .put("type", type == null ? "" : type)
                    .put("value", value == null ? "" : value);
            HttpResponse<String> resp = http.send(req("/habits/me/remove", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            return parseHabitProfile(parseJsonObj(resp.body()));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static UserHabitProfileDto parseHabitProfile(JSONObject o) {
        List<UserHabitProfileDto.HabitEntry> topics = parseHabitEntries(o.optJSONArray("topTopics"));
        List<UserHabitProfileDto.HabitEntry> phrases = parseHabitEntries(o.optJSONArray("topPhrases"));
        return new UserHabitProfileDto(
                o.optString("userId", ""),
                o.optBoolean("learningEnabled", true),
                o.optString("preferredSalutation", ""),
                o.optInt("messageCount", 0),
                o.optInt("peakHour", -1),
                topics,
                phrases,
                o.optString("updatedAt", "")
        );
    }

    private static List<UserHabitProfileDto.HabitEntry> parseHabitEntries(JSONArray arr) {
        List<UserHabitProfileDto.HabitEntry> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) {
                list.add(new UserHabitProfileDto.HabitEntry(o.optString("label", ""), o.optInt("count", 0)));
            }
        }
        return list;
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

    public ActionResponse updateOrgMemory(
            String id,
            String question,
            String answer,
            String category,
            String scope,
            UserSession user
    ) {
        try {
            JSONObject body = new JSONObject()
                    .put("action", "EDIT")
                    .put("question", question == null ? "" : question)
                    .put("answer", answer == null ? "" : answer)
                    .put("category", category == null ? "" : category)
                    .put("scope", scope == null ? "" : scope)
                    .put("reviewerRole", user.role())
                    .put("reviewerName", user.bestDisplayName());
            HttpResponse<String> resp = http.send(req("/org-knowledge/" + enc(id) + "/review", 8)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, json.optString("status", ""), ok ? "Đã cập nhật tri thức thành công." : json.optString("error", "Cập nhật thất bại."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ActionResponse promoteOrgMemoryToShared(String id, UserSession user) {
        return reviewOrgMemory(id, "PROMOTE_TO_SHARED", user);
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
                    if (o != null) list.add(parseInvoiceItem(o));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public List<InvoiceRequestDto> fetchMyInvoices() {
        List<InvoiceRequestDto> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/invoices/my", 5).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonObj(resp.body()).optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) list.add(parseInvoiceItem(o));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public long fetchPendingInvoiceCount() {
        try {
            HttpResponse<String> resp = http.send(req("/invoices?status=PENDING_ADMIN", 5).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return 0L;
            JSONObject obj = parseJsonObj(resp.body());
            return obj.optLong("pendingCount", obj.optLong("count", 0L));
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static InvoiceRequestDto parseInvoiceItem(JSONObject o) {
        return new InvoiceRequestDto(
                o.optString("id", ""), o.optString("conversationId", ""), o.optString("orderCode", ""),
                o.optString("buyerName", ""), o.optString("taxCode", ""), o.optString("buyerEmail", ""),
                o.optString("itemSummary", ""), o.optLong("subtotalVnd", 0L), o.optInt("vatPercent", 10),
                o.optLong("vatAmountVnd", 0L), o.optLong("totalVnd", 0L), o.optString("status", ""),
                o.optString("requestedByName", ""), o.optString("reviewedByName", ""),
                o.optString("rejectReason", ""), o.optString("invoiceNumber", ""), o.optString("pdfFileName", ""),
                o.optString("pdfFileId", ""), o.optString("pdfSha256", ""), o.optLong("pdfSizeBytes", 0L),
                o.optLong("requestedAt", 0L), o.optString("digitalSignature", ""), o.optString("signerKeyFingerprint", "")
        );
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

    // ================= SECURITY PUBLIC KEY, MULTICAST & HTTP HEAD =================

    public PublicKeyInfo fetchServerPublicKey() {
        try {
            HttpResponse<String> resp = http.send(req("/security/public-key", 5).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            if (resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"))) {
                return new PublicKeyInfo(
                        true,
                        json.optString("publicKey", ""),
                        json.optString("fingerprint", ""),
                        json.optString("algorithm", "RSA-2048"),
                        ""
                );
            }
            return new PublicKeyInfo(false, "", "", "", json.optString("error", "Không lấy được khóa công khai."));
        } catch (Exception ex) {
            return new PublicKeyInfo(false, "", "", "", "Lỗi kết nối: " + ex.getMessage());
        }
    }

    public ActionResponse sendMulticastAnnouncement(String channel, String priority, String title, String message) {
        try {
            JSONObject body = new JSONObject()
                    .put("channel", channel == null ? "ALL" : channel)
                    .put("priority", priority == null ? "INFO" : priority)
                    .put("title", title == null ? "" : title.trim())
                    .put("message", message == null ? "" : message.trim());
            HttpResponse<String> resp = http.send(req("/multicast/announce", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            return new ActionResponse(ok, ok ? "SENT" : "ERROR",
                    json.optString(ok ? "message" : "error", ok ? "Đã phát thông báo UDP Multicast." : "Không thể phát thông báo."), null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public List<UdpMulticastClient.MulticastAnnouncementItem> fetchMulticastAnnouncements() {
        List<UdpMulticastClient.MulticastAnnouncementItem> list = new ArrayList<>();
        try {
            HttpResponse<String> resp = http.send(req("/multicast/announcements", 5).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return list;
            JSONArray arr = parseJsonObj(resp.body()).optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    list.add(new UdpMulticastClient.MulticastAnnouncementItem(
                            o.optString("id", ""),
                            o.optString("channel", "ALL"),
                            o.optString("groupAddress", UdpMulticastClient.GROUP_ALL),
                            o.optInt("port", UdpMulticastClient.DEFAULT_MULTICAST_PORT),
                            o.optString("priority", "INFO"),
                            o.optString("title", ""),
                            o.optString("message", ""),
                            o.optString("senderName", ""),
                            o.optString("senderRole", ""),
                            o.optLong("timestamp", 0L)
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public FileHeadInfo headFileMetadata(String fileId, String cachedSha256) {
        if (fileId == null || fileId.isBlank()) {
            return new FileHeadInfo(400, false, "", "", 0L, "");
        }
        try {
            HttpRequest.Builder b = req("/files/" + enc(fileId), 5)
                    .method("HEAD", HttpRequest.BodyPublishers.noBody());
            if (cachedSha256 != null && !cachedSha256.isBlank()) {
                b.header("If-None-Match", "\"" + cachedSha256.trim().toLowerCase(Locale.ROOT) + "\"");
            }
            HttpResponse<Void> resp = http.send(b.build(), HttpResponse.BodyHandlers.discarding());
            int code = resp.statusCode();
            String sha = resp.headers().firstValue("X-File-Sha256").orElse("");
            if (sha.isBlank()) {
                sha = resp.headers().firstValue("ETag").orElse("").replace("\"", "");
            }
            String fileName = resp.headers().firstValue("X-File-Name").orElse("");
            String mimeType = resp.headers().firstValue("Content-Type").orElse("application/octet-stream");
            long len = resp.headers().firstValue("Content-Length").map(s -> {
                try { return Long.parseLong(s.trim()); } catch (Exception ignored) { return 0L; }
            }).orElse(0L);
            return new FileHeadInfo(code, code == 304, fileName, mimeType, len, sha);
        } catch (Exception ex) {
            return new FileHeadInfo(0, false, "", "", 0L, "");
        }
    }

    // ================= MODERATION REVIEWS & ML TOXIC ANALYSIS =================

    public record ModerationListResult(
            List<ModerationReviewDto> items,
            long pendingCount,
            String disclaimer
    ) {}

    public record ModerationAnalyzeResult(
            boolean success,
            boolean ruleBlocked,
            String ruleCode,
            List<String> matchedTerms,
            boolean mlAvailable,
            boolean mlToxic,
            String mlLabel,
            double mlToxicProbability,
            String mlReason,
            String disclaimer,
            String error
    ) {}

    public ModerationListResult fetchModerationReviews(String status) {
        List<ModerationReviewDto> list = new ArrayList<>();
        String defaultDisclaimer = "Kết quả dự đoán từ mô hình TF-IDF + LogisticRegression chỉ là xác suất — cần kiểm duyệt viên xác nhận.";
        try {
            String st = (status == null || status.isBlank()) ? "ALL" : status.trim().toUpperCase(Locale.ROOT);
            HttpResponse<String> resp = http.send(req("/moderation/reviews?status=" + enc(st) + "&limit=100", 6).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                return new ModerationListResult(list, 0L, defaultDisclaimer);
            }
            JSONObject root = parseJsonObj(resp.body());
            JSONArray arr = root.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    list.add(new ModerationReviewDto(
                            o.optString("id", ""),
                            o.optString("messageId", ""),
                            o.optString("conversationId", ""),
                            o.optString("senderId", ""),
                            o.optString("content", ""),
                            o.optString("predictedLabel", ""),
                            o.optDouble("confidence", 0.0),
                            o.optString("modelSource", ""),
                            o.optString("reviewStatus", "PENDING"),
                            o.optString("reviewedBy", ""),
                            o.optLong("createdAt", 0L)
                    ));
                }
            }
            return new ModerationListResult(list, root.optLong("pendingCount", 0L),
                    root.optString("disclaimer", defaultDisclaimer));
        } catch (Exception ex) {
            return new ModerationListResult(list, 0L, defaultDisclaimer);
        }
    }

    public ActionResponse decideModerationReview(String reviewId, String decision) {
        try {
            JSONObject body = new JSONObject().put("decision", decision == null ? "" : decision.trim());
            HttpResponse<String> resp = http.send(req("/moderation/reviews/" + enc(reviewId) + "/decision", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject json = parseJsonObj(resp.body());
            boolean ok = resp.statusCode() == 200 && "SUCCESS".equalsIgnoreCase(json.optString("status"));
            String msg = ok
                    ? ("CONFIRM".equalsIgnoreCase(decision) ? "Đã xác nhận vi phạm." : "Đã đánh dấu báo nhầm (bỏ qua).")
                    : json.optString("error", "Không thể cập nhật trạng thái duyệt.");
            return new ActionResponse(ok, ok ? "UPDATED" : "ERROR", msg, null);
        } catch (Exception ex) {
            return new ActionResponse(false, "ERROR", "Lỗi kết nối: " + ex.getMessage(), null);
        }
    }

    public ModerationAnalyzeResult analyzeModerationText(String text) {
        String defaultDisclaimer = "Kết quả dự đoán từ mô hình TF-IDF + LogisticRegression chỉ là xác suất — cần kiểm duyệt viên xác nhận.";
        try {
            JSONObject body = new JSONObject().put("text", text == null ? "" : text.trim());
            HttpResponse<String> resp = http.send(req("/moderation/analyze", 6)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject o = parseJsonObj(resp.body());
            if (resp.statusCode() != 200 || !"SUCCESS".equalsIgnoreCase(o.optString("status"))) {
                return new ModerationAnalyzeResult(false, false, "", List.of(), false, false,
                        "ERROR", 0.0, "", defaultDisclaimer, o.optString("error", "Không phân tích được."));
            }
            return new ModerationAnalyzeResult(
                    true,
                    o.optBoolean("ruleBlocked", false),
                    o.optString("ruleCode", "OK"),
                    parseStringList(o.optJSONArray("matchedTerms")),
                    o.optBoolean("mlAvailable", false),
                    o.optBoolean("mlToxic", false),
                    o.optString("mlLabel", "CLEAN"),
                    o.optDouble("mlToxicProbability", 0.0),
                    o.optString("mlReason", ""),
                    o.optString("disclaimer", defaultDisclaimer),
                    ""
            );
        } catch (Exception ex) {
            return new ModerationAnalyzeResult(false, false, "", List.of(), false, false,
                    "ERROR", 0.0, "", defaultDisclaimer, "Lỗi kết nối: " + ex.getMessage());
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
                    o.optString("contributorName", ""),
                    o.optString("sourceConversationId", ""),
                    o.optString("sourceMessageId", ""),
                    o.optString("messageSnippet", "")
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
