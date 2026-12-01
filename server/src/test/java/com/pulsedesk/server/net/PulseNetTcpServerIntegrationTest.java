package com.pulsedesk.server.net;

import com.pulsedesk.server.net.protocol.MessageType;
import com.pulsedesk.server.net.protocol.PulseMessage;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm thử tích hợp tự động toàn diện cho Máy chủ TCP PulseDesk:
 * - Giả lập Client TCP thực tế kết nối qua Socket.
 * - Kiểm tra Framing Type-Length-Value (TLV), chống dính/cắt gói.
 * - Kiểm tra Đăng ký, Đăng nhập, Chat 1-1, Tạo nhóm, Gia nhập nhóm, Chat nhóm và Lịch sử.
 * - Kiểm tra xử lý ngắt kết nối đột ngột mà không sập Server.
 */
@SpringBootTest
public class PulseNetTcpServerIntegrationTest {

    private static final String HOST = "127.0.0.1";
    private static final int PORT = 8887; // Cổng của PulseNetTcpServer

    @Test
    @DisplayName("Kiểm thử chu trình đầy đủ: Đăng ký -> Đăng nhập -> Chat 1-1 -> Tạo nhóm -> Chat nhóm -> Xem lịch sử")
    void testFullTcpCommunicationCycle() throws Exception {
        // 1. Tạo Client 1 (Alice)
        Socket socketAlice = new Socket(HOST, PORT);
        DataOutputStream outAlice = new DataOutputStream(socketAlice.getOutputStream());
        DataInputStream inAlice = new DataInputStream(socketAlice.getInputStream());

        // Đăng ký Alice
        String aliceEmail = "alice_" + System.currentTimeMillis() + "@pulsedesk.vn";
        JSONObject regAlice = new JSONObject()
                .put("email", aliceEmail)
                .put("password", "SecurePass123!")
                .put("fullName", "Alice Nguyen")
                .put("role", "STAFF");
        new PulseMessage(MessageType.REGISTER, regAlice.toString()).writeTo(outAlice);

        PulseMessage regRespAlice = PulseMessage.readFrom(inAlice);
        assertNotNull(regRespAlice);
        assertEquals(MessageType.ACK, regRespAlice.getType());
        JSONObject regJsonAlice = new JSONObject(regRespAlice.getPayload());
        assertEquals("SUCCESS", regJsonAlice.getString("status"));
        String aliceId = regJsonAlice.getString("userId");

        // Đăng nhập Alice
        JSONObject loginAlice = new JSONObject()
                .put("identifier", aliceEmail)
                .put("password", "SecurePass123!");
        new PulseMessage(MessageType.LOGIN, loginAlice.toString()).writeTo(outAlice);

        PulseMessage loginRespAlice = PulseMessage.readFrom(inAlice);
        assertNotNull(loginRespAlice);
        assertEquals(MessageType.ACK, loginRespAlice.getType());

        // 2. Tạo Client 2 (Bob)
        Socket socketBob = new Socket(HOST, PORT);
        DataOutputStream outBob = new DataOutputStream(socketBob.getOutputStream());
        DataInputStream inBob = new DataInputStream(socketBob.getInputStream());

        // Đăng ký Bob
        String bobEmail = "bob_" + System.currentTimeMillis() + "@pulsedesk.vn";
        JSONObject regBob = new JSONObject()
                .put("email", bobEmail)
                .put("password", "BobPass12345!")
                .put("fullName", "Bob Tran")
                .put("role", "STAFF");
        new PulseMessage(MessageType.REGISTER, regBob.toString()).writeTo(outBob);
        PulseMessage regRespBob = PulseMessage.readFrom(inBob);
        assertEquals(MessageType.ACK, regRespBob.getType());
        String bobId = new JSONObject(regRespBob.getPayload()).getString("userId");

        // Đăng nhập Bob -> Server phát broadcast USER_ONLINE tới Alice
        JSONObject loginBob = new JSONObject()
                .put("identifier", bobEmail)
                .put("password", "BobPass12345!");
        new PulseMessage(MessageType.LOGIN, loginBob.toString()).writeTo(outBob);
        PulseMessage loginRespBob = PulseMessage.readFrom(inBob);
        assertEquals(MessageType.ACK, loginRespBob.getType());

        // Alice nhận thông báo Bob Online
        PulseMessage aliceReceiveBobOnline = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.ACK, aliceReceiveBobOnline.getType());
        assertTrue(new JSONObject(aliceReceiveBobOnline.getPayload()).getString("event").equals("USER_ONLINE"));

