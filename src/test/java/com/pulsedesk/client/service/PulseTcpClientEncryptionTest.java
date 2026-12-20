package com.pulsedesk.client.service;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.EndpointSource;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.UserSession;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PulseTcpClientEncryptionTest {

    @Test
    void encryptsAndDecryptsAesGcmRoundTripAndRejectsTampering() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        String plain = "{\"message\":\"Xin chào PulseDesk Bảo Mật 2026!\"}";

        String ct1 = PulseTcpClient.encryptAesGcm(plain, key);
        String ct2 = PulseTcpClient.encryptAesGcm(plain, key);
        assertNotEquals(ct1, ct2, "Mỗi lần mã hóa AES-GCM phải dùng IV ngẫu nhiên khác nhau");
        assertEquals(plain, PulseTcpClient.decryptAesGcm(ct1, key));

        byte[] raw = Base64.getDecoder().decode(ct1);
        raw[raw.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);
        assertThrows(IllegalStateException.class, () -> PulseTcpClient.decryptAesGcm(tampered, key));
    }

    @Test
    void performsRsa2048HandshakeAndEncryptsTrafficBothWays() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair serverKeys = kpg.generateKeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(serverKeys.getPublic().getEncoded());

        String secretToken = "SUPER_SECRET_BEARER_TOKEN_999";
        String secretChatText = "Nội dung bảo mật tiếng Việt không lộ trên Wireshark";

        ServerEndpoint previous = ServerEndpointConfig.getCurrent();
        PulseTcpClient client = new PulseTcpClient();
        AtomicReference<String> rawAuthLine = new AtomicReference<>();
        AtomicReference<String> decryptedAuthLine = new AtomicReference<>();
        AtomicReference<String> rawChatLine = new AtomicReference<>();
        AtomicReference<String> decryptedChatLine = new AtomicReference<>();
        AtomicReference<ChatMessageItem> receivedChat = new AtomicReference<>();
        CountDownLatch authReceived = new CountDownLatch(1);
        CountDownLatch chatReceivedByServer = new CountDownLatch(1);
        CountDownLatch chatReceivedByClient = new CountDownLatch(1);

        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            ServerEndpointConfig.applyEndpoint("127.0.0.1", 8080, port, 8889, 8890, 1099, "Test", EndpointSource.MANUAL_UI, false);

            Thread serverThread = new Thread(() -> {
                try (Socket sock = ss.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(sock.getOutputStream(), true, StandardCharsets.UTF_8)) {

                    // 1. Send welcome SYSTEM packet containing serverRsaPublicKey
                    out.println(new JSONObject()
                            .put("type", "SYSTEM")
                            .put("serverRsaPublicKey", pubB64)
                            .toString());

                    // 2. Receive EXCHANGE_SESSION_KEY and decrypt AES-256 session key
                    JSONObject exchange = new JSONObject(in.readLine());
                    assertEquals("EXCHANGE_SESSION_KEY", exchange.optString("action"));
                    Cipher rsaDec = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    rsaDec.init(Cipher.DECRYPT_MODE, serverKeys.getPrivate());
                    byte[] aesKey = rsaDec.doFinal(Base64.getDecoder().decode(exchange.getString("encryptedAesKey")));
                    assertEquals(32, aesKey.length);

                    // 3. Send SESSION_KEY_ACK plaintext
                    out.println(new JSONObject()
                            .put("type", "SESSION_KEY_ACK")
                            .put("status", "ESTABLISHED")
                            .put("cipherSuite", "AES-256-GCM")
                            .toString());

                    // 4. Receive encrypted AUTH_TOKEN
                    String authWire = in.readLine();
                    rawAuthLine.set(authWire);
                    JSONObject authEnv = new JSONObject(authWire);
                    decryptedAuthLine.set(PulseTcpClient.decryptAesGcm(authEnv.getString("cipherText"), aesKey));
                    authReceived.countDown();

                    // 5. Send encrypted CHAT_MESSAGE to client
                    String inboundPlain = new JSONObject()
                            .put("type", "CHAT_MESSAGE")
                            .put("id", "m_srv_1")
                            .put("conversationId", "dm_a__b")
                            .put("senderId", "staff@pulsedesk.vn")
                            .put("senderName", "Nhân viên A")
                            .put("sender", "AGENT")
                            .put("message", "Chào bạn từ kênh mã hóa AES-256-GCM")
                            .toString();
                    out.println(new JSONObject()
                            .put("type", "SECURE_PAYLOAD")
                            .put("cipherText", PulseTcpClient.encryptAesGcm(inboundPlain, aesKey))
                            .toString());

                    // 6. Receive encrypted outbound CHAT_MESSAGE from client
                    String chatWire = in.readLine();
                    rawChatLine.set(chatWire);
                    JSONObject chatEnv = new JSONObject(chatWire);
                    decryptedChatLine.set(PulseTcpClient.decryptAesGcm(chatEnv.getString("cipherText"), aesKey));
                    chatReceivedByServer.countDown();
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
            }, "test-tcp-crypto-server");
            serverThread.setDaemon(true);
            serverThread.start();

            client.addListener(new PulseTcpClient.TcpListener() {
                @Override
                public void onChatMessage(ChatMessageItem msg) {
                    receivedChat.set(msg);
                    chatReceivedByClient.countDown();
                }
            });

            UserSession session = new UserSession("u1", "cust@gmail.com", "user_cust", "Khách", "CUSTOMER", "Khách hàng", secretToken, "OFF_DUTY", "CA_SANG");
            client.connect(session);

            assertTrue(authReceived.await(4, TimeUnit.SECONDS), "Server phải nhận được gói AUTH_TOKEN đã mã hóa");
            assertTrue(client.isEncrypted(), "PulseTcpClient phải báo isEncrypted() == true");
            assertFalse(rawAuthLine.get().contains(secretToken), "Bearer token tuyệt đối không được lộ dạng rõ trên TCP");
            assertTrue(decryptedAuthLine.get().contains(secretToken));

            assertTrue(chatReceivedByClient.await(4, TimeUnit.SECONDS), "Client phải giải mã được CHAT_MESSAGE từ Server");
            assertEquals("Chào bạn từ kênh mã hóa AES-256-GCM", receivedChat.get().content());

            assertTrue(client.sendChatMessage("m_cli_1", "dm_a__b", session, secretChatText, null));
            assertTrue(chatReceivedByServer.await(4, TimeUnit.SECONDS), "Server phải nhận được tin nhắn chat mã hóa từ Client");
            assertFalse(rawChatLine.get().contains(secretChatText), "Nội dung tin nhắn không được lộ dạng rõ trên TCP");
            assertTrue(decryptedChatLine.get().contains(secretChatText));
        } finally {
            client.disconnect();
            ServerEndpointConfig.applyEndpoint(
                    previous.host(), previous.httpPort(), previous.tcpPort(),
                    previous.udpPort(), previous.filePort(), previous.rmiPort(),
                    previous.serverName(), previous.source(), false
            );
        }
    }
}
