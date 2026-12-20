package com.pulsedesk.client.service;

import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.SupportLockDto;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PulseTcpClientDispatchTest {

    @Test
    void dispatchesBlockedEventsAndPreservesSpamMetadataOnGroupSync() {
        PulseTcpClient client = new PulseTcpClient();

        AtomicReference<String[]> spamBlocked = new AtomicReference<>();
        AtomicReference<String[]> modBlocked = new AtomicReference<>();
        AtomicReference<String[]> lockBlocked = new AtomicReference<>();
        AtomicReference<String[]> secErr = new AtomicReference<>();
        AtomicReference<Object[]> spamUpdated = new AtomicReference<>();
        AtomicReference<ConversationItem> syncedGroup = new AtomicReference<>();

        client.addListener(new PulseTcpClient.TcpListener() {
            @Override
            public void onSpamBlocked(String conversationId, String messageId, String message) {
                spamBlocked.set(new String[]{conversationId, messageId, message});
            }

            @Override
            public void onModerationBlocked(String conversationId, String messageId, String message, String politeSuggestion) {
                modBlocked.set(new String[]{conversationId, messageId, message, politeSuggestion});
            }

            @Override
            public void onLockViolation(String conversationId, String messageId, String message, SupportLockDto lock) {
                lockBlocked.set(new String[]{conversationId, messageId, message});
            }

            @Override
            public void onSecurityError(String conversationId, String messageId, String message) {
                secErr.set(new String[]{conversationId, messageId, message});
            }

            @Override
            public void onSpamStatusUpdated(String conversationId, boolean spam, String reason, int score) {
                spamUpdated.set(new Object[]{conversationId, spam, reason, score});
            }

            @Override
            public void onGroupSynced(ConversationItem group) {
                syncedGroup.set(group);
            }
        });

        client.handleLine(new JSONObject()
                .put("type", "SPAM_BLOCKED")
                .put("conversationId", "grp_1")
                .put("messageId", "msg_spam_3")
                .put("message", "Bị chặn spam")
                .toString());
        assertArrayEquals(new String[]{"grp_1", "msg_spam_3", "Bị chặn spam"}, spamBlocked.get());

        client.handleLine(new JSONObject()
                .put("type", "RATE_LIMIT_EXCEEDED")
                .put("conversationId", "grp_1")
                .put("messageId", "msg_rl_1")
                .put("error", "Quá ngưỡng lưu lượng")
                .toString());
        assertArrayEquals(new String[]{"grp_1", "msg_rl_1", "Quá ngưỡng lưu lượng"}, spamBlocked.get());

        client.handleLine(new JSONObject()
                .put("type", "MESSAGE_MODERATION_BLOCKED")
                .put("conversationId", "grp_2")
                .put("messageId", "msg_mod_1")
                .put("message", "Từ ngữ chưa chuẩn")
                .put("politeSuggestion", "Gợi ý lịch sự")
                .toString());
        assertArrayEquals(new String[]{"grp_2", "msg_mod_1", "Từ ngữ chưa chuẩn", "Gợi ý lịch sự"}, modBlocked.get());

        client.handleLine(new JSONObject()
                .put("type", "CONVERSATION_LOCKED_BY_OTHER")
                .put("conversationId", "support_1")
                .put("messageId", "msg_lock_1")
                .put("message", "Đang có người khác giữ")
                .toString());
        assertArrayEquals(new String[]{"support_1", "msg_lock_1", "Đang có người khác giữ"}, lockBlocked.get());

        client.handleLine(new JSONObject()
                .put("type", "SECURITY_ERROR")
                .put("conversationId", "grp_3")
                .put("messageId", "msg_sec_1")
                .put("error", "Bạn đang bị tạm cấm gửi")
                .toString());
        assertArrayEquals(new String[]{"grp_3", "msg_sec_1", "Bạn đang bị tạm cấm gửi"}, secErr.get());

        client.handleLine(new JSONObject()
                .put("type", "SPAM_STATUS_UPDATE")
                .put("conversationId", "grp_1")
                .put("spam", true)
                .put("reason", "Lặp nội dung 3 lần")
                .put("spamScore", 80)
                .toString());
        assertArrayEquals(new Object[]{"grp_1", true, "Lặp nội dung 3 lần", 80}, spamUpdated.get());

        client.handleLine(new JSONObject()
                .put("type", "GROUP_SYNC")
                .put("id", "grp_1")
                .put("customerName", "Nhóm IT")
                .put("topic", "Trao đổi")
                .put("groupCode", "123456")
                .put("members", new JSONArray().put("admin_minh@pulsedesk.vn"))
                .put("spam", true)
                .put("spamReason", "Lặp nội dung 3 lần")
                .put("spamScore", 80)
                .toString());
        assertNotNull(syncedGroup.get());
        assertTrue(syncedGroup.get().spam());
        assertEquals("Lặp nội dung 3 lần", syncedGroup.get().spamReason());
        assertEquals(80, syncedGroup.get().spamScore());
    }
}
