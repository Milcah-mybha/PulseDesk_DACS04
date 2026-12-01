package com.pulsedesk

import com.pulsedesk.model.ChatMessage
import com.pulsedesk.model.FileAttachment
import com.pulsedesk.model.MessageSenderType
import com.pulsedesk.network.extension.AdvisorySeverity
import com.pulsedesk.network.extension.ChatSafetyExtensionModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MainSyncAndPrivacyTest {

    @Test
    fun mergeConversationMessagesDeduplicatesOptimisticTwinWhilePreservingMetadata() {
        val optimisticLocal = ChatMessage(
            id = "msg_179000001_ab12",
            conversationId = "support_cust1_gmail_com",
            senderType = MessageSenderType.CUSTOMER,
            message = "Kiểm tra đơn hàng giúp em",
            timestamp = "09:15",
            fileAttachment = FileAttachment(
                fileId = "doc_1",
                fileName = "invoice.pdf",
                fileSize = "120 KB",
                isVerified = true,
                verificationHash = "abc123",
                localPath = "/home/user/invoice.pdf"
            ),
            senderName = "Khách Hàng A",
            senderAvatar = "avatar_preset_2"
        )
        val persistedRemote = ChatMessage(
            id = "6b0305fda3739b73d363f999",
            conversationId = "support_cust1_gmail_com",
            senderType = MessageSenderType.CUSTOMER,
            message = "Kiểm tra đơn hàng giúp em",
            timestamp = "09:15",
            fileAttachment = FileAttachment(
                fileId = "doc_1",
                fileName = "invoice.pdf",
                fileSize = "120 KB",
                isVerified = true,
                verificationHash = "abc123",
                localPath = null
            ),
            senderName = "Khách Hàng A",
            senderAvatar = ""
        )

        val merged = mergeConversationMessages(listOf(optimisticLocal), listOf(persistedRemote))
        assertEquals(1, merged.size)
        assertEquals("6b0305fda3739b73d363f999", merged.first().id)
        assertEquals("avatar_preset_2", merged.first().senderAvatar)
        assertEquals("/home/user/invoice.pdf", merged.first().fileAttachment?.localPath)
    }

    @Test
    fun isConversationAllowedForUserIsolatesCustomersAndPeers() {
        // Customer only sees own support_* room
        assertTrue(isConversationAllowedForUser("support_cust1_gmail_com", isCustomerRole = true, currentUserKey = "cust1_gmail_com"))
        assertFalse(isConversationAllowedForUser("support_other_gmail_com", isCustomerRole = true, currentUserKey = "cust1_gmail_com"))
        assertFalse(isConversationAllowedForUser("dm_cust1_gmail_com__staff_gmail_com", isCustomerRole = true, currentUserKey = "cust1_gmail_com"))
        assertFalse(isConversationAllowedForUser("grp_internal_ops", isCustomerRole = true, currentUserKey = "cust1_gmail_com"))

        // Staff sees all customer support_* rooms, own dm_* rooms, internal groups, but NOT other colleagues' dm_*
        assertTrue(isConversationAllowedForUser("support_other_gmail_com", isCustomerRole = false, currentUserKey = "staff_a"))
        assertTrue(isConversationAllowedForUser("dm_staff_a__staff_b", isCustomerRole = false, currentUserKey = "staff_a"))
        assertTrue(isConversationAllowedForUser("dm_admin_x__staff_a", isCustomerRole = false, currentUserKey = "staff_a"))
        assertTrue(isConversationAllowedForUser("grp_internal_ops", isCustomerRole = false, currentUserKey = "staff_a"))
        assertFalse(isConversationAllowedForUser("dm_staff_b__staff_c", isCustomerRole = false, currentUserKey = "staff_a"))
    }

    @Test
    fun chatSafetyExtensionBlocksStaffOffensiveTextWithoutFalsePositives() {
        val blockedSamples = listOf(
            "Khách hỏi nguuuu thế",
            "Đồ n.g.u không hiểu à",
            "địt mẹ mày",
            "Trả lời kiểu vcl"
        )
        blockedSamples.forEach { text ->
            val res = ChatSafetyExtensionModule.evaluateSync(text, isCustomerRole = false, isSupportChannel = true)
            assertTrue(res.shouldBlockSend, "Expected staff block for: $text")
            assertEquals(AdvisorySeverity.WARNING, res.severity)
            assertTrue(res.matchedKeywords.isNotEmpty())
        }

        val safeBusinessSamples = listOf(
            "Dạ em đặt đơn lại cho anh/chị ạ",
            "Em bị lộn mã vận đơn, xin lỗi anh/chị",
            "Chúc anh/chị ngủ ngon ạ",
            "Em xin phép CC sếp vào email đối soát nhé"
        )
        safeBusinessSamples.forEach { text ->
            val res = ChatSafetyExtensionModule.evaluateSync(text, isCustomerRole = false, isSupportChannel = true)
            assertFalse(res.shouldBlockSend, "Unexpected false positive for: $text -> ${res.matchedKeywords}")
            assertEquals(AdvisorySeverity.NONE, res.severity)
        }

        // Customer complaints are not blocked; OTP still raises CAUTION
        val complaint = ChatSafetyExtensionModule.evaluateSync("Shop làm ăn chậm quá như lừa đảo", isCustomerRole = true, isSupportChannel = true)
        assertFalse(complaint.shouldBlockSend)
        assertEquals(AdvisorySeverity.NONE, complaint.severity)

        val otpWarn = ChatSafetyExtensionModule.evaluateSync("Mã otp của em là 123456", isCustomerRole = true, isSupportChannel = true)
        assertFalse(otpWarn.shouldBlockSend)
        assertEquals(AdvisorySeverity.CAUTION, otpWarn.severity)
    }
}
