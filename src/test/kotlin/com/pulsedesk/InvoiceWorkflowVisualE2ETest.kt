package com.pulsedesk

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.pulsedesk.data.MockData
import com.pulsedesk.model.*
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.server.model.UserRole
import com.pulsedesk.server.security.ApiSessionManager
import com.pulsedesk.server.service.InvoiceWorkflowService
import com.pulsedesk.ui.screens.*
import com.pulsedesk.ui.theme.PulseDeskTheme
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InvoiceWorkflowVisualE2ETest {

    private fun renderToPng(file: File, width: Int = 1120, height: Int = 720, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1.25f)) {
            PulseDeskTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFFEFF6FF))
                        .padding(18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    content()
                }
            }
        }
        try {
            val image = scene.render(nanoTime = 1_000_000L)
            val pngData = image.encodeToData(EncodedImageFormat.PNG) ?: error("PNG encode failed")
            file.parentFile?.mkdirs()
            file.writeBytes(pngData.bytes)
        } finally {
            scene.close()
        }
    }

    @Test
    fun captureFullInvoiceWorkflowScreenshotsWhenRequested() {
        if (System.getenv("CAPTURE_INVOICE_SCREENSHOTS") != "true") return

        val outDir = File("/home/my/.gemini/antigravity/brain/86946399-6016-4917-8924-3e2dc2dc16d5")
        val service = InvoiceWorkflowService()
        val sessionManager = ApiSessionManager()
        val staffSession = sessionManager.issueSession("s1", "buihamy2006@gmail.com", "staff_my", "Milcah Bui", UserRole.STAFF)
        val adminSession = sessionManager.issueSession("a1", "leobui12@gmail.com", "admin_leo", "Leo Bui", UserRole.ADMIN)

        val convId = "support_buihaianh12_gmail_com"
        val customerMsgText = "Dạ shop xuất giúp em hóa đơn VAT 8% bản mềm cho đơn #DH2026, Công ty TNHH Công nghệ VKU, MST 0101234567, email ketoan@vku.vn, 2 Laptop Pro tổng 30 triệu ạ"

        val baseConv = Conversation(
            id = convId,
            customerName = "Bui Hai Anh",
            avatarInitials = "BA",
            avatarColorIndex = 2,
            topic = "Khách hàng · Hỗ trợ CSKH",
            lastMessage = customerMsgText,
            timestamp = "20:15",
            isOnline = true,
            customerEmail = "buihaianh12@gmail.com"
        )

        val msg1 = ChatMessage(
            id = "m1",
            conversationId = convId,
            senderType = MessageSenderType.CUSTOMER,
            message = customerMsgText,
            timestamp = "20:15",
            senderName = "Bui Hai Anh"
        )

        val staffLock = ConversationLockStateDto(
            conversationId = convId,
            state = TicketLockState.ASSIGNED,
            assignedUserId = "buihamy2006@gmail.com",
            assignedInternalName = "Milcah Bui",
            assignedRole = "STAFF",
            assignedShiftCode = "CA_TOI"
        )

        // BƯỚC 1: Khách hàng gửi yêu cầu xuất hóa đơn bản mềm trong khung chat CSKH
        renderToPng(File(outDir, "invoice_step1_customer_request.png")) {
            ChatDetailPane(
                conversation = baseConv.copy(customerName = "Hỗ trợ khách hàng"),
                messages = listOf(msg1),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Bui Hai Anh",
                isCustomerRole = true,
                isAdminRole = false,
                currentUserId = "buihaianh12@gmail.com",
                onSendMessage = { _, _ -> }
            )
        }

        // BƯỚC 2: Nhân viên CSKH (STAFF) mở hội thoại — thấy nút "🧾 Yêu cầu HĐ"
        renderToPng(File(outDir, "invoice_step2_staff_chat_button.png")) {
            ChatDetailPane(
                conversation = baseConv,
                messages = listOf(msg1),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Milcah Bui",
                isCustomerRole = false,
                isAdminRole = false,
                currentUserId = "buihamy2006@gmail.com",
                lockState = staffLock,
                currentShiftStatus = ShiftStatus.ON_DUTY,
                onSendMessage = { _, _ -> }
            )
        }

        // BƯỚC 3: AI tự động bóc tách dữ liệu thật từ tin nhắn khách hàng trên form của Nhân viên (STAFF)
        val draft = service.extractDraftFromChat(customerMsgText, baseConv.customerName, baseConv.customerEmail)
        assertEquals("#DH2026", draft.orderCode)
        assertEquals("0101234567", draft.taxCode)
        assertEquals(30_000_000L, draft.subtotalVnd)
        assertEquals(8, draft.vatPercent)

        val draftDto = PulseAuthApiClient.InvoiceDraftDto(
            orderCode = draft.orderCode,
            buyerName = draft.buyerName,
            taxCode = draft.taxCode,
            buyerEmail = draft.buyerEmail,
            itemSummary = draft.itemSummary,
            subtotalVnd = draft.subtotalVnd,
            vatPercent = draft.vatPercent,
            totalVnd = draft.totalVnd,
            aiNote = draft.aiNote
        )

        renderToPng(File(outDir, "invoice_step3_staff_ai_extract.png"), width = 920, height = 760) {
            InvoiceWorkflowCardContent(
                conversation = baseConv,
                messages = listOf(msg1),
                isAdminRole = false,
                onDismiss = {},
                onFeedbackMessage = {},
                initialTab = 1,
                initialDraft = draftDto,
                skipRemoteLoad = true
            )
        }

        // BƯỚC 4: Nhân viên tạo yêu cầu PENDING_ADMIN (và xác minh RBAC: Staff KHÔNG có quyền ADMIN)
        val pendingRec = service.createRequest(
            convId, draft.orderCode, draft.buyerName, draft.taxCode,
            draft.buyerEmail, draft.itemSummary, draft.subtotalVnd, draft.vatPercent,
            staffSession.preferredSenderId(), staffSession.preferredDisplayName()
        )
        assertEquals(InvoiceWorkflowService.STATUS_PENDING_ADMIN, pendingRec.status)
        assertFalse(staffSession.role == UserRole.ADMIN)

        val pendingDto = PulseAuthApiClient.InvoiceRequestDto(
            id = pendingRec.id,
            conversationId = pendingRec.conversationId,
            orderCode = pendingRec.orderCode,
            buyerName = pendingRec.buyerName,
            taxCode = pendingRec.taxCode,
            buyerEmail = pendingRec.buyerEmail,
            itemSummary = pendingRec.itemSummary,
            subtotalVnd = pendingRec.subtotalVnd,
            vatPercent = pendingRec.vatPercent,
            vatAmountVnd = pendingRec.vatAmountVnd,
            totalVnd = pendingRec.totalVnd,
            status = pendingRec.status,
            requestedByName = pendingRec.requestedByName,
            reviewedByName = "",
            rejectReason = "",
            invoiceNumber = "",
            pdfFileName = ""
        )

        renderToPng(File(outDir, "invoice_step4_staff_pending_sent.png"), width = 920, height = 660) {
            InvoiceWorkflowCardContent(
                conversation = baseConv,
                messages = listOf(msg1),
                isAdminRole = false,
                onDismiss = {},
                onFeedbackMessage = {},
                initialTab = 0,
                initialRequests = listOf(pendingDto),
                initialStatusNotice = "✅ Đã tạo yêu cầu xuất hóa đơn bản mềm và chuyển Quản trị viên (ADMIN) phê duyệt.",
                skipRemoteLoad = true
            )
        }

        // BƯỚC 5: Quản trị viên (ADMIN) mở tab Chờ duyệt — thấy nút "✅ Duyệt & Xuất PDF vào Chat" và "❌ Từ chối"
        renderToPng(File(outDir, "invoice_step5_admin_approval.png"), width = 920, height = 660) {
            InvoiceWorkflowCardContent(
                conversation = baseConv,
                messages = listOf(msg1),
                isAdminRole = true,
                onDismiss = {},
                onFeedbackMessage = {},
                initialTab = 0,
                initialRequests = listOf(pendingDto),
                skipRemoteLoad = true
            )
        }

        // BƯỚC 6: Admin phê duyệt -> Backend sinh tệp PDF thật + SHA-256 và gửi thẳng vào chat Khách hàng
        assertTrue(adminSession.role == UserRole.ADMIN)
        val invoiceNo = service.nextInvoiceNumber()
        val pdfBytes = service.generateInvoicePdfBytes(pendingRec, invoiceNo, adminSession.preferredDisplayName())
        val sha256 = InvoiceWorkflowService.computeSha256Hex(pdfBytes)
        val pdfFileName = "HoaDon_DH2026.pdf"
        val pdfOutFile = File(outDir, "scratch/$pdfFileName")
        pdfOutFile.parentFile?.mkdirs()
        pdfOutFile.writeBytes(pdfBytes)
        assertTrue(pdfBytes.size > 400 && String(pdfBytes.copyOf(8)).startsWith("%PDF-1.4"))

        val issuedRec = service.markIssued(
            pendingRec, adminSession.preferredDisplayName(), invoiceNo,
            "inv_pdf_demo", pdfFileName, sha256, pdfBytes.size.toLong()
        )
        assertEquals(InvoiceWorkflowService.STATUS_ISSUED, issuedRec.status)

        val msg2Pdf = ChatMessage(
            id = "m2_pdf",
            conversationId = convId,
            senderType = MessageSenderType.AGENT,
            message = "🧾 [Hóa đơn điện tử bản mềm $invoiceNo] Đã được Quản trị viên (${adminSession.preferredDisplayName()}) phê duyệt & xuất cho đơn #DH2026 · Tổng thanh toán: 32.400.000 VNĐ (VAT 8%).",
            timestamp = "20:16",
            senderName = "Hỗ trợ khách hàng",
            fileAttachment = FileAttachment(
                fileId = "inv_pdf_demo",
                fileName = pdfFileName,
                fileSize = "${pdfBytes.size} B",
                fileSizeBytes = pdfBytes.size.toLong(),
                isVerified = true,
                verificationHash = "#sha256_${sha256.take(10)}",
                localPath = pdfOutFile.absolutePath
            )
        )

        val msg2Caption = ChatMessage(
            id = "m2_txt",
            conversationId = convId,
            senderType = MessageSenderType.AGENT,
            message = "🧾 [Hóa đơn điện tử bản mềm $invoiceNo] Đã được Quản trị viên (${adminSession.preferredDisplayName()}) phê duyệt & xuất cho đơn #DH2026 · Tổng thanh toán: 32.400.000 VNĐ (VAT 8%).",
            timestamp = "20:16",
            senderName = "Hỗ trợ khách hàng"
        )

        renderToPng(File(outDir, "invoice_step6_customer_received_pdf.png")) {
            ChatDetailPane(
                conversation = baseConv.copy(customerName = "Hỗ trợ khách hàng"),
                messages = listOf(msg1, msg2Caption, msg2Pdf),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Bui Hai Anh",
                isCustomerRole = true,
                isAdminRole = false,
                currentUserId = "buihaianh12@gmail.com",
                onSendMessage = { _, _ -> }
            )
        }
    }

    @Test
    fun captureChapter3ScreenshotsWhenRequested() {
        if (System.getenv("CAPTURE_CH3_SCREENSHOTS") != "true") return

        val outDir = File("/home/my/.gemini/antigravity/brain/86946399-6016-4917-8924-3e2dc2dc16d5")
        val service = InvoiceWorkflowService()
        val convId = "support_buihaianh12_gmail_com"
        val customerMsgText = "Dạ shop xuất giúp em hóa đơn VAT 8% bản mềm cho đơn #DH2026, Công ty TNHH Công nghệ VKU, MST 0101234567, email ketoan@vku.vn, 2 Laptop Pro tổng 30 triệu ạ"

        val baseConv = Conversation(
            id = convId,
            customerName = "Bui Hai Anh",
            avatarInitials = "BA",
            avatarColorIndex = 2,
            topic = "Khách hàng · Hỗ trợ CSKH",
            lastMessage = customerMsgText,
            timestamp = "20:15",
            isOnline = true,
            customerEmail = "buihaianh12@gmail.com"
        )
        val msg1 = ChatMessage(
            id = "ch3_m1",
            conversationId = convId,
            senderType = MessageSenderType.CUSTOMER,
            message = customerMsgText,
            timestamp = "20:15",
            senderName = "Bui Hai Anh"
        )
        val msg2 = ChatMessage(
            id = "ch3_m2",
            conversationId = convId,
            senderType = MessageSenderType.AGENT,
            message = "Dạ chào anh/chị, em đã tiếp nhận thông tin đơn #DH2026 và chuyển yêu cầu xuất hóa đơn bản mềm lên Quản trị viên phê duyệt ạ.",
            timestamp = "20:16",
            senderName = "Milcah Bui"
        )
        val staffLock = ConversationLockStateDto(
            conversationId = convId,
            state = TicketLockState.ASSIGNED,
            assignedUserId = "buihamy2006@gmail.com",
            assignedInternalName = "Milcah Bui",
            assignedRole = "STAFF",
            assignedShiftCode = "CA_TOI"
        )
        val adminLock = ConversationLockStateDto(
            conversationId = convId,
            state = TicketLockState.ASSIGNED,
            assignedUserId = "leobui12@gmail.com",
            assignedInternalName = "Leo Bui",
            assignedRole = "ADMIN",
            assignedShiftCode = "CA_SANG"
        )

        // 1. Đăng nhập & Đăng ký (bản sạch mới nhất — đã xóa thanh kỹ thuật Backend Server 8080/8888)
        renderToPng(File(outDir, "ch3_01_auth_login.png"), width = 1040, height = 760) {
            AuthScreen(
                onLoginSuccess = { _, _ -> },
                initialTab = AuthTab.LOG_IN,
                initialRole = com.pulsedesk.ui.screens.UserRole.CUSTOMER
            )
        }
        renderToPng(File(outDir, "ch3_02_auth_register.png"), width = 1040, height = 780) {
            AuthScreen(
                onLoginSuccess = { _, _ -> },
                initialTab = AuthTab.REGISTER,
                initialRole = com.pulsedesk.ui.screens.UserRole.CUSTOMER
            )
        }

        // 2. Trợ lý AI (Khách hàng & Quản trị)
        renderToPng(File(outDir, "ch3_03_customer_ai.png"), width = 1120, height = 740) {
            AiAssistantScreen(userRole = "Customer", userId = "buihaianh12@gmail.com")
        }

        // 3. Kênh Hỗ trợ CSKH của Khách hàng
        renderToPng(File(outDir, "ch3_04_customer_chat.png"), width = 1120, height = 720) {
            ChatDetailPane(
                conversation = baseConv.copy(customerName = "Hỗ trợ khách hàng"),
                messages = listOf(msg1, msg2),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Bui Hai Anh",
                isCustomerRole = true,
                isAdminRole = false,
                currentUserId = "buihaianh12@gmail.com",
                onSendMessage = { _, _ -> }
            )
        }

        // 4. Tra cứu Chính sách công khai của Khách hàng
        val publicPolicies = MockData.knowledgeBase.filter { !it.category.contains("Nội bộ", ignoreCase = true) }
        renderToPng(File(outDir, "ch3_05_customer_policies.png"), width = 1120, height = 740) {
            KnowledgeBaseScreen(
                articles = publicPolicies,
                searchQuery = "",
                onArticleClick = {},
                canCreateArticle = false,
                canApplyToChat = false
            )
        }

        // 5. Giao diện Nhân viên CSKH (đã căn giữa các nút Nhả khóa / Chuyển giao / Hoàn tất / Yêu cầu HĐ / Spam)
        renderToPng(File(outDir, "ch3_06_staff_support_chat.png"), width = 1160, height = 720) {
            ChatDetailPane(
                conversation = baseConv,
                messages = listOf(msg1, msg2),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Milcah Bui",
                isCustomerRole = false,
                isAdminRole = false,
                currentUserId = "buihamy2006@gmail.com",
                lockState = staffLock,
                currentShiftStatus = ShiftStatus.ON_DUTY,
                onToggleSpamConversation = {},
                onSendMessage = { _, _ -> }
            )
        }

        // 6. Giao diện Hội thoại trong Mục Spam (banner đỏ + nút Không phải Spam)
        val spamConv = baseConv.copy(
            customerName = "Tài khoản Quảng cáo",
            avatarInitials = "QC",
            isSpam = true,
            spamReason = "Nội dung quảng cáo / rác (tai xiu)"
        )
        renderToPng(File(outDir, "ch3_07_staff_spam_banner.png"), width = 1160, height = 720) {
            ChatDetailPane(
                conversation = spamConv,
                messages = listOf(
                    ChatMessage(
                        id = "sp1",
                        conversationId = convId,
                        senderType = MessageSenderType.SYSTEM,
                        message = "Hệ thống đã tự động chặn tin nhắn quảng cáo rác và chuyển hội thoại vào Mục Spam.",
                        timestamp = "20:20"
                    )
                ),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Milcah Bui",
                isCustomerRole = false,
                isAdminRole = false,
                currentUserId = "buihamy2006@gmail.com",
                lockState = staffLock,
                currentShiftStatus = ShiftStatus.ON_DUTY,
                onToggleSpamConversation = {},
                onSendMessage = { _, _ -> }
            )
        }

        // 7. Giao diện Quản trị viên điều phối CSKH (có nút Hóa đơn PDF)
        renderToPng(File(outDir, "ch3_08_admin_support_chat.png"), width = 1160, height = 720) {
            ChatDetailPane(
                conversation = baseConv,
                messages = listOf(msg1, msg2),
                isCustomerTyping = false,
                autoReplyEnabled = false,
                assignee = "Leo Bui",
                isCustomerRole = false,
                isAdminRole = true,
                currentUserId = "leobui12@gmail.com",
                lockState = adminLock,
                currentShiftStatus = ShiftStatus.ON_DUTY,
                onToggleSpamConversation = {},
                onSendMessage = { _, _ -> }
            )
        }

        // 8. Cài đặt hệ thống (bản sạch mới nhất cho Staff & Admin)
        renderToPng(File(outDir, "ch3_09_staff_settings.png"), width = 1040, height = 720) {
            SettingsScreen(isAdmin = false, isTcpOnline = true)
        }
        renderToPng(File(outDir, "ch3_10_admin_settings.png"), width = 1040, height = 720) {
            SettingsScreen(isAdmin = true, isTcpOnline = true)
        }

        // 9. Hộp thoại Hóa đơn PDF mới (nút gửi cố định ở đáy + căn giữa đẹp)
        val draft = service.extractDraftFromChat(customerMsgText, baseConv.customerName, baseConv.customerEmail)
        val draftDto = PulseAuthApiClient.InvoiceDraftDto(
            orderCode = draft.orderCode,
            buyerName = draft.buyerName,
            taxCode = draft.taxCode,
            buyerEmail = draft.buyerEmail,
            itemSummary = draft.itemSummary,
            subtotalVnd = draft.subtotalVnd,
            vatPercent = draft.vatPercent,
            totalVnd = draft.totalVnd,
            aiNote = draft.aiNote
        )
        val pendingRec = service.createRequest(
            convId, draft.orderCode, draft.buyerName, draft.taxCode,
            draft.buyerEmail, draft.itemSummary, draft.subtotalVnd, draft.vatPercent,
            "buihamy2006@gmail.com", "Milcah Bui"
        )
        val pendingDto = PulseAuthApiClient.InvoiceRequestDto(
            id = pendingRec.id,
            conversationId = pendingRec.conversationId,
            orderCode = pendingRec.orderCode,
            buyerName = pendingRec.buyerName,
            taxCode = pendingRec.taxCode,
            buyerEmail = pendingRec.buyerEmail,
            itemSummary = pendingRec.itemSummary,
            subtotalVnd = pendingRec.subtotalVnd,
            vatPercent = pendingRec.vatPercent,
            vatAmountVnd = pendingRec.vatAmountVnd,
            totalVnd = pendingRec.totalVnd,
            status = pendingRec.status,
            requestedByName = pendingRec.requestedByName,
            reviewedByName = "",
            rejectReason = "",
            invoiceNumber = "",
            pdfFileName = ""
        )
        renderToPng(File(outDir, "ch3_11_invoice_staff_extract.png"), width = 940, height = 780) {
            InvoiceWorkflowCardContent(
                conversation = baseConv,
                messages = listOf(msg1),
                isAdminRole = false,
                onDismiss = {},
                onFeedbackMessage = {},
                initialTab = 1,
                initialDraft = draftDto,
                skipRemoteLoad = true
            )
        }
        renderToPng(File(outDir, "ch3_12_invoice_admin_approve.png"), width = 940, height = 660) {
            InvoiceWorkflowCardContent(
                conversation = baseConv,
                messages = listOf(msg1),
                isAdminRole = true,
                onDismiss = {},
                onFeedbackMessage = {},
                initialTab = 0,
                initialRequests = listOf(pendingDto),
                skipRemoteLoad = true
            )
        }
    }
}
