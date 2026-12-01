package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsedesk.model.Conversation
import com.pulsedesk.model.ConversationLockStateDto
import com.pulsedesk.model.TicketLockState
import com.pulsedesk.model.isSupportConversation
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.ui.components.UserAvatarBadge
import com.pulsedesk.ui.theme.*

@Composable
fun ConversationListCard(
    conversation: Conversation,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    peerAvatarSpec: String = "",
    lockState: ConversationLockStateDto? = null,
    currentStaffIdentity: String = "",
    showSupportLockBadge: Boolean = false
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (isSelected) Color(0xFFE0F2FE) else Color(0xFFF8FAFC)
            )
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) NeonCyan else Color(0xFFE2E8F0),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val resolvedAvatarSpec = peerAvatarSpec.ifBlank {
                if (conversation.avatarInitials.isNotBlank()) {
                    "preset:${conversation.avatarColorIndex}:${conversation.avatarInitials}"
                } else {
                    ""
                }
            }
            UserAvatarBadge(
                avatarSpec = resolvedAvatarSpec,
                fallbackName = conversation.customerName,
                size = 40.dp,
                borderColor = when {
                    isSelected -> NeonCyan
                    conversation.isOnline -> NeonTeal.copy(alpha = 0.7f)
                    else -> Color(0xFFCBD5E1)
                }
            )

            Spacer(modifier = Modifier.width(10.dp))

            // Thông tin hội thoại (tối đa 3 dòng gọn gàng)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.customerName,
                    color = TextWhite,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                if (conversation.isSpam) {
                    val spamLabel = if (conversation.spamReason.isNotBlank()) {
                        "🚫 Spam · ${conversation.spamReason}"
                    } else {
                        "🚫 Spam"
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(StatusError.copy(alpha = 0.14f))
                            .border(0.6.dp, StatusError.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = spamLabel,
                            color = StatusError,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (showSupportLockBadge && isSupportConversation(conversation.id)) {
                    val effectiveState = lockState?.state ?: TicketLockState.WAITING
                    val handlerName = lockState?.assignedInternalName?.takeIf { it.isNotBlank() }
                    val isMine = effectiveState == TicketLockState.ASSIGNED &&
                        (PulseAuthApiClient.isSameAccount(lockState?.assignedUserId.orEmpty(), currentStaffIdentity) ||
                            PulseAuthApiClient.isSameAccount(lockState?.assignedInternalName.orEmpty(), currentStaffIdentity))
                    val (badgeText, badgeColor) = when {
                        effectiveState == TicketLockState.RESOLVED ->
                            (if (handlerName != null) "✅ Đã xử lý: $handlerName" else "✅ Đã xử lý") to NeonGreen
                        isMine -> "🟢 Bạn đang xử lý" to NeonTeal
                        effectiveState == TicketLockState.ASSIGNED ->
                            "🔒 ${handlerName ?: "Người khác"} đang xử lý" to StatusError
                        else -> "⏳ Chờ tiếp nhận" to AmberVip
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeColor.copy(alpha = 0.14f))
                            .border(0.6.dp, badgeColor.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = badgeText,
                            color = badgeColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Text(
                        text = conversation.topic,
                        color = TextMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = conversation.lastMessage,
                    color = TextDim,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Thời gian & Huy hiệu số tin chưa đọc (chỉ hiện khi có tin chưa đọc)
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.heightIn(min = 42.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (conversation.isOnline) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(NeonGreen)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = conversation.timestamp,
                        color = TextDim,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Normal
                    )
                }

                if (conversation.unreadCount > 0) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(NeonCyan)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (conversation.unreadCount > 99) "99+" else conversation.unreadCount.toString(),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
