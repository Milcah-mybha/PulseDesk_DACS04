package com.pulsedesk.ui.screens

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pulsedesk.model.Conversation
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.components.modalSurface
import com.pulsedesk.ui.theme.*

@Composable
fun CreateGroupDialog(
    onDismiss: () -> Unit,
    onGroupCreated: (name: String, topic: String) -> Unit
) {
    var groupName by remember { mutableStateOf("") }
    var groupTopic by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(480.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonPurple, shadowElevation = 32.dp)
                .padding(24.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonPurple.copy(alpha = 0.25f))
                                .border(1.dp, NeonPurple, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.GroupAdd,
                                contentDescription = null,
                                tint = NeonPurple,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Tạo phòng chat nhóm mới",
                                color = TextWhite,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Phòng hội thoại phân luồng nội bộ SME & CSKH",
                                color = TextDim,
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
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng",
                            tint = TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text("Tên nhóm thảo luận *", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                DialogTextField(
                    value = groupName,
                    onValueChange = {
                        groupName = it
                        errorMsg = null
                    },
                    placeholder = "Ví dụ: Tổ Kỹ thuật Thanh toán 502"
                )

                Spacer(modifier = Modifier.height(14.dp))

                Text("Chủ đề / Mục tiêu hỗ trợ", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                DialogTextField(
                    value = groupTopic,
                    onValueChange = { groupTopic = it },
                    placeholder = "Ví dụ: Xử lý sự cố lỗi kết nối cổng ngân hàng"
                )

                errorMsg?.let { err ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = "⚠️ $err", color = StatusError, fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(24.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Hủy bỏ", color = TextDim, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .shadow(8.dp, RoundedCornerShape(12.dp), spotColor = Color(0x407C3AED))
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.horizontalGradient(listOf(NeonPurple, Color(0xFF6D28D9))))
                            .border(1.dp, NeonPurple.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .clickable {
                                if (groupName.isBlank()) {
                                    errorMsg = "Vui lòng nhập tên nhóm thảo luận!"
                                } else {
                                    val finalTopic = if (groupTopic.isBlank()) "Trao đổi nghiệp vụ" else groupTopic.trim()
                                    onGroupCreated(groupName.trim(), finalTopic)
                                    onDismiss()
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Tạo nhóm ngay", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun JoinGroupDialog(
    onDismiss: () -> Unit,
    availableGroups: List<Conversation>,
    onJoinGroup: (code: String) -> Unit
) {
    var groupCodeInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(460.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonTeal, shadowElevation = 32.dp)
                .padding(24.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonTeal.copy(alpha = 0.25f))
                                .border(1.dp, NeonTeal, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.VpnKey,
                                contentDescription = null,
                                tint = NeonTeal,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Gia nhập nhóm bằng mã",
                                color = TextWhite,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Nhập mã định danh nhóm (Group Access Code)",
                                color = TextDim,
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
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng",
                            tint = TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text("Mã nhóm (Group Code) *", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                DialogTextField(
                    value = groupCodeInput,
                    onValueChange = {
                        groupCodeInput = it.uppercase()
                        errorMsg = null
                    },
                    placeholder = "Ví dụ: PULSE-SME-01 hoặc TECH-PAY-502"
                )

                // Gợi ý mã nhóm hiện hành
                if (availableGroups.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Gợi ý mã nhóm đang hoạt động:", color = TextDim, fontSize = 11.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        availableGroups.take(2).forEach { grp ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
                                    .clickable { groupCodeInput = grp.groupCode }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(grp.groupCode, color = NeonCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                errorMsg?.let { err ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = "⚠️ $err", color = StatusError, fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(24.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Hủy bỏ", color = TextDim, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .shadow(8.dp, RoundedCornerShape(12.dp), spotColor = Color(0x400284C7))
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                            .border(1.dp, Color(0xFF0284C7).copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .clickable {
                                val cleanCode = groupCodeInput.trim()
                                if (cleanCode.isBlank()) {
                                    errorMsg = "Vui lòng nhập mã nhóm hợp lệ!"
                                } else {
                                    onJoinGroup(cleanCode)
                                    onDismiss()
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Tham gia nhóm", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun GroupMembersDialog(
    conversation: Conversation,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(460.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonPurple, shadowElevation = 32.dp)
                .padding(24.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonPurple.copy(alpha = 0.25f))
                                .border(1.dp, NeonPurple, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Groups,
                                contentDescription = null,
                                tint = NeonPurple,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Thành viên nhóm",
                                color = TextWhite,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${conversation.customerName} • Mã: ${conversation.groupCode}",
                                color = TextDim,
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
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng",
                            tint = TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "DANH SÁCH THÀNH VIÊN (${conversation.members.size})",
                    color = NeonCyan,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp
                )

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(conversation.members) { member ->
                        val isAdmin = member.contains("Admin", ignoreCase = true)
                        val isAi = member.contains("AI", ignoreCase = true)
                        val isStaff = member.contains("Staff", ignoreCase = true)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF8FAFC))
                                .border(0.8.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isAdmin -> Brush.linearGradient(listOf(Color(0xFFE11D48), Color(0xFF9333EA)))
                                            isAi -> Brush.linearGradient(listOf(NeonTeal, Color(0xFF2563EB)))
                                            else -> Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF059669)))
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isAi) "AI" else member.take(2).uppercase(),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(10.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = member,
                                    color = TextWhite,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = when {
                                        isAdmin -> "Quản trị viên nhóm"
                                        isAi -> "Trợ lý hỗ trợ AI RAG Engine"
                                        else -> "Nhân viên trực tuyến • Đang hoạt động"
                                    },
                                    color = if (isAi) NeonPurple else TextDim,
                                    fontSize = 10.5.sp
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (isAi) NeonPurple else NeonGreen)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF1F5F9))
            .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, color = TextDim, fontSize = 12.5.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(color = TextWhite, fontSize = 13.sp),
            cursorBrush = SolidColor(NeonCyan),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
