package com.pulsedesk.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pulsedesk.model.*
import com.pulsedesk.network.FileTransferManager
import com.pulsedesk.network.PulseAiApiClient
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.network.TransferDirection
import com.pulsedesk.network.TransferPhase
import com.pulsedesk.network.extension.AdvisorySeverity
import com.pulsedesk.network.extension.ChatSafetyExtensionModule
import com.pulsedesk.network.extension.SafetyAdvisoryResult
import com.pulsedesk.ui.components.AvatarBitmapCache
import com.pulsedesk.ui.components.HorizontalInputResizeHandle
import com.pulsedesk.ui.components.UserAvatarBadge
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.components.modalSurface
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ChatDetailPane(
    conversation: Conversation?,
    messages: List<ChatMessage>,
    isCustomerTyping: Boolean = false,
    autoReplyEnabled: Boolean = true,
    assignee: String = "Staff Member",
    currentUserAvatar: String = "",
    isCustomerRole: Boolean = false,
    isAdminRole: Boolean = false,
    onToggleAutoReply: () -> Unit = {},
    onViewGroupMembers: () -> Unit = {},
    onSendAttachment: (FileAttachment) -> Unit = {},
    onSendMessage: (text: String, senderType: MessageSenderType) -> Unit,
    modifier: Modifier = Modifier,
    currentUserId: String = "",
    lockState: ConversationLockStateDto? = null,
    currentShiftStatus: ShiftStatus = ShiftStatus.ON_DUTY,
    onDutyColleagues: List<AgentShiftStateDto> = emptyList(),
    lockNoticeMessage: String? = null,
    onDismissLockNotice: () -> Unit = {},
    onClaimConversation: () -> Unit = {},
    onReleaseConversation: () -> Unit = {},
    onTransferConversation: (targetUserId: String) -> Unit = {},
    onResolveConversation: () -> Unit = {},
    onQuickGoOnDuty: () -> Unit = {},
    onSaveMessageToOrgKnowledge: ((question: String, answer: String, messageId: String) -> Unit)? = null,
    officialArticles: List<KnowledgeItem> = emptyList(),
    onToggleSpamConversation: ((markSpam: Boolean) -> Unit)? = null
) {
    if (conversation == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .glassmorphism(shape = RoundedCornerShape(26.dp))
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.ChatBubbleOutline,
                    contentDescription = null,
                    tint = TextDim,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Chọn một hội thoại ở cột bên trái để bắt đầu",
                    color = TextMuted,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        return
    }

    var inputText by remember { mutableStateOf("") }
    var inputBarHeightDp by remember { mutableStateOf(44f) }
    var previewingAttachment by remember { mutableStateOf<Pair<FileAttachment, File?>?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val isUnifiedSupportChat = isSupportConversation(conversation.id)

    var aiSuggestion by remember { mutableStateOf("Dạ em chào anh/chị, em có thể hỗ trợ kiểm tra đơn hàng giúp mình ngay ạ.") }
    var aiSuggestionSource by remember { mutableStateOf("") }
    var isAiGeneratingSuggestion by remember { mutableStateOf(false) }

    fun triggerCopilotSuggest(customerMessage: String) {
        if (isCustomerRole || !isUnifiedSupportChat || customerMessage.isBlank()) return
        isAiGeneratingSuggestion = true
        scope.launch {
            val copilot = com.pulsedesk.network.PulseAiApiClient.generateCopilotAssist(
                conversationId = conversation.id,
                customerMessage = customerMessage,
                ticketTopic = conversation.topic,
                userRole = if (isAdminRole) "ADMIN" else "STAFF",
                userId = currentUserId.ifBlank { assignee }
            )
            aiSuggestion = copilot.suggestion
            aiSuggestionSource = copilot.sourceLabel
            isAiGeneratingSuggestion = false
        }
    }

    // Tự động phân tích tin nhắn mới nhất của khách trên kênh CSKH và sinh gợi ý từ Trí nhớ Tổ chức
    LaunchedEffect(messages.size, conversation.id, isCustomerRole, isUnifiedSupportChat) {
        if (isCustomerRole || !isUnifiedSupportChat) return@LaunchedEffect
        val lastCustomerMsg = messages.lastOrNull { it.senderType == MessageSenderType.CUSTOMER }?.message
        if (!lastCustomerMsg.isNullOrBlank()) {
            triggerCopilotSuggest(lastCustomerMsg)
        }
    }

    val effectiveLockState = lockState?.state ?: TicketLockState.WAITING
    val handlerDisplayName = lockState?.assignedInternalName?.takeIf { it.isNotBlank() }
    val isResolvedTicket = !isCustomerRole && isUnifiedSupportChat && effectiveLockState == TicketLockState.RESOLVED
    val isAssignedToMe = lockState?.state == TicketLockState.ASSIGNED &&
        (PulseAuthApiClient.isSameAccount(lockState.assignedUserId, currentUserId) ||
            PulseAuthApiClient.isSameAccount(lockState.assignedInternalName, assignee))
    val isLockedByOther = !isCustomerRole && isUnifiedSupportChat &&
        lockState?.state == TicketLockState.ASSIGNED && !isAssignedToMe
    val isAgentOffDuty = !isCustomerRole && isUnifiedSupportChat && currentShiftStatus != ShiftStatus.ON_DUTY
    val canComposeMessage = isCustomerRole || !isUnifiedSupportChat || (!isLockedByOther && !isAgentOffDuty && !isResolvedTicket)
    var showTransferDialog by remember(conversation.id) { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var showInsertKnowledgeDialog by remember(conversation.id) { mutableStateOf(false) }
    var showInvoiceDialog by remember(conversation.id) { mutableStateOf(false) }

    LaunchedEffect(messages.size, isCustomerTyping) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .glassmorphism(shape = RoundedCornerShape(26.dp), shadowElevation = 16.dp)
    ) {
        // 1. Chat Header (tự động căn chỉnh theo độ rộng khung chat)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            val isCompactHeader = maxWidth < 580.dp
            val headerScale = (maxWidth.value / 760f).coerceIn(0.88f, 1.15f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val peerAvatarSpec = remember(messages, conversation.id, assignee, isCustomerRole, isUnifiedSupportChat) {
                    if (isCustomerRole && isUnifiedSupportChat) {
                        "preset:4:🎧"
                    } else {
                        messages.lastOrNull { msg ->
                            val sender = msg.senderName.trim()
                            msg.senderType != MessageSenderType.SYSTEM &&
                                msg.senderAvatar.isNotBlank() &&
                                (sender.isBlank() ||
                                    !com.pulsedesk.network.PulseAuthApiClient.isSameAccount(sender, assignee))
                        }?.senderAvatar.orEmpty()
                    }
                }
                UserAvatarBadge(
                    avatarSpec = peerAvatarSpec.ifBlank {
                        if (conversation.avatarInitials.isNotBlank()) {
                            "preset:${conversation.avatarColorIndex}:${conversation.avatarInitials}"
                        } else {
                            ""
                        }
                    },
                    fallbackName = if (isCustomerRole && isUnifiedSupportChat) CUSTOMER_FACING_SUPPORT_NAME else conversation.customerName,
                    size = (36f * headerScale).coerceIn(30f, 40f).dp,
                    borderColor = if (conversation.isGroup) NeonPurple.copy(alpha = 0.65f) else NeonTeal.copy(alpha = 0.55f)
                )
                Spacer(modifier = Modifier.width(12.dp))

                // Tên cuộc hội thoại & Trạng thái Active / Thông tin Nhóm
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val headerTitle = when {
                            isCustomerRole && isUnifiedSupportChat -> CUSTOMER_FACING_SUPPORT_NAME
                            else -> conversation.customerName
                        }
                        Text(
                            text = headerTitle,
                            color = TextWhite,
                            fontSize = if (isCompactHeader) 15.sp else 16.5.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (conversation.isGroup) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(NeonPurple.copy(alpha = 0.2f))
                                    .border(0.8.dp, NeonPurple.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Mã: ${conversation.groupCode}",
                                    color = NeonPurple,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (conversation.isGroup) {
                            Text(
                                text = "👥 ${conversation.memberCount} thành viên: ${conversation.members.take(3).joinToString(", ")}${if (conversation.members.size > 3) "..." else ""}",
                                color = NeonTeal,
                                fontSize = 11.5.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        } else {
                            val (statusLabel, statusColor) = when {
                                !isCustomerRole && isUnifiedSupportChat && effectiveLockState == TicketLockState.RESOLVED ->
                                    "Đã hoàn tất" to NeonGreen
                                !isCustomerRole && isUnifiedSupportChat && effectiveLockState == TicketLockState.ASSIGNED ->
                                    "Đang xử lý" to NeonCyan
                                !isCustomerRole && isUnifiedSupportChat ->
                                    "Chờ tiếp nhận" to AmberVip
                                !isCustomerRole ->
                                    conversation.topic.ifBlank { "Trao đổi nội bộ" } to TextMuted
                                else -> "Trực tuyến" to NeonTeal
                            }
                            Text(
                                text = statusLabel,
                                color = statusColor,
                                fontSize = 11.5.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.wrapContentWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isCompactHeader) 6.dp else 8.dp)
                ) {
                    if (isCustomerRole) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFFE3F6EC))
                                .border(0.8.dp, Color(0xFFA7F3D0), RoundedCornerShape(18.dp))
                                .padding(horizontal = if (isCompactHeader) 10.dp else 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isCompactHeader) "🎧 CSKH 24/7" else "🎧 Hỗ trợ 24/7",
                                color = Color(0xFF0F766E),
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else if (isUnifiedSupportChat) {
                        // Chỉ hiển thị nút AI Auto-Reply trên kênh hỗ trợ khách hàng (support_*)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (autoReplyEnabled) Color(0xFFE3F6EC) else Color(0xFFF1F5F9))
                                .border(
                                    0.8.dp,
                                    if (autoReplyEnabled) NeonTeal else Color(0xFFCBD5E1),
                                    RoundedCornerShape(18.dp)
                                )
                                .clickable { onToggleAutoReply() }
                                .padding(horizontal = if (isCompactHeader) 9.dp else 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isCompactHeader) {
                                    if (autoReplyEnabled) "⚡ AI: BẬT" else "💬 Thủ công"
                                } else {
                                    if (autoReplyEnabled) "⚡ AI Tự động: BẬT" else "💬 Thủ công"
                                },
                                color = if (autoReplyEnabled) NeonTeal else NeonCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else if (conversation.isGroup) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(NeonPurple.copy(alpha = 0.14f))
                                .border(0.8.dp, NeonPurple.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                                .clickable { onViewGroupMembers() }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "👥 Thành viên (${conversation.memberCount})",
                                color = NeonPurple,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (isAdminRole) NeonPurple.copy(alpha = 0.12f) else Color(0xFFF1F5F9))
                                .border(0.8.dp, if (isAdminRole) NeonPurple.copy(alpha = 0.4f) else Color(0xFFCBD5E1), RoundedCornerShape(18.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isAdminRole) "🛡️ Admin" else "💬 Nội bộ",
                                color = if (isAdminRole) NeonPurple else TextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // Đường kẻ phân cách mờ
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color(0xFFE2E8F0))
        )

        // Thanh Điều khiển Tiếp nhận & Khóa hội thoại CSKH (chỉ cho Staff/Admin trên kênh support_*)
        if (!isCustomerRole && isUnifiedSupportChat) {
            val effectiveState = lockState?.state ?: TicketLockState.WAITING
            val bannerColor = when {
                isLockedByOther -> StatusError
                isAssignedToMe -> NeonTeal
                effectiveState == TicketLockState.RESOLVED -> NeonGreen
                else -> AmberVip
            }
            val bannerBg = when {
                isLockedByOther -> Color(0xFFFEE2E2)
                isAssignedToMe -> Color(0xFFE3F6EC)
                effectiveState == TicketLockState.RESOLVED -> Color(0xFFDCFCE7)
                else -> Color(0xFFFEF3C7)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(bannerBg)
                    .border(0.8.dp, bannerColor.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val statusHeadline = when {
                        isLockedByOther -> "🔒 ${lockState?.assignedInternalName} đang xử lý (Chỉ xem)"
                        isAssignedToMe -> "🟢 Bạn đang phụ trách hội thoại này"
                        effectiveState == TicketLockState.RESOLVED ->
                            "✅ Đã xử lý hoàn tất bởi ${handlerDisplayName ?: "CSKH"}"
                        else -> "⏳ Đang chờ tư vấn viên tiếp nhận"
                    }
                    Text(
                        text = statusHeadline,
                        color = bannerColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        modifier = Modifier.weight(1f)
                    )

                    if (effectiveState == TicketLockState.RESOLVED) {
                        // Đã hiển thị rõ ở tiêu đề banner
                    } else if (isAgentOffDuty && !isLockedByOther) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonTeal.copy(alpha = 0.22f))
                                .border(0.8.dp, NeonTeal, RoundedCornerShape(10.dp))
                                .clickable { onQuickGoOnDuty() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🟢 Bật Trực ca", color = NeonTeal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    } else if (isAssignedToMe) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFFFFFFF))
                                .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                                .clickable { onReleaseConversation() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🔓 Nhả khóa", color = TextWhite, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonCyan.copy(alpha = 0.18f))
                                .border(0.8.dp, NeonCyan.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                .clickable { showTransferDialog = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🔄 Chuyển giao", color = NeonCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonGreen.copy(alpha = 0.2f))
                                .border(0.8.dp, NeonGreen.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                .clickable { onResolveConversation() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("✅ Hoàn tất", color = NeonGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    } else if (!isLockedByOther) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonTeal.copy(alpha = 0.24f))
                                .border(0.8.dp, NeonTeal, RoundedCornerShape(10.dp))
                                .clickable { onClaimConversation() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("✋ Tiếp nhận xử lý", color = NeonTeal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(NeonPurple.copy(alpha = 0.12f))
                            .border(0.8.dp, NeonPurple.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .clickable { showInvoiceDialog = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isAdminRole) "🧾 Hóa đơn PDF" else "🧾 Yêu cầu HĐ",
                            color = NeonPurple,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (!conversation.isSpam && onToggleSpamConversation != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(StatusError.copy(alpha = 0.12f))
                                .border(0.8.dp, StatusError.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .clickable { onToggleSpamConversation(true) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🚫 Spam", color = StatusError, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        if (!isCustomerRole && conversation.isSpam) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFFFF1F2))
                    .border(0.9.dp, StatusError.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = buildString {
                            append("🚫 Hội thoại đang ở mục Spam")
                            if (conversation.spamReason.isNotBlank()) {
                                append(" · Lý do: ${conversation.spamReason}")
                            }
                        },
                        color = StatusError,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (onToggleSpamConversation != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFDCFCE7))
                                .border(0.8.dp, NeonGreen.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                .clickable { onToggleSpamConversation(false) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "✅ Không phải Spam",
                                color = Color(0xFF15803D),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        if (!lockNoticeMessage.isNullOrBlank()) {
            val isSuccessNotice = lockNoticeMessage.startsWith("✅")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isSuccessNotice) Color(0xFFE3F6EC) else Color(0xFFFEE2E2))
                    .border(0.8.dp, if (isSuccessNotice) Color(0xFF86EFAC) else Color(0xFFFCA5A5), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (isSuccessNotice) lockNoticeMessage else "⚠️ $lockNoticeMessage",
                        color = if (isSuccessNotice) Color(0xFF15803D) else StatusError,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Đóng",
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onDismissLockNotice() }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }

        // 2. Danh sách tin nhắn cuộn mượt (truyền độ rộng khung chat thực tế để co giãn linh hoạt)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            val chatPaneWidthDp = maxWidth.value
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(items = messages, key = { _, msg -> msg.id }) { idx, msg ->
                    if (msg.fileAttachment != null) {
                        DocumentAttachmentItem(
                            attachment = msg.fileAttachment,
                            senderType = msg.senderType,
                            senderName = msg.senderName,
                            senderAvatar = msg.senderAvatar,
                            timestamp = msg.timestamp,
                            currentUserName = assignee,
                            currentUserAvatar = currentUserAvatar,
                            defaultOtherName = if (conversation.isGroup) "Thành viên nhóm" else conversation.customerName,
                            isCustomerRole = isCustomerRole,
                            isUnifiedSupportChat = isUnifiedSupportChat,
                            chatPaneWidthDp = chatPaneWidthDp,
                            onPreviewFile = { att, file -> previewingAttachment = att to file }
                        )
                    } else if (msg.message.isNotBlank()) {
                        val canSaveKnowledge = !isCustomerRole &&
                            onSaveMessageToOrgKnowledge != null &&
                            msg.senderType == MessageSenderType.AGENT &&
                            msg.message.trim().length >= 25
                        val saveHandler: (() -> Unit)? = if (canSaveKnowledge) {
                            {
                                var prevQuestion = ""
                                for (j in idx - 1 downTo 0) {
                                    val candidate = messages[j]
                                    if (candidate.senderType == MessageSenderType.SYSTEM || candidate.message.isBlank()) continue
                                    val isPeerMessage = candidate.senderType == MessageSenderType.CUSTOMER ||
                                        (candidate.senderName.isNotBlank() && !PulseAuthApiClient.isSameAccount(candidate.senderName, assignee))
                                    if (isPeerMessage) {
                                        prevQuestion = candidate.message.trim()
                                        break
                                    }
                                }
                                val topicCandidate = conversation.topic.trim().takeIf { topic ->
                                    val lower = topic.lowercase()
                                    topic.isNotBlank() &&
                                        !lower.contains("khách hàng · hỗ trợ cskh") &&
                                        !lower.contains("hỗ trợ cskh trực tuyến") &&
                                        !lower.contains("trao đổi nội bộ") &&
                                        !lower.contains("kênh cskh")
                                } ?: ""
                                val finalQuestion = prevQuestion.ifBlank { topicCandidate }
                                onSaveMessageToOrgKnowledge?.invoke(finalQuestion, msg.message.trim(), msg.id)
                            }
                        } else null

                        ChatBubbleRow(
                            message = msg,
                            currentUserName = assignee,
                            currentUserAvatar = currentUserAvatar,
                            defaultOtherName = if (conversation.isGroup) "Thành viên nhóm" else conversation.customerName,
                            isCustomerRole = isCustomerRole,
                            isUnifiedSupportChat = isUnifiedSupportChat,
                            chatPaneWidthDp = chatPaneWidthDp,
                            onSaveAsOrgKnowledge = saveHandler
                        )
                    }
                }
            }
        }

        // 3. AI Suggestion Pill (Chỉ hiển thị trên kênh CSKH khi tư vấn viên đang có quyền phản hồi)
        if (!isCustomerRole && isUnifiedSupportChat && canComposeMessage) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFFF3E8FF))
                        .border(0.8.dp, NeonPurple.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                        .clickable {
                            inputText = aiSuggestion
                        }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isAiGeneratingSuggestion) "⏳ AI đang phân tích...: " else "🪄 Gợi ý AI: ",
                            color = NeonPurple,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = aiSuggestion,
                            color = TextWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (aiSuggestionSource.isNotBlank()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.78f))
                                    .border(0.6.dp, NeonPurple.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = aiSuggestionSource,
                                    color = NeonPurple,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Nút Gửi nhanh câu gợi ý ngay lập tức
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Brush.horizontalGradient(listOf(NeonPurple, Color(0xFF6D28D9))))
                        .border(0.8.dp, NeonPurple.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .clickable {
                            if (aiSuggestion.isNotBlank() && canComposeMessage) {
                                onSendMessage(aiSuggestion, MessageSenderType.AGENT)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Gửi ngay",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Nút Đổi câu gợi ý khác từ Trí nhớ Tổ chức + Gemini
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFF1F5F9))
                        .border(0.8.dp, Color(0xFFCBD5E1), CircleShape)
                        .clickable {
                            val lastCustomerMsg = messages.lastOrNull { it.senderType == MessageSenderType.CUSTOMER }?.message
                                ?: conversation.topic
                            triggerCopilotSuggest(lastCustomerMsg)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh AI Suggestion",
                        tint = NeonPurple,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
        }

        val latestTransfer by FileTransferManager.latestTransfer.collectAsState()

        fun pickAndSendFileFromComputer(imagesOnly: Boolean) {
            val dialog = java.awt.FileDialog(
                null as java.awt.Frame?,
                if (imagesOnly) "Chọn hình ảnh từ máy tính để gửi" else "Chọn tệp bất kỳ từ máy tính (Tối đa 25MB)",
                java.awt.FileDialog.LOAD
            )
            if (imagesOnly) {
                dialog.file = "*.png;*.jpg;*.jpeg;*.webp;*.gif;*.bmp"
                dialog.setFilenameFilter { _, name -> FileTransferManager.isImageFileName(name) }
            }
            dialog.isVisible = true
            val pickedFile = dialog.file
            val pickedDir = dialog.directory
            if (pickedFile != null && pickedDir != null) {
                val chosen = File(pickedDir, pickedFile)
                if (chosen.exists() && chosen.isFile) {
                    scope.launch {
                        val uploadRes = FileTransferManager.uploadFile(
                            file = chosen,
                            conversationId = conversation.id,
                            senderId = currentUserId.ifBlank { assignee },
                            senderName = assignee,
                            isGroup = conversation.isGroup
                        )
                        uploadRes.onSuccess { verifiedAttachment ->
                            onSendAttachment(verifiedAttachment)
                        }.onFailure {
                            if (chosen.length() <= FileTransferManager.maxFileSizeBytes) {
                                val fallbackSha = runCatching { FileTransferManager.computeSha256Hex(chosen).take(12) }.getOrDefault("local")
                                onSendAttachment(
                                    FileAttachment(
                                        fileId = "local_${System.currentTimeMillis()}",
                                        fileName = chosen.name,
                                        fileSize = FileTransferManager.formatFileSize(chosen.length()),
                                        fileSizeBytes = chosen.length(),
                                        isVerified = true,
                                        verificationHash = "#sha256_$fallbackSha",
                                        localPath = chosen.absolutePath
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        var safetyAdvisory by remember { mutableStateOf(SafetyAdvisoryResult.none()) }
        var isSafetyDismissed by remember { mutableStateOf(false) }
        var isRewritingPolite by remember { mutableStateOf(false) }

        // Kiểm duyệt ngôn từ & an toàn dữ liệu theo vai trò (chặn gửi ngay với Staff/Admin nếu thiếu chuẩn mực)
        LaunchedEffect(inputText, isCustomerRole, isUnifiedSupportChat) {
            isSafetyDismissed = false
            if (inputText.isBlank()) {
                safetyAdvisory = SafetyAdvisoryResult.none()
            } else {
                delay(120)
                safetyAdvisory = ChatSafetyExtensionModule.evaluateMessageSafety(
                    text = inputText,
                    timeoutMs = 450L,
                    isCustomerRole = isCustomerRole,
                    isSupportChannel = isUnifiedSupportChat
                )
            }
        }

        // Thanh cảnh báo / chặn gửi khi phát hiện từ ngữ thiếu chuẩn mực hoặc dữ liệu nhạy cảm
        if (safetyAdvisory.severity != AdvisorySeverity.NONE && (safetyAdvisory.shouldBlockSend || !isSafetyDismissed)) {
            val isHardBlocked = safetyAdvisory.shouldBlockSend
            val accentColor = when {
                isHardBlocked -> StatusError
                safetyAdvisory.severity == AdvisorySeverity.WARNING -> StatusError
                else -> NeonPurple
            }
            val bannerBg = if (isHardBlocked) Color(0xFFFEF2F2) else Color(0xFFFAF5FF)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(bannerBg)
                    .border(0.9.dp, accentColor.copy(alpha = if (isHardBlocked) 0.75f else 0.5f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isHardBlocked) safetyAdvisory.headline else "🛡️ ${safetyAdvisory.headline}",
                            color = accentColor,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val matchedInfo = if (isHardBlocked && safetyAdvisory.matchedKeywords.isNotEmpty()) {
                            "Từ phát hiện: ${safetyAdvisory.matchedKeywords.joinToString(", ")} • "
                        } else ""
                        Text(
                            text = "${matchedInfo}Đề xuất lịch sự: \"${safetyAdvisory.suggestion}\"",
                            color = TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 2
                        )
                    }
                    if (!isCustomerRole && isHardBlocked) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFF3E8FF))
                                .border(0.7.dp, NeonPurple.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                .clickable(enabled = !isRewritingPolite) {
                                    isRewritingPolite = true
                                    scope.launch {
                                        val aiRewritten = PulseAiApiClient.rewritePoliteMessage(inputText)
                                        isRewritingPolite = false
                                        inputText = aiRewritten?.takeIf { it.isNotBlank() } ?: safetyAdvisory.suggestion
                                        safetyAdvisory = SafetyAdvisoryResult.none()
                                        isSafetyDismissed = true
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isRewritingPolite) "Đang viết lại..." else "✨ AI viết lại lịch sự",
                                color = NeonPurple,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(NeonTeal.copy(alpha = 0.22f))
                            .border(0.7.dp, NeonTeal.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                            .clickable {
                                inputText = safetyAdvisory.suggestion
                                safetyAdvisory = SafetyAdvisoryResult.none()
                                isSafetyDismissed = true
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (isHardBlocked) "Dùng câu mẫu" else "Dùng câu lịch sự",
                            color = NeonTeal,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (!isHardBlocked) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFF1F5F9))
                                .clickable { isSafetyDismissed = true }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text("Bỏ qua", color = TextDim, fontSize = 10.5.sp)
                        }
                    }
                }
            }
        }

        // Thanh hiển thị tiến độ Truyền / Tải tệp & Đối soát SHA-256 (Kênh TCP riêng Port 8890)
        latestTransfer?.let { transfer ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFF8FAFC))
                    .border(
                        0.8.dp,
                        when (transfer.phase) {
                            TransferPhase.FAILED -> StatusError.copy(alpha = 0.7f)
                            TransferPhase.COMPLETED -> NeonTeal.copy(alpha = 0.7f)
                            else -> NeonCyan.copy(alpha = 0.6f)
                        },
                        RoundedCornerShape(14.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val actionLabel = if (transfer.direction == TransferDirection.UPLOAD) "⬆ Đang gửi tệp" else "⬇ Đang tải tệp"
                        val statusText = when (transfer.phase) {
                            TransferPhase.VALIDATING_SIZE -> "$actionLabel (${transfer.fileName}): Kiểm tra dung lượng..."
                            TransferPhase.HASHING_SHA256 -> "$actionLabel (${transfer.fileName}): Đang chuẩn bị tệp..."
                            TransferPhase.CONNECTING -> "$actionLabel (${transfer.fileName}): Đang kết nối máy chủ tệp..."
                            TransferPhase.TRANSFERRING -> "$actionLabel (${transfer.fileName}): ${transfer.progressPercent}% (${FileTransferManager.formatFileSize(transfer.transferredBytes)} / ${FileTransferManager.formatFileSize(transfer.totalBytes)})"
                            TransferPhase.VERIFYING_SHA256 -> "$actionLabel (${transfer.fileName}): Đang hoàn tất..."
                            TransferPhase.COMPLETED -> "✅ Đã ${if (transfer.direction == TransferDirection.UPLOAD) "gửi" else "tải xuống"} '${transfer.fileName}' (${FileTransferManager.formatFileSize(transfer.totalBytes)})"
                            TransferPhase.FAILED -> "❌ Lỗi truyền tệp: ${transfer.errorMessage ?: "Không xác định"}"
                            TransferPhase.IDLE -> ""
                        }
                        Text(
                            text = statusText,
                            color = when (transfer.phase) {
                                TransferPhase.FAILED -> StatusError
                                TransferPhase.COMPLETED -> NeonTeal
                                else -> TextWhite
                            },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        if (transfer.phase == TransferPhase.COMPLETED && transfer.savedFilePath != null) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(NeonCyan.copy(alpha = 0.2f))
                                    .border(0.7.dp, NeonCyan.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                                    .clickable {
                                        val savedFile = File(transfer.savedFilePath)
                                        val att = FileAttachment(
                                            fileId = transfer.fileId ?: "",
                                            fileName = transfer.fileName,
                                            fileSize = FileTransferManager.formatFileSize(transfer.totalBytes),
                                            fileSizeBytes = transfer.totalBytes,
                                            isVerified = transfer.isSha256Verified,
                                            verificationHash = "#sha256_${transfer.actualSha256.take(10)}",
                                            localPath = transfer.savedFilePath
                                        )
                                        previewingAttachment = att to savedFile
                                    }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "👁 Mở xem ngay",
                                    color = NeonCyan,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .border(0.7.dp, Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
                                    .clickable { FileTransferManager.openContainingFolder(File(transfer.savedFilePath)) }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "📂 Thư mục",
                                    color = TextWhite,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))
                        }

                        if (transfer.phase == TransferPhase.COMPLETED || transfer.phase == TransferPhase.FAILED) {
                            Text(
                                text = "✕",
                                color = TextDim,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { FileTransferManager.clearLatestTransfer() }
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }

                        Text(
                            text = "${transfer.progressPercent}%",
                            color = NeonCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    // Thanh Progress Bar mượt theo từng chunk byte
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFFE2E8F0))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction = (transfer.progressPercent / 100f).coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(NeonCyan, NeonTeal)
                                    )
                                )
                        )
                    }
                }
            }
        }

        // Thanh kéo điều chỉnh độ cao khung nhập tin nhắn
        HorizontalInputResizeHandle(
            currentHeightDp = inputBarHeightDp,
            onHeightChange = { inputBarHeightDp = it }
        )

        // 4. Input Bar (Khóa khi bị người khác giữ, đang OFF_DUTY hoặc đã RESOLVED để tránh trả lời trùng)
        val outgoingSenderType = if (isCustomerRole) MessageSenderType.CUSTOMER else MessageSenderType.AGENT
        if (!canComposeMessage) {
            val lockBarBg = when {
                isLockedByOther -> Color(0xFFFEE2E2)
                isResolvedTicket -> Color(0xFFDCFCE7)
                else -> Color(0xFFFEF3C7)
            }
            val lockBarBorder = when {
                isLockedByOther -> Color(0xFFFCA5A5)
                isResolvedTicket -> Color(0xFF86EFAC)
                else -> Color(0xFFFCD34D)
            }
            val lockBarTextColor = when {
                isLockedByOther -> Color(0xFF991B1B)
                isResolvedTicket -> Color(0xFF166534)
                else -> Color(0xFF92400E)
            }
            val lockBarMessage = when {
                isLockedByOther ->
                    "🔒 Khung gửi tin đã bị khóa: Hội thoại đang được ${lockState?.assignedInternalName} giữ quyền trả lời."
                isResolvedTicket ->
                    "✅ Hội thoại đã được ${handlerDisplayName ?: "CSKH"} xác nhận xử lý hoàn tất. Phiên hỗ trợ sẽ tự mở lại nếu khách hàng nhắn tin mới."
                else ->
                    "⚪ Bạn đang ở trạng thái ${currentShiftStatus.label}. Bật 'Đang trực ca' để trả lời khách hàng."
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(lockBarBg)
                    .border(
                        0.8.dp,
                        lockBarBorder,
                        RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = lockBarMessage,
                        color = lockBarTextColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (!isLockedByOther && !isResolvedTicket && isAgentOffDuty) {
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonTeal.copy(alpha = 0.25f))
                                .border(0.8.dp, NeonTeal, RoundedCornerShape(10.dp))
                                .clickable { onQuickGoOnDuty() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Bật Trực ca ngay", color = NeonTeal, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Nút chọn Ảnh trực tiếp từ máy tính 🖼️
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(NeonCyan.copy(alpha = 0.16f))
                    .border(0.8.dp, NeonCyan.copy(alpha = 0.55f), CircleShape)
                    .clickable { pickAndSendFileFromComputer(imagesOnly = true) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Image,
                    contentDescription = "Gửi ảnh từ máy",
                    tint = NeonCyan,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Nút Ghim 📎: Khách hàng mở thẳng chọn tệp; Staff/Admin chọn Đính kèm tệp hoặc Chèn Tài liệu / Tri thức AI
            Box {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (showAttachMenu) NeonTeal.copy(alpha = 0.16f) else Color(0xFFF1F5F9))
                        .border(0.8.dp, if (showAttachMenu) NeonTeal else Color(0xFFCBD5E1), CircleShape)
                        .clickable {
                            if (isCustomerRole) {
                                pickAndSendFileFromComputer(imagesOnly = false)
                            } else {
                                showAttachMenu = true
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.AttachFile,
                        contentDescription = if (isCustomerRole) "Gửi tệp từ máy" else "Đính kèm tệp hoặc chèn Tri thức AI",
                        tint = if (showAttachMenu) NeonTeal else TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (!isCustomerRole) {
                    DropdownMenu(
                        expanded = showAttachMenu,
                        onDismissRequest = { showAttachMenu = false },
                        modifier = Modifier.background(Color.White)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        "📎 Đính kèm tệp từ máy",
                                        color = TextWhite,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "PDF, hình ảnh, biên lai",
                                        color = TextDim,
                                        fontSize = 10.5.sp
                                    )
                                }
                            },
                            onClick = {
                                showAttachMenu = false
                                pickAndSendFileFromComputer(imagesOnly = false)
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        "📚 Chèn Tài liệu / Tri thức AI",
                                        color = NeonTeal,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "Chính sách SME & kinh nghiệm đã duyệt",
                                        color = TextDim,
                                        fontSize = 10.5.sp
                                    )
                                }
                            },
                            onClick = {
                                showAttachMenu = false
                                showInsertKnowledgeDialog = true
                            }
                        )
                    }
                }
            }

            // Khung nhập tin nhắn dạng Pill (tự mở rộng nhiều dòng khi kéo cao)
            val isMultilineInput = inputBarHeightDp > 54f
            fun submitInput() {
                val clean = inputText.trim()
                if (clean.isBlank()) return
                val syncCheck = ChatSafetyExtensionModule.evaluateSync(
                    text = clean,
                    isCustomerRole = isCustomerRole,
                    isSupportChannel = isUnifiedSupportChat
                )
                if (syncCheck.shouldBlockSend) {
                    safetyAdvisory = syncCheck
                    isSafetyDismissed = false
                    return
                }
                inputText = ""
                safetyAdvisory = SafetyAdvisoryResult.none()
                onSendMessage(clean, outgoingSenderType)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(inputBarHeightDp.dp)
                    .clip(RoundedCornerShape(if (isMultilineInput) 16.dp else 22.dp))
                    .background(Color(0xFFF1F5F9))
                    .border(
                        1.dp,
                        Color(0xFFCBD5E1),
                        RoundedCornerShape(if (isMultilineInput) 16.dp else 22.dp)
                    )
                    .padding(horizontal = 18.dp, vertical = if (isMultilineInput) 10.dp else 0.dp),
                contentAlignment = if (isMultilineInput) Alignment.TopStart else Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = if (isMultilineInput) Alignment.Top else Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = when {
                                    isCustomerRole -> "Nhập câu hỏi gửi CSKH..."
                                    isUnifiedSupportChat -> "Nhập phản hồi cho khách hàng..."
                                    else -> "Nhập tin nhắn nội bộ..."
                                },
                                color = TextDim,
                                fontSize = 13.5.sp
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            textStyle = TextStyle(color = TextWhite, fontSize = 13.5.sp),
                            cursorBrush = SolidColor(NeonCyan),
                            singleLine = !isMultilineInput,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onPreviewKeyEvent { keyEvent ->
                                    if ((keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) &&
                                        !keyEvent.isShiftPressed
                                    ) {
                                        if (keyEvent.type == KeyEventType.KeyDown) {
                                            submitInput()
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                        )
                    }
                }
            }

            // Nút Send hình viên thuốc pastel xanh dương -> xanh lục (hoặc khóa đỏ khi bị chặn ngôn từ)
            val sendBlocked = safetyAdvisory.shouldBlockSend
            Box(
                modifier = Modifier
                    .height(44.dp)
                    .shadow(8.dp, RoundedCornerShape(22.dp), spotColor = if (sendBlocked) StatusError.copy(alpha = 0.25f) else Color(0x400284C7))
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        if (sendBlocked) {
                            Brush.horizontalGradient(listOf(Color(0xFFEF4444), Color(0xFFDC2626)))
                        } else {
                            Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B)))
                        }
                    )
                    .border(
                        1.dp,
                        if (sendBlocked) Color(0xFFB91C1C).copy(alpha = 0.55f) else Color(0xFF0284C7).copy(alpha = 0.45f),
                        RoundedCornerShape(22.dp)
                    )
                    .clickable(enabled = !sendBlocked) {
                        submitInput()
                    }
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (sendBlocked) "Đã chặn" else "Send",
                        color = Color.White,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = if (sendBlocked) Icons.Default.Block else Icons.AutoMirrored.Filled.Send,
                        contentDescription = if (sendBlocked) "Bị chặn" else "Send",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
        }

        if (showTransferDialog) {
            Dialog(onDismissRequest = { showTransferDialog = false }) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .modalSurface(shape = RoundedCornerShape(22.dp))
                        .padding(20.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "🔄 Chuyển giao hội thoại cho đồng nghiệp trực ca",
                            color = TextWhite,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val candidates = onDutyColleagues.filter {
                            !PulseAuthApiClient.isSameAccount(it.userId, currentUserId) &&
                                it.online &&
                                it.shiftStatus == ShiftStatus.ON_DUTY
                        }
                        if (candidates.isEmpty()) {
                            Text(
                                text = "Hiện chưa có nhân viên/admin nào khác đang bật trạng thái Đang trực ca (ON_DUTY). Bạn có thể chọn 'Nhả khóa' để đưa hội thoại về hàng chờ chung.",
                                color = TextMuted,
                                fontSize = 12.5.sp
                            )
                        } else {
                            candidates.forEach { colleague ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFFF1F5F9))
                                        .border(0.8.dp, NeonCyan.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                        .clickable {
                                            showTransferDialog = false
                                            onTransferConversation(colleague.userId)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        UserAvatarBadge(
                                            avatarSpec = "",
                                            fallbackName = colleague.internalName,
                                            size = 30.dp,
                                            borderColor = NeonTeal
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = colleague.internalName,
                                                color = TextWhite,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "🟢 ${colleague.role} • ${ShiftCode.fromCode(colleague.shiftCode).label}",
                                                color = NeonTeal,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Text("Chọn →", color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .border(0.7.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                                    .clickable { showTransferDialog = false }
                                    .padding(horizontal = 14.dp, vertical = 7.dp)
                            ) {
                                Text("Đóng", color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        if (showInsertKnowledgeDialog && !isCustomerRole) {
            InsertKnowledgeInChatDialog(
                isAdminRole = isAdminRole,
                isCustomerChannel = isUnifiedSupportChat,
                localOfficialArticles = officialArticles,
                onDismiss = { showInsertKnowledgeDialog = false },
                onFillInput = { text ->
                    inputText = if (inputText.isBlank()) text else "${inputText.trimEnd()}\n$text"
                    showInsertKnowledgeDialog = false
                },
                onSendDirect = { text ->
                    showInsertKnowledgeDialog = false
                    onSendMessage(text, outgoingSenderType)
                }
            )
        }

        if (showInvoiceDialog && !isCustomerRole) {
            InvoiceWorkflowDialog(
                conversation = conversation,
                messages = messages,
                isAdminRole = isAdminRole,
                onDismiss = { showInvoiceDialog = false },
                onFeedbackMessage = { _ -> }
            )
        }

        previewingAttachment?.let { (att, file) ->
            AttachmentPreviewDialog(
                attachment = att,
                file = file,
                onDismiss = { previewingAttachment = null }
            )
        }
    }
}

private data class ResolvedBubbleParticipant(
    val isFromMe: Boolean,
    val displayName: String,
    val avatarSpec: String,
    val bodyText: String
)

private fun sanitizeUiMessageCopy(rawText: String): String {
    return rawText
        .replace(" (chữ ký SHA-256 hợp lệ)", "")
        .replace(" đã ký số SHA-256", "")
}

private fun resolveBubbleParticipant(
    senderType: MessageSenderType,
    explicitName: String,
    explicitAvatar: String,
    rawMessage: String,
    currentUserName: String,
    currentUserAvatar: String,
    defaultOtherName: String,
    isCustomerRole: Boolean,
    isUnifiedSupportChat: Boolean = false
): ResolvedBubbleParticipant {
    val cleanExplicitName = explicitName.trim()
    val isFromMe = when {
        isCustomerRole && isUnifiedSupportChat -> {
            senderType == MessageSenderType.CUSTOMER &&
                (cleanExplicitName.isBlank() || PulseAuthApiClient.isSameAccount(cleanExplicitName, currentUserName))
        }
        cleanExplicitName.isNotBlank() && currentUserName.isNotBlank() -> {
            PulseAuthApiClient.isSameAccount(cleanExplicitName, currentUserName)
        }
        isCustomerRole -> senderType == MessageSenderType.CUSTOMER
        else -> senderType == MessageSenderType.AGENT
    }

    // Phía Khách hàng trong kênh hỗ trợ chung: mọi nhân viên/admin đều hiển thị thống nhất dưới 1 tên duy nhất
    if (isCustomerRole && isUnifiedSupportChat && !isFromMe) {
        return ResolvedBubbleParticipant(
            isFromMe = false,
            displayName = CUSTOMER_FACING_SUPPORT_NAME,
            avatarSpec = "preset:4:🎧",
            bodyText = sanitizeUiMessageCopy(rawMessage)
        )
    }

    val (displayName, cleanBody) = resolveSenderDisplay(
        explicitName = explicitName,
        rawMessage = sanitizeUiMessageCopy(rawMessage),
        isAgent = isFromMe,
        currentUserName = currentUserName,
        defaultOtherName = defaultOtherName
    )
    return ResolvedBubbleParticipant(
        isFromMe = isFromMe,
        displayName = displayName,
        avatarSpec = if (isFromMe) currentUserAvatar else explicitAvatar,
        bodyText = cleanBody
    )
}

// Tách tên người gửi & nội dung hiển thị rõ ràng trong cả Chat 1-1 lẫn Chat Nhóm
private fun resolveSenderDisplay(
    explicitName: String,
    rawMessage: String,
    isAgent: Boolean,
    currentUserName: String,
    defaultOtherName: String
): Pair<String, String> {
    if (isAgent) {
        return currentUserName.ifBlank { explicitName.ifBlank { "Bạn" } } to rawMessage
    }
    if (explicitName.isNotBlank()) {
        return explicitName to rawMessage
    }
    val colonIdx = rawMessage.indexOf(": ")
    if (colonIdx in 2..36) {
        val candidateName = rawMessage.substring(0, colonIdx).trim()
        val body = rawMessage.substring(colonIdx + 2)
        if (candidateName.isNotBlank() && body.isNotBlank()) {
            return candidateName to body
        }
    }
    return defaultOtherName to rawMessage
}

private data class ChatMessageLayoutMetrics(
    val avatarSize: androidx.compose.ui.unit.Dp,
    val maxBubbleWidth: androidx.compose.ui.unit.Dp
)

private fun computeChatLayoutMetrics(chatPaneWidthDp: Float): ChatMessageLayoutMetrics {
    val chatScale = (chatPaneWidthDp / 760f).coerceIn(0.88f, 1.16f)
    return ChatMessageLayoutMetrics(
        avatarSize = (34f * chatScale).coerceIn(29f, 38f).dp,
        maxBubbleWidth = (chatPaneWidthDp * 0.72f).coerceIn(240f, 760f).dp
    )
}

@Composable
private fun SenderMetaHeaderRow(
    displayName: String,
    timestamp: String,
    isAgent: Boolean
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
    ) {
        if (isAgent) {
            if (timestamp.isNotBlank()) {
                Text(
                    text = timestamp,
                    color = TextDim,
                    fontSize = 10.sp,
                    lineHeight = 13.sp
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = displayName,
                color = NeonCyan,
                fontSize = 11.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.width(5.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(NeonCyan.copy(alpha = 0.18f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = "Bạn",
                    color = NeonCyan,
                    fontSize = 9.5.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            Text(
                text = displayName,
                color = NeonTeal,
                fontSize = 11.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Bold
            )
            if (timestamp.isNotBlank()) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = timestamp,
                    color = TextDim,
                    fontSize = 10.sp,
                    lineHeight = 13.sp
                )
            }
        }
    }
}

// Bong bóng tin nhắn văn bản (Hiển thị Avatar + Tên người nhắn trong Chat 1-1 & Chat Nhóm)
@Composable
private fun ChatBubbleRow(
    message: ChatMessage,
    currentUserName: String = "Bạn",
    currentUserAvatar: String = "",
    defaultOtherName: String = "Khách hàng",
    isCustomerRole: Boolean = false,
    isUnifiedSupportChat: Boolean = false,
    chatPaneWidthDp: Float = 760f,
    onSaveAsOrgKnowledge: (() -> Unit)? = null
) {
    if (message.senderType == MessageSenderType.SYSTEM) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFE0F2FE))
                    .border(0.7.dp, Color(0xFF7DD3FC), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = message.message,
                    color = NeonCyan,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        return
    }

    val layoutMetrics = remember(chatPaneWidthDp) { computeChatLayoutMetrics(chatPaneWidthDp) }
    val participant = remember(
        message.senderType,
        message.senderName,
        message.senderAvatar,
        message.message,
        currentUserName,
        currentUserAvatar,
        defaultOtherName,
        isCustomerRole,
        isUnifiedSupportChat
    ) {
        resolveBubbleParticipant(
            senderType = message.senderType,
            explicitName = message.senderName,
            explicitAvatar = message.senderAvatar,
            rawMessage = message.message,
            currentUserName = currentUserName,
            currentUserAvatar = currentUserAvatar,
            defaultOtherName = defaultOtherName,
            isCustomerRole = isCustomerRole,
            isUnifiedSupportChat = isUnifiedSupportChat
        )
    }
    val isFromMe = participant.isFromMe

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isFromMe) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        // Avatar người nhắn (bên trái)
        if (!isFromMe) {
            UserAvatarBadge(
                avatarSpec = participant.avatarSpec,
                fallbackName = participant.displayName,
                size = layoutMetrics.avatarSize,
                borderColor = NeonTeal.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
        }

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = layoutMetrics.maxBubbleWidth)
                .padding(
                    start = if (isFromMe) 28.dp else 0.dp,
                    end = if (isFromMe) 0.dp else 28.dp
                ),
            horizontalAlignment = if (isFromMe) Alignment.End else Alignment.Start
        ) {
            SenderMetaHeaderRow(
                displayName = participant.displayName,
                timestamp = message.timestamp,
                isAgent = isFromMe
            )

            Spacer(modifier = Modifier.height(2.dp))

            Box(
                modifier = Modifier
                    .then(
                        if (isFromMe) {
                            Modifier
                                .clip(RoundedCornerShape(20.dp, 4.dp, 20.dp, 20.dp))
                                .background(Color(0xFFE0F2FE))
                                .border(
                                    1.dp,
                                    Brush.linearGradient(listOf(Color(0xFF7DD3FC), Color(0xFFBAE6FD))),
                                    RoundedCornerShape(20.dp, 4.dp, 20.dp, 20.dp)
                                )
                        } else {
                            Modifier
                                .clip(RoundedCornerShape(4.dp, 20.dp, 20.dp, 20.dp))
                                .background(Color(0xFFF1F5F9))
                                .border(
                                    0.9.dp,
                                    Color(0xFFCBD5E1),
                                    RoundedCornerShape(4.dp, 20.dp, 20.dp, 20.dp)
                                )
                        }
                    )
                    .padding(horizontal = 16.dp, vertical = 11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = participant.bodyText,
                        color = TextWhite,
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    if (isFromMe) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(NeonTeal)
                        )
                    }
                }
            }

            if (onSaveAsOrgKnowledge != null && isFromMe) {
                var savedLocally by remember(message.id) { mutableStateOf(false) }
                Spacer(modifier = Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (savedLocally) Color(0xFFE3F6EC) else Color(0xFFF5F3FF))
                        .clickable(enabled = !savedLocally) {
                            savedLocally = true
                            onSaveAsOrgKnowledge()
                        }
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (savedLocally) "✅ Đã lưu vào Trí nhớ AI" else "💡 Lưu tri thức",
                        color = if (savedLocally) Color(0xFF15803D) else NeonPurple.copy(alpha = 0.85f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Avatar của chính bạn (bên phải)
        if (isFromMe) {
            Spacer(modifier = Modifier.width(10.dp))
            UserAvatarBadge(
                avatarSpec = participant.avatarSpec,
                fallbackName = participant.displayName,
                size = layoutMetrics.avatarSize,
                borderColor = NeonCyan.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

// Thẻ tài liệu / ảnh đính kèm (Hiển thị Thumbnail Ảnh, Tải về & Mở xem trực tiếp)
@Composable
private fun DocumentAttachmentItem(
    attachment: FileAttachment,
    senderType: MessageSenderType = MessageSenderType.CUSTOMER,
    senderName: String = "",
    senderAvatar: String = "",
    timestamp: String = "",
    currentUserName: String = "Bạn",
    currentUserAvatar: String = "",
    defaultOtherName: String = "Khách hàng",
    isCustomerRole: Boolean = false,
    isUnifiedSupportChat: Boolean = false,
    chatPaneWidthDp: Float = 760f,
    onPreviewFile: (FileAttachment, File?) -> Unit = { _, _ -> }
) {
    val scope = rememberCoroutineScope()
    val layoutMetrics = remember(chatPaneWidthDp) { computeChatLayoutMetrics(chatPaneWidthDp) }
    val isImage = remember(attachment.fileName) { FileTransferManager.isImageFileName(attachment.fileName) }
    var resolvedFile by remember(attachment.fileId, attachment.localPath) {
        mutableStateOf(FileTransferManager.resolveLocalFile(attachment, includeServerStorage = isImage))
    }
    var isDownloading by remember(attachment.fileId) { mutableStateOf(false) }

    LaunchedEffect(attachment.fileId, isImage) {
        if (isImage && resolvedFile == null) {
            FileTransferManager.downloadFile(fileId = attachment.fileId).onSuccess { downloaded ->
                resolvedFile = downloaded
            }
        }
    }

    val imageBitmap = remember(resolvedFile?.absolutePath, isImage) {
        if (isImage && resolvedFile != null) AvatarBitmapCache.loadBitmap(resolvedFile!!.absolutePath) else null
    }

    val participant = remember(
        senderType,
        senderName,
        senderAvatar,
        currentUserName,
        currentUserAvatar,
        defaultOtherName,
        isCustomerRole,
        isUnifiedSupportChat
    ) {
        resolveBubbleParticipant(
            senderType = senderType,
            explicitName = senderName,
            explicitAvatar = senderAvatar,
            rawMessage = "",
            currentUserName = currentUserName,
            currentUserAvatar = currentUserAvatar,
            defaultOtherName = defaultOtherName,
            isCustomerRole = isCustomerRole,
            isUnifiedSupportChat = isUnifiedSupportChat
        )
    }
    val isFromMe = participant.isFromMe

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isFromMe) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isFromMe) {
            UserAvatarBadge(
                avatarSpec = participant.avatarSpec,
                fallbackName = participant.displayName,
                size = layoutMetrics.avatarSize,
                borderColor = NeonTeal.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
        }

        Column(
            modifier = Modifier.weight(1f, fill = false),
            horizontalAlignment = if (isFromMe) Alignment.End else Alignment.Start
        ) {
            SenderMetaHeaderRow(
                displayName = participant.displayName,
                timestamp = timestamp,
                isAgent = isFromMe
            )

            Spacer(modifier = Modifier.height(2.dp))

            // Khung ảnh hoặc tài liệu đính kèm
            Box(
                modifier = Modifier
                    .widthIn(min = 220.dp, max = layoutMetrics.maxBubbleWidth.coerceIn(240.dp, 460.dp))
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (isFromMe) Color(0xFFE0F2FE) else Color(0xFFF1F5F9))
                    .border(
                        1.dp,
                        if (isFromMe) {
                            Brush.linearGradient(listOf(Color(0xFF7DD3FC), Color(0xFF5EEAD4)))
                        } else {
                            Brush.linearGradient(listOf(Color(0xFFCBD5E1), Color(0xFF93C5FD)))
                        },
                        RoundedCornerShape(18.dp)
                    )
                    .padding(14.dp)
            ) {
                Column {
                    // Hiển thị ảnh thu nhỏ ngay bên trong bong bóng chat nếu là tệp hình ảnh
                    if (isImage && imageBitmap != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 110.dp, max = 210.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                                .clickable { onPreviewFile(attachment, resolvedFile) }
                        ) {
                            Image(
                                bitmap = imageBitmap,
                                contentDescription = attachment.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xB8090F1E))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "🔍 Bấm phóng to",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Icon file / ảnh chữ nhật bo góc
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFFFFFFF))
                                .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isImage) Icons.Default.Image else Icons.Default.Description,
                                contentDescription = attachment.fileName,
                                tint = if (isImage) NeonCyan else TextMuted,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = attachment.fileName,
                                color = TextWhite,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                // Nút Mở xem hoặc Tải & Mở xem
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (resolvedFile != null) NeonTeal.copy(alpha = 0.22f) else NeonCyan.copy(alpha = 0.2f))
                                        .border(
                                            0.7.dp,
                                            if (resolvedFile != null) NeonTeal.copy(alpha = 0.65f) else NeonCyan.copy(alpha = 0.6f),
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable(enabled = !isDownloading) {
                                            val existing = resolvedFile ?: FileTransferManager.resolveLocalFile(attachment, includeServerStorage = false)
                                            if (existing != null) {
                                                resolvedFile = existing
                                                onPreviewFile(attachment, existing)
                                            } else {
                                                scope.launch {
                                                    isDownloading = true
                                                    val res = FileTransferManager.downloadFile(fileId = attachment.fileId)
                                                    isDownloading = false
                                                    res.onSuccess { downloaded ->
                                                        resolvedFile = downloaded
                                                        onPreviewFile(attachment, downloaded)
                                                    }
                                                }
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = when {
                                            isDownloading -> "⏳ Đang tải..."
                                            resolvedFile != null -> "👁 Mở xem"
                                            else -> "⬇ Tải & Mở xem"
                                        },
                                        color = if (resolvedFile != null) NeonTeal else NeonCyan,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                if (resolvedFile != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFFFFFFFF))
                                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                                            .clickable {
                                                resolvedFile?.let { FileTransferManager.openFileWithSystemViewer(it) }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "🚀 Mở ngoài",
                                            color = TextWhite,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Text(
                                text = "${attachment.fileSize} • ${if (isImage) "Hình ảnh" else "Tài liệu đính kèm"}",
                                color = TextDim,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (isFromMe) {
            Spacer(modifier = Modifier.width(10.dp))
            UserAvatarBadge(
                avatarSpec = participant.avatarSpec,
                fallbackName = participant.displayName,
                size = layoutMetrics.avatarSize,
                borderColor = NeonCyan.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun AttachmentPreviewDialog(
    attachment: FileAttachment,
    file: File?,
    onDismiss: () -> Unit
) {
    val isImage = remember(attachment.fileName) { FileTransferManager.isImageFileName(attachment.fileName) }
    val imageBitmap = remember(file?.absolutePath, isImage) {
        if (isImage && file != null) AvatarBitmapCache.loadBitmap(file.absolutePath) else null
    }
    val textContent = remember(file?.absolutePath, isImage) {
        if (!isImage && file != null && file.exists() && file.length() <= 512L * 1024L) {
            runCatching {
                val rawBytes = file.readBytes()
                val looksLikeBinaryPdf = rawBytes.size >= 5 && rawBytes.take(5).toByteArray().decodeToString() == "%PDF-"
                val hasNullByte = rawBytes.any { it == 0.toByte() }
                if (looksLikeBinaryPdf || hasNullByte) {
                    null
                } else {
                    rawBytes.decodeToString()
                }
            }.getOrNull()
        } else null
    }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(620.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonCyan, shadowElevation = 32.dp)
                .padding(24.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f).padding(end = 10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonCyan.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isImage) Icons.Default.Image else Icons.Default.Description,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = attachment.fileName,
                                color = TextWhite,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${attachment.fileSize} • ${if (isImage) "Hình ảnh" else "Tài liệu"}",
                                color = NeonTeal,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF1F5F9))
                            .border(0.8.dp, Color(0xFFCBD5E1), CircleShape)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Đóng", tint = TextMuted, modifier = Modifier.size(15.dp))
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Vùng xem ảnh phóng to hoặc nội dung tệp
                when {
                    imageBitmap != null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 200.dp, max = 420.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFF1F5F9))
                                .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = imageBitmap,
                                contentDescription = attachment.fileName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().padding(6.dp)
                            )
                        }
                    }
                    textContent != null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 340.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFF8FAFC))
                                .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
                                .padding(14.dp)
                        ) {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                Text(
                                    text = textContent,
                                    color = TextWhite,
                                    fontSize = 12.5.sp,
                                    lineHeight = 19.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                    else -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFF1F5F9))
                                .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
                                .padding(18.dp)
                        ) {
                            Text(
                                text = "Tệp '${attachment.fileName}' (${attachment.fileSize}) đã được lưu trên máy của bạn.\nHãy bấm nút '🚀 Mở bằng ứng dụng máy tính' bên dưới để mở xem trực tiếp.",
                                color = TextMuted,
                                fontSize = 12.5.sp,
                                lineHeight = 19.sp
                            )
                        }
                    }
                }

                if (file != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "📁 Đường dẫn lưu trên máy: ${file.absolutePath}",
                        color = TextDim,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (file != null && file.exists()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF1F5F9))
                                .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                                .clickable { FileTransferManager.openContainingFolder(file) }
                                .padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Text("📂 Mở thư mục chứa tệp", color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                                .border(0.9.dp, Color(0xFF0284C7).copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .clickable { FileTransferManager.openFileWithSystemViewer(file) }
                                .padding(horizontal = 16.dp, vertical = 9.dp)
                        ) {
                            Text("🚀 Mở bằng ứng dụng máy tính", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF1F5F9))
                                .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                                .clickable { onDismiss() }
                                .padding(horizontal = 16.dp, vertical = 9.dp)
                        ) {
                            Text("Đóng", color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

private data class ChatKnowledgeDocEntry(
    val id: String,
    val title: String,
    val category: String,
    val content: String,
    val tags: List<String>,
    val internalOnly: Boolean,
    val source: String
)

@Composable
private fun InsertKnowledgeInChatDialog(
    isAdminRole: Boolean,
    isCustomerChannel: Boolean,
    localOfficialArticles: List<KnowledgeItem>,
    onDismiss: () -> Unit,
    onFillInput: (String) -> Unit,
    onSendDirect: (String) -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) } // 0 = Tài liệu chuẩn | 1 = Kinh nghiệm AI
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }
    var serverDocs by remember { mutableStateOf<List<OfficialDocItem>>(emptyList()) }
    var approvedMemories by remember { mutableStateOf<List<OrgMemoryItem>>(emptyList()) }

    LaunchedEffect(Unit) {
        isLoading = true
        val roleTag = if (isAdminRole) "ADMIN" else "STAFF"
        serverDocs = PulseAiApiClient.fetchOfficialDocs()
        approvedMemories = PulseAiApiClient.fetchOrgMemories(status = "APPROVED", role = roleTag)
            .filter { it.approvalStatus == "APPROVED" }
        isLoading = false
    }

    val mergedDocs = remember(serverDocs, localOfficialArticles, isCustomerChannel, searchQuery) {
        val backendMapped = serverDocs.map { doc ->
            ChatKnowledgeDocEntry(
                id = doc.id,
                title = doc.title,
                category = doc.category,
                content = doc.content,
                tags = doc.tags,
                internalOnly = doc.internalOnly,
                source = doc.source
            )
        }
        val backendTitles = backendMapped.map { it.title.trim().lowercase() }.toSet()
        val fallbackMapped = localOfficialArticles
            .filter { it.title.trim().lowercase() !in backendTitles }
            .map { item ->
                ChatKnowledgeDocEntry(
                    id = item.id,
                    title = item.title,
                    category = item.category,
                    content = item.summary,
                    tags = item.tags,
                    internalOnly = false,
                    source = "Kho chuẩn mặc định"
                )
            }
        (backendMapped + fallbackMapped)
            .filter { !isCustomerChannel || !it.internalOnly }
            .filter { doc ->
                searchQuery.isBlank() ||
                    doc.title.contains(searchQuery, true) ||
                    doc.content.contains(searchQuery, true) ||
                    doc.category.contains(searchQuery, true) ||
                    doc.tags.any { t -> t.contains(searchQuery, true) }
            }
    }

    val filteredMemories = remember(approvedMemories, isCustomerChannel, searchQuery) {
        approvedMemories
            .filter { !isCustomerChannel || it.scope != "INTERNAL_ONLY" }
            .filter { mem ->
                searchQuery.isBlank() ||
                    mem.canonicalQuestion.contains(searchQuery, true) ||
                    mem.verifiedAnswer.contains(searchQuery, true) ||
                    mem.category.contains(searchQuery, true) ||
                    mem.tags.any { t -> t.contains(searchQuery, true) }
            }
    }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(640.dp)
                .heightIn(max = 580.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonTeal, shadowElevation = 24.dp)
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "📚 Chèn Tài liệu & Tri thức AI vào Chat",
                            color = TextWhite,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isCustomerChannel) {
                                "Đang tự động ẩn nội dung Chỉ Nội bộ để an toàn khi trả lời Khách hàng"
                            } else {
                                "Kênh nội bộ — hiển thị cả tài liệu Công khai & Nội bộ"
                            },
                            color = if (isCustomerChannel) NeonTeal else TextDim,
                            fontSize = 11.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF1F5F9))
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Đóng", tint = TextMuted, modifier = Modifier.size(16.dp))
                    }
                }

                // Tabs + Search
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(
                        0 to "📘 Tài liệu chuẩn (${mergedDocs.size})",
                        1 to "🧠 Kinh nghiệm AI (${filteredMemories.size})"
                    ).forEach { (idx, label) ->
                        val active = selectedTab == idx
                        val accent = if (idx == 0) NeonCyan else NeonPurple
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) accent.copy(alpha = 0.16f) else Color(0xFFF1F5F9))
                                .border(0.9.dp, if (active) accent else Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                                .clickable { selectedTab = idx }
                                .padding(horizontal = 11.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = label,
                                color = if (active) accent else TextMuted,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFFF8FAFC))
                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = TextDim, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    Text("Tìm tài liệu, câu hỏi, #tag...", color = TextDim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    textStyle = TextStyle(color = TextWhite, fontSize = 11.5.sp),
                                    singleLine = true,
                                    cursorBrush = SolidColor(NeonCyan),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f, fill = false).heightIn(min = 240.dp, max = 390.dp).fillMaxWidth()) {
                    if (isLoading && mergedDocs.isEmpty() && filteredMemories.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Đang tải Tài liệu & Trí nhớ AI...", color = TextMuted, fontSize = 12.5.sp)
                        }
                    } else if (selectedTab == 0) {
                        if (mergedDocs.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Không tìm thấy tài liệu chuẩn phù hợp.", color = TextDim, fontSize = 12.5.sp)
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(items = mergedDocs, key = { "${it.id}_${it.title}" }) { doc ->
                                    val insertPayload = "[Tài liệu: ${doc.title}]\n${doc.content}"
                                    ChatKnowledgeInsertCard(
                                        category = doc.category,
                                        isInternalOnly = doc.internalOnly,
                                        title = doc.title,
                                        bodyPreview = doc.content,
                                        tags = doc.tags,
                                        footerMeta = doc.source,
                                        onFill = { onFillInput(insertPayload) },
                                        onSendNow = { onSendDirect(insertPayload) }
                                    )
                                }
                            }
                        }
                    } else {
                        if (filteredMemories.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Chưa có kinh nghiệm tư vấn AI phù hợp.", color = TextDim, fontSize = 12.5.sp)
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(items = filteredMemories, key = { it.id }) { mem ->
                                    ChatKnowledgeInsertCard(
                                        category = mem.category,
                                        isInternalOnly = mem.scope == "INTERNAL_ONLY",
                                        title = "❓ ${mem.canonicalQuestion}",
                                        bodyPreview = mem.verifiedAnswer,
                                        tags = mem.tags,
                                        footerMeta = "👤 ${mem.contributorName} • Dùng ${mem.reuseCount} lượt",
                                        onFill = { onFillInput(mem.verifiedAnswer) },
                                        onSendNow = { onSendDirect(mem.verifiedAnswer) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatKnowledgeInsertCard(
    category: String,
    isInternalOnly: Boolean,
    title: String,
    bodyPreview: String,
    tags: List<String>,
    footerMeta: String,
    onFill: () -> Unit,
    onSendNow: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFFF8FAFC))
            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFFE0F2FE))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(category, color = NeonCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isInternalOnly) Color(0xFFFEF3C7) else Color(0xFFE3F6EC))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (isInternalOnly) "🔒 Nội bộ" else "🌐 Công khai",
                            color = if (isInternalOnly) Color(0xFFB45309) else Color(0xFF15803D),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(footerMeta, color = TextDim, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Text(title, color = TextWhite, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(
                text = bodyPreview,
                color = TextMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    tags.take(4).forEach { tag ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.White)
                                .border(0.6.dp, Color(0xFFE2E8F0), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("#$tag", color = TextDim, fontSize = 10.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFFE0F2FE))
                            .border(0.8.dp, Color(0xFF7DD3FC), RoundedCornerShape(8.dp))
                            .clickable(onClick = onFill)
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Text("✏️ Điền vào ô nhập", color = NeonCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFFE3F6EC))
                            .border(0.8.dp, Color(0xFF86EFAC), RoundedCornerShape(8.dp))
                            .clickable(onClick = onSendNow)
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Text("💬 Gửi ngay", color = Color(0xFF15803D), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
