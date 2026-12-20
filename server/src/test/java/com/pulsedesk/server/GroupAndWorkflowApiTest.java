package com.pulsedesk.server;

import com.pulsedesk.server.ai.SecureAiRagEngine;
import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.controller.PulseDeskApiController;
import com.pulsedesk.server.model.ConversationDocument;
import com.pulsedesk.server.model.SenderType;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.repository.InvoiceRequestRepository;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.repository.MessageRepository;
import com.pulsedesk.server.repository.UserRepository;
import com.pulsedesk.server.service.DatabaseService;
import com.pulsedesk.server.service.InvoiceWorkflowService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.socket.PulseTcpSocketServer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GroupAndWorkflowApiTest {

    @TempDir
    Path tempDir;

    private SqliteDatabaseManager db;
    private ConversationRepository convRepo;
    private DatabaseService dbService;
    private InvoiceWorkflowService invoiceService;
    private SecureAiRagEngine ragEngine;
    private PulseTcpSocketServer tcpSocketServer;
    private PulseDeskApiController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        db = new SqliteDatabaseManager(tempDir.resolve("workflow_test.db").toString());
        UserRepository userRepo = new UserRepository(db);
        convRepo = new ConversationRepository(db);
        MessageRepository msgRepo = new MessageRepository(db);
        KnowledgeBaseRepository kbRepo = new KnowledgeBaseRepository(db);
        InvoiceRequestRepository invRepo = new InvoiceRequestRepository(db);
        dbService = new DatabaseService(db, userRepo, convRepo, msgRepo, kbRepo, new BCryptPasswordEncoder(10));
        invoiceService = new InvoiceWorkflowService();
        invoiceService.setInvoiceRequestRepository(invRepo);
        tcpSocketServer = mock(PulseTcpSocketServer.class);
        ragEngine = mock(SecureAiRagEngine.class);

        controller = new PulseDeskApiController(
                dbService,
                convRepo,
                msgRepo,
                kbRepo,
                ragEngine,
                new SupportShiftAndLockService(),
                tcpSocketServer
        );
        controller.setInvoiceWorkflowService(invoiceService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void bootstrapStatusAndRolelessLoginWorkCorrectly() throws Exception {
        // Hệ thống đã hủy phân quyền: bootstrap-status luôn trả hasAdmin=true, allowAdminBootstrap=false
        MvcResult beforeRes = mockMvc.perform(get("/api/auth/bootstrap-status"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(beforeRes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasAdmin").value(true))
                .andExpect(jsonPath("$.allowAdminBootstrap").value(false));

        // Đăng ký tài khoản với role bất kỳ -> luôn được đồng bộ về USER
        UserDocument admin = dbService.registerUserAsync("Admin One", "quantri@pulsedesk.vn", "admin_1", "123456", UserRole.ADMIN).get();
        assertNotNull(admin.getId());
        assertEquals(UserRole.USER, admin.getRole());

        MvcResult afterRes = mockMvc.perform(get("/api/auth/bootstrap-status"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(afterRes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasAdmin").value(true))
                .andExpect(jsonPath("$.allowAdminBootstrap").value(false));

        // Đăng nhập không truyền expectedRole -> trả về vai trò thật
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"quantri@pulsedesk.vn\",\"password\":\"123456\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(loginRes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.role").value("USER"));
    }

    @Test
    void createsAndJoinsPersistentGroupsWithSqliteAndMemberVisibility() throws Exception {
        String staff1Token = controller.getApiSessionManager()
                .issueSession("s1", "staff1@pulsedesk.vn", "staff_1", "Nhân viên 1", UserRole.STAFF)
                .token();
        String staff2Token = controller.getApiSessionManager()
                .issueSession("s2", "staff2@pulsedesk.vn", "staff_2", "Nhân viên 2", UserRole.STAFF)
                .token();
        String custToken = controller.getApiSessionManager()
                .issueSession("c1", "cust@gmail.com", "user_c1", "Khách", UserRole.CUSTOMER)
                .token();

        // Người dùng thường (CUSTOMER) CŨNG tạo được nhóm như Zalo
        MvcResult custCreated = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nhóm bạn bè\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andReturn();
        String custGroupId = new JSONObject(custCreated.getResponse().getContentAsString())
                .getJSONObject("group").getString("id");

        // Staff 2 chưa tham gia nhóm của custToken -> không được xem tin nhắn nhóm (403)
        MvcResult unjoinedRead = mockMvc.perform(get("/api/conversations/" + custGroupId + "/messages")
                        .header("Authorization", "Bearer " + staff2Token))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(unjoinedRead))
                .andExpect(status().isForbidden());

        // Staff 1 tạo nhóm -> lưu SQLite conversations & conversation_members
        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + staff1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nhóm trực tối\",\"topic\":\"Xử lý đơn gấp\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.group.group").value(true))
                .andExpect(jsonPath("$.group.customerName").value("Nhóm trực tối"))
                .andReturn();

        JSONObject groupJson = new JSONObject(created.getResponse().getContentAsString()).getJSONObject("group");
        String groupId = groupJson.getString("id");
        String groupCode = groupJson.getString("groupCode");
        assertTrue(groupCode.matches("\\d{6}"), "groupCode must be 6 digits: " + groupCode);
        assertTrue(convRepo.findByGroupCode(groupCode).isPresent());
        verify(tcpSocketServer, times(1)).broadcastGroupCreatedOrUpdated(any(ConversationDocument.class), eq("Nhân viên 1"));

        // Staff 2 chưa tham gia -> không thấy nhóm riêng trong GET /api/conversations
        MvcResult listBeforeJoin = mockMvc.perform(get("/api/conversations")
                        .header("Authorization", "Bearer " + staff2Token))
                .andExpect(request().asyncStarted())
                .andReturn();
        String beforeJson = mockMvc.perform(asyncDispatch(listBeforeJoin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertFalse(beforeJson.contains(groupId));

        // Nhập mã phòng sai -> 404 GROUP_NOT_FOUND
        mockMvc.perform(post("/api/groups/join")
                        .header("Authorization", "Bearer " + staff2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groupCode\":\"000000\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));

        // Staff 2 join bằng mã phòng đúng -> 200 OK và thấy nhóm trong danh sách
        mockMvc.perform(post("/api/groups/join")
                        .header("Authorization", "Bearer " + staff2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groupCode\":\"" + groupCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyMember").value(false))
                .andExpect(jsonPath("$.group.customerName").value("Nhóm trực tối"));

        var reloadedGroup = convRepo.findById(groupId).orElseThrow();
        assertTrue(reloadedGroup.getMemberIds().contains("staff2@pulsedesk.vn"));

        MvcResult listAfterJoin = mockMvc.perform(get("/api/conversations")
                        .header("Authorization", "Bearer " + staff2Token))
                .andExpect(request().asyncStarted())
                .andReturn();
        String afterJson = mockMvc.perform(asyncDispatch(listAfterJoin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(afterJson.contains(groupId));
    }

    @Test
    void customerInvoicesEndpointIsIsolatedAndReadResetsUnreadCount() throws Exception {
        String custAToken = controller.getApiSessionManager()
                .issueSession("ca", "an@gmail.com", "user_an_gmail", "An Gmail", UserRole.CUSTOMER)
                .token();
        String custBToken = controller.getApiSessionManager()
                .issueSession("cb", "an@company.vn", "user_an_co", "An Company", UserRole.CUSTOMER)
                .token();

        String convA = "support_an_gmail_com";
        String convB = "support_an_company_vn";

        invoiceService.createRequest(convA, "#DHA", "An Gmail", "0101111111", "an@gmail.com", "Laptop A", 10_000_000L, 10, "s1", "Staff");
        invoiceService.createRequest(convB, "#DHB", "An Company", "0202222222", "an@company.vn", "Laptop B", 20_000_000L, 8, "s1", "Staff");

        // Chưa đăng nhập -> 401
        mockMvc.perform(get("/api/invoices/my"))
                .andExpect(status().isUnauthorized());

        // Customer A chỉ thấy hóa đơn #DHA, không thấy #DHB
        String bodyA = mockMvc.perform(get("/api/invoices/my")
                        .header("Authorization", "Bearer " + custAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andReturn().getResponse().getContentAsString();
        JSONArray itemsA = new JSONObject(bodyA).getJSONArray("items");
        assertEquals("#DHA", itemsA.getJSONObject(0).getString("orderCode"));

        // Customer B chỉ thấy hóa đơn #DHB
        String bodyB = mockMvc.perform(get("/api/invoices/my")
                        .header("Authorization", "Bearer " + custBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andReturn().getResponse().getContentAsString();
        JSONArray itemsB = new JSONObject(bodyB).getJSONArray("items");
        assertEquals("#DHB", itemsB.getJSONObject(0).getString("orderCode"));

        // Test mark read resets unread_count và chặn cross-customer
        dbService.saveIncomingMessageAsync("m_a1", convA, "an@gmail.com", "An Gmail", SenderType.CUSTOMER, "Xin chào", null).get();
        assertEquals(1, convRepo.findById(convA).orElseThrow().getUnreadCount());

        mockMvc.perform(post("/api/conversations/" + convA + "/read")
                        .header("Authorization", "Bearer " + custBToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/conversations/" + convA + "/read")
                        .header("Authorization", "Bearer " + custAToken))
                .andExpect(status().isOk());
        assertEquals(0, convRepo.findById(convA).orElseThrow().getUnreadCount());
    }

    @Test
    void anyTwoCustomersCanDmAndSearchEachOtherWhileThirdPartyIsBlocked() throws Exception {
        dbService.registerUserAsync("An Gmail", "an.dm@gmail.com", null, "an_dm", "123456", UserRole.CUSTOMER).get();
        dbService.registerUserAsync("Mai Gmail", "mai.dm@gmail.com", null, "mai_dm", "123456", UserRole.CUSTOMER).get();
        dbService.registerUserAsync("Third User", "third.dm@gmail.com", null, "third_dm", "123456", UserRole.CUSTOMER).get();

        String tokenA = controller.getApiSessionManager()
                .issueSession("ca", "an.dm@gmail.com", "user_an_dm", "An Gmail", UserRole.CUSTOMER).token();
        String tokenB = controller.getApiSessionManager()
                .issueSession("cb", "mai.dm@gmail.com", "user_mai_dm", "Mai Gmail", UserRole.CUSTOMER).token();
        String tokenC = controller.getApiSessionManager()
                .issueSession("cc", "third.dm@gmail.com", "user_third_dm", "Third User", UserRole.CUSTOMER).token();

        // A searches B by @username
        MvcResult searchAsync = mockMvc.perform(get("/api/users?q=@mai_dm")
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(request().asyncStarted())
                .andReturn();
        String searchBody = mockMvc.perform(asyncDispatch(searchAsync))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(searchBody.contains("mai_dm"));

        String dmId = "dm_an_dm_gmail_com__mai_dm_gmail_com";

        // A sends DM to B -> 200 OK
        MvcResult sendAsync = mockMvc.perform(post("/api/conversations/" + dmId + "/messages")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"content\":\"Chào Mai!\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(sendAsync))
                .andExpect(status().isOk());

        // B reads DM -> 200 OK
        MvcResult readB = mockMvc.perform(get("/api/conversations/" + dmId + "/messages")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(request().asyncStarted())
                .andReturn();
        String dmMsgs = mockMvc.perform(asyncDispatch(readB))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(dmMsgs.contains("Chào Mai!"));

        // C (third party) tries to read DM -> 403 FORBIDDEN
        MvcResult readC = mockMvc.perform(get("/api/conversations/" + dmId + "/messages")
                        .header("Authorization", "Bearer " + tokenC))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(readC))
                .andExpect(status().isForbidden());
    }

    @Test
    void groupMemberCanAddAnotherUserByUsernameAndNonMemberIsBlocked() throws Exception {
        dbService.registerUserAsync("An Owner", "owner.g@gmail.com", null, "an_owner", "123456", UserRole.CUSTOMER).get();
        dbService.registerUserAsync("Mai Add", "mai.add@gmail.com", null, "mai_add", "123456", UserRole.CUSTOMER).get();
        dbService.registerUserAsync("Outsider", "out.g@gmail.com", null, "out_g", "123456", UserRole.CUSTOMER).get();

        String ownerToken = controller.getApiSessionManager()
                .issueSession("o1", "owner.g@gmail.com", "user_o1", "An Owner", UserRole.CUSTOMER).token();
        String maiToken = controller.getApiSessionManager()
                .issueSession("m1", "mai.add@gmail.com", "user_m1", "Mai Add", UserRole.CUSTOMER).token();
        String outToken = controller.getApiSessionManager()
                .issueSession("x1", "out.g@gmail.com", "user_x1", "Outsider", UserRole.CUSTOMER).token();

        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nhóm thêm TV\",\"topic\":\"Test\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupId = new JSONObject(created.getResponse().getContentAsString())
                .getJSONObject("group").getString("id");

        // Non-member cannot add people -> 403
        mockMvc.perform(post("/api/groups/" + groupId + "/members")
                        .header("Authorization", "Bearer " + outToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberIds\":[\"@mai_add\"]}"))
                .andExpect(status().isForbidden());

        // Owner adds @mai_add -> 200 OK, addedCount = 1, persisted and broadcast
        mockMvc.perform(post("/api/groups/" + groupId + "/members")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberIds\":[\"@mai_add\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.addedCount").value(1));

        assertTrue(convRepo.findById(groupId).orElseThrow().getMemberIds().contains("mai.add@gmail.com"));
        verify(tcpSocketServer, times(2)).broadcastGroupCreatedOrUpdated(any(ConversationDocument.class), eq("An Owner"));

        // Re-adding same user -> 200 OK, addedCount = 0 (no duplicate)
        mockMvc.perform(post("/api/groups/" + groupId + "/members")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberIds\":[\"@mai_add\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.addedCount").value(0));

        // Newly added member sees group in GET /api/conversations and can read messages (200 OK)
        MvcResult maiList = mockMvc.perform(get("/api/conversations")
                        .header("Authorization", "Bearer " + maiToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        String maiListBody = mockMvc.perform(asyncDispatch(maiList))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(maiListBody.contains(groupId));

        MvcResult maiRead = mockMvc.perform(get("/api/conversations/" + groupId + "/messages")
                        .header("Authorization", "Bearer " + maiToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(maiRead))
                .andExpect(status().isOk());
    }

    @Test
    void updatesUserProfileAndChangesPasswordSecurely() throws Exception {
        UserDocument u1 = dbService.registerUserAsync("Người Một", "u1.prof@gmail.com", null, "user_one", "oldpass", UserRole.CUSTOMER).get();
        UserDocument u2 = dbService.registerUserAsync("Người Hai", "u2.prof@gmail.com", null, "user_two", "pass22", UserRole.CUSTOMER).get();

        String tok1 = controller.getApiSessionManager().issueSession(u1).token();

        // Unauthenticated -> 401
        MvcResult unauthProfile = mockMvc.perform(put("/api/users/me/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Anon\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(unauthProfile))
                .andExpect(status().isUnauthorized());

        // Duplicate username -> 400
        MvcResult dupUser = mockMvc.perform(put("/api/users/me/profile")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"fullName\":\"Người Một Mới\",\"username\":\"user_two\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(dupUser))
                .andExpect(status().isBadRequest());

        // Valid profile update -> 200 and session fullName updated
        MvcResult okProfile = mockMvc.perform(put("/api/users/me/profile")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"fullName\":\"Người Một Đã Đổi\",\"username\":\"user_one_new\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(okProfile))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.fullName").value("Người Một Đã Đổi"))
                .andExpect(jsonPath("$.username").value("user_one_new"));
        assertEquals("Người Một Đã Đổi",
                controller.getApiSessionManager().resolveToken(tok1).orElseThrow().fullName());

        // Wrong current password -> 400
        MvcResult wrongPwd = mockMvc.perform(post("/api/users/me/password")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"wrong\",\"newPassword\":\"newpass\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(wrongPwd))
                .andExpect(status().isBadRequest());

        // Too short new password -> 400
        MvcResult shortPwd = mockMvc.perform(post("/api/users/me/password")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"oldpass\",\"newPassword\":\"12\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(shortPwd))
                .andExpect(status().isBadRequest());

        // Valid password change -> 200
        MvcResult okPwd = mockMvc.perform(post("/api/users/me/password")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"oldpass\",\"newPassword\":\"newpass123\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(okPwd))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        // Old password fails, new password succeeds
        MvcResult loginOld = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"user_one_new\",\"password\":\"oldpass\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(loginOld))
                .andExpect(status().isUnauthorized());

        MvcResult loginNew = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"user_one_new\",\"password\":\"newpass123\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(loginNew))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        assertNotNull(u2.getId());
    }

    @Test
    void renamesGroupClearsMessagesLeavesAndDeletesEmptyGroup() throws Exception {
        UserDocument a = dbService.registerUserAsync("Alice", "alice.g@gmail.com", null, "alice_g", "123456", UserRole.CUSTOMER).get();
        UserDocument b = dbService.registerUserAsync("Bob", "bob.g@gmail.com", null, "bob_g", "123456", UserRole.CUSTOMER).get();
        UserDocument out = dbService.registerUserAsync("Eve", "eve.g@gmail.com", null, "eve_g", "123456", UserRole.CUSTOMER).get();

        String tokA = controller.getApiSessionManager().issueSession(a).token();
        String tokB = controller.getApiSessionManager().issueSession(b).token();
        String tokOut = controller.getApiSessionManager().issueSession(out).token();

        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tokA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"name\":\"Nhóm ban đầu\",\"topic\":\"Chung\",\"memberIds\":[\"bob.g@gmail.com\"]}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupId = new JSONObject(created.getResponse().getContentAsString())
                .getJSONObject("group").getString("id");

        // Non-member blocked from rename, clear, and leave -> 403
        mockMvc.perform(put("/api/groups/" + groupId)
                        .header("Authorization", "Bearer " + tokOut)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Hacked\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/conversations/" + groupId + "/messages")
                        .header("Authorization", "Bearer " + tokOut))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/groups/" + groupId + "/leave")
                        .header("Authorization", "Bearer " + tokOut))
                .andExpect(status().isForbidden());

        // Rename & update topic -> 200
        mockMvc.perform(put("/api/groups/" + groupId)
                        .header("Authorization", "Bearer " + tokA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"name\":\"Nhóm đã đổi tên\",\"topic\":\"Kế hoạch Q1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.group.customerName").value("Nhóm đã đổi tên"))
                .andExpect(jsonPath("$.group.issueType").value("Kế hoạch Q1"));

        // Save message and clear -> 200 and empty history
        dbService.saveIncomingMessageAsync("m_clr_1", groupId, a.getEmail(), a.getFullName(), SenderType.CUSTOMER, "Tin nhắn cần xóa", null).get();
        mockMvc.perform(delete("/api/conversations/" + groupId + "/messages")
                        .header("Authorization", "Bearer " + tokA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
        assertTrue(dbService.getConversationMessagesAsync(groupId).get().isEmpty());
        assertEquals("", convRepo.findById(groupId).orElseThrow().getLastMessageSnippet());

        // Bob leaves -> deletedGroup = false, Bob removed
        mockMvc.perform(post("/api/groups/" + groupId + "/leave")
                        .header("Authorization", "Bearer " + tokB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedGroup").value(false));
        assertFalse(convRepo.findById(groupId).orElseThrow().getMemberIds().contains("bob.g@gmail.com"));

        // Alice (last member) leaves -> deletedGroup = true and group deleted from SQLite
        mockMvc.perform(post("/api/groups/" + groupId + "/leave")
                        .header("Authorization", "Bearer " + tokA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedGroup").value(true));
        assertTrue(convRepo.findById(groupId).isEmpty());
    }

    @Test
    void groupNicknamesPersistInSqliteAndEnforceMembership() throws Exception {
        UserDocument lead = dbService.registerUserAsync("Minh Quân", "lead.n@pulsedesk.vn", "lead_n", "quan_lead", "123456", UserRole.ADMIN).get();
        UserDocument dev = dbService.registerUserAsync("Quốc Hùng", "dev.n@pulsedesk.vn", "dev_n", "hung_dev", "123456", UserRole.STAFF).get();
        UserDocument outsider = dbService.registerUserAsync("Người ngoài", "out.n@gmail.com", null, "out_n", "123456", UserRole.CUSTOMER).get();

        String tokLead = controller.getApiSessionManager().issueSession(lead).token();
        String tokDev = controller.getApiSessionManager().issueSession(dev).token();
        String tokOut = controller.getApiSessionManager().issueSession(outsider).token();

        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tokLead)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"name\":\"Team IT\",\"topic\":\"Kỹ thuật\",\"memberIds\":[\"@hung_dev\"]}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupId = new JSONObject(created.getResponse().getContentAsString())
                .getJSONObject("group").getString("id");
        reset(tcpSocketServer);

        // Non-member blocked -> 403
        mockMvc.perform(put("/api/groups/" + groupId + "/nicknames")
                        .header("Authorization", "Bearer " + tokOut)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"memberId\":\"@hung_dev\",\"nickname\":\"Hacker\"}"))
                .andExpect(status().isForbidden());

        // Single update via @username -> 200
        mockMvc.perform(put("/api/groups/" + groupId + "/nicknames")
                        .header("Authorization", "Bearer " + tokDev)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"memberId\":\"@hung_dev\",\"nickname\":\"Hùng • Backend\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        // Batch update mixing @username and email -> 200
        mockMvc.perform(put("/api/groups/" + groupId + "/nicknames")
                        .header("Authorization", "Bearer " + tokLead)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"nicknames\":{\"@quan_lead\":\"Quân • Tech Lead\",\"dev.n@pulsedesk.vn\":\"Hùng • Senior Backend\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        var reloaded = convRepo.findById(groupId).orElseThrow();
        String leadKey = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(lead.getEmail());
        String devKey = com.pulsedesk.server.security.ApiSessionManager.normalizeAccountKey(dev.getEmail());
        assertEquals("Quân • Tech Lead", reloaded.getMemberNicknames().get(leadKey));
        assertEquals("Hùng • Senior Backend", reloaded.getMemberNicknames().get(devKey));
        verify(tcpSocketServer, times(2)).broadcastGroupCreatedOrUpdated(any(ConversationDocument.class), anyString());

        // Clear single nickname -> removed from map
        mockMvc.perform(put("/api/groups/" + groupId + "/nicknames")
                        .header("Authorization", "Bearer " + tokLead)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"memberId\":\"@hung_dev\",\"nickname\":\"\"}"))
                .andExpect(status().isOk());
        var afterClear = convRepo.findById(groupId).orElseThrow();
        assertFalse(afterClear.getMemberNicknames().containsKey(devKey));
        assertEquals("Quân • Tech Lead", afterClear.getMemberNicknames().get(leadKey));
    }

    @Test
    void messageReplyForwardEditPinRecallDeleteFlow() throws Exception {
        UserDocument u1 = dbService.registerUserAsync("Minh", "m1.msg@pulsedesk.vn", null, "m1_msg", "123456", UserRole.CUSTOMER).get();
        UserDocument u2 = dbService.registerUserAsync("Lan", "m2.msg@pulsedesk.vn", null, "m2_msg", "123456", UserRole.CUSTOMER).get();
        UserDocument outsider = dbService.registerUserAsync("Eve", "eve.msg@pulsedesk.vn", null, "eve_msg", "123456", UserRole.CUSTOMER).get();

        String tok1 = controller.getApiSessionManager().issueSession(u1).token();
        String tok2 = controller.getApiSessionManager().issueSession(u2).token();
        String tokOut = controller.getApiSessionManager().issueSession(outsider).token();

        MvcResult g1 = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"name\":\"Nhóm A\",\"memberIds\":[\"@m2_msg\"]}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupA = new JSONObject(g1.getResponse().getContentAsString()).getJSONObject("group").getString("id");

        MvcResult g2 = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"name\":\"Nhóm B\",\"memberIds\":[\"@m2_msg\"]}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupB = new JSONObject(g2.getResponse().getContentAsString()).getJSONObject("group").getString("id");

        // 1. Send original message
        MvcResult sent1 = mockMvc.perform(post("/api/conversations/" + groupA + "/messages")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"id\":\"orig_1\",\"content\":\"Chốt deploy bản 2.1 lúc 22h nhé\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(sent1)).andExpect(status().isOk());

        // 2. Reply auto-resolves original sender & snippet
        MvcResult sentReply = mockMvc.perform(post("/api/conversations/" + groupA + "/messages")
                        .header("Authorization", "Bearer " + tok2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"id\":\"rep_1\",\"content\":\"Ok đã nhận lịch\",\"replyToMessageId\":\"orig_1\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        String replyJson = mockMvc.perform(asyncDispatch(sentReply))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(replyJson.contains("orig_1"));
        assertTrue(replyJson.contains("Chốt deploy bản 2.1"));

        // 3. Forward to Group B with note
        MvcResult fwdRes = mockMvc.perform(post("/api/conversations/" + groupA + "/messages/orig_1/forward")
                        .header("Authorization", "Bearer " + tok2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"targetConversationIds\":[\"" + groupB + "\"],\"note\":\"Thông báo lại:\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.forwardedCount").value(1))
                .andReturn();
        JSONObject fwdMsg = new JSONObject(fwdRes.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .getJSONArray("messages").getJSONObject(0);
        assertTrue(fwdMsg.getBoolean("forwarded"));
        assertTrue(fwdMsg.getString("content").contains("Thông báo lại:"));

        // 4. Edit message (other user blocked 403, sender succeeds 200)
        mockMvc.perform(put("/api/conversations/" + groupA + "/messages/orig_1")
                        .header("Authorization", "Bearer " + tok2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"content\":\"Sửa trái phép\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/conversations/" + groupA + "/messages/orig_1")
                        .header("Authorization", "Bearer " + tok1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"content\":\"Chốt deploy bản 2.2 lúc 23h nhé\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message.edited").value(true))
                .andExpect(jsonPath("$.message.content").value("Chốt deploy bản 2.2 lúc 23h nhé"));

        // 5. Pin & unpin
        mockMvc.perform(post("/api/conversations/" + groupA + "/messages/orig_1/pin")
                        .header("Authorization", "Bearer " + tok2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pinned\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pinned").value(true));
        assertEquals("orig_1", convRepo.findById(groupA).orElseThrow().getPinnedMessageId());

        // 6. Group OWNER recalls MEMBER's reply (rep_1) -> allowed; outsider blocked -> 403
        mockMvc.perform(post("/api/conversations/" + groupA + "/messages/rep_1/recall")
                        .header("Authorization", "Bearer " + tokOut))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/conversations/" + groupA + "/messages/rep_1/recall")
                        .header("Authorization", "Bearer " + tok1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message.recalled").value(true));

        // 7. Delete message by OWNER succeeds; member cannot delete owner's message
        mockMvc.perform(delete("/api/conversations/" + groupA + "/messages/orig_1")
                        .header("Authorization", "Bearer " + tok2))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/conversations/" + groupA + "/messages/orig_1")
                        .header("Authorization", "Bearer " + tok1))
                .andExpect(status().isOk());
        assertNull(convRepo.findById(groupA).orElseThrow().getPinnedMessageId());
    }

    @Test
    void groupAdminRolesMuteSettingsTransferAndDisbandFlow() throws Exception {
        UserDocument owner = dbService.registerUserAsync("Owner", "ow.a@pulsedesk.vn", null, "ow_a", "123456", UserRole.CUSTOMER).get();
        UserDocument admin = dbService.registerUserAsync("Admin", "ad.a@pulsedesk.vn", null, "ad_a", "123456", UserRole.CUSTOMER).get();
        UserDocument member = dbService.registerUserAsync("Member", "mb.a@pulsedesk.vn", null, "mb_a", "123456", UserRole.CUSTOMER).get();
        UserDocument extra = dbService.registerUserAsync("Extra", "ex.a@pulsedesk.vn", null, "ex_a", "123456", UserRole.CUSTOMER).get();

        String tokOwner = controller.getApiSessionManager().issueSession(owner).token();
        String tokAdmin = controller.getApiSessionManager().issueSession(admin).token();
        String tokMember = controller.getApiSessionManager().issueSession(member).token();

        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tokOwner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"name\":\"Nhóm Quản trị\",\"memberIds\":[\"@ad_a\",\"@mb_a\"]}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupId = new JSONObject(created.getResponse().getContentAsString()).getJSONObject("group").getString("id");

        // Promote @ad_a -> ADMIN (MEMBER blocked 403)
        mockMvc.perform(put("/api/groups/" + groupId + "/members/role")
                        .header("Authorization", "Bearer " + tokMember)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberId\":\"@ad_a\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/groups/" + groupId + "/members/role")
                        .header("Authorization", "Bearer " + tokOwner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberId\":\"@ad_a\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk());

        // Mute @mb_a -> 403 MEMBER_MUTED when sending
        mockMvc.perform(put("/api/groups/" + groupId + "/members/mute")
                        .header("Authorization", "Bearer " + tokAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberId\":\"@mb_a\",\"muted\":true}"))
                .andExpect(status().isOk());
        MvcResult mutedSend = mockMvc.perform(post("/api/conversations/" + groupId + "/messages")
                        .header("Authorization", "Bearer " + tokMember)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"content\":\"Test bị cấm chat\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(mutedSend))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_MUTED"));

        // Unmute and test onlyAdminsCanSend / Edit / Add
        mockMvc.perform(put("/api/groups/" + groupId + "/members/mute")
                        .header("Authorization", "Bearer " + tokAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberId\":\"@mb_a\",\"muted\":false}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/groups/" + groupId + "/settings")
                        .header("Authorization", "Bearer " + tokAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"onlyAdminsCanSend\":true,\"onlyAdminsCanEditInfo\":true,\"onlyAdminsCanAddMembers\":true}"))
                .andExpect(status().isOk());
        MvcResult adminsOnlySend = mockMvc.perform(post("/api/conversations/" + groupId + "/messages")
                        .header("Authorization", "Bearer " + tokMember)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Blocked by group setting\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(adminsOnlySend))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("GROUP_ADMINS_ONLY"));
        mockMvc.perform(put("/api/groups/" + groupId)
                        .header("Authorization", "Bearer " + tokMember)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Denied\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/groups/" + groupId + "/members")
                        .header("Authorization", "Bearer " + tokMember)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberIds\":[\"" + extra.getEmail() + "\"]}"))
                .andExpect(status().isForbidden());

        // ADMIN cannot kick OWNER (403) but can kick MEMBER (200)
        mockMvc.perform(post("/api/groups/" + groupId + "/members/remove")
                        .header("Authorization", "Bearer " + tokAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberId\":\"@ow_a\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/groups/" + groupId + "/members/remove")
                        .header("Authorization", "Bearer " + tokAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"memberId\":\"@mb_a\"}"))
                .andExpect(status().isOk());
        assertEquals(2, convRepo.findById(groupId).orElseThrow().getMemberIds().size());

        // Transfer OWNER -> @ad_a
        mockMvc.perform(post("/api/groups/" + groupId + "/transfer-owner")
                        .header("Authorization", "Bearer " + tokOwner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetMemberId\":\"@ad_a\"}"))
                .andExpect(status().isOk());

        // Old owner (now ADMIN) cannot disband -> 403; new OWNER can disband -> 200
        mockMvc.perform(delete("/api/groups/" + groupId)
                        .header("Authorization", "Bearer " + tokOwner))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/groups/" + groupId)
                        .header("Authorization", "Bearer " + tokAdmin))
                .andExpect(status().isOk());
        assertTrue(convRepo.findById(groupId).isEmpty());
    }

    @Test
    void inChatAssistantRequiresAuthAndConversationAccessAndReturnsMemoryGroundedAnswer() throws Exception {
        dbService.registerUserAsync("Lead AI", "lead.ai@pulsedesk.vn", "st_lead_ai", "lead_ai", "123456", UserRole.STAFF).get();
        dbService.registerUserAsync("Outsider AI", "out.ai@gmail.com", null, "out_ai", "123456", UserRole.CUSTOMER).get();
        String tokLead = controller.getApiSessionManager()
                .issueSession("la", "lead.ai@pulsedesk.vn", "st_lead_ai", "Lead AI", UserRole.STAFF).token();
        String tokOut = controller.getApiSessionManager()
                .issueSession("oa", "out.ai@gmail.com", "cust_oa", "Outsider AI", UserRole.CUSTOMER).token();

        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tokLead)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nhóm AI\",\"topic\":\"Test\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupId = new JSONObject(created.getResponse().getContentAsString())
                .getJSONObject("group").getString("id");

        // 401 không có token
        MvcResult noAuth = mockMvc.perform(post("/api/ai/chat-assist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"prompt\":\"Tóm tắt\"}"))
                .andReturn();
        if (noAuth.getRequest().isAsyncStarted()) {
            mockMvc.perform(asyncDispatch(noAuth)).andExpect(status().isUnauthorized());
        } else {
            assertEquals(401, noAuth.getResponse().getStatus());
        }

        // 403 người ngoài nhóm
        MvcResult forbiddenRes = mockMvc.perform(post("/api/ai/chat-assist")
                        .header("Authorization", "Bearer " + tokOut)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + groupId + "\",\"prompt\":\"Tóm tắt\"}"))
                .andReturn();
        if (forbiddenRes.getRequest().isAsyncStarted()) {
            mockMvc.perform(asyncDispatch(forbiddenRes)).andExpect(status().isForbidden());
        } else {
            assertEquals(403, forbiddenRes.getResponse().getStatus());
        }

        // 200 cho thành viên nhóm kèm trích dẫn Trí nhớ AI
        var citation = new SecureAiRagEngine.Citation(
                "Quy trình đổi trả 15 ngày", "Trí nhớ AI • CSKH", "pulsedesk://org-memory/m1",
                0.91, "INHERITED_MEMORY", "Lead AI (CSKH)", "m1"
        );
        var assistResp = new SecureAiRagEngine.RagResponse(
                "Tóm tắt: Áp dụng đổi mới 15 ngày theo Trí nhớ AI.",
                java.util.List.of(citation), false, null, "sha", "sig",
                0.91, "AUTO_ANSWERED", false, "", "qlog1", 1
        );
        when(ragEngine.processInChatAssistantQuery(anyString(), anyString(), anyList(), eq("STAFF"), anyString(), anyList()))
                .thenReturn(assistResp);

        MvcResult okAssist = mockMvc.perform(post("/api/ai/chat-assist")
                        .header("Authorization", "Bearer " + tokLead)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"conversationId\":\"" + groupId + "\",\"conversationTitle\":\"Nhóm AI\",\"prompt\":\"Tóm tắt đoạn chat\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(okAssist))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.answer").value("Tóm tắt: Áp dụng đổi mới 15 ngày theo Trí nhớ AI."))
                .andExpect(jsonPath("$.inheritedSourceCount").value(1));

        // /api/ai/copilot-suggest trả thêm mảng suggestions tương thích ngược
        when(ragEngine.processSecureRagQuery(anyString(), eq("STAFF"), anyString(), anyList(), eq("COPILOT")))
                .thenReturn(assistResp);
        MvcResult okCopilot = mockMvc.perform(post("/api/ai/copilot-suggest")
                        .header("Authorization", "Bearer " + tokLead)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content("{\"conversationId\":\"" + groupId + "\",\"customerMessage\":\"Đổi trả thế nào?\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        assertEquals("Trí nhớ AI • Lead AI (CSKH)",
                new JSONObject(mockMvc.perform(asyncDispatch(okCopilot))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("SUCCESS"))
                        .andExpect(jsonPath("$.suggestions[0].text").value("Tóm tắt: Áp dụng đổi mới 15 ngày theo Trí nhớ AI."))
                        .andExpect(jsonPath("$.suggestions[0].sourceLabel").value("Trí nhớ AI • Lead AI (CSKH)"))
                        .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                        .getJSONArray("suggestions").getJSONObject(0).getString("sourceLabel"));
    }

    @Test
    void mentioningAiInGroupTriggersSharedAiAssistantReply() throws Exception {
        dbService.registerUserAsync("Minh PM", "minh.pm@pulsedesk.vn", "st_minh", "minh_pm", "123456", UserRole.STAFF).get();
        String tokMinh = controller.getApiSessionManager()
                .issueSession("mp", "minh.pm@pulsedesk.vn", "st_minh", "Minh PM", UserRole.STAFF).token();

        MvcResult created = mockMvc.perform(post("/api/groups")
                        .header("Authorization", "Bearer " + tokMinh)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nhóm @AI Chung\",\"topic\":\"Phối hợp\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String groupId = new JSONObject(created.getResponse().getContentAsString())
                .getJSONObject("group").getString("id");

        PulseTcpSocketServer realTcp = spy(new PulseTcpSocketServer(
                dbService,
                mock(com.pulsedesk.server.security.NonceChallengeManager.class),
                ragEngine,
                mock(com.pulsedesk.server.security.RsaKeyManager.class),
                mock(com.pulsedesk.server.security.SecuritySessionManager.class),
                mock(com.pulsedesk.server.security.RateLimiterFilter.class),
                new SupportShiftAndLockService()
        ));
        realTcp.setConversationRepository(convRepo);

        var aiReply = new SecureAiRagEngine.RagResponse(
                "Tóm tắt cho cả nhóm: đã thống nhất lịch họp 14h hôm nay.",
                java.util.List.of(), false, null, "sha", "sig",
                0.85, "AUTO_ANSWERED", false, "", "q_shared", 0
        );
        when(ragEngine.processInChatAssistantQuery(contains("tóm tắt giúp nhóm"), eq("Nhóm @AI Chung"), anyList(), eq("STAFF"), anyString(), anyList()))
                .thenReturn(aiReply);

        var userMsg = dbService.saveIncomingMessageAsync(
                "u_ai_1", groupId, "minh.pm@pulsedesk.vn", "Minh PM",
                SenderType.STAFF, "@AI tóm tắt giúp nhóm", null
        ).get();

        assertTrue(PulseTcpSocketServer.containsAiMention("@AI tóm tắt giúp nhóm"));
        assertFalse(PulseTcpSocketServer.containsAiMention("mail@aicom.vn"));
        assertEquals("tóm tắt giúp nhóm", PulseTcpSocketServer.extractAiMentionPrompt("@AI tóm tắt giúp nhóm"));

        realTcp.triggerSharedAiMentionIfNeeded(groupId, userMsg);

        // Chờ CompletableFuture nền lưu tin nhắn AI_ASSISTANT vào SQLite
        boolean found = false;
        for (int i = 0; i < 30; i++) {
            var msgs = dbService.getConversationMessagesAsync(groupId).get();
            found = msgs.stream().anyMatch(m ->
                    m.getSenderType() == SenderType.AI_ASSISTANT
                            && "Trợ lý AI".equals(m.getSenderName())
                            && m.getContent().contains("đã thống nhất lịch họp 14h hôm nay"));
            if (found) break;
            Thread.sleep(100);
        }
        assertTrue(found, "Phải lưu tin nhắn AI_ASSISTANT công khai vào SQLite khi có @AI trong nhóm");
        verify(realTcp, timeout(2000).atLeastOnce()).broadcastChatMessageFromHttp(argThat(m ->
                m != null && m.getSenderType() == SenderType.AI_ASSISTANT && "Trợ lý AI".equals(m.getSenderName())));
    }
}
