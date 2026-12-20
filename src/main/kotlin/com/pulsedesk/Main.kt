package com.pulsedesk

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.pulsedesk.data.MockData
import com.pulsedesk.data.local.DatabaseManager
import com.pulsedesk.model.*
import com.pulsedesk.network.EmbeddedServerManager
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.network.PulseSocketClient
import com.pulsedesk.network.PulseUdpHeartbeatClient
import com.pulsedesk.network.ServerEndpointConfig
import com.pulsedesk.ui.components.AppLogo
import com.pulsedesk.ui.components.AvatarProfileDialog
import com.pulsedesk.ui.components.extractInitials
import com.pulsedesk.ui.components.stableAvatarColorIndex
import com.pulsedesk.ui.components.DesktopNavTab
import com.pulsedesk.ui.components.MainContentTab
import com.pulsedesk.ui.components.PulseDeskRootBackground
import com.pulsedesk.ui.components.ResizableChatFrameBox
import com.pulsedesk.ui.components.UserAvatarBadge
import com.pulsedesk.ui.components.VerticalPaneSplitter
import com.pulsedesk.ui.components.WindowResizeHandles
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.screens.*
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import kotlin.concurrent.thread

private fun shutdownDesktopApp(onExit: () -> Unit) {
    try {
        PulseUdpHeartbeatClient.stopHeartbeat()
    } catch (_: Exception) {}
    try {
        EmbeddedServerManager.shutdownIfOwned()
    } catch (_: Exception) {}
    onExit()
    thread(isDaemon = true, name = "PulseDesk-Shutdown-Hook") {
        Thread.sleep(200)
        kotlin.system.exitProcess(0)
    }
}

