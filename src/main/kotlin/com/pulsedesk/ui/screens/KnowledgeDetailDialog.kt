package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Visibility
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
import com.pulsedesk.model.KnowledgeItem
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.components.modalSurface
import com.pulsedesk.ui.theme.*

@Composable
fun KnowledgeDetailDialog(
    article: KnowledgeItem,
    onDismiss: () -> Unit,
    onApplyToChat: (String) -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(600.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonTeal, shadowElevation = 32.dp)
                .padding(26.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                // Header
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
                                .background(NeonTeal.copy(alpha = 0.2f))
                                .border(1.dp, NeonTeal, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = null,
                                tint = NeonTeal,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "CƠ SỞ TRI THỨC SME",
                                color = NeonTeal,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                            Text(
                                text = "Cập nhật gần nhất: ${article.lastUpdated}",
                                color = TextDim,
                                fontSize = 10.sp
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

                // Tiêu đề bài viết
                Text(
                    text = article.title,
                    color = TextWhite,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 24.sp
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Tags & View Count
                Row(verticalAlignment = Alignment.CenterVertically) {
                    article.tags.forEach { tag ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(NeonTeal.copy(alpha = 0.15f))
                                .border(0.8.dp, NeonTeal.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 2.5.dp)
                        ) {
                            Text(text = "#$tag", color = NeonCyan, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = null,
                            tint = TextDim,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = "${article.viewsCount} lượt xem", color = TextDim, fontSize = 10.5.sp)
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Tóm tắt nội dung
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
                        .padding(16.dp)
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(NeonTeal)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Nội dung chuẩn hướng dẫn:",
                                color = NeonTeal,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = article.summary,
                            color = TextWhite.copy(alpha = 0.95f),
                            fontSize = 13.5.sp,
                            lineHeight = 21.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Nút hành động
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF1F5F9))
                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text(text = "Đóng", color = TextMuted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .shadow(8.dp, RoundedCornerShape(12.dp), spotColor = Color(0x400284C7))
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                            .border(1.dp, Color(0xFF0284C7).copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .clickable {
                                onApplyToChat(article.summary)
                                onDismiss()
                            }
                            .padding(horizontal = 18.dp, vertical = 9.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Trích dẫn vào hội thoại",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CreateKnowledgeDialog(
    onDismiss: () -> Unit,
    onKnowledgeCreated: (title: String, category: String, tags: List<String>, summary: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Chính sách SME") }
    var tagsInput by remember { mutableStateOf("rag, cskh") }
    var summary by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(560.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonTeal, shadowElevation = 32.dp)
                .padding(24.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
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
                                .background(NeonTeal.copy(alpha = 0.2f))
                                .border(1.dp, NeonTeal, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = NeonTeal,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Thêm tài liệu vào kho RAG",
                                color = TextWhite,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Dùng để nhân viên trích dẫn nhanh & AI Copilot đối soát",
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

                Text("Tiêu đề tài liệu *", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                KbDialogField(
                    value = title,
                    onValueChange = { title = it; errorMsg = null },
                    placeholder = "Ví dụ: Quy trình xử lý khiếu nại giao hàng chậm"
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Danh mục", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(6.dp))
                        KbDialogField(
                            value = category,
                            onValueChange = { category = it },
                            placeholder = "Chính sách SME"
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Thẻ (#tag cách nhau bởi dấu phẩy)", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(6.dp))
                        KbDialogField(
                            value = tagsInput,
                            onValueChange = { tagsInput = it },
                            placeholder = "refund, policy"
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text("Nội dung chuẩn hướng dẫn *", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                        .padding(14.dp)
                ) {
                    if (summary.isEmpty()) {
                        Text(
                            text = "Nhập các bước xử lý hoặc câu trả lời mẫu chuẩn để nhân viên trích dẫn...",
                            color = TextDim,
                            fontSize = 12.5.sp
                        )
                    }
                    BasicTextField(
                        value = summary,
                        onValueChange = { summary = it; errorMsg = null },
                        textStyle = TextStyle(color = TextWhite, fontSize = 13.sp, lineHeight = 19.sp),
                        cursorBrush = SolidColor(NeonCyan),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                errorMsg?.let { err ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = "⚠️ $err", color = StatusError, fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF1F5F9))
                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text("Hủy bỏ", color = TextMuted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .shadow(8.dp, RoundedCornerShape(12.dp), spotColor = Color(0x400284C7))
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                            .border(1.dp, Color(0xFF0284C7).copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .clickable {
                                if (title.isBlank() || summary.isBlank()) {
                                    errorMsg = "Vui lòng nhập đầy đủ Tiêu đề và Nội dung hướng dẫn!"
                                } else {
                                    val parsedTags = tagsInput.split(",")
                                        .map { it.trim().removePrefix("#") }
                                        .filter { it.isNotBlank() }
                                        .ifEmpty { listOf("rag") }
                                    onKnowledgeCreated(
                                        title.trim(),
                                        category.trim().ifBlank { "Chính sách SME" },
                                        parsedTags,
                                        summary.trim()
                                    )
                                    onDismiss()
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 9.dp)
                    ) {
                        Text("Lưu vào kho RAG", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun KbDialogField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF1F5F9))
            .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, color = TextDim, fontSize = 12.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(color = TextWhite, fontSize = 12.5.sp),
            cursorBrush = SolidColor(NeonCyan),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