        // 3. Alice kiểm tra Online List
        new PulseMessage(MessageType.ONLINE_LIST, "{}").writeTo(outAlice);
        PulseMessage onlineResp = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.ONLINE_LIST, onlineResp.getType());
        JSONArray onlineUsers = new JSONObject(onlineResp.getPayload()).getJSONArray("onlineUsers");
        assertTrue(onlineUsers.toList().contains(aliceId));
        assertTrue(onlineUsers.toList().contains(bobId));

        // 4. Alice gửi tin nhắn cá nhân 1-1 cho Bob
        String privateContent = "Chào Bob! Bạn đã cấu hình xong cổng Webhook TCP chưa?";
        JSONObject privMsg = new JSONObject()
                .put("recipientId", bobId)
                .put("content", privateContent);
        new PulseMessage(MessageType.PRIVATE_MSG, privMsg.toString()).writeTo(outAlice);

        // Alice nhận ACK gửi thành công
        PulseMessage ackAlice = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.ACK, ackAlice.getType());

        // Bob nhận được tin nhắn 1-1 từ Alice
        PulseMessage bobReceivedMsg = PulseMessage.readFrom(inBob);
        assertEquals(MessageType.PRIVATE_MSG, bobReceivedMsg.getType());
        JSONObject bobMsgJson = new JSONObject(bobReceivedMsg.getPayload());
        assertEquals(aliceId, bobMsgJson.getString("senderId"));
        assertEquals(privateContent, bobMsgJson.getString("content"));

        // 5. Alice tạo nhóm chat "Phòng Kỹ thuật SME"
        JSONObject createGroupPayload = new JSONObject().put("groupName", "Phòng Kỹ thuật SME");
        new PulseMessage(MessageType.CREATE_GROUP, createGroupPayload.toString()).writeTo(outAlice);

        PulseMessage createGroupResp = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.ACK, createGroupResp.getType());
        JSONObject groupJson = new JSONObject(createGroupResp.getPayload());
        String groupId = groupJson.getString("groupId");
        String groupCode = groupJson.getString("groupCode");
        assertNotNull(groupCode);

        // 6. Bob tham gia nhóm bằng mã nhóm (groupCode)
        JSONObject joinPayload = new JSONObject().put("groupCode", groupCode);
        new PulseMessage(MessageType.JOIN_GROUP, joinPayload.toString()).writeTo(outBob);

        PulseMessage joinResp = PulseMessage.readFrom(inBob);
        assertEquals(MessageType.ACK, joinResp.getType());
        assertEquals("JOINED", new JSONObject(joinResp.getPayload()).getString("status"));

        // Alice nhận thông báo hệ thống Bob đã vào nhóm
        PulseMessage aliceGroupNotify = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.GROUP_MSG, aliceGroupNotify.getType());
        assertTrue(new JSONObject(aliceGroupNotify.getPayload()).getString("content").contains("Bob Tran"));

        // 7. Bob gửi tin nhắn nhóm
        String groupMsgText = "Xin chào cả nhóm! Tôi đã gia nhập thành công!";
        JSONObject sendGroupPayload = new JSONObject()
                .put("groupId", groupId)
                .put("content", groupMsgText);
        new PulseMessage(MessageType.GROUP_MSG, sendGroupPayload.toString()).writeTo(outBob);

        // Bob nhận ACK
        PulseMessage bobGroupAck = PulseMessage.readFrom(inBob);
        assertEquals(MessageType.ACK, bobGroupAck.getType());

        // Alice nhận tin nhắn nhóm từ Bob
        PulseMessage aliceReceivedGroupMsg = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.GROUP_MSG, aliceReceivedGroupMsg.getType());
        JSONObject gMsgFromBob = new JSONObject(aliceReceivedGroupMsg.getPayload());
        assertEquals(bobId, gMsgFromBob.getString("senderId"));
        assertEquals(groupMsgText, gMsgFromBob.getString("content"));

        // 8. Alice truy vấn lịch sử tin nhắn của nhóm
        JSONObject histReq = new JSONObject()
                .put("conversationId", groupId)
                .put("limit", 10);
        new PulseMessage(MessageType.HISTORY_REQ, histReq.toString()).writeTo(outAlice);

        PulseMessage histResp = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.HISTORY_RESP, histResp.getType());
        JSONArray historyArr = new JSONObject(histResp.getPayload()).getJSONArray("messages");
        assertTrue(historyArr.length() >= 1, "Phải có ít nhất 1 tin nhắn trong lịch sử nhóm");

        // 9. Ngắt kết nối Bob đột ngột (Mô phỏng đứt cáp / Crash)
        socketBob.close();

        // Alice nhận thông báo Bob đã Offline
        PulseMessage bobOfflineMsg = PulseMessage.readFrom(inAlice);
        assertEquals(MessageType.ACK, bobOfflineMsg.getType());
        JSONObject offlineJson = new JSONObject(bobOfflineMsg.getPayload());
        assertEquals("USER_OFFLINE", offlineJson.getString("event"));
        assertEquals(bobId, offlineJson.getString("userId"));

        // Dọn dẹp Alice
        socketAlice.close();

        System.out.println("🎉 TOÀN BỘ CHU TRÌNH GIAO THỨC TCP ĐA LUỒNG PULSEDESK ĐÃ VƯỢT QUA KIỂM THỬ THÀNH CÔNG RỰC RỠ!");
    }
}