fun main() {
    // Tự động khởi động và theo dõi Spring Boot Backend Server nhúng (HTTP 8080 + TCP 8888/8887 + UDP 8889 + File 8890 + RMI 1099)
    EmbeddedServerManager.startIfNeeded()
    Runtime.getRuntime().addShutdownHook(Thread({
        EmbeddedServerManager.shutdownIfOwned()
    }, "PulseDesk-EmbeddedServer-Shutdown"))

    application {
        val windowState = rememberWindowState(
            size = DpSize(1200.dp, 720.dp),
            position = WindowPosition.Aligned(Alignment.Center)
        )

        Window(
            onCloseRequest = {
                shutdownDesktopApp { exitApplication() }
            },
            title = "PulseDesk - Hệ thống CSKH & Tư vấn nội bộ SME",
            state = windowState,
            undecorated = true,
            transparent = true,
            resizable = true
        ) {
            val transparentAwt = java.awt.Color(0, 0, 0, 0)
            LaunchedEffect(window) {
                window.background = transparentAwt
                window.contentPane.background = transparentAwt
                window.rootPane.background = transparentAwt
                window.minimumSize = java.awt.Dimension(760, 480)
            }

            PulseDeskTheme {
                val isMaximized = windowState.placement == WindowPlacement.Maximized
                val cornerRadius = if (isMaximized) 0.dp else 16.dp
                val windowShape = RoundedCornerShape(cornerRadius)

                // Khung viền bo góc ứng dụng chuẩn Light Pastel Glassmorphism
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(windowShape)
                        .background(BgNavy)
                        .then(
                            if (!isMaximized) Modifier.border(1.dp, Color(0xFFCBD5E1), windowShape)
                            else Modifier
                        )
                ) {
                    var isAuthenticated by remember { mutableStateOf(false) }
                    var loggedStaffId by remember { mutableStateOf("") }
                    var loggedUserRole by remember { mutableStateOf("Staff Member") }
                    var authInitialTab by remember { mutableStateOf(AuthTab.LOG_IN) }
                    var authInitialRole by remember { mutableStateOf(UserRole.CUSTOMER) }
                    var openFullRegisterTrigger by remember { mutableStateOf(0) }
                    var openInAppRegisterTrigger by remember { mutableStateOf(0) }

                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        // Thanh Title Bar MacOS Light Glassmorphism tích hợp WindowDraggableArea gốc siêu mượt
                        WindowDraggableArea(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .background(Color(0xFFFFFFFF))
                                    .border(0.8.dp, Color(0xFFE2E8F0))
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Nút Đóng (Đỏ)
                                Box(
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFF5F56))
                                        .clickable {
                                            shutdownDesktopApp { exitApplication() }
                                        }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                // Nút Thu nhỏ (Vàng)
                                Box(
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFFBD2E))
                                        .clickable {
                                            windowState.isMinimized = true
                                        }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                // Nút Phóng to / Thu lại (Xanh lá)
                                Box(
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF27C93F))
                                        .clickable {
                                            windowState.placement = if (windowState.placement == WindowPlacement.Maximized) {
                                                WindowPlacement.Floating
                                            } else {
                                                WindowPlacement.Maximized
                                            }
                                        }
                                )

                                Spacer(modifier = Modifier.weight(1f))

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AppLogo(size = 18.dp)
                                    Spacer(modifier = Modifier.width(7.dp))
                                    Text(
                                        text = "PulseDesk - Hệ thống CSKH & Tư vấn nội bộ SME",
                                        color = TextWhite.copy(alpha = 0.9f),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.3.sp
                                    )
                                }

                                Spacer(modifier = Modifier.weight(1f))

                                // Nút mở nhanh Giao diện Đăng ký Tài khoản (chỉ hiển thị cho Admin)
                                val isTitleAdmin = loggedUserRole.contains("Admin", ignoreCase = true) ||
                                    loggedUserRole.contains("Quản trị", ignoreCase = true)
                                if (isAuthenticated && isTitleAdmin) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(NeonTeal.copy(alpha = 0.14f))
                                            .border(0.8.dp, NeonTeal.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                            .clickable {
                                                openInAppRegisterTrigger++
                                            }
                                            .padding(horizontal = 10.dp, vertical = 3.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "✨ Tạo tài khoản",
                                            color = NeonTeal,
                                            fontSize = 11.sp,
                                            lineHeight = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        // Phần thân nội dung PulseDesk (Phủ kín 100% diện tích cửa sổ, triệt tiêu hoàn toàn vệt đen insets)
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            if (!isAuthenticated) {
                                AuthScreen(
                                    onLoginSuccess = { staffId, role ->
                                        loggedStaffId = staffId
                                        loggedUserRole = role
                                        isAuthenticated = true
                                    },
                                    initialTab = authInitialTab,
                                    initialRole = authInitialRole,
                                    openRegisterTrigger = openFullRegisterTrigger
                                )
                            } else {
                                key(loggedStaffId) {
                                    PulseDeskApp(
                                        staffId = loggedStaffId,
                                        userRole = loggedUserRole,
                                        openRegisterTrigger = openInAppRegisterTrigger,
                                        onOpenFullRegister = {
                                            val tokenToRevoke = PulseAuthApiClient.currentAuthToken
                                            PulseAuthApiClient.clearLocalSession()
                                            CoroutineScope(Dispatchers.IO).launch { PulseAuthApiClient.revokeRemoteSession(tokenToRevoke) }
                                            authInitialTab = AuthTab.REGISTER
                                            authInitialRole = UserRole.CUSTOMER
                                            openFullRegisterTrigger++
                                            isAuthenticated = false
                                        },
                                        onSwitchAccount = { newStaffId, newRole ->
                                            loggedStaffId = newStaffId
                                            loggedUserRole = newRole
                                            isAuthenticated = true
                                        },
                                        onLogOut = {
                                            val tokenToRevoke = PulseAuthApiClient.currentAuthToken
                                            PulseAuthApiClient.clearLocalSession()
                                            CoroutineScope(Dispatchers.IO).launch { PulseAuthApiClient.revokeRemoteSession(tokenToRevoke) }
                                            authInitialTab = AuthTab.LOG_IN
                                            isAuthenticated = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    WindowResizeHandles(
                        window = window,
                        isMaximized = isMaximized
                    )
                }
            }
        }
    }
}

@Composable
fun PulseDeskApp(
    staffId: String = "",
    userRole: String = "Staff Member",
    initialNavTab: DesktopNavTab = DesktopNavTab.CHATS,
    initialMainTab: MainContentTab = MainContentTab.ACTIVE_CHATS,
    openRegisterTrigger: Int = 0,
    onOpenFullRegister: () -> Unit = {},
    onSwitchAccount: (staffId: String, role: String) -> Unit = { _, _ -> },
    onLogOut: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()

    val isAdminRole = userRole.contains("Admin", ignoreCase = true) || userRole.contains("Quản trị", ignoreCase = true)
    val isCustomerRole = userRole.contains("Khách", ignoreCase = true) || userRole.contains("Customer", ignoreCase = true)

    // 1. Trạng thái điều hướng chính (Chats, AI Assistant, Settings)
    var currentNavTab by remember(initialNavTab) { mutableStateOf(initialNavTab) }

    // 2. Trạng thái tab phân loại ("Active Chats" và "Knowledge Base")
    var currentMainTab by remember(initialMainTab) { mutableStateOf(initialMainTab) }

    // 3. Trạng thái tìm kiếm
    var searchQuery by remember { mutableStateOf("") }

    // 4. Dữ liệu hội thoại thực tế từ SQLite và các tài khoản đã đăng ký
    val conversationList = remember { mutableStateListOf(*MockData.conversations.toTypedArray()) }
    var selectedConversationId by remember { mutableStateOf<String?>(null) }

    // 5. Lịch sử tin nhắn
    val chatMessages = remember {
        mutableStateMapOf<String, List<ChatMessage>>().apply {
            MockData.conversations.forEach { conv ->
                put(conv.id, MockData.getMessagesFor(conv.id))
            }
        }
    }

    // 6. Trạng thái Socket TCP, Hồ sơ Avatar cá nhân & Tương tác đa người dùng thực tế
    var userDisplayName by remember(staffId) { mutableStateOf(staffId.substringBefore("@").ifBlank { "Nhân viên CSKH" }) }
    var userAvatarSpec by remember(staffId) { mutableStateOf("") }
    var showAvatarDialog by remember { mutableStateOf(false) }
    var isTcpOnline by remember { mutableStateOf(true) }
    var isCustomerTyping by remember { mutableStateOf(false) }
    var autoReplyEnabled by remember { mutableStateOf(false) }
    var selectedKbArticle by remember { mutableStateOf<KnowledgeItem?>(null) }
    val knowledgeArticles = remember { mutableStateListOf(*MockData.knowledgeBase.toTypedArray()) }
    var showCreateKbDialog by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var showJoinGroupDialog by remember { mutableStateOf(false) }
    var showGroupMembersDialog by remember { mutableStateOf(false) }
    var showRegisterAccountDialog by remember { mutableStateOf(false) }
    var sidebarWidthRatio by remember { mutableStateOf(0.29f) }
    var isSidebarCollapsed by remember { mutableStateOf(false) }

    // Trạng thái ca trực (Shift & On-Duty) & Khóa hội thoại chống rep trùng (Ticket Claim & Lock)
    var currentShiftStatus by remember(staffId) {
        mutableStateOf(if (isCustomerRole) ShiftStatus.OFF_DUTY else ShiftStatus.ON_DUTY)
    }
    var currentShiftCode by remember(staffId) { mutableStateOf(ShiftCode.CA_SANG) }
    val conversationLocks = remember { mutableStateMapOf<String, ConversationLockStateDto>() }
    val agentShiftSessions = remember { mutableStateMapOf<String, AgentShiftStateDto>() }
    var lockNoticeMessage by remember { mutableStateOf<String?>(null) }
    var legacyDmMigrated by remember(staffId) { mutableStateOf(false) }
    var sendOutgoingMessageRef by remember(staffId) {
        mutableStateOf<((String, String, MessageSenderType, FileAttachment?) -> Unit)?>(null)
    }

    fun applySupportSnapshot(snapshot: SupportSystemSnapshot) {
        snapshot.locks.forEach { lock ->
            if (lock.conversationId.isNotBlank()) {
                conversationLocks[lock.conversationId] = lock
            }
        }
        snapshot.agents.forEach { agent ->
            if (agent.userId.isNotBlank()) {
                agentShiftSessions[PulseAuthApiClient.normalizeAccountKey(agent.userId)] = agent
            }
        }
    }

    LaunchedEffect(openRegisterTrigger) {
        if (openRegisterTrigger > 0) {
            showRegisterAccountDialog = true
        }
    }

    // Socket Client kết nối thời gian thực tới nhiều người dùng khác nhau qua Server Port 8888
    val socketClient = remember {
        PulseSocketClient(
            onMessageReceived = { msg ->
                val targetConvId = msg.conversationId.ifBlank { selectedConversationId ?: "" }
                if (targetConvId.isBlank()) return@PulseSocketClient
                val myAccountKey = PulseAuthApiClient.normalizeAccountKey(staffId)
                if (!isConversationAllowedForUser(targetConvId, isCustomerRole, myAccountKey)) {
                    return@PulseSocketClient
                }
                val finalMsg = msg.copy(conversationId = targetConvId)
                val current = chatMessages[targetConvId] ?: emptyList()
                val isDuplicate = current.any { isSemanticMessageMatch(it, finalMsg) }
                if (!isDuplicate) {
                    chatMessages[targetConvId] = current + finalMsg
                }

                val previewText = finalMsg.message.ifBlank { "[Tệp: ${finalMsg.fileAttachment?.fileName ?: "Tệp đính kèm"}]" }
                val idx = conversationList.indexOfFirst { it.id == targetConvId }
                if (idx != -1) {
                    val isCurrentChat = targetConvId == selectedConversationId
                    val updatedConv = conversationList[idx].copy(
                        lastMessage = previewText,
                        timestamp = finalMsg.timestamp,
                        unreadCount = if (isCurrentChat) 0 else if (isDuplicate) conversationList[idx].unreadCount else conversationList[idx].unreadCount + 1,
                        isOnline = true
                    )
                    if ((targetConvId.startsWith("support_") || targetConvId.startsWith("dm_")) && idx > 0) {
                        conversationList.removeAt(idx)
                        conversationList.add(0, updatedConv)
                    } else {
                        conversationList[idx] = updatedConv
                    }
                    scope.launch(Dispatchers.IO) {
                        DatabaseManager.updateConversation(updatedConv)
                        if (!isDuplicate) {
                            DatabaseManager.saveMessage(finalMsg)
                        }
                    }
                } else {
                    val isSupport = isSupportConversation(targetConvId)
                    val senderLabel = when {
                        isCustomerRole && isSupport -> CUSTOMER_FACING_SUPPORT_NAME
                        finalMsg.senderName.isNotBlank() -> finalMsg.senderName
                        finalMsg.senderType == MessageSenderType.CUSTOMER -> "Khách hàng"
                        else -> CUSTOMER_FACING_SUPPORT_NAME
                    }
                    val newConv = Conversation(
                        id = targetConvId,
                        customerName = senderLabel,
                        avatarInitials = if (isCustomerRole && isSupport) "🎧" else extractInitials(senderLabel),
                        avatarColorIndex = if (isCustomerRole && isSupport) 4 else stableAvatarColorIndex(senderLabel),
                        topic = when {
                            isSupport -> "Hỗ trợ CSKH Trực tuyến"
                            targetConvId.startsWith("dm_") -> "Trao đổi nội bộ 1-1"
                            else -> "Kênh CSKH trực tuyến"
                        },
                        lastMessage = previewText,
                        timestamp = finalMsg.timestamp,
                        unreadCount = if (targetConvId == selectedConversationId) 0 else 1,
                        isOnline = true,
                        category = ConversationCategory.UNREAD,
                        planTier = if (isSupport) "CSKH Tổng đài" else "Nội bộ"
                    )
                    conversationList.add(0, newConv)
                    if (selectedConversationId == null) {
                        selectedConversationId = newConv.id
                    }
                    scope.launch(Dispatchers.IO) {
                        DatabaseManager.updateConversation(newConv)
                        DatabaseManager.saveMessage(finalMsg)
                    }
                }

                // AI chỉ tự trả lời thay thế nhân viên khi bật Auto-Reply, đang trực ca ON_DUTY và không bị đồng nghiệp giữ khóa
                if (!isCustomerRole &&
                    isSupportConversation(targetConvId) &&
                    finalMsg.senderType == MessageSenderType.CUSTOMER &&
                    autoReplyEnabled &&
                    currentShiftStatus == ShiftStatus.ON_DUTY &&
                    finalMsg.message.isNotBlank()
                ) {
                    scope.launch {
                        delay(800)
                        val lockBefore = conversationLocks[targetConvId]
                        val lockedByOtherBefore = lockBefore?.state == TicketLockState.ASSIGNED &&
                            !PulseAuthApiClient.isSameAccount(lockBefore.assignedUserId, staffId) &&
                            !PulseAuthApiClient.isSameAccount(lockBefore.assignedInternalName, userDisplayName)
                        if (lockedByOtherBefore || currentShiftStatus != ShiftStatus.ON_DUTY) return@launch

                        val copilotRes = com.pulsedesk.network.PulseAiApiClient.generateCopilotAssist(
                            conversationId = targetConvId,
                            customerMessage = finalMsg.message,
                            ticketTopic = conversationList.find { it.id == targetConvId }?.topic ?: "CSKH",
                            userRole = if (isAdminRole) "ADMIN" else "STAFF",
                            userId = staffId
                        )
                        val suggestion = copilotRes.suggestion.trim()
                        if (suggestion.isBlank()) return@launch

                        val lockAfter = conversationLocks[targetConvId]
                        val lockedByOtherAfter = lockAfter?.state == TicketLockState.ASSIGNED &&
                            !PulseAuthApiClient.isSameAccount(lockAfter.assignedUserId, staffId) &&
                            !PulseAuthApiClient.isSameAccount(lockAfter.assignedInternalName, userDisplayName)
                        if (!lockedByOtherAfter && currentShiftStatus == ShiftStatus.ON_DUTY) {
                            sendOutgoingMessageRef?.invoke(targetConvId, suggestion, MessageSenderType.AGENT, null)
                        }
                    }
                }
            },
            onConnectionStatusChanged = { status ->
                isTcpOnline = status
            },
            onGroupSynced = { syncedGroup ->
                if (conversationList.none { it.id == syncedGroup.id || (it.isGroup && it.groupCode == syncedGroup.groupCode) }) {
                    conversationList.add(0, syncedGroup)
                    val welcomeMsg = ChatMessage(
                        id = "sync_${System.currentTimeMillis()}",
                        conversationId = syncedGroup.id,
                        senderType = MessageSenderType.SYSTEM,
                        message = "Nhóm ${syncedGroup.customerName} (Mã: ${syncedGroup.groupCode}) vừa được đồng bộ từ thành viên trực tuyến.",
                        timestamp = "Vừa xong"
                    )
                    chatMessages[syncedGroup.id] = listOf(welcomeMsg)
                    scope.launch(Dispatchers.IO) {
                        DatabaseManager.updateConversation(syncedGroup)
                        DatabaseManager.saveMessage(welcomeMsg)
                    }
                }
            },
            onConversationLockChanged = { lockDto ->
                if (lockDto.conversationId.isNotBlank()) {
                    conversationLocks[lockDto.conversationId] = lockDto
                }
            },
            onShiftStateChanged = { agentDto ->
                if (agentDto.userId.isNotBlank()) {
                    agentShiftSessions[PulseAuthApiClient.normalizeAccountKey(agentDto.userId)] = agentDto
                }
            },
            onLockViolation = { violation ->
                lockNoticeMessage = violation.message
                violation.lock?.let {
                    if (it.conversationId.isNotBlank()) {
                        conversationLocks[it.conversationId] = it
                    }
                }
            },
            onModerationBlocked = { _, msg ->
                lockNoticeMessage = msg
            },
            onSpamBlocked = { _, msg ->
                lockNoticeMessage = msg
            },
            onSpamStatusUpdated = { convId, isSpam, reason ->
                val idx = conversationList.indexOfFirst { it.id == convId }
                if (idx >= 0) {
                    conversationList[idx] = conversationList[idx].copy(
                        isSpam = isSpam,
                        spamReason = if (isSpam) reason else ""
                    )
                }
                if (!isCustomerRole && isSpam) {
                    lockNoticeMessage = "🚫 Hệ thống vừa chuyển hội thoại vào mục Spam${if (reason.isNotBlank()) " ($reason)" else ""}."
                }
            }
        )
    }

    suspend fun syncSpamConversationsFromServer() {
        if (isCustomerRole) return
        val spamItems = PulseAuthApiClient.fetchSpamConversations()
        val spamByConvId = spamItems.filter { it.spam }.associateBy { it.conversationId }
        withContext(Dispatchers.Main) {
            for (i in conversationList.indices) {
                val conv = conversationList[i]
                val rec = spamByConvId[conv.id]
                val nextSpam = rec != null
                val nextReason = rec?.reason ?: ""
                if (conv.isSpam != nextSpam || conv.spamReason != nextReason) {
                    conversationList[i] = conv.copy(isSpam = nextSpam, spamReason = nextReason)
                }
            }
        }
    }

    suspend fun pushShiftUpdate(newStatus: ShiftStatus, newCode: ShiftCode) {
        currentShiftStatus = newStatus
        currentShiftCode = newCode
        val roleTag = if (isAdminRole) "ADMIN" else "STAFF"
        PulseAuthApiClient.updateShiftStatus(
            userId = staffId,
            internalName = userDisplayName,
            role = roleTag,
            shiftCode = newCode.code,
            shiftStatus = newStatus
        )
        if (newStatus == ShiftStatus.ON_DUTY) {
            PulseUdpHeartbeatClient.startHeartbeat(staffId)
        } else {
            PulseUdpHeartbeatClient.stopHeartbeat()
        }
        applySupportSnapshot(PulseAuthApiClient.fetchSupportSnapshot())
    }

    suspend fun syncConversationHistoryFromServer(convId: String) {
        if (convId.isBlank()) return
        val remoteMsgs = PulseAuthApiClient.fetchConversationMessages(convId)
        val sqliteMsgs = withContext(Dispatchers.IO) {
            DatabaseManager.getMessagesForConversation(convId)
        }
        val currentRamMsgs = withContext(Dispatchers.Main) {
            chatMessages[convId].orEmpty()
        }
        val localMerged = mergeConversationMessages(sqliteMsgs, currentRamMsgs)
        val finalMerged = mergeConversationMessages(localMerged, remoteMsgs)
        if (finalMerged.isEmpty()) return

        val sqliteIds = sqliteMsgs.map { it.id }.toSet()
        val finalIds = finalMerged.map { it.id }.toSet()
        val missingInSqlite = finalMerged.filter { it.id !in sqliteIds }
        val obsoleteSqliteIds = sqliteIds.filter { it !in finalIds && isLocalOptimisticMessageId(it) }

        withContext(Dispatchers.Main) {
            val previousRam = chatMessages[convId].orEmpty()
            if (finalMerged != previousRam) {
                chatMessages[convId] = finalMerged
            }

            val latest = finalMerged.lastOrNull() ?: return@withContext
            val preview = latest.message.ifBlank { "[Tệp: ${latest.fileAttachment?.fileName ?: "Tệp đính kèm"}]" }
            val idx = conversationList.indexOfFirst { it.id == convId }
            var updatedConvToSave: Conversation? = null
            if (idx != -1) {
                val existing = conversationList[idx]
                val hasNewRemote = finalMerged.size > previousRam.size && previousRam.isNotEmpty()
                val newUnread = if (convId == selectedConversationId) 0 else if (hasNewRemote) existing.unreadCount + (finalMerged.size - previousRam.size) else existing.unreadCount
                if (existing.lastMessage != preview || existing.timestamp != latest.timestamp || existing.unreadCount != newUnread) {
                    val updatedConv = existing.copy(
                        lastMessage = preview,
                        timestamp = latest.timestamp,
                        unreadCount = newUnread,
                        isOnline = true
                    )
                    conversationList[idx] = updatedConv
                    updatedConvToSave = updatedConv
                }
            }

            if (missingInSqlite.isNotEmpty() || obsoleteSqliteIds.isNotEmpty() || updatedConvToSave != null) {
                withContext(Dispatchers.IO) {
                    updatedConvToSave?.let { DatabaseManager.updateConversation(it) }
                    if (obsoleteSqliteIds.isNotEmpty()) {
                        DatabaseManager.deleteMessagesByIds(obsoleteSqliteIds)
                    }
                    DatabaseManager.saveMessagesBatch(missingInSqlite)
                }
            }
        }
    }

    suspend fun syncRegisteredAccountsIntoConversations(
        autoSelectFirstReal: Boolean = false,
        includeAllHistory: Boolean = !legacyDmMigrated
    ) {
        val includeLegacyDm = !legacyDmMigrated
        val activeConvSnapshot = selectedConversationId
        val users = PulseAuthApiClient.fetchRegisteredUsers()
        val snapshot = PulseAuthApiClient.fetchSupportSnapshot()
        withContext(Dispatchers.Main) {
            applySupportSnapshot(snapshot)
        }
        if (users.isEmpty()) return

        val myAccount = users.firstOrNull { it.matchesIdentity(staffId, userDisplayName) }
        val resolvedMyName = if (myAccount != null && myAccount.fullName.isNotBlank()) {
            myAccount.fullName.trim()
        } else {
            userDisplayName
        }
        val myKey = myAccount?.canonicalKey() ?: PulseAuthApiClient.normalizeAccountKey(staffId)

        val validAccounts = users.filter { account ->
            val lowerEmail = account.email.trim().lowercase()
            val lowerStaff = account.staffId.trim().lowercase()
            lowerEmail !in setOf("staff_01@pulsedesk.vn", "admin@pulsedesk.vn") &&
                lowerStaff !in setOf("staff_01", "admin_01")
        }

        val staffAdminAccounts = validAccounts.filter { it.normalizedRole in setOf("STAFF", "ADMIN") }
        val customerAccounts = validAccounts.filter { it.normalizedRole == "CUSTOMER" }

        val savedCustomName = withContext(Dispatchers.IO) {
            DatabaseManager.getSetting("profile_name_$staffId", "")
        }

        suspend fun loadMergedSupportMessages(
            customerKey: String,
            supportId: String,
            fetchRemote: Boolean
        ): Pair<List<ChatMessage>, Set<String>> {
            val supportSqlite = DatabaseManager.getMessagesForConversation(supportId)
            val sqliteIds = supportSqlite.map { it.id }.toSet()
            val supportRemote = if (fetchRemote) {
                PulseAuthApiClient.fetchConversationMessages(supportId)
            } else {
                emptyList()
            }

            val allLegacyMsgs = if (includeLegacyDm) {
                val legacyDmIds = staffAdminAccounts.map { PulseAuthApiClient.buildDirectConversationId(customerKey, it.canonicalKey()) }
                coroutineScope {
                    legacyDmIds.map { dmId ->
                        async(Dispatchers.IO) {
                            val lSql = DatabaseManager.getMessagesForConversation(dmId)
                            val lRem = PulseAuthApiClient.fetchConversationMessages(dmId)
                            mergeConversationMessages(lSql, lRem).map { it.copy(conversationId = supportId) }
                        }
                    }.awaitAll().flatten()
                }
            } else {
                emptyList()
            }

            val baseMerged = mergeConversationMessages(supportSqlite, supportRemote)
            val combinedMerged = mergeConversationMessages(allLegacyMsgs, baseMerged)
            return combinedMerged to sqliteIds
        }

        if (isCustomerRole) {
            val supportId = buildCustomerSupportConversationId(myKey)
            val (finalMsgs, sqliteIds) = withContext(Dispatchers.IO) {
                loadMergedSupportMessages(myKey, supportId, fetchRemote = true)
            }

            withContext(Dispatchers.Main) {
                if (savedCustomName.isBlank() && myAccount != null && myAccount.fullName.isNotBlank()) {
                    userDisplayName = myAccount.bestDisplayName
                }

                // Khách hàng chỉ thấy duy nhất 1 kênh "Nhân viên tư vấn khách hàng" (ẩn mọi dm_ rời rạc)
                val legacyMockIds = setOf("conv_1", "conv_2", "conv_3", "conv_4")
                conversationList.removeAll { conv ->
                    conv.id in legacyMockIds || conv.id.startsWith("dm_") || (conv.id.startsWith("support_") && conv.id != supportId)
                }
                legacyMockIds.forEach { chatMessages.remove(it) }
                chatMessages.keys.filter { it.startsWith("dm_") }.forEach { chatMessages.remove(it) }

                val currentRamMsgs = chatMessages[supportId].orEmpty()
                val mergedAll = mergeConversationMessages(currentRamMsgs, finalMsgs)
                if (mergedAll.isNotEmpty() && mergedAll != currentRamMsgs) {
                    chatMessages[supportId] = mergedAll
                }

                val existing = conversationList.firstOrNull { it.id == supportId }
                val latestMsg = mergedAll.lastOrNull()
                val preview = latestMsg?.let { msg ->
                    msg.message.ifBlank { "[Tệp: ${msg.fileAttachment?.fileName ?: "Tệp đính kèm"}]" }
                } ?: existing?.lastMessage?.takeIf { it.isNotBlank() }
                    ?: "Nhấn để nhắn trực tiếp với Nhân viên tư vấn khách hàng"

                val unifiedConv = (existing ?: Conversation(
                    id = supportId,
                    customerName = CUSTOMER_FACING_SUPPORT_NAME,
                    avatarInitials = "🎧",
                    avatarColorIndex = 4,
                    topic = "Kênh CSKH Tổng đài · Hỗ trợ 24/7",
                    lastMessage = preview,
                    timestamp = latestMsg?.timestamp ?: "Trực tuyến",
                    unreadCount = 0,
                    isOnline = true,
                    category = ConversationCategory.ALL,
                    planTier = "CSKH Tổng đài"
                )).copy(
                    customerName = CUSTOMER_FACING_SUPPORT_NAME,
                    avatarInitials = "🎧",
                    avatarColorIndex = 4,
                    topic = "Kênh CSKH Tổng đài · Hỗ trợ 24/7",
                    lastMessage = preview,
                    timestamp = latestMsg?.timestamp ?: existing?.timestamp ?: "Trực tuyến",
                    isOnline = true
                )

                val restTop = conversationList.firstOrNull()?.id
                if (existing == null || restTop != supportId || existing != unifiedConv) {
                    conversationList.removeAll { it.id == supportId }
                    conversationList.add(0, unifiedConv)
                }

                val finalIds = mergedAll.map { it.id }.toSet()
                val toSave = mergedAll.filter { it.id !in sqliteIds }
                val toDelete = sqliteIds.filter { it !in finalIds && isLocalOptimisticMessageId(it) }
                if (toSave.isNotEmpty() || toDelete.isNotEmpty() || existing == null) {
                    withContext(Dispatchers.IO) {
                        DatabaseManager.updateConversation(unifiedConv)
                        if (toDelete.isNotEmpty()) {
                            DatabaseManager.deleteMessagesByIds(toDelete)
                        }
                        DatabaseManager.saveMessagesBatch(toSave)
                    }
                }

                legacyDmMigrated = true
                if (autoSelectFirstReal || selectedConversationId == null || !isSupportConversation(selectedConversationId)) {
                    selectedConversationId = supportId
                }
            }
            return
        }

        // Vai trò STAFF / ADMIN: Hiển thị toàn bộ kênh Khách hàng (support_*) ở trên + đồng nghiệp nội bộ (dm_*) ở dưới
        val customerLegacyDmIds = mutableSetOf<String>()
        val customerSnapshots = coroutineScope {
            customerAccounts.map { cust ->
                async(Dispatchers.IO) {
                    val custKey = cust.canonicalKey()
                    staffAdminAccounts.forEach { st ->
                        customerLegacyDmIds.add(PulseAuthApiClient.buildDirectConversationId(custKey, st.canonicalKey()))
                    }
                    val supportId = buildCustomerSupportConversationId(custKey)
                    val fetchRemote = includeAllHistory || supportId == activeConvSnapshot
                    val (merged, sqliteIds) = loadMergedSupportMessages(custKey, supportId, fetchRemote = fetchRemote)
                    Triple(cust, supportId, merged to sqliteIds)
                }
            }.awaitAll()
        }

        val colleagueAccounts = staffAdminAccounts.filter { account ->
            val isSelf = (myAccount != null && account.canonicalKey() == myAccount.canonicalKey()) ||
                account.matchesIdentity(staffId, resolvedMyName)
            !isSelf
        }

        val colleagueSnapshots = coroutineScope {
            colleagueAccounts.map { peer ->
                async(Dispatchers.IO) {
                    val directId = PulseAuthApiClient.buildDirectConversationId(myKey, peer.canonicalKey())
                    val sqliteMsgs = DatabaseManager.getMessagesForConversation(directId)
                    val remoteMsgs = if (includeAllHistory || directId == activeConvSnapshot) {
                        PulseAuthApiClient.fetchConversationMessages(directId)
                    } else {
                        emptyList()
                    }
                    val merged = mergeConversationMessages(sqliteMsgs, remoteMsgs)
                    Triple(peer, directId, merged to sqliteMsgs.map { it.id }.toSet())
                }
            }.awaitAll()
        }

        withContext(Dispatchers.Main) {
            if (savedCustomName.isBlank() && myAccount != null && myAccount.fullName.isNotBlank()) {
                userDisplayName = myAccount.bestDisplayName
            }

            val myMarker = "__${myKey}"
            val myPrefix = "dm_${myKey}__"
            val legacyMockIds = setOf("conv_1", "conv_2", "conv_3", "conv_4")
            conversationList.removeAll { conv ->
                val isMock = conv.id in legacyMockIds ||
                    conv.id.contains("staff_01_pulsedesk_vn") ||
                    conv.id.contains("admin_pulsedesk_vn")
                val isMigratedCustomerDm = conv.id in customerLegacyDmIds
                val isOtherUserDm = conv.id.startsWith("dm_") && !conv.id.startsWith(myPrefix) && !conv.id.endsWith(myMarker)
                isMock || isMigratedCustomerDm || isOtherUserDm
            }
            legacyMockIds.forEach { chatMessages.remove(it) }
            customerLegacyDmIds.forEach { chatMessages.remove(it) }

            val orderedConvs = mutableListOf<Conversation>()
            val convsToSave = mutableListOf<Conversation>()
            val msgsToSave = mutableListOf<ChatMessage>()
            val msgsToDelete = mutableListOf<String>()

            // 1. Kênh hỗ trợ Khách hàng (support_*) — ưu tiên lên đầu theo trạng thái chờ / có tin nhắn
            val sortedCustomers = customerSnapshots.sortedWith(
                compareBy<Triple<PulseAuthApiClient.RegisteredAccountInfo, String, Pair<List<ChatMessage>, Set<String>>>> { (_, sId, _) ->
                    val lock = conversationLocks[sId]
                    val assignedMine = lock?.state == TicketLockState.ASSIGNED &&
                        (PulseAuthApiClient.isSameAccount(lock.assignedUserId, staffId) ||
                            PulseAuthApiClient.isSameAccount(lock.assignedInternalName, resolvedMyName))
                    when {
                        assignedMine -> 0
                        lock == null || lock.state == TicketLockState.WAITING -> 1
                        lock.state == TicketLockState.ASSIGNED -> 2
                        else -> 3
                    }
                }.thenBy { it.third.first.isEmpty() }
                    .thenBy { it.first.bestDisplayName.lowercase() }
            )

            sortedCustomers.forEach { (cust, supportId, msgPair) ->
                val (loadedMerged, sqliteIds) = msgPair
                val currentRam = chatMessages[supportId].orEmpty()
                val finalMerged = mergeConversationMessages(currentRam, loadedMerged)
                if (finalMerged.isNotEmpty() && finalMerged != currentRam) {
                    chatMessages[supportId] = finalMerged
                }
                val finalIds = finalMerged.map { it.id }.toSet()
                msgsToSave.addAll(finalMerged.filter { it.id !in sqliteIds })
                msgsToDelete.addAll(sqliteIds.filter { it !in finalIds && isLocalOptimisticMessageId(it) })

                val existing = conversationList.firstOrNull { it.id == supportId }
                val latestMsg = finalMerged.lastOrNull()
                val preview = latestMsg?.let { msg ->
                    msg.message.ifBlank { "[Tệp: ${msg.fileAttachment?.fileName ?: "Tệp đính kèm"}]" }
                } ?: existing?.lastMessage?.takeIf { it.isNotBlank() }
                    ?: "Nhấn Tiếp nhận để tư vấn khách hàng ${cust.bestDisplayName}"
                val custName = cust.bestDisplayName
                val conv = (existing ?: Conversation(
                    id = supportId,
                    customerName = custName,
                    avatarInitials = extractInitials(custName),
                    avatarColorIndex = stableAvatarColorIndex(custName),
                    topic = "Khách hàng · Hỗ trợ CSKH",
                    lastMessage = preview,
                    timestamp = latestMsg?.timestamp ?: "Sẵn sàng",
                    unreadCount = 0,
                    isOnline = true,
                    category = ConversationCategory.ALL,
                    customerEmail = cust.email,
                    planTier = "Khách hàng"
                )).copy(
                    customerName = custName,
                    avatarInitials = extractInitials(custName),
                    avatarColorIndex = stableAvatarColorIndex(custName),
                    topic = "Khách hàng · Hỗ trợ CSKH",
                    lastMessage = preview,
                    timestamp = latestMsg?.timestamp ?: existing?.timestamp ?: "Sẵn sàng",
                    isOnline = true,
                    customerEmail = cust.email,
                    planTier = "Khách hàng"
                )
                orderedConvs.add(conv)
                if (finalMerged.isNotEmpty() || existing != null) {
                    convsToSave.add(conv)
                }
            }

            // 2. Kênh trao đổi nội bộ giữa Staff / Admin (dm_*)
            val sortedColleagues = colleagueSnapshots.sortedWith(
                compareBy<Triple<PulseAuthApiClient.RegisteredAccountInfo, String, Pair<List<ChatMessage>, Set<String>>>> {
                    it.third.first.isEmpty()
                }.thenBy { it.first.bestDisplayName.lowercase() }
            )

            sortedColleagues.forEach { (peer, directId, msgPair) ->
                val (loadedMerged, sqliteIds) = msgPair
                val currentRam = chatMessages[directId].orEmpty()
                val finalMerged = mergeConversationMessages(currentRam, loadedMerged)
                if (finalMerged.isNotEmpty() && finalMerged != currentRam) {
                    chatMessages[directId] = finalMerged
                }
                val finalIds = finalMerged.map { it.id }.toSet()
                msgsToSave.addAll(finalMerged.filter { it.id !in sqliteIds })
                msgsToDelete.addAll(sqliteIds.filter { it !in finalIds && isLocalOptimisticMessageId(it) })

                val roleLabel = if (peer.normalizedRole == "ADMIN") "Quản trị viên (Admin)" else "Nhân viên CSKH (Staff)"
                val peerName = peer.bestDisplayName
                val existing = conversationList.firstOrNull { it.id == directId }
                val latestMsg = finalMerged.lastOrNull()
                val preview = latestMsg?.let { msg ->
                    msg.message.ifBlank { "[Tệp: ${msg.fileAttachment?.fileName ?: "Tệp đính kèm"}]" }
                } ?: existing?.lastMessage?.takeIf { it.isNotBlank() }
                    ?: "Trao đổi nội bộ với $peerName"

                val conv = (existing ?: Conversation(
                    id = directId,
                    customerName = peerName,
                    avatarInitials = extractInitials(peerName),
                    avatarColorIndex = stableAvatarColorIndex(peerName),
                    topic = "$roleLabel · Trao đổi nội bộ",
                    lastMessage = preview,
                    timestamp = latestMsg?.timestamp ?: "Sẵn sàng",
                    unreadCount = 0,
                    isOnline = true,
                    isVip = peer.normalizedRole == "ADMIN",
                    category = ConversationCategory.ALL,
                    customerEmail = peer.email,
                    planTier = roleLabel
                )).copy(
                    customerName = peerName,
                    avatarInitials = extractInitials(peerName),
                    avatarColorIndex = stableAvatarColorIndex(peerName),
                    topic = "$roleLabel · Trao đổi nội bộ",
                    lastMessage = preview,
                    timestamp = latestMsg?.timestamp ?: existing?.timestamp ?: "Sẵn sàng",
                    isOnline = true,
                    customerEmail = peer.email,
                    planTier = roleLabel
                )
                orderedConvs.add(conv)
                if (finalMerged.isNotEmpty() || existing != null) {
                    convsToSave.add(conv)
                }
            }

            if (orderedConvs.isNotEmpty()) {
                val managedIds = orderedConvs.map { it.id }.toSet()
                val currentTop = conversationList.take(orderedConvs.size)
                if (currentTop != orderedConvs || conversationList.drop(orderedConvs.size).any { it.id in managedIds }) {
                    conversationList.removeAll { it.id in managedIds }
                    conversationList.addAll(0, orderedConvs)
                }
            }

            if (msgsToSave.isNotEmpty() || msgsToDelete.isNotEmpty() || convsToSave.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    convsToSave.forEach { DatabaseManager.updateConversation(it) }
                    if (msgsToDelete.isNotEmpty()) {
                        DatabaseManager.deleteMessagesByIds(msgsToDelete)
                    }
                    DatabaseManager.saveMessagesBatch(msgsToSave)
                }
            }

            legacyDmMigrated = true
            if (autoSelectFirstReal && orderedConvs.isNotEmpty()) {
                val preferred = orderedConvs.firstOrNull { isSupportConversation(it.id) && !chatMessages[it.id].isNullOrEmpty() }
                    ?: orderedConvs.firstOrNull { isSupportConversation(it.id) }
                    ?: orderedConvs.first()
                val validSelection = selectedConversationId != null && conversationList.any { it.id == selectedConversationId }
                if (!validSelection) {
                    selectedConversationId = preferred.id
                }
            }
        }
    }

    // Tải dữ liệu bền vững từ SQLite trên Dispatchers.IO + kết nối Socket đa người dùng
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val savedName = DatabaseManager.getSetting("profile_name_$staffId", "")
            val savedAvatar = DatabaseManager.getSetting("profile_avatar_$staffId", "")
            val dbConvs = DatabaseManager.getAllConversations()
            val dbMsgs = dbConvs.associate { it.id to DatabaseManager.getMessagesForConversation(it.id) }
            val dbKb = DatabaseManager.getAllKnowledgeArticles()
            withContext(Dispatchers.Main) {
                if (savedName.isNotBlank()) userDisplayName = savedName
                if (savedAvatar.isNotBlank()) userAvatarSpec = savedAvatar
                if (dbConvs.isNotEmpty()) {
                    conversationList.clear()
                    conversationList.addAll(dbConvs)
                    if (dbConvs.none { it.id == selectedConversationId }) {
                        selectedConversationId = dbConvs.firstOrNull { !it.isGroup }?.id
                    }
                }
                dbMsgs.forEach { (id, msgs) ->
                    if (msgs.isNotEmpty()) chatMessages[id] = msgs
                }
                if (dbKb.isNotEmpty()) {
                    knowledgeArticles.clear()
                    knowledgeArticles.addAll(dbKb)
                }
            }
        }
        syncRegisteredAccountsIntoConversations(autoSelectFirstReal = true)
        if (!isCustomerRole) {
            PulseAuthApiClient.updateShiftStatus(
                userId = staffId,
                internalName = userDisplayName,
                role = if (isAdminRole) "ADMIN" else "STAFF",
                shiftCode = currentShiftCode.code,
                shiftStatus = currentShiftStatus
            )
            if (currentShiftStatus == ShiftStatus.ON_DUTY) {
                PulseUdpHeartbeatClient.startHeartbeat(staffId)
            }
        }
        val ep = ServerEndpointConfig.current
        socketClient.connect(host = ep.host, port = ep.tcpPort)
    }

    var activeSocketTarget by remember {
        val ep = ServerEndpointConfig.current
        mutableStateOf(ep.host to ep.tcpPort)
    }
    LaunchedEffect(Unit) {
        ServerEndpointConfig.endpoint.collect { ep ->
            val target = ep.host to ep.tcpPort
            if (target != activeSocketTarget) {
                activeSocketTarget = target
                socketClient.connect(host = ep.host, port = ep.tcpPort)
            }
        }
    }

    LaunchedEffect(staffId) {
        while (true) {
            delay(30_000L)
            syncRegisteredAccountsIntoConversations(autoSelectFirstReal = false, includeAllHistory = false)
            syncSpamConversationsFromServer()
        }
    }

    LaunchedEffect(staffId, isCustomerRole) {
        if (!isCustomerRole && staffId.isNotBlank()) {
            delay(1_200L)
            syncSpamConversationsFromServer()
        }
    }

    LaunchedEffect(isCustomerRole, currentMainTab, conversationList.size) {
        if (!isCustomerRole && currentMainTab == MainContentTab.KNOWLEDGE_BASE) {
            currentMainTab = MainContentTab.ACTIVE_CHATS
        } else if (isCustomerRole && (currentMainTab == MainContentTab.GROUP_CHATS || currentMainTab == MainContentTab.SPAM_CHATS)) {
            currentMainTab = MainContentTab.ACTIVE_CHATS
        }
        val selectedConv = conversationList.find { it.id == selectedConversationId }
        if (currentMainTab == MainContentTab.GROUP_CHATS && selectedConv?.isGroup != true) {
            selectedConversationId = conversationList.firstOrNull { it.isGroup }?.id
        } else if (currentMainTab == MainContentTab.SPAM_CHATS && (selectedConv == null || !selectedConv.isSpam || selectedConv.isGroup)) {
            selectedConversationId = conversationList.firstOrNull { !it.isGroup && it.isSpam }?.id
        } else if (currentMainTab == MainContentTab.ACTIVE_CHATS &&
            (selectedConv == null || selectedConv.isGroup || (!isCustomerRole && selectedConv.isSpam))
        ) {
            selectedConversationId = conversationList.firstOrNull { !it.isGroup && (isCustomerRole || !it.isSpam) }?.id
        }
    }

    LaunchedEffect(isTcpOnline, staffId, currentShiftStatus, currentShiftCode) {
        if (isTcpOnline && !isCustomerRole && staffId.isNotBlank()) {
            socketClient.sendShiftStatus(
                userId = staffId,
                internalName = userDisplayName,
                role = if (isAdminRole) "ADMIN" else "STAFF",
                shiftCode = currentShiftCode.code,
                shiftStatus = currentShiftStatus
            )
        }
    }

    LaunchedEffect(selectedConversationId) {
        val activeConvId = selectedConversationId ?: return@LaunchedEffect
        if (activeConvId.startsWith("dm_") || activeConvId.startsWith("support_")) {
            while (true) {
                syncConversationHistoryFromServer(activeConvId)
                val snap = PulseAuthApiClient.fetchSupportSnapshot()
                withContext(Dispatchers.Main) { applySupportSnapshot(snap) }
                delay(10_000L)
            }
        } else {
            syncConversationHistoryFromServer(activeConvId)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            PulseUdpHeartbeatClient.stopHeartbeat()
            socketClient.disconnect()
        }
    }

    fun dispatchOutgoingMessage(
        convId: String,
        text: String,
        senderType: MessageSenderType,
        attachment: FileAttachment? = null
    ) {
        if (convId.isBlank()) return
        val cleanText = text.trim()
        if (cleanText.isBlank() && attachment == null) return
        val effectiveSenderType = if (isCustomerRole) MessageSenderType.CUSTOMER else senderType
        val roleTag = when {
            isCustomerRole -> "CUSTOMER"
            isAdminRole -> "ADMIN"
            else -> "STAFF"
        }

        fun sendValidatedNow() {
            val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val wireText = if (attachment != null && cleanText == attachment.fileName) "" else cleanText
            val newMsg = ChatMessage(
                id = "msg_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}",
                conversationId = convId,
                senderType = effectiveSenderType,
                message = cleanText,
                timestamp = nowTime,
                fileAttachment = attachment,
                senderName = userDisplayName,
                senderAvatar = userAvatarSpec
            )

            val currentList = chatMessages[convId] ?: emptyList()
            chatMessages[convId] = currentList + newMsg

            val preview = cleanText.ifBlank { "[Tệp: ${attachment?.fileName ?: "Tệp đính kèm"}]" }
            val idx = conversationList.indexOfFirst { it.id == convId }
            if (idx != -1) {
                val updatedConv = conversationList[idx].copy(
                    lastMessage = preview,
                    timestamp = nowTime,
                    unreadCount = 0
                )
                conversationList[idx] = updatedConv
                scope.launch(Dispatchers.IO) {
                    DatabaseManager.updateConversation(updatedConv)
                    DatabaseManager.saveMessage(newMsg)
                }
            } else {
                scope.launch(Dispatchers.IO) { DatabaseManager.saveMessage(newMsg) }
            }

            val sentViaTcp = socketClient.sendMessage(
                conversationId = convId,
                sender = effectiveSenderType,
                text = wireText,
                senderId = staffId,
                senderName = userDisplayName,
                senderAvatar = userAvatarSpec,
                attachment = attachment,
                messageId = newMsg.id,
                shiftCode = currentShiftCode.code,
                role = roleTag
            )
            if (!sentViaTcp) {
                scope.launch {
                    val httpRes = PulseAuthApiClient.sendMessageViaHttp(
                        conversationId = convId,
                        messageId = newMsg.id,
                        senderName = userDisplayName,
                        senderType = roleTag,
                        content = wireText,
                        shiftCode = currentShiftCode.code,
                        attachment = attachment
                    )
                    httpRes.lock?.let { conversationLocks[convId] = it }
                    if (!httpRes.success && httpRes.message.isNotBlank()) {
                        lockNoticeMessage = httpRes.message
                    }
                }
            }
        }

        if (!isCustomerRole && isSupportConversation(convId)) {
            if (currentShiftStatus != ShiftStatus.ON_DUTY) {
                lockNoticeMessage = "Bạn cần bật trạng thái 'Đang trực ca (ON_DUTY)' trước khi phản hồi khách hàng."
                return
            }
            val currentLock = conversationLocks[convId]
            val isMine = currentLock?.state == TicketLockState.ASSIGNED &&
                (PulseAuthApiClient.isSameAccount(currentLock.assignedUserId, staffId) ||
                    PulseAuthApiClient.isSameAccount(currentLock.assignedInternalName, userDisplayName))
            if (currentLock?.state == TicketLockState.ASSIGNED && !isMine) {
                lockNoticeMessage = "Hội thoại này đang được ${currentLock.assignedInternalName} giữ quyền trả lời!"
                return
            }
            if (!isMine) {
                scope.launch {
                    val claimRes = PulseAuthApiClient.claimConversation(
                        convId, staffId, userDisplayName, roleTag, currentShiftCode.code
                    )
                    claimRes.lock?.let { conversationLocks[convId] = it }
                    if (!claimRes.success) {
                        lockNoticeMessage = claimRes.message.ifBlank {
                            "Không thể gửi tin: Hội thoại đã được tư vấn viên khác tiếp nhận."
                        }
                        return@launch
                    }
                    lockNoticeMessage = null
                    sendValidatedNow()
                }
                return
            }
        }

        lockNoticeMessage = null
        sendValidatedNow()
    }

    sendOutgoingMessageRef = ::dispatchOutgoingMessage

    fun handleSendMessage(text: String, senderType: MessageSenderType, attachment: FileAttachment? = null) {
        val convId = selectedConversationId ?: return
        dispatchOutgoingMessage(convId, text, senderType, attachment)
    }

    val selectedConversation = conversationList.find { it.id == selectedConversationId }
    val activeMessages = selectedConversationId?.let { chatMessages[it] } ?: emptyList()

    val filteredConversations by remember {
        derivedStateOf {
            conversationList.filter { conv ->
                searchQuery.isBlank() ||
                        conv.customerName.contains(searchQuery, true) ||
                        conv.topic.contains(searchQuery, true) ||
                        conv.lastMessage.contains(searchQuery, true)
            }
        }
    }

    PulseDeskRootBackground {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp)
        ) {
            val totalWidthDp = maxWidth.value.coerceAtLeast(760f)
            val maxAllowedSidebarDp = (totalWidthDp - 420f).coerceIn(220f, 500f)
            val effectiveSidebarWidthDp = (totalWidthDp * sidebarWidthRatio).coerceIn(220f, maxAllowedSidebarDp)
            val sidebarScale = (effectiveSidebarWidthDp / 310f).coerceIn(0.86f, 1.22f)

            Row(
                modifier = Modifier.fillMaxSize()
            ) {
            // ==================== PANEL BÊN TRÁI (LEFT SIDEBAR) ====================
            if (!isSidebarCollapsed) {
            Column(
                modifier = Modifier
                    .width(effectiveSidebarWidthDp.dp)
                    .fillMaxHeight()
                    .glassmorphism(shape = RoundedCornerShape(24.dp), shadowElevation = 18.dp)
                    .padding(14.dp)
            ) {
                // 1. Header (Logo "PulseDesk" & Profile Capsule linh hoạt theo tỷ lệ khung)
                val isCompactSidebar = effectiveSidebarWidthDp < 280f
                val profileAvatarSize = (32f * sidebarScale).coerceIn(28f, 36f).dp
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (effectiveSidebarWidthDp >= 255f) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = (10f * sidebarScale).dp)
                        ) {
                            AppLogo(size = (26f * sidebarScale).dp)
                            Spacer(modifier = Modifier.width(if (isCompactSidebar) 6.dp else 8.dp))
                            Text(
                                text = "PulseDesk",
                                color = TextWhite,
                                fontSize = (16.5f * sidebarScale).sp,
                                lineHeight = (18f * sidebarScale).sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.2.sp,
                                maxLines = 1
                            )
                        }
                    } else {
                        AppLogo(size = 24.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                    }

                    val isOnlineNow = isTcpOnline

                    // Thanh Profile Capsule co giãn linh hoạt theo độ rộng Sidebar
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .widthIn(max = 250.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xFFF1F5F9))
                            .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(22.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { showAvatarDialog = true }
                                .padding(end = 4.dp)
                        ) {
                            // Avatar với Chấm xanh Online phát sáng ở góc dưới phải (lệch nhẹ không che chữ)
                            Box(
                                modifier = Modifier.size(profileAvatarSize),
                                contentAlignment = Alignment.Center
                            ) {
                                UserAvatarBadge(
                                    avatarSpec = userAvatarSpec,
                                    fallbackName = userDisplayName,
                                    size = profileAvatarSize,
                                    borderColor = Color(0xFF38BDF8)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .align(Alignment.BottomEnd)
                                        .offset(x = 1.dp, y = 1.dp)
                                        .clip(CircleShape)
                                        .background(Color.White)
                                        .padding(1.5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                            .background(if (isOnlineNow) NeonGreen else StatusError)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = userDisplayName,
                                    color = TextWhite,
                                    fontSize = (12f * sidebarScale).coerceIn(11f, 13.5f).sp,
                                    lineHeight = (13.5f * sidebarScale).sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                val roleShortLabel = when {
                                    isAdminRole -> "Admin"
                                    isCustomerRole -> "Khách hàng"
                                    else -> "Staff CSKH"
                                }
                                Text(
                                    text = if (isOnlineNow) "● $roleShortLabel" else "○ Ngoại tuyến",
                                    color = if (isOnlineNow) NeonGreen else TextDim,
                                    fontSize = (10f * sidebarScale).coerceIn(9.5f, 11f).sp,
                                    lineHeight = (11.5f * sidebarScale).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        // Đường gạch ngăn cách mỏng tinh tế
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(16.dp)
                                .background(Color(0xFFCBD5E1))
                        )

                        Spacer(modifier = Modifier.width(6.dp))

                        // Nút Đăng xuất
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFE2E8F0))
                                .clickable { onLogOut() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Logout,
                                contentDescription = "Log Out",
                                tint = TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }

                // 1b. Thanh Quản lý Ca trực (Shift & On-Duty) dành riêng cho Staff & Admin
                if (!isCustomerRole) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFFF1F5F9))
                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val shiftAccent = when (currentShiftStatus) {
                            ShiftStatus.ON_DUTY -> NeonTeal
                            ShiftStatus.BREAK -> AmberVip
                            ShiftStatus.OFF_DUTY -> TextDim
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(shiftAccent.copy(alpha = 0.14f))
                                .border(0.8.dp, shiftAccent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .clickable {
                                    val nextStatus = when (currentShiftStatus) {
                                        ShiftStatus.ON_DUTY -> ShiftStatus.BREAK
                                        ShiftStatus.BREAK -> ShiftStatus.OFF_DUTY
                                        ShiftStatus.OFF_DUTY -> ShiftStatus.ON_DUTY
                                    }
                                    scope.launch { pushShiftUpdate(nextStatus, currentShiftCode) }
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${currentShiftStatus.badgeIcon} ${currentShiftStatus.label}",
                                color = shiftAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFFFFFFF))
                                .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                                .clickable {
                                    val codes = ShiftCode.entries
                                    val nextCode = codes[(codes.indexOf(currentShiftCode) + 1) % codes.size]
                                    scope.launch { pushShiftUpdate(currentShiftStatus, nextCode) }
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val shortShift = when (currentShiftCode) {
                                ShiftCode.CA_SANG -> "Ca sáng"
                                ShiftCode.CA_CHIEU -> "Ca chiều"
                                ShiftCode.CA_TOI -> "Ca tối"
                            }
                            Text(
                                text = shortShift,
                                color = NeonCyan,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 2. Search Bar dạng Pill tròn
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(19.dp))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            tint = TextDim,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                val searchPlaceholder = when (currentMainTab) {
                                    MainContentTab.ACTIVE_CHATS -> if (isCustomerRole) "Tìm kênh hỗ trợ CSKH..." else "Tìm khách hàng, đồng nghiệp..."
                                    MainContentTab.GROUP_CHATS -> "Tìm nhóm chat..."
                                    MainContentTab.SPAM_CHATS -> "Tìm hội thoại trong mục Spam..."
                                    MainContentTab.KNOWLEDGE_BASE -> "Tìm chính sách, hướng dẫn..."
                                }
                                Text(
                                    text = searchPlaceholder,
                                    color = TextDim,
                                    fontSize = 12.5.sp
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                textStyle = TextStyle(color = TextWhite, fontSize = 12.5.sp),
                                cursorBrush = SolidColor(NeonCyan),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 3. Category Tabs tinh gọn (2 tab rõ ràng theo vai trò)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Tab 1: Hội thoại / Hỗ trợ CSKH
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                currentMainTab = MainContentTab.ACTIVE_CHATS
                                val currentSel = conversationList.find { it.id == selectedConversationId }
                                if (currentSel == null || currentSel.isGroup || (!isCustomerRole && currentSel.isSpam)) {
                                    selectedConversationId = conversationList.find { !it.isGroup && (isCustomerRole || !it.isSpam) }?.id
                                }
                            }
                            .padding(bottom = 6.dp)
                    ) {
                        Text(
                            text = if (isCustomerRole) "Hỗ trợ CSKH" else "Hội thoại",
                            color = if (currentMainTab == MainContentTab.ACTIVE_CHATS) TextWhite else TextDim,
                            fontSize = 12.5.sp,
                            fontWeight = if (currentMainTab == MainContentTab.ACTIVE_CHATS) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        if (currentMainTab == MainContentTab.ACTIVE_CHATS) {
                            Box(
                                modifier = Modifier
                                    .width(48.dp)
                                    .height(2.5.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(NeonCyan)
                            )
                        } else {
                            Box(modifier = Modifier.height(2.5.dp))
                        }
                    }

                    if (!isCustomerRole) {
                        // Tab 2 (Staff/Admin): Nhóm nội bộ (Tài liệu RAG được gộp chung vào hub Tri thức)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    currentMainTab = MainContentTab.GROUP_CHATS
                                    if (conversationList.find { it.id == selectedConversationId }?.isGroup != true) {
                                        selectedConversationId = conversationList.find { it.isGroup }?.id
                                    }
                                }
                                .padding(bottom = 6.dp)
                        ) {
                            Text(
                                text = "Nhóm (${conversationList.count { it.isGroup }})",
                                color = if (currentMainTab == MainContentTab.GROUP_CHATS) TextWhite else TextDim,
                                fontSize = 12.5.sp,
                                fontWeight = if (currentMainTab == MainContentTab.GROUP_CHATS) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            if (currentMainTab == MainContentTab.GROUP_CHATS) {
                                Box(
                                    modifier = Modifier
                                        .width(52.dp)
                                        .height(2.5.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(NeonPurple)
                                )
                            } else {
                                Box(modifier = Modifier.height(2.5.dp))
                            }
                        }

                        // Tab 3 (Staff/Admin): Mục Spam (Hội thoại bị hệ thống tự động lọc hoặc gắn nhãn Spam)
                        val spamCount = conversationList.count { !it.isGroup && it.isSpam }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    currentMainTab = MainContentTab.SPAM_CHATS
                                    val currentSel = conversationList.find { it.id == selectedConversationId }
                                    if (currentSel == null || !currentSel.isSpam || currentSel.isGroup) {
                                        selectedConversationId = conversationList.find { !it.isGroup && it.isSpam }?.id
                                    }
                                    scope.launch { syncSpamConversationsFromServer() }
                                }
                                .padding(bottom = 6.dp)
                        ) {
                            Text(
                                text = if (spamCount > 0) "Spam ($spamCount)" else "Spam",
                                color = when {
                                    currentMainTab == MainContentTab.SPAM_CHATS -> StatusError
                                    spamCount > 0 -> StatusError.copy(alpha = 0.85f)
                                    else -> TextDim
                                },
                                fontSize = 12.5.sp,
                                fontWeight = if (currentMainTab == MainContentTab.SPAM_CHATS || spamCount > 0) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            if (currentMainTab == MainContentTab.SPAM_CHATS) {
                                Box(
                                    modifier = Modifier
                                        .width(46.dp)
                                        .height(2.5.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(StatusError)
                                )
                            } else {
                                Box(modifier = Modifier.height(2.5.dp))
                            }
                        }
                    } else {
                        // Tab 2 (Khách hàng): Chính sách CSKH
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { currentMainTab = MainContentTab.KNOWLEDGE_BASE }
                                .padding(bottom = 6.dp)
                        ) {
                            Text(
                                text = "Chính sách",
                                color = if (currentMainTab == MainContentTab.KNOWLEDGE_BASE) TextWhite else TextDim,
                                fontSize = 12.5.sp,
                                fontWeight = if (currentMainTab == MainContentTab.KNOWLEDGE_BASE) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            if (currentMainTab == MainContentTab.KNOWLEDGE_BASE) {
                                Box(
                                    modifier = Modifier
                                        .width(56.dp)
                                        .height(2.5.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(NeonTeal)
                                )
                            } else {
                                Box(modifier = Modifier.height(2.5.dp))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 4. Danh sách các cuộc hội thoại (LazyColumn) hoặc Knowledge Base
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (currentMainTab == MainContentTab.ACTIVE_CHATS ||
                        currentMainTab == MainContentTab.GROUP_CHATS ||
                        currentMainTab == MainContentTab.SPAM_CHATS
                    ) {
                        val isShowingGroups = currentMainTab == MainContentTab.GROUP_CHATS
                        val isShowingSpam = currentMainTab == MainContentTab.SPAM_CHATS
                        val displayedConversations = filteredConversations.filter {
                            when {
                                isShowingGroups -> it.isGroup
                                isShowingSpam -> !it.isGroup && it.isSpam
                                else -> !it.isGroup && (isCustomerRole || !it.isSpam)
                            }
                        }

                        Column(modifier = Modifier.fillMaxSize()) {
                            // Thanh công cụ Nhóm (Chỉ Staff/Admin được Tạo nhóm mới; Khách hàng dùng Nhập mã nhóm)
                            if (isShowingGroups) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (!isCustomerRole) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(NeonPurple.copy(alpha = 0.14f))
                                                .border(0.8.dp, NeonPurple.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                                .clickable { showCreateGroupDialog = true }
                                                .padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("+ Tạo nhóm mới", color = NeonPurple, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xFFF1F5F9))
                                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                                            .clickable { showJoinGroupDialog = true }
                                            .padding(vertical = 6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (isCustomerRole) "🔑 Nhập mã nhóm để vào phòng hỗ trợ" else "🔑 Nhập mã nhóm",
                                            color = TextMuted,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }

                            if (isShowingSpam && displayedConversations.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "🛡️ Mục Spam đang trống\nHội thoại bị gửi dồn dập, lặp nội dung hoặc chứa tin rác quảng cáo sẽ tự động chuyển vào đây.",
                                        color = TextDim,
                                        fontSize = 12.sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                            } else {
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(items = displayedConversations, key = { it.id }) { conv ->
                                    val peerAvatarSpec = (chatMessages[conv.id] ?: emptyList())
                                        .lastOrNull { msg ->
                                            val sender = msg.senderName.trim()
                                            msg.senderType != MessageSenderType.SYSTEM &&
                                                msg.senderAvatar.isNotBlank() &&
                                                (sender.isBlank() || !PulseAuthApiClient.isSameAccount(sender, userDisplayName))
                                        }?.senderAvatar.orEmpty()
                                    ConversationListCard(
                                        conversation = conv,
                                        isSelected = conv.id == selectedConversationId,
                                        peerAvatarSpec = if (isCustomerRole && isSupportConversation(conv.id)) "preset:4:🎧" else peerAvatarSpec,
                                        lockState = conversationLocks[conv.id],
                                        currentStaffIdentity = staffId,
                                        showSupportLockBadge = !isCustomerRole,
                                        onClick = {
                                            selectedConversationId = conv.id
                                            val index = conversationList.indexOfFirst { it.id == conv.id }
                                            if (index != -1 && conversationList[index].unreadCount > 0) {
                                                conversationList[index] = conversationList[index].copy(unreadCount = 0)
                                                scope.launch(Dispatchers.IO) { DatabaseManager.markAsRead(conv.id) }
                                            }
                                        }
                                    )
                                }
                            }
                            }
                        }
                    } else {
                        // Knowledge Base / Chính sách Screen (phân quyền Admin/Staff/Khách hàng)
                        val visibleArticles = if (isCustomerRole) {
                            knowledgeArticles.filter { !it.category.contains("Nội bộ", ignoreCase = true) }
                        } else {
                            knowledgeArticles
                        }
                        KnowledgeBaseScreen(
                            articles = visibleArticles,
                            searchQuery = searchQuery,
                            onArticleClick = { selectedKbArticle = it },
                            onApplyToChat = { article ->
                                if (!isCustomerRole) {
                                    handleSendMessage("[Tài liệu: ${article.title}]\n${article.summary}", MessageSenderType.AGENT)
                                    currentNavTab = DesktopNavTab.CHATS
                                    currentMainTab = if (selectedConversation?.isGroup == true) MainContentTab.GROUP_CHATS else MainContentTab.ACTIVE_CHATS
                                }
                            },
                            onCreateClick = { if (isAdminRole) showCreateKbDialog = true },
                            canCreateArticle = isAdminRole,
                            canApplyToChat = !isCustomerRole
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 5. Bottom Navigation Bar tinh gọn
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Mục Chat
                    val isChats = currentNavTab == DesktopNavTab.CHATS
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable {
                                currentNavTab = DesktopNavTab.CHATS
                                if (!isCustomerRole && currentMainTab == MainContentTab.KNOWLEDGE_BASE) {
                                    currentMainTab = MainContentTab.ACTIVE_CHATS
                                }
                            }
                            .padding(2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isChats) Color(0x220D9488) else Color.Transparent)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = "Chat",
                                tint = if (isChats) NeonTeal else TextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isCustomerRole) "Hỗ trợ" else "Chat",
                            color = if (isChats) TextWhite else TextDim,
                            fontSize = 10.sp,
                            fontWeight = if (isChats) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }

                    // Mục Trợ lý AI
                    val isAi = currentNavTab == DesktopNavTab.AI_ASSISTANT
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable { currentNavTab = DesktopNavTab.AI_ASSISTANT }
                            .padding(2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isAi) Color(0x1E7C3AED) else Color.Transparent)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.SmartToy,
                                contentDescription = "Trợ lý AI",
                                tint = if (isAi) NeonPurple else TextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Trợ lý AI",
                            color = if (isAi) TextWhite else TextDim,
                            fontSize = 10.sp,
                            fontWeight = if (isAi) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }

                    // Mục Tri thức AI (chỉ hiển thị cho Staff & Admin)
                    if (!isCustomerRole) {
                        val isOrgKnowledge = currentNavTab == DesktopNavTab.ORG_KNOWLEDGE
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable { currentNavTab = DesktopNavTab.ORG_KNOWLEDGE }
                                .padding(2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isOrgKnowledge) Color(0x227C3AED) else Color.Transparent)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Psychology,
                                    contentDescription = "Tri thức",
                                    tint = if (isOrgKnowledge) NeonPurple else TextDim,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Tri thức",
                                color = if (isOrgKnowledge) TextWhite else TextDim,
                                fontSize = 10.sp,
                                fontWeight = if (isOrgKnowledge) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }

                    // Mục Hệ thống (chỉ hiển thị cho Staff & Admin)
                    if (!isCustomerRole) {
                        val isSettings = currentNavTab == DesktopNavTab.SETTINGS
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable { currentNavTab = DesktopNavTab.SETTINGS }
                                .padding(2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSettings) Color(0x1E0284C7) else Color.Transparent)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Hệ thống",
                                    tint = if (isSettings) NeonCyan else TextDim,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Hệ thống",
                                color = if (isSettings) TextWhite else TextDim,
                                fontSize = 10.sp,
                                fontWeight = if (isSettings) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            }

            VerticalPaneSplitter(
                isSidebarCollapsed = isSidebarCollapsed,
                currentSidebarWidthDp = effectiveSidebarWidthDp,
                onDragWidthTo = { newWidthDp ->
                    val clamped = newWidthDp.coerceIn(220f, maxAllowedSidebarDp)
                    sidebarWidthRatio = (clamped / totalWidthDp).coerceIn(0.18f, 0.46f)
                },
                onToggleSidebar = { isSidebarCollapsed = !isSidebarCollapsed }
            )

            // ==================== PANEL BÊN PHẢI (MAIN CONTENT / CHAT PANE) ====================
            ResizableChatFrameBox(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                val effectiveNavTab = if (isCustomerRole && (currentNavTab == DesktopNavTab.SETTINGS || currentNavTab == DesktopNavTab.ORG_KNOWLEDGE)) {
                    DesktopNavTab.CHATS
                } else {
                    currentNavTab
                }
                when (effectiveNavTab) {
                    DesktopNavTab.CHATS -> {
                        val activeConvId = selectedConversation?.id
                        val activeLock = activeConvId?.let { conversationLocks[it] }
                        val roleTag = if (isAdminRole) "ADMIN" else "STAFF"
                        ChatDetailPane(
                            conversation = selectedConversation,
                            messages = activeMessages,
                            isCustomerTyping = isCustomerTyping,
                            autoReplyEnabled = if (isCustomerRole) false else autoReplyEnabled,
                            assignee = userDisplayName,
                            currentUserAvatar = userAvatarSpec,
                            isCustomerRole = isCustomerRole,
                            isAdminRole = isAdminRole,
                            currentUserId = staffId,
                            lockState = activeLock,
                            currentShiftStatus = currentShiftStatus,
                            onDutyColleagues = agentShiftSessions.values.toList(),
                            lockNoticeMessage = lockNoticeMessage,
                            onDismissLockNotice = { lockNoticeMessage = null },
                            onClaimConversation = {
                                val targetId = activeConvId ?: return@ChatDetailPane
                                scope.launch {
                                    val res = PulseAuthApiClient.claimConversation(
                                        targetId, staffId, userDisplayName, roleTag, currentShiftCode.code
                                    )
                                    res.lock?.let { conversationLocks[targetId] = it }
                                    if (!res.success && res.message.isNotBlank()) {
                                        lockNoticeMessage = res.message
                                    }
                                }
                            },
                            onReleaseConversation = {
                                val targetId = activeConvId ?: return@ChatDetailPane
                                scope.launch {
                                    val res = PulseAuthApiClient.releaseConversation(targetId, staffId)
                                    res.lock?.let { conversationLocks[targetId] = it }
                                    if (!res.success && res.message.isNotBlank()) {
                                        lockNoticeMessage = res.message
                                    }
                                }
                            },
                            onTransferConversation = { targetUserId ->
                                val targetId = activeConvId ?: return@ChatDetailPane
                                scope.launch {
                                    val res = PulseAuthApiClient.transferConversation(targetId, staffId, targetUserId)
                                    res.lock?.let { conversationLocks[targetId] = it }
                                    if (!res.success && res.message.isNotBlank()) {
                                        lockNoticeMessage = res.message
                                    }
                                }
                            },
                            onResolveConversation = {
                                val targetId = activeConvId ?: return@ChatDetailPane
                                scope.launch {
                                    val res = PulseAuthApiClient.resolveConversation(targetId, staffId, roleTag)
                                    res.lock?.let { conversationLocks[targetId] = it }
                                    if (res.success) {
                                        lockNoticeMessage = "✅ Đã hoàn tất hội thoại & tự động chưng cất tri thức ẩn danh PII vào Trí nhớ Tổ chức!"
                                    } else if (res.message.isNotBlank()) {
                                        lockNoticeMessage = res.message
                                    }
                                }
                            },
                            onQuickGoOnDuty = {
                                scope.launch { pushShiftUpdate(ShiftStatus.ON_DUTY, currentShiftCode) }
                            },
                            onToggleAutoReply = { if (!isCustomerRole) autoReplyEnabled = !autoReplyEnabled },
                            onViewGroupMembers = { showGroupMembersDialog = true },
                            onSendAttachment = { file ->
                                val senderRoleType = if (isCustomerRole) MessageSenderType.CUSTOMER else MessageSenderType.AGENT
                                handleSendMessage("", senderRoleType, file)
                            },
                            onSendMessage = { text, senderType ->
                                handleSendMessage(text, senderType)
                            },
                            onSaveMessageToOrgKnowledge = { questionText, answerText, messageId ->
                                val targetId = activeConvId ?: ""
                                val scopeTag = if (targetId.startsWith("dm_") || targetId.startsWith("grp_")) {
                                    "INTERNAL_ONLY"
                                } else {
                                    "PUBLIC_CUSTOMER"
                                }
                                scope.launch {
                                    val (saved, err) = com.pulsedesk.network.PulseAiApiClient.captureManualMemory(
                                        question = questionText,
                                        answer = answerText,
                                        scope = scopeTag,
                                        contributorId = staffId,
                                        contributorName = userDisplayName,
                                        contributorRole = roleTag,
                                        sourceConversationId = targetId,
                                        sourceMessageId = messageId
                                    )
                                    lockNoticeMessage = when {
                                        saved != null && saved.approvalStatus == "APPROVED" ->
                                            "✅ Đã lưu & kích hoạt: \"${saved.canonicalQuestion}\""
                                        saved != null ->
                                            "✅ Đã gửi duyệt (đã ẩn danh PII): \"${saved.canonicalQuestion}\""
                                        else -> err ?: "Không thể lưu tri thức vào Trí nhớ Tổ chức."
                                    }
                                }
                            },
                            officialArticles = knowledgeArticles,
                            onToggleSpamConversation = if (!isCustomerRole && activeConvId != null && isSupportConversation(activeConvId)) {
                                { markSpam ->
                                    val targetId = activeConvId
                                    scope.launch {
                                        val ok = if (markSpam) {
                                            PulseAuthApiClient.markConversationSpam(targetId, "Nhân viên đánh dấu thủ công")
                                        } else {
                                            PulseAuthApiClient.unmarkConversationSpam(targetId)
                                        }
                                        if (ok) {
                                            val idx = conversationList.indexOfFirst { it.id == targetId }
                                            if (idx >= 0) {
                                                conversationList[idx] = conversationList[idx].copy(
                                                    isSpam = markSpam,
                                                    spamReason = if (markSpam) "Nhân viên đánh dấu thủ công" else ""
                                                )
                                            }
                                            if (markSpam) {
                                                currentMainTab = MainContentTab.SPAM_CHATS
                                                lockNoticeMessage = "🚫 Đã chuyển hội thoại vào mục Spam."
                                            } else {
                                                currentMainTab = MainContentTab.ACTIVE_CHATS
                                                lockNoticeMessage = "✅ Đã khôi phục hội thoại về danh sách Hội thoại bình thường."
                                            }
                                        } else {
                                            lockNoticeMessage = "Không thể cập nhật trạng thái Spam với máy chủ."
                                        }
                                    }
                                }
                            } else null,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    DesktopNavTab.AI_ASSISTANT -> {
                        AiAssistantScreen(
                            userRole = userRole,
                            userId = staffId,
                            onArticleClick = { selectedKbArticle = it },
                            onHandoffToHumanSupport = { summary ->
                                if (isCustomerRole) {
                                    val supportConv = conversationList.firstOrNull { isSupportConversation(it.id) }
                                    if (supportConv != null) {
                                        selectedConversationId = supportConv.id
                                    }
                                    currentNavTab = DesktopNavTab.CHATS
                                    currentMainTab = MainContentTab.ACTIVE_CHATS
                                    if (summary.isNotBlank()) {
                                        handleSendMessage(summary, MessageSenderType.CUSTOMER)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    DesktopNavTab.ORG_KNOWLEDGE -> {
                        OrgKnowledgeHubScreen(
                            userId = staffId,
                            userDisplayName = userDisplayName,
                            userRole = userRole,
                            isAdmin = isAdminRole,
                            officialArticles = knowledgeArticles,
                            onOfficialArticleClick = { selectedKbArticle = it },
                            onApplyOfficialArticleToChat = { article ->
                                handleSendMessage("[Tài liệu: ${article.title}]\n${article.summary}", MessageSenderType.AGENT)
                                currentNavTab = DesktopNavTab.CHATS
                                currentMainTab = if (selectedConversation?.isGroup == true) MainContentTab.GROUP_CHATS else MainContentTab.ACTIVE_CHATS
                            },
                            onCreateOfficialArticleClick = { if (isAdminRole) showCreateKbDialog = true },
                            onOfficialDocImported = {
                                scope.launch {
                                    // Trigger UI sync of local articles if needed
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    DesktopNavTab.SETTINGS -> {
                        val currentEndpoint by ServerEndpointConfig.endpoint.collectAsState()
                        SettingsScreen(
                            initialHost = currentEndpoint.host,
                            initialPort = currentEndpoint.tcpPort.toString(),
                            isAdmin = isAdminRole,
                            isTcpOnline = isTcpOnline,
                            onSaveSettings = { host, port ->
                                val tcpPort = port.toIntOrNull() ?: 8888
                                EmbeddedServerManager.connectToRemote(
                                    rawHost = host,
                                    tcpPort = tcpPort,
                                    persist = true
                                )
                                activeSocketTarget = ServerEndpointConfig.current.host to tcpPort
                                socketClient.connect(ServerEndpointConfig.current.host, tcpPort)
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
            }
        }

        // Hộp thoại tạo nhóm chat mới
        if (showCreateGroupDialog) {
            CreateGroupDialog(
                onDismiss = { showCreateGroupDialog = false },
                onGroupCreated = { name, topic ->
                    val randomCode = "PULSE-${(100..999).random()}"
                    val newGroup = Conversation(
                        id = "grp_${System.currentTimeMillis()}",
                        customerName = name,
                        avatarInitials = "👥",
                        avatarColorIndex = 2,
                        topic = topic,
                        lastMessage = "Hệ thống: Nhóm $name đã được khởi tạo thành công",
                        timestamp = "Vừa xong",
                        isOnline = true,
                        isGroup = true,
                        groupCode = randomCode,
                        memberCount = 3,
                        members = listOf("Leo Bui (Admin)", "Nguyễn Văn Vũ (Staff)", "Trợ lý AI Copilot")
                    )
                    conversationList.add(0, newGroup)
                    val initMsg = ChatMessage(
                        id = "msg_${System.currentTimeMillis()}",
                        conversationId = newGroup.id,
                        senderType = MessageSenderType.SYSTEM,
                        message = "Chào mừng bạn đến với nhóm $name (Mã: $randomCode)! Nhóm đã sẵn sàng hoạt động.",
                        timestamp = "Vừa xong"
                    )
                    chatMessages[newGroup.id] = listOf(initMsg)
                    selectedConversationId = newGroup.id
                    currentMainTab = MainContentTab.GROUP_CHATS
                    scope.launch(Dispatchers.IO) {
                        DatabaseManager.updateConversation(newGroup)
                        DatabaseManager.saveMessage(initMsg)
                    }
                    socketClient.sendGroupSync(newGroup, staffId, userDisplayName)
                    socketClient.sendMessage(newGroup.id, MessageSenderType.SYSTEM, initMsg.message, staffId, userDisplayName, userAvatarSpec)
                }
            )
        }

        // Hộp thoại gia nhập nhóm bằng mã
        if (showJoinGroupDialog) {
            JoinGroupDialog(
                onDismiss = { showJoinGroupDialog = false },
                availableGroups = conversationList.filter { it.isGroup },
                onJoinGroup = { code ->
                    val found = conversationList.find { it.isGroup && it.groupCode.equals(code, ignoreCase = true) }
                    if (found != null) {
                        selectedConversationId = found.id
                        currentMainTab = MainContentTab.GROUP_CHATS
                    } else {
                        val joinedGroup = Conversation(
                            id = "grp_${System.currentTimeMillis()}",
                            customerName = "Nhóm tham gia $code",
                            avatarInitials = "👥",
                            avatarColorIndex = 3,
                            topic = "Trao đổi sự cố liên phòng ban",
                            lastMessage = "Bạn đã tham gia nhóm thành công bằng mã $code",
                            timestamp = "Vừa xong",
                            isOnline = true,
                            isGroup = true,
                            groupCode = code,
                            memberCount = 4,
                            members = listOf("Leo Bui (Admin)", "Nguyễn Văn Vũ (Staff)", "$userDisplayName (Member)", "Trợ lý AI Copilot")
                        )
                        conversationList.add(0, joinedGroup)
                        val welcomeMsg = ChatMessage(
                            id = "msg_${System.currentTimeMillis()}",
                            conversationId = joinedGroup.id,
                            senderType = MessageSenderType.SYSTEM,
                            message = "Bạn đã tham gia nhóm $code thành công.",
                            timestamp = "Vừa xong"
                        )
                        chatMessages[joinedGroup.id] = listOf(welcomeMsg)
                        selectedConversationId = joinedGroup.id
                        currentMainTab = MainContentTab.GROUP_CHATS
                        scope.launch(Dispatchers.IO) {
                            DatabaseManager.updateConversation(joinedGroup)
                            DatabaseManager.saveMessage(welcomeMsg)
                        }
                    }
                }
            )
        }

        // Hộp thoại xem thành viên nhóm
        if (showGroupMembersDialog && selectedConversation != null && selectedConversation.isGroup) {
            GroupMembersDialog(
                conversation = selectedConversation,
                onDismiss = { showGroupMembersDialog = false }
            )
        }

        // Hộp thoại xem bài viết tri thức nếu có
        selectedKbArticle?.let { article ->
            KnowledgeDetailDialog(
                article = article,
                onDismiss = { selectedKbArticle = null },
                onApplyToChat = { summary ->
                    if (!isCustomerRole) {
                        handleSendMessage(summary, MessageSenderType.AGENT)
                        currentNavTab = DesktopNavTab.CHATS
                        currentMainTab = if (selectedConversation?.isGroup == true) MainContentTab.GROUP_CHATS else MainContentTab.ACTIVE_CHATS
                    }
                }
            )
        }

        // Hộp thoại thêm tài liệu mới vào kho RAG
        if (showCreateKbDialog) {
            CreateKnowledgeDialog(
                onDismiss = { showCreateKbDialog = false },
                onKnowledgeCreated = { title, category, tags, summary ->
                    val newItem = KnowledgeItem(
                        id = "kb_${System.currentTimeMillis()}",
                        title = title,
                        category = category,
                        summary = summary,
                        tags = tags,
                        lastUpdated = "Vừa xong",
                        viewsCount = 1
                    )
                    knowledgeArticles.add(0, newItem)
                    scope.launch(Dispatchers.IO) {
                        DatabaseManager.saveKnowledgeArticle(newItem)
                        if (isAdminRole) {
                            com.pulsedesk.network.PulseAiApiClient.importOfficialKnowledgeDoc(
                                title = title,
                                category = category,
                                content = summary,
                                tags = tags,
                                internalOnly = category.contains("Nội bộ", ignoreCase = true),
                                role = "ADMIN",
                                authorName = userDisplayName
                            )
                        }
                    }
                }
            )
        }

        // Hộp thoại thay đổi Avatar & Tên hiển thị cá nhân
        if (showAvatarDialog) {
            AvatarProfileDialog(
                currentDisplayName = userDisplayName,
                currentAvatarSpec = userAvatarSpec,
                onDismiss = { showAvatarDialog = false },
                onSaveProfile = { newName, newAvatar ->
                    val previousName = userDisplayName
                    userDisplayName = newName
                    userAvatarSpec = newAvatar
                    chatMessages.keys.toList().forEach { convId ->
                        val list = chatMessages[convId] ?: return@forEach
                        val updatedList = list.map { msg ->
                            if (msg.senderName.isNotBlank() && PulseAuthApiClient.isSameAccount(msg.senderName, previousName)) {
                                msg.copy(senderName = newName, senderAvatar = newAvatar)
                            } else msg
                        }
                        if (updatedList != list) {
                            chatMessages[convId] = updatedList
                        }
                    }
                    scope.launch(Dispatchers.IO) {
                        DatabaseManager.saveSetting("profile_name_$staffId", newName)
                        DatabaseManager.saveSetting("profile_avatar_$staffId", newAvatar)
                        DatabaseManager.updateUserMessagesProfile(previousName, newName, newAvatar)
                    }
                }
            )
        }

        // Hộp thoại Giao diện Đăng ký Tài khoản Mới ngay trong ứng dụng
        if (showRegisterAccountDialog) {
            RegisterAccountDialog(
                onDismiss = {
                    showRegisterAccountDialog = false
                    scope.launch {
                        syncRegisteredAccountsIntoConversations(autoSelectFirstReal = false)
                    }
                },
                onRegisteredAndSwitch = { newAccountId, newRoleTitle, newFullName ->
                    scope.launch(Dispatchers.IO) {
                        if (newFullName.isNotBlank()) {
                            DatabaseManager.saveSetting("profile_name_$newAccountId", newFullName)
                        }
                        withContext(Dispatchers.Main) {
                            onSwitchAccount(newAccountId, newRoleTitle)
                        }
                    }
                },
                onOpenFullRegisterScreen = {
                    showRegisterAccountDialog = false
                    onOpenFullRegister()
                }
            )
        }
    }
}

internal fun isLocalOptimisticMessageId(id: String): Boolean =
    id.startsWith("msg_") || id.startsWith("sock_")

internal fun isConversationAllowedForUser(
    conversationId: String,
    isCustomerRole: Boolean,
    currentUserKey: String
): Boolean {
    val conv = conversationId.trim()
    val userKey = currentUserKey.trim()
    if (conv.isBlank() || userKey.isBlank()) return false

    if (isSupportConversation(conv)) {
        return !isCustomerRole || conv == buildCustomerSupportConversationId(userKey)
    }
    if (conv.startsWith("dm_")) {
        if (isCustomerRole) return false
        val rest = conv.removePrefix("dm_")
        val sep = rest.indexOf("__")
        if (sep <= 0) return false
        val partA = rest.substring(0, sep)
        val partB = rest.substring(sep + 2)
        return partA == userKey || partB == userKey
    }
    if (conv.startsWith("grp_") || conv.startsWith("group_")) {
        return !isCustomerRole
    }
    return !isCustomerRole || conv == userKey
}

internal fun isSemanticMessageMatch(a: ChatMessage, b: ChatMessage): Boolean {
    if (a.id == b.id) return true
    val sameSender = PulseAuthApiClient.isSameAccount(a.senderName, b.senderName) ||
        PulseAuthApiClient.normalizeAccountKey(a.senderName) == PulseAuthApiClient.normalizeAccountKey(b.senderName)
    return sameSender &&
        a.message.trim() == b.message.trim() &&
        a.fileAttachment?.fileName.orEmpty() == b.fileAttachment?.fileName.orEmpty() &&
        a.timestamp == b.timestamp
}

internal fun mergeConversationMessages(local: List<ChatMessage>, remote: List<ChatMessage>): List<ChatMessage> {
    if (remote.isEmpty()) return local
    if (local.isEmpty()) return remote

    val remainingLocal = local.toMutableList()
    val merged = mutableListOf<ChatMessage>()
    val seenIds = mutableSetOf<String>()

    fun mergeMetadata(base: ChatMessage, extra: ChatMessage): ChatMessage {
        return base.copy(
            senderAvatar = base.senderAvatar.ifBlank { extra.senderAvatar },
            fileAttachment = when {
                base.fileAttachment == null -> extra.fileAttachment
                extra.fileAttachment?.localPath != null && base.fileAttachment.localPath == null ->
                    base.fileAttachment.copy(localPath = extra.fileAttachment.localPath)
                else -> base.fileAttachment
            }
        )
    }

    remote.forEach { remoteMsg ->
        if (!seenIds.add(remoteMsg.id)) return@forEach
        val matchIdx = remainingLocal.indexOfFirst { it.id == remoteMsg.id }
            .takeIf { it != -1 }
            ?: remainingLocal.indexOfFirst { isSemanticMessageMatch(it, remoteMsg) }
        var mergedRemote = remoteMsg
        if (matchIdx != -1) {
            val localMsg = remainingLocal.removeAt(matchIdx)
            seenIds.add(localMsg.id)
            mergedRemote = mergeMetadata(mergedRemote, localMsg)
        }

        // Loại bỏ tối đa 1 bản sao cục bộ cũ (msg_*/sock_*) nếu remote trả về ObjectId sinh bởi server cũ
        if (!isLocalOptimisticMessageId(remoteMsg.id)) {
            val twinIdx = remainingLocal.indexOfFirst {
                isLocalOptimisticMessageId(it.id) && isSemanticMessageMatch(it, remoteMsg)
            }
            if (twinIdx != -1) {
                val twin = remainingLocal.removeAt(twinIdx)
                seenIds.add(twin.id)
                mergedRemote = mergeMetadata(mergedRemote, twin)
            }
        }

        merged.add(mergedRemote)
    }

    remainingLocal.forEach { localMsg ->
        if (seenIds.add(localMsg.id)) {
            merged.add(localMsg)
        }
    }

    return merged
}
