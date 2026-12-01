package com.pulsedesk

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsedesk.data.MockData
import com.pulsedesk.model.*
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.server.service.InvoiceWorkflowService
import com.pulsedesk.ui.components.AppLogo
import com.pulsedesk.ui.components.DesktopNavTab
import com.pulsedesk.ui.components.MainContentTab
import com.pulsedesk.ui.components.UserAvatarBadge
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.screens.*
import com.pulsedesk.ui.theme.*
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test

class Chapter3FullAppCaptureTest {

    private fun renderAppPng(file: File, width: Int = 1360, height: Int = 840, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1.15f)) {
            PulseDeskTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFF0F9FF), Color(0xFFECFDF5), Color(0xFFF8FAFC))
                            )
                        )
                        .padding(14.dp)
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

    @Composable
    private fun FullPulseDeskShell(
        userName: String,
        roleLabel: String,
        isCustomerRole: Boolean,
        isAdminRole: Boolean,
        activeNavTab: DesktopNavTab,
        activeMainTab: MainContentTab,
        conversations: List<Conversation>,
        selectedConvId: String,
        locks: Map<String, ConversationLockStateDto> = emptyMap(),
        currentStaffId: String = "",
        modalOverlay: (@Composable () -> Unit)? = null,
        rightPane: @Composable () -> Unit
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFFF8FAFC))
                    .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(22.dp))
            ) {
                // Top Window Title Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(11.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                        Spacer(Modifier.width(7.dp))
                        Box(Modifier.size(11.dp).clip(CircleShape).background(Color(0xFFF59E0B)))
                        Spacer(Modifier.width(7.dp))
                        Box(Modifier.size(11.dp).clip(CircleShape).background(Color(0xFF22C55E)))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppLogo(size = 20.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "PulseDesk - Hệ thống CSKH & Tư vấn nội bộ SME",
                            color = TextWhite,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFFE0F2FE))
                            .border(0.8.dp, NeonCyan.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isAdminRole) "✨ Tạo tài khoản" else roleLabel,
                            color = NeonCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Main 2-column Workspace
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // LEFT SIDEBAR
                    Column(
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight()
                            .glassmorphism(shape = RoundedCornerShape(22.dp), shadowElevation = 10.dp)
                            .padding(14.dp)
                    ) {
                        // Brand + User Header
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AppLogo(size = 28.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("PulseDesk", color = TextWhite, fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                UserAvatarBadge(
                                    avatarSpec = "preset:${if (isAdminRole) 0 else if (isCustomerRole) 2 else 1}:${userName.take(2).uppercase()}",
                                    fallbackName = userName,
                                    size = 24.dp
                                )
                                Spacer(Modifier.width(6.dp))
                                Column {
                                    Text(userName, color = TextWhite, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    Text("● $roleLabel", color = NeonTeal, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        if (!isCustomerRole) {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFFDCFCE7))
                                        .border(0.8.dp, Color(0xFF86EFAC), RoundedCornerShape(10.dp))
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("🟢 Đang trực ca", color = Color(0xFF15803D), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFFE0F2FE))
                                        .border(0.8.dp, NeonCyan.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Ca sáng", color = NeonCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        // Search bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF1F5F9))
                                .border(0.8.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = TextDim, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isCustomerRole) "Tìm kênh hỗ trợ CSKH..." else "Tìm khách hàng, đồng nghiệp...",
                                color = TextDim,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        // Sidebar Tabs
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val tabItems = if (isCustomerRole) {
                                listOf(
                                    Triple(MainContentTab.ACTIVE_CHATS, "Hỗ trợ CSKH", NeonCyan),
                                    Triple(MainContentTab.KNOWLEDGE_BASE, "Chính sách", NeonTeal)
                                )
                            } else {
                                val spamCount = conversations.count { !it.isGroup && it.isSpam }
                                val grpCount = conversations.count { it.isGroup }
                                listOf(
                                    Triple(MainContentTab.ACTIVE_CHATS, "Hội thoại", NeonCyan),
                                    Triple(MainContentTab.GROUP_CHATS, "Nhóm ($grpCount)", NeonPurple),
                                    Triple(MainContentTab.SPAM_CHATS, if (spamCount > 0) "Spam ($spamCount)" else "Spam", StatusError)
                                )
                            }
                            tabItems.forEach { (tab, label, accent) ->
                                val isSel = activeMainTab == tab
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = label,
                                        color = if (isSel) accent else if (tab == MainContentTab.SPAM_CHATS && label.contains("(")) StatusError.copy(alpha = 0.85f) else TextDim,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSel || label.contains("(")) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .width(44.dp)
                                            .height(2.5.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(if (isSel) accent else Color.Transparent)
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        // Conversation List
                        val visibleConvs = conversations.filter {
                            when (activeMainTab) {
                                MainContentTab.GROUP_CHATS -> it.isGroup
                                MainContentTab.SPAM_CHATS -> !it.isGroup && it.isSpam
                                else -> !it.isGroup && (isCustomerRole || !it.isSpam)
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(visibleConvs, key = { it.id }) { conv ->
                                ConversationListCard(
                                    conversation = conv,
                                    isSelected = conv.id == selectedConvId,
                                    onClick = {},
                                    lockState = locks[conv.id],
                                    currentStaffIdentity = currentStaffId,
                                    showSupportLockBadge = !isCustomerRole
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        // Bottom Navigation Bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFF1F5F9))
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            val navItems = if (isCustomerRole) {
                                listOf(
                                    DesktopNavTab.CHATS to "Hội thoại",
                                    DesktopNavTab.AI_ASSISTANT to "Trợ lý AI"
                                )
                            } else {
                                listOf(
                                    DesktopNavTab.CHATS to "Hội thoại",
                                    DesktopNavTab.AI_ASSISTANT to "Trợ lý AI",
                                    DesktopNavTab.ORG_KNOWLEDGE to "Tri thức",
                                    DesktopNavTab.SETTINGS to "Hệ thống"
                                )
                            }
                            navItems.forEach { (tab, shortTitle) ->
                                val sel = activeNavTab == tab
                                Column(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (sel) NeonCyan.copy(alpha = 0.14f) else Color.Transparent)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = null,
                                        tint = if (sel) NeonCyan else TextDim,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Text(
                                        text = shortTitle,
                                        color = if (sel) NeonCyan else TextDim,
                                        fontSize = 9.5.sp,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    // RIGHT MAIN PANE
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        rightPane()
                    }
                }
            }

            if (modalOverlay != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0x770F172A)),
                    contentAlignment = Alignment.Center
                ) {
                    modalOverlay()
                }
            }
        }
    }

    @Test
    fun captureFullAppChapter3ScreenshotsWhenRequested() {
        if (System.getenv("CAPTURE_FULL_APP_CH3") != "true") return

        val outDir = File("/home/my/.gemini/antigravity/brain/86946399-6016-4917-8924-3e2dc2dc16d5")
        val service = InvoiceWorkflowService()

        val convCust1 = Conversation(
            id = "support_buihaianh12_gmail_com",
            customerName = "Bui Hai Anh",
            avatarInitials = "BA",
            avatarColorIndex = 1,
            topic = "Khách hàng · Hỗ trợ CSKH",
            lastMessage = "Dạ shop xuất giúp em hóa đơn VAT 8% đơn #DH2026...",
            timestamp = "09:24",
            isOnline = true,
            customerEmail = "buihaianh12@gmail.com"
        )
        val convCust2 = Conversation(
            id = "support_minhtran_gmail_com",
            customerName = "Trần Hoàng Minh",
            avatarInitials = "TM",
            avatarColorIndex = 3,
            topic = "Khách hàng · Bảo hành 1-1",
            lastMessage = "Màn hình em mới mua 5 ngày bị sọc dọc ạ",
            timestamp = "09:18",
            unreadCount = 2,
            isOnline = true,
            customerEmail = "minhtran@gmail.com"
        )
        val convDm = Conversation(
            id = "dm_buihamy2006__vuhk06",
            customerName = "Van Vu Nguyen",
            avatarInitials = "VN",
            avatarColorIndex = 4,
            topic = "Nhân viên CSKH · Trao đổi nội bộ",
            lastMessage = "Anh kiểm tra giúp em mã vận đơn #GH882 nhé",
            timestamp = "09:05",
            isOnline = true
        )
        val convGrp1 = Conversation(
            id = "grp_cskh_ca_sang",
            customerName = "Tổ CSKH Ca Sáng",
            avatarInitials = "CS",
            avatarColorIndex = 2,
            topic = "Nhóm nội bộ · Mã: CSKH01",
            lastMessage = "Leo Bui: Đã cập nhật chính sách bảo hành mới",
            timestamp = "08:45",
            isGroup = true,
            groupCode = "CSKH01",
            memberCount = 4
        )
        val convGrp2 = Conversation(
            id = "grp_ke_toan_hoa_don",
            customerName = "Đối soát & Hóa đơn VAT",
            avatarInitials = "KT",
            avatarColorIndex = 5,
            topic = "Nhóm nội bộ · Mã: VAT2026",
            lastMessage = "Milcah Bui: Đã gửi 2 yêu cầu hóa đơn chờ duyệt",
            timestamp = "08:30",
            isGroup = true,
            groupCode = "VAT2026",
            memberCount = 3
        )
        val convSpam = Conversation(
            id = "support_spam_bot99",
            customerName = "Tài khoản Quảng cáo",
            avatarInitials = "QC",
            avatarColorIndex = 0,
            topic = "Khách hàng · Hỗ trợ CSKH",
            lastMessage = "Tin nhắn quảng cáo đã bị hệ thống chặn",
            timestamp = "09:20",
            isSpam = true,
            spamReason = "Nội dung quảng cáo / rác (tai xiu)"
        )
        val allStaffConvs = listOf(convCust1, convCust2, convDm, convGrp1, convGrp2, convSpam)

        val lockStaff = ConversationLockStateDto(
            conversationId = convCust1.id,
            state = TicketLockState.ASSIGNED,
            assignedUserId = "buihamy2006@gmail.com",
            assignedInternalName = "Milcah Bui",
            assignedRole = "STAFF",
            assignedShiftCode = "CA_SANG"
        )
        val lockAdmin = ConversationLockStateDto(
            conversationId = convCust1.id,
            state = TicketLockState.ASSIGNED,
            assignedUserId = "leobui12@gmail.com",
            assignedInternalName = "Leo Bui",
            assignedRole = "ADMIN",
            assignedShiftCode = "CA_SANG"
        )
        val lockWaiting = ConversationLockStateDto(
            conversationId = convCust2.id,
            state = TicketLockState.WAITING
        )
        val staffLocks = mapOf(convCust1.id to lockStaff, convCust2.id to lockWaiting)
        val adminLocks = mapOf(convCust1.id to lockAdmin, convCust2.id to lockWaiting)

        val richChatMsgs = listOf(
            ChatMessage("r1", convCust1.id, MessageSenderType.CUSTOMER, "Chào shop ạ, em vừa nhận 2 máy Laptop Pro của đơn hàng #DH2026, máy chạy rất mượt ạ!", "09:20", senderName = "Bui Hai Anh"),
            ChatMessage("r2", convCust1.id, MessageSenderType.AGENT, "Dạ em chào anh/chị Bui Hai Anh! Cảm ơn mình đã tin tưởng mua sắm tại PulseDesk. Em có thể hỗ trợ thêm thông tin gì cho mình không ạ?", "09:21", senderName = "Milcah Bui"),
            ChatMessage("r3", convCust1.id, MessageSenderType.CUSTOMER, "Dạ shop xuất giúp em hóa đơn VAT 8% bản mềm cho đơn #DH2026, Công ty TNHH Công nghệ VKU, MST 0101234567, email ketoan@vku.vn, tổng tiền hàng 30 triệu ạ.", "09:23", senderName = "Bui Hai Anh"),
            ChatMessage("r4", convCust1.id, MessageSenderType.AGENT, "Dạ em đã tiếp nhận đầy đủ thông tin xuất hóa đơn VAT cho đơn #DH2026 và chuyển yêu cầu lên Quản trị viên phê duyệt ký xuất bản mềm PDF gửi ngay vào khung chat cho mình ạ.", "09:24", senderName = "Milcah Bui")
        )

        val customerReceivedMsgs = richChatMsgs + listOf(
            ChatMessage(
                "r5_txt", convCust1.id, MessageSenderType.AGENT,
                "🧾 [Hóa đơn điện tử bản mềm HD-2026-1002] Đã được Quản trị viên (Leo Bui) phê duyệt & xuất cho đơn #DH2026 · Tổng thanh toán: 32.400.000 VNĐ (VAT 8%).",
                "09:25", senderName = "Hỗ trợ khách hàng"
            ),
            ChatMessage(
                "r5_pdf", convCust1.id, MessageSenderType.AGENT,
                "", "09:25", senderName = "Hỗ trợ khách hàng",
                fileAttachment = FileAttachment("inv_pdf_demo", "HoaDon_DH2026.pdf", "2.4 KB", 2398L, true, "#sha256_9a4f82bc10")
            )
        )

        // 1. Full App — Khách hàng: Hỗ trợ CSKH (nhiều tin nhắn + nhận hóa đơn PDF)
        val custSidebar = listOf(convCust1.copy(customerName = "Hỗ trợ khách hàng", lastMessage = "🧾 Đã gửi HoaDon_DH2026.pdf"))
        renderAppPng(File(outDir, "ch3_04_customer_chat.png")) {
            FullPulseDeskShell(
                userName = "Bui Hai Anh",
                roleLabel = "Khách hàng",
                isCustomerRole = true,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = custSidebar,
                selectedConvId = convCust1.id
            ) {
                ChatDetailPane(
                    conversation = custSidebar.first(),
                    messages = customerReceivedMsgs,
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

        // 2. Full App — Khách hàng: Chính sách công khai
        renderAppPng(File(outDir, "ch3_05_customer_policies.png")) {
            FullPulseDeskShell(
                userName = "Bui Hai Anh",
                roleLabel = "Khách hàng",
                isCustomerRole = true,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.KNOWLEDGE_BASE,
                conversations = custSidebar,
                selectedConvId = convCust1.id
            ) {
                KnowledgeBaseScreen(
                    articles = MockData.knowledgeBase.filter { !it.category.contains("Nội bộ", ignoreCase = true) },
                    searchQuery = "",
                    onArticleClick = {},
                    canCreateArticle = false,
                    canApplyToChat = false
                )
            }
        }

        // 3. Full App — Khách hàng: Trợ lý AI
        renderAppPng(File(outDir, "ch3_03_customer_ai.png")) {
            FullPulseDeskShell(
                userName = "Bui Hai Anh",
                roleLabel = "Khách hàng",
                isCustomerRole = true,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.AI_ASSISTANT,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = custSidebar,
                selectedConvId = convCust1.id
            ) {
                AiAssistantScreen(userRole = "Customer", userId = "buihaianh12@gmail.com")
            }
        }

        // 4. Full App — Nhân viên CSKH: Hội thoại, Trực ca, Khóa xử lý, Gợi ý AI Copilot & nút Yêu cầu HĐ/Spam
        renderAppPng(File(outDir, "ch3_06_staff_support_chat.png")) {
            FullPulseDeskShell(
                userName = "Milcah Bui",
                roleLabel = "Staff",
                isCustomerRole = false,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = staffLocks,
                currentStaffId = "buihamy2006@gmail.com"
            ) {
                ChatDetailPane(
                    conversation = convCust1,
                    messages = richChatMsgs,
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Milcah Bui",
                    isCustomerRole = false,
                    isAdminRole = false,
                    currentUserId = "buihamy2006@gmail.com",
                    lockState = lockStaff,
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onToggleSpamConversation = {},
                    onSendMessage = { _, _ -> }
                )
            }
        }

        // 5. Full App — Nhân viên CSKH: Tab Mục Spam đang mở (cột trái hiện Spam (1) + thẻ đỏ, cột phải hiện banner Spam & nút Không phải Spam)
        renderAppPng(File(outDir, "ch3_07_staff_spam_banner.png")) {
            FullPulseDeskShell(
                userName = "Milcah Bui",
                roleLabel = "Staff",
                isCustomerRole = false,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.SPAM_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convSpam.id,
                locks = staffLocks,
                currentStaffId = "buihamy2006@gmail.com"
            ) {
                ChatDetailPane(
                    conversation = convSpam,
                    messages = listOf(
                        ChatMessage("sp0", convSpam.id, MessageSenderType.CUSTOMER, "Chơi tài xỉu nổ hũ tặng 100k nhận quà miễn phí ngay hôm nay!", "09:20", senderName = "Tài khoản Quảng cáo"),
                        ChatMessage("sp1", convSpam.id, MessageSenderType.SYSTEM, "Hệ thống chống Spam tự động đã tạm chặn người gửi (15 giây) và chuyển hội thoại vào Mục Spam.", "09:20")
                    ),
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Milcah Bui",
                    isCustomerRole = false,
                    isAdminRole = false,
                    currentUserId = "buihamy2006@gmail.com",
                    lockState = ConversationLockStateDto(convSpam.id, TicketLockState.WAITING),
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onToggleSpamConversation = {},
                    onSendMessage = { _, _ -> }
                )
            }
        }

        // 6. Full App — Quản trị viên: Điều phối CSKH + nút Hóa đơn PDF
        renderAppPng(File(outDir, "ch3_08_admin_support_chat.png")) {
            FullPulseDeskShell(
                userName = "Leo Bui",
                roleLabel = "Admin",
                isCustomerRole = false,
                isAdminRole = true,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = adminLocks,
                currentStaffId = "leobui12@gmail.com"
            ) {
                ChatDetailPane(
                    conversation = convCust1,
                    messages = customerReceivedMsgs,
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Leo Bui",
                    isCustomerRole = false,
                    isAdminRole = true,
                    currentUserId = "leobui12@gmail.com",
                    lockState = lockAdmin,
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onToggleSpamConversation = {},
                    onSendMessage = { _, _ -> }
                )
            }
        }

        // 7. Full App — Cài đặt hệ thống (Staff & Admin)
        renderAppPng(File(outDir, "ch3_09_staff_settings.png")) {
            FullPulseDeskShell(
                userName = "Milcah Bui",
                roleLabel = "Staff",
                isCustomerRole = false,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.SETTINGS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = staffLocks,
                currentStaffId = "buihamy2006@gmail.com"
            ) {
                SettingsScreen(isAdmin = false, isTcpOnline = true)
            }
        }
        renderAppPng(File(outDir, "ch3_10_admin_settings.png")) {
            FullPulseDeskShell(
                userName = "Leo Bui",
                roleLabel = "Admin",
                isCustomerRole = false,
                isAdminRole = true,
                activeNavTab = DesktopNavTab.SETTINGS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = adminLocks,
                currentStaffId = "leobui12@gmail.com"
            ) {
                SettingsScreen(isAdmin = true, isTcpOnline = true)
            }
        }

        // 8. Full App + Modal Overlay — Nhân viên AI bóc tách & Quản trị viên Duyệt xuất Hóa đơn PDF
        val draft = service.extractDraftFromChat(richChatMsgs[2].message, convCust1.customerName, convCust1.customerEmail)
        val draftDto = PulseAuthApiClient.InvoiceDraftDto(
            draft.orderCode, draft.buyerName, draft.taxCode, draft.buyerEmail,
            draft.itemSummary, draft.subtotalVnd, draft.vatPercent, draft.totalVnd, draft.aiNote
        )
        val pendingRec = service.createRequest(
            convCust1.id, draft.orderCode, draft.buyerName, draft.taxCode,
            draft.buyerEmail, draft.itemSummary, draft.subtotalVnd, draft.vatPercent,
            "buihamy2006@gmail.com", "Milcah Bui"
        )
        val pendingDto = PulseAuthApiClient.InvoiceRequestDto(
            pendingRec.id, pendingRec.conversationId, pendingRec.orderCode, pendingRec.buyerName,
            pendingRec.taxCode, pendingRec.buyerEmail, pendingRec.itemSummary, pendingRec.subtotalVnd,
            pendingRec.vatPercent, pendingRec.vatAmountVnd, pendingRec.totalVnd, pendingRec.status,
            pendingRec.requestedByName, "", "", "", ""
        )

        renderAppPng(File(outDir, "ch3_11_invoice_staff_extract.png")) {
            FullPulseDeskShell(
                userName = "Milcah Bui",
                roleLabel = "Staff",
                isCustomerRole = false,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = staffLocks,
                currentStaffId = "buihamy2006@gmail.com",
                modalOverlay = {
                    InvoiceWorkflowCardContent(
                        conversation = convCust1,
                        messages = richChatMsgs,
                        isAdminRole = false,
                        onDismiss = {},
                        onFeedbackMessage = {},
                        initialTab = 1,
                        initialDraft = draftDto,
                        skipRemoteLoad = true
                    )
                }
            ) {
                ChatDetailPane(
                    conversation = convCust1,
                    messages = richChatMsgs,
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Milcah Bui",
                    isCustomerRole = false,
                    isAdminRole = false,
                    currentUserId = "buihamy2006@gmail.com",
                    lockState = lockStaff,
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onToggleSpamConversation = {},
                    onSendMessage = { _, _ -> }
                )
            }
        }

        renderAppPng(File(outDir, "ch3_12_invoice_admin_approve.png")) {
            FullPulseDeskShell(
                userName = "Leo Bui",
                roleLabel = "Admin",
                isCustomerRole = false,
                isAdminRole = true,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = adminLocks,
                currentStaffId = "leobui12@gmail.com",
                modalOverlay = {
                    InvoiceWorkflowCardContent(
                        conversation = convCust1,
                        messages = richChatMsgs,
                        isAdminRole = true,
                        onDismiss = {},
                        onFeedbackMessage = {},
                        initialTab = 0,
                        initialRequests = listOf(pendingDto),
                        skipRemoteLoad = true
                    )
                }
            ) {
                ChatDetailPane(
                    conversation = convCust1,
                    messages = richChatMsgs,
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Leo Bui",
                    isCustomerRole = false,
                    isAdminRole = true,
                    currentUserId = "leobui12@gmail.com",
                    lockState = lockAdmin,
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onToggleSpamConversation = {},
                    onSendMessage = { _, _ -> }
                )
            }
        }

        // 9. Full App — Nhân viên: Trao đổi nội bộ 1-1 (Direct Message)
        val dmMessages = listOf(
            ChatMessage("dm1", convDm.id, MessageSenderType.CUSTOMER, "My ơi, khách Bui Hai Anh vừa nhắn hỏi tiến độ đơn #DH2026 và xuất hóa đơn VAT 8%.", "09:02", senderName = "Van Vu Nguyen"),
            ChatMessage("dm2", convDm.id, MessageSenderType.AGENT, "Dạ em đang khóa xử lý hội thoại này rồi anh Vũ ạ. Em đã dùng AI bóc tách thông tin MST 0101234567 và gửi yêu cầu lên anh Leo duyệt xuất PDF.", "09:04", senderName = "Milcah Bui"),
            ChatMessage("dm3", convDm.id, MessageSenderType.CUSTOMER, "Tuyệt vời! Anh kiểm tra vận đơn #GH882 thấy kho đã giao đủ 2 máy Laptop Pro rồi, em báo khách yên tâm nhé.", "09:05", senderName = "Van Vu Nguyen")
        )
        renderAppPng(File(outDir, "ch3_13_staff_internal_dm.png")) {
            FullPulseDeskShell(
                userName = "Milcah Bui",
                roleLabel = "Staff",
                isCustomerRole = false,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convDm.id,
                locks = staffLocks,
                currentStaffId = "buihamy2006@gmail.com"
            ) {
                ChatDetailPane(
                    conversation = convDm,
                    messages = dmMessages,
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Milcah Bui",
                    isCustomerRole = false,
                    isAdminRole = false,
                    currentUserId = "buihamy2006@gmail.com",
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onSendMessage = { _, _ -> }
                )
            }
        }

        // 10. Full App — Nhân viên: Nhóm chat nội bộ (Tab Nhóm)
        val groupMessages = listOf(
            ChatMessage("g1", convGrp1.id, MessageSenderType.CUSTOMER, "Chào cả nhóm ca sáng! Anh vừa cập nhật chính sách Bảo hành 1 đổi 1 trong 30 ngày lên Kho Tài liệu chuẩn rồi nhé.", "08:40", senderName = "Leo Bui"),
            ChatMessage("g2", convGrp1.id, MessageSenderType.AGENT, "Dạ rõ ạ anh Leo! Em đã thấy bài mới trong mục Chèn tài liệu, khi tư vấn khách bị lỗi màn hình em sẽ gửi trực tiếp mẫu đó luôn.", "08:42", senderName = "Milcah Bui"),
            ChatMessage("g3", convGrp1.id, MessageSenderType.CUSTOMER, "Ok team, nhớ lưu lại các câu trả lời chuẩn vào Trung tâm Tri thức AI để ca chiều kế thừa nha.", "08:45", senderName = "Van Vu Nguyen")
        )
        renderAppPng(File(outDir, "ch3_14_staff_groups.png")) {
            FullPulseDeskShell(
                userName = "Milcah Bui",
                roleLabel = "Staff",
                isCustomerRole = false,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.GROUP_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convGrp1.id,
                locks = staffLocks,
                currentStaffId = "buihamy2006@gmail.com"
            ) {
                ChatDetailPane(
                    conversation = convGrp1,
                    messages = groupMessages,
                    isCustomerTyping = false,
                    autoReplyEnabled = false,
                    assignee = "Milcah Bui",
                    isCustomerRole = false,
                    isAdminRole = false,
                    currentUserId = "buihamy2006@gmail.com",
                    currentShiftStatus = ShiftStatus.ON_DUTY,
                    onSendMessage = { _, _ -> }
                )
            }
        }

        // 11. Full App — Quản trị viên: Trung tâm Tri thức AI (3 tab: Đã duyệt, Tài liệu chuẩn, Thống kê)
        val sampleMemories = listOf(
            OrgMemoryItem(
                id = "mem_01",
                canonicalQuestion = "Khách hàng yêu cầu xuất hóa đơn điện tử VAT bản mềm (PDF) cho đơn hàng cần cung cấp thông tin gì?",
                verifiedAnswer = "Khách hàng vui lòng cung cấp Mã đơn hàng <MÃ_ĐƠN>, Tên công ty/người mua, Mã số thuế và Email <EMAIL>. Nhân viên CSKH sẽ dùng AI bóc tách lập yêu cầu và chuyển Quản trị viên phê duyệt, xuất tệp PDF gửi thẳng vào khung chat trong vòng 15 phút.",
                category = "Hóa đơn & Chứng từ VAT",
                department = "CSKH & Kế toán",
                tags = listOf("hóa đơn", "VAT", "PDF", "chứng từ"),
                contributorId = "buihamy2006@gmail.com",
                contributorName = "Milcah Bui",
                contributorRole = "STAFF",
                sourceConversationId = convCust1.id,
                scope = "PUBLIC_CUSTOMER",
                approvalStatus = "APPROVED",
                version = 2,
                supersedesMemoryId = "",
                conflictWithMemoryId = "",
                conflictSimilarity = 0.0,
                reuseCount = 28,
                helpfulCount = 24,
                unhelpfulCount = 1,
                piiRedacted = true,
                reviewedBy = "Leo Bui",
                updatedAt = "2026-12-01 09:10"
            ),
            OrgMemoryItem(
                id = "mem_02",
                canonicalQuestion = "Chính sách bảo hành 1 đổi 1 cho thiết bị lỗi màn hình trong 30 ngày đầu áp dụng ra sao?",
                verifiedAnswer = "Với lỗi phần cứng từ nhà sản xuất (sọc màn hình, điểm chết) trong 30 ngày đầu, PulseDesk hỗ trợ đổi mới 1-1 miễn phí. Khách hàng cung cấp <MÃ_ĐƠN> và liên hệ qua <SĐT> hoặc khung chat CSKH để nhân viên tạo phiếu tiếp nhận.",
                category = "Bảo hành & Kỹ thuật",
                department = "Kỹ thuật CSKH",
                tags = listOf("bảo hành", "1 đổi 1", "màn hình"),
                contributorId = "vuhk06@gmail.com",
                contributorName = "Van Vu Nguyen",
                contributorRole = "STAFF",
                sourceConversationId = convCust2.id,
                scope = "PUBLIC_CUSTOMER",
                approvalStatus = "APPROVED",
                version = 1,
                supersedesMemoryId = "",
                conflictWithMemoryId = "",
                conflictSimilarity = 0.0,
                reuseCount = 19,
                helpfulCount = 17,
                unhelpfulCount = 0,
                piiRedacted = true,
                reviewedBy = "Leo Bui",
                updatedAt = "2026-11-30 16:40"
            ),
            OrgMemoryItem(
                id = "mem_03",
                canonicalQuestion = "Quy trình nội bộ xử lý khi khách hàng gửi tin nhắn quảng cáo rác hoặc spam dồn dập?",
                verifiedAnswer = "Hệ thống tự động chặn 15 giây và chuyển hội thoại sang tab Spam. Nhân viên kiểm tra trong Mục Spam: nếu là khách thật bấm 'Không phải Spam' để khôi phục, nếu đúng quảng cáo rác thì giữ nguyên cô lập.",
                category = "Kinh nghiệm Tư vấn CSKH",
                department = "Vận hành CSKH",
                tags = listOf("spam", "nội bộ", "kiểm duyệt"),
                contributorId = "leobui12@gmail.com",
                contributorName = "Leo Bui",
                contributorRole = "ADMIN",
                sourceConversationId = "",
                scope = "INTERNAL_ONLY",
                approvalStatus = "APPROVED",
                version = 1,
                supersedesMemoryId = "",
                conflictWithMemoryId = "",
                conflictSimilarity = 0.0,
                reuseCount = 14,
                helpfulCount = 12,
                unhelpfulCount = 0,
                piiRedacted = false,
                reviewedBy = "Leo Bui",
                updatedAt = "2026-11-29 11:20"
            )
        )
        val sampleOfficialDocs = listOf(
            OfficialDocItem(
                id = "doc_01",
                title = "Quy trình xuất Hóa đơn điện tử bản mềm (PDF) phân quyền Admin",
                category = "Hóa đơn & Chứng từ VAT",
                content = "Khách hàng gửi thông tin mã đơn, tên công ty, MST, email. Nhân viên dùng AI bóc tách lập yêu cầu. Quản trị viên phê duyệt và ký xuất PDF tự động gửi vào khung chat.",
                tags = listOf("hóa đơn", "PDF", "Admin"),
                internalOnly = false,
                source = "Tài liệu chính thức SME",
                viewCount = 142,
                updatedAt = "2026-12-01"
            ),
            OfficialDocItem(
                id = "doc_02",
                title = "Chính sách Đổi trả & Bảo hành 1 đổi 1 trong 30 ngày",
                category = "Bảo hành & Kỹ thuật",
                content = "Áp dụng đổi mới 1-1 cho lỗi phần cứng từ nhà sản xuất trong 30 ngày đầu kể từ ngày nhận hàng, miễn phí vận chuyển hai chiều.",
                tags = listOf("bảo hành", "đổi trả", "30 ngày"),
                internalOnly = false,
                source = "Tài liệu chính thức SME",
                viewCount = 198,
                updatedAt = "2026-11-28"
            ),
            OfficialDocItem(
                id = "doc_03",
                title = "Quy chuẩn giao tiếp CSKH & Xử lý khiếu nại nội bộ",
                category = "Kinh nghiệm Tư vấn CSKH",
                content = "Nhân viên luôn giữ thái độ lịch sự, không sử dụng ngôn từ thiếu chuẩn mực. Sử dụng công cụ AI viết lại lịch sự khi cần điều chỉnh văn phong phản hồi.",
                tags = listOf("nội bộ", "quy chuẩn", "CSKH"),
                internalOnly = true,
                source = "Sổ tay nội bộ",
                viewCount = 87,
                updatedAt = "2026-11-25"
            )
        )
        val sampleAnalytics = OrgKnowledgeAnalytics(
            totalMemories = 18,
            approvedMemories = 15,
            pendingReviewCount = 2,
            needsReviewCount = 1,
            supersededCount = 3,
            totalQueries = 146,
            autoAnsweredCount = 98,
            copilotAssistCount = 34,
            escalatedCount = 14,
            deflectionRatePercent = 67.1,
            helpfulFeedbackCount = 86,
            unhelpfulFeedbackCount = 5,
            satisfactionRatePercent = 94.5,
            topContributors = listOf(
                ContributorStatDto("Milcah Bui", "STAFF", "CSKH Ca sáng", 7, 64, 52),
                ContributorStatDto("Leo Bui", "ADMIN", "Quản trị vận hành", 5, 48, 41),
                ContributorStatDto("Van Vu Nguyen", "STAFF", "Kỹ thuật CSKH", 3, 29, 25)
            ),
            knowledgeGaps = listOf(
                KnowledgeGapDto("Hỗ trợ xuất hóa đơn điều chỉnh giảm khi khách đổi sản phẩm?", 5, 0.34, "2026-12-01 08:50"),
                KnowledgeGapDto("Chính sách giao hàng hỏa tốc ngoài giờ hành chính tại Đà Nẵng?", 4, 0.41, "2026-11-30 19:15")
            )
        )

        renderAppPng(File(outDir, "ch3_15_admin_knowledge_approved.png")) {
            FullPulseDeskShell(
                userName = "Leo Bui",
                roleLabel = "Admin",
                isCustomerRole = false,
                isAdminRole = true,
                activeNavTab = DesktopNavTab.ORG_KNOWLEDGE,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = adminLocks,
                currentStaffId = "leobui12@gmail.com"
            ) {
                OrgKnowledgeHubScreen(
                    userId = "leobui12@gmail.com",
                    userDisplayName = "Leo Bui",
                    userRole = "ADMIN",
                    isAdmin = true,
                    officialArticles = MockData.knowledgeBase,
                    initialTab = OrgKnowledgeSubTab.APPROVED_MEMORIES,
                    initialMemories = sampleMemories,
                    initialServerDocs = sampleOfficialDocs,
                    initialAnalytics = sampleAnalytics,
                    skipRemoteLoad = true
                )
            }
        }

        renderAppPng(File(outDir, "ch3_16_admin_knowledge_docs.png")) {
            FullPulseDeskShell(
                userName = "Leo Bui",
                roleLabel = "Admin",
                isCustomerRole = false,
                isAdminRole = true,
                activeNavTab = DesktopNavTab.ORG_KNOWLEDGE,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = adminLocks,
                currentStaffId = "leobui12@gmail.com"
            ) {
                OrgKnowledgeHubScreen(
                    userId = "leobui12@gmail.com",
                    userDisplayName = "Leo Bui",
                    userRole = "ADMIN",
                    isAdmin = true,
                    officialArticles = MockData.knowledgeBase,
                    initialTab = OrgKnowledgeSubTab.OFFICIAL_DOCS,
                    initialMemories = sampleMemories,
                    initialServerDocs = sampleOfficialDocs,
                    initialAnalytics = sampleAnalytics,
                    skipRemoteLoad = true
                )
            }
        }

        renderAppPng(File(outDir, "ch3_17_admin_knowledge_analytics.png")) {
            FullPulseDeskShell(
                userName = "Leo Bui",
                roleLabel = "Admin",
                isCustomerRole = false,
                isAdminRole = true,
                activeNavTab = DesktopNavTab.ORG_KNOWLEDGE,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = allStaffConvs,
                selectedConvId = convCust1.id,
                locks = adminLocks,
                currentStaffId = "leobui12@gmail.com"
            ) {
                OrgKnowledgeHubScreen(
                    userId = "leobui12@gmail.com",
                    userDisplayName = "Leo Bui",
                    userRole = "ADMIN",
                    isAdmin = true,
                    officialArticles = MockData.knowledgeBase,
                    initialTab = OrgKnowledgeSubTab.ANALYTICS,
                    initialMemories = sampleMemories,
                    initialServerDocs = sampleOfficialDocs,
                    initialAnalytics = sampleAnalytics,
                    skipRemoteLoad = true
                )
            }
        }

        // 12. Full App — Khách hàng: Nhận tệp Hóa đơn điện tử bản mềm HoaDon_DH2026.pdf ngay trong khung chat
        val focusedPdfMsgs = listOf(
            ChatMessage("p1", convCust1.id, MessageSenderType.CUSTOMER, "Dạ shop xuất giúp em hóa đơn VAT 8% bản mềm cho đơn #DH2026, Công ty TNHH Công nghệ VKU, MST 0101234567, email ketoan@vku.vn, tổng tiền hàng 30 triệu ạ.", "09:23", senderName = "Bui Hai Anh"),
            ChatMessage(
                "p2", convCust1.id, MessageSenderType.AGENT,
                "🧾 [Hóa đơn điện tử bản mềm HD-2026-1002] Đã được Quản trị viên (Leo Bui) phê duyệt & xuất cho đơn #DH2026 · Tổng thanh toán: 32.400.000 VNĐ (VAT 8%).",
                "09:25", senderName = "Hỗ trợ khách hàng"
            ),
            ChatMessage(
                "p3", convCust1.id, MessageSenderType.AGENT,
                "", "09:25", senderName = "Hỗ trợ khách hàng",
                fileAttachment = FileAttachment("inv_pdf_demo", "HoaDon_DH2026.pdf", "2.4 KB", 2398L, true, "#sha256_9a4f82bc10")
            )
        )
        renderAppPng(File(outDir, "ch3_18_customer_received_pdf.png")) {
            FullPulseDeskShell(
                userName = "Bui Hai Anh",
                roleLabel = "Khách hàng",
                isCustomerRole = true,
                isAdminRole = false,
                activeNavTab = DesktopNavTab.CHATS,
                activeMainTab = MainContentTab.ACTIVE_CHATS,
                conversations = custSidebar,
                selectedConvId = convCust1.id
            ) {
                ChatDetailPane(
                    conversation = custSidebar.first(),
                    messages = focusedPdfMsgs,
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
    }
}
