package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsedesk.data.MockData
import com.pulsedesk.model.AiAssistantMessage
import com.pulsedesk.network.PulseAiApiClient
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun AiAssistantScreen(
    userRole: String = "Administrator",
    userId: String = "user_01",
    onArticleClick: ((com.pulsedesk.model.KnowledgeItem) -> Unit)? = null,
    onHandoffToHumanSupport: ((summary: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var messages by remember { mutableStateOf(MockData.aiAssistantInitialMessages) }
    var inputQuery by remember { mutableStateOf("") }
    var isAiThinking by remember { mutableStateOf(false) }
    var approvedOrgCount by remember { mutableStateOf(0) }
    var activeEngineStatus by remember { mutableStateOf("Trợ lý AI • Kế thừa Tri thức Tổ chức") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val isAdmin = userRole.contains("Admin", ignoreCase = true) || userRole.contains("Quản trị", ignoreCase = true)
    val isCustomer = userRole.contains("Khách", ignoreCase = true) || userRole.contains("Customer", ignoreCase = true)
    val normalizedRole = when {
        isAdmin -> "ADMIN"
        isCustomer -> "CUSTOMER"
        else -> "STAFF"
    }

    LaunchedEffect(normalizedRole) {
        val approved = PulseAiApiClient.fetchOrgMemories(status = "APPROVED", role = normalizedRole)
        approvedOrgCount = approved.size
        activeEngineStatus = if (approvedOrgCount > 0) {
            "Kế thừa toàn công ty • $approvedOrgCount kinh nghiệm"
        } else {
            "Hybrid RAG • Kế thừa Tri thức Tổ chức"
        }
    }

    LaunchedEffect(messages.size, isAiThinking) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size + (if (isAiThinking) 0 else -1))
        }
    }

    val suggestedQuestions = remember(isCustomer) {
        if (isCustomer) {
            listOf(
                "Sản phẩm của tôi lỗi trong 15 ngày đầu được đổi mới 1-1 thế nào?",
                "Tôi quét mã QR bị trừ tiền 2 lần thì bao lâu được hoàn tiền?",
                "Làm sao để yêu cầu xuất hóa đơn điện tử VAT (PDF) cho đơn hàng?",
                "Tôi muốn gặp nhân viên tư vấn trực tiếp"
            )
        } else {
            listOf(
                "Chính sách bảo hành và đổi mới 1-1 trong 15 ngày quy định thế nào?",
                "Quy trình hoàn tiền khi khách mua Laptop bị trừ tiền 2 lần?",
                "Hướng dẫn xuất hóa đơn điện tử VAT (PDF) cho khách doanh nghiệp?",
                "Kinh nghiệm xử lý lỗi phần cứng từ đồng nghiệp tổ kỹ thuật?"
            )
        }
    }

    fun handleSend(query: String) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank() || isAiThinking) return
        val historyBefore = messages.map { Pair(it.isUser, it.text) }
        val userMsg = AiAssistantMessage(
            id = "user_${System.currentTimeMillis()}",
            isUser = true,
            text = cleanQuery,
            timestamp = "Vừa xong"
        )
        messages = messages + userMsg
        inputQuery = ""
        isAiThinking = true

        scope.launch {
            val result = PulseAiApiClient.askGemini(
                question = cleanQuery,
                userRole = normalizedRole,
                userId = userId,
                chatHistory = historyBefore
            )

            activeEngineStatus = when {
                result.source == "BACKEND_RAG" && result.inheritedSourceCount > 0 ->
                    "Kế thừa ${result.inheritedSourceCount} kinh nghiệm đồng nghiệp • Hybrid RAG"
                result.source == "BACKEND_RAG" ->
                    if (approvedOrgCount > 0) "Kế thừa toàn công ty • $approvedOrgCount kinh nghiệm" else "Backend Hybrid RAG • PulseDesk"
                else ->
                    "Trợ lý AI PulseDesk"
            }

            val botMsg = AiAssistantMessage(
                id = "bot_${System.currentTimeMillis()}",
                isUser = false,
                text = result.answer,
                timestamp = "Vừa xong",
                citations = result.citations,
                confidenceScore = if (result.source == "BACKEND_RAG" || result.confidenceScore > 0.0) result.confidenceScore else null,
                routingDecision = result.routingDecision,
                shouldHandoffToHuman = result.shouldHandoffToHuman,
                handoffSummary = result.handoffSummary,
                queryLogId = result.queryLogId,
                inheritedSourceCount = result.inheritedSourceCount
            )
            messages = messages + botMsg
            isAiThinking = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .glassmorphism(shape = RoundedCornerShape(22.dp))
            .padding(18.dp)
    ) {
        // Tiêu đề AI Assistant & Trạng thái kế thừa
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .shadow(8.dp, CircleShape, spotColor = NeonPurple)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(NeonPurple, Color(0xFF6B21A8)))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "PulseDesk AI Assistant",
                            color = TextWhite,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(NeonPurple.copy(alpha = 0.16f))
                                .border(0.8.dp, NeonPurple.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = activeEngineStatus,
                                color = NeonPurple,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Text(
                        text = "Kế thừa kinh nghiệm tư vấn toàn tổ chức • Tự động ẩn danh & trích dẫn nguồn",
                        color = TextDim,
                        fontSize = 11.sp
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFF1F5F9))
                    .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                    .clickable {
                        messages = MockData.aiAssistantInitialMessages
                        inputQuery = ""
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "New Chat",
                        tint = TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Đoạn chat mới",
                        color = TextMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(items = messages, key = { it.id }) { msg ->
                AiMessageBubble(
                    message = msg,
                    isCustomer = isCustomer,
                    onArticleClick = onArticleClick,
                    onHandoffToHumanSupport = onHandoffToHumanSupport,
                    onSubmitFeedback = { msgId, queryLogId, helpful ->
                        scope.launch {
                            val ok = PulseAiApiClient.submitAiFeedback(queryLogId, helpful)
                            if (ok) {
                                messages = messages.map {
                                    if (it.id == msgId) it.copy(feedbackState = if (helpful) "HELPFUL" else "UNHELPFUL")
                                    else it
                                }
                            }
                        }
                    }
                )
            }

            if (isAiThinking) {
                item {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 3.dp))
                            .background(Color(0xFFF3E8FF))
                            .border(1.dp, NeonPurple.copy(alpha = 0.45f), RoundedCornerShape(16.dp, 16.dp, 16.dp, 3.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Psychology,
                                contentDescription = null,
                                tint = NeonPurple,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Đang truy xuất Trí nhớ Tổ chức & Tài liệu chuẩn PulseDesk...",
                                color = TextWhite,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            suggestedQuestions.forEach { question ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                        .clickable { handleSend(question) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = question,
                        color = TextMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .glassmorphism(shape = RoundedCornerShape(18.dp), shadowElevation = 8.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (inputQuery.isEmpty()) {
                        Text(
                            text = "Hỏi Chatbot thông minh về chính sách hoặc kinh nghiệm xử lý (Enter để gửi)...",
                            color = TextDim,
                            fontSize = 13.sp
                        )
                    }
                    BasicTextField(
                        value = inputQuery,
                        onValueChange = { inputQuery = it },
                        textStyle = TextStyle(color = TextWhite, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(NeonPurple),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { keyEvent ->
                                if ((keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) && !keyEvent.isShiftPressed) {
                                    if (keyEvent.type == KeyEventType.KeyDown) {
                                        handleSend(inputQuery)
                                    }
                                    true
                                } else false
                            }
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .shadow(8.dp, CircleShape, spotColor = NeonPurple)
                        .clip(CircleShape)
                        .background(
                            if (inputQuery.isNotBlank() && !isAiThinking) {
                                Brush.linearGradient(listOf(NeonPurple, Color(0xFF6B21A8)))
                            } else {
                                Brush.linearGradient(listOf(Color(0xFFE2E8F0), Color(0xFFCBD5E1)))
                            }
                        )
                        .clickable(enabled = inputQuery.isNotBlank() && !isAiThinking) {
                            handleSend(inputQuery)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = if (inputQuery.isNotBlank() && !isAiThinking) Color.White else TextDim,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AiMessageBubble(
    message: AiAssistantMessage,
    isCustomer: Boolean,
    onArticleClick: ((com.pulsedesk.model.KnowledgeItem) -> Unit)? = null,
    onHandoffToHumanSupport: ((summary: String) -> Unit)? = null,
    onSubmitFeedback: (msgId: String, queryLogId: String, helpful: Boolean) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.isUser) Alignment.End else Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 700.dp)
                .then(
                    if (message.isUser) {
                        Modifier
                            .clip(RoundedCornerShape(16.dp, 16.dp, 3.dp, 16.dp))
                            .background(Brush.linearGradient(listOf(Color(0xFFE0F2FE), Color(0xFFDBEAFE))))
                            .border(1.dp, Color(0xFF7DD3FC), RoundedCornerShape(16.dp, 16.dp, 3.dp, 16.dp))
                    } else {
                        Modifier
                            .clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 3.dp))
                            .background(Color(0xFFF8FAFC))
                            .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(16.dp, 16.dp, 16.dp, 3.dp))
                    }
                )
                .padding(14.dp)
        ) {
            Column {
                // Nhãn Confidence Routing cho câu trả lời Chatbot
                if (!message.isUser && message.confidenceScore != null && message.routingDecision.isNotBlank()) {
                    val pct = (message.confidenceScore * 100).toInt()
                    val (badgeBg, badgeBorder, badgeTextColor, badgeLabel) = when (message.routingDecision) {
                        "AUTO_ANSWERED" -> listOf(
                            Color(0xFFDCFCE7), Color(0xFF86EFAC), Color(0xFF15803D),
                            "✅ Tin cậy cao $pct% • Trả lời từ tri thức xác thực"
                        )
                        "COPILOT_ASSIST" -> listOf(
                            Color(0xFFFEF3C7), Color(0xFFFCD34D), Color(0xFFB45309),
                            "💡 Độ tin cậy trung bình $pct% • Thông tin tham khảo"
                        )
                        "ESCALATED_TO_HUMAN" -> listOf(
                            Color(0xFFFEE2E2), Color(0xFFFCA5A5), Color(0xFFB91C1C),
                            "🎧 Tin cậy $pct% • Đề xuất chuyển Tư vấn viên trực ca"
                        )
                        else -> listOf(
                            Color(0xFFFEE2E2), Color(0xFFFCA5A5), Color(0xFFB91C1C),
                            "🛡️ Chặn bảo mật"
                        )
                    }
                    Box(
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(badgeBg as Color)
                            .border(0.7.dp, badgeBorder as Color, RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = badgeLabel as String,
                            color = badgeTextColor as Color,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Text(
                    text = message.text,
                    color = TextWhite,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )

                // Nút chuyển sang nhân viên trực ca kèm tóm tắt nếu độ tin cậy thấp hoặc khách yêu cầu người thật
                if (!message.isUser && message.shouldHandoffToHuman && isCustomer && onHandoffToHumanSupport != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.horizontalGradient(listOf(NeonCyan, NeonTeal)))
                            .clickable {
                                val summary = message.handoffSummary.ifBlank { message.text }
                                onHandoffToHumanSupport(summary)
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.SupportAgent,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Chuyển ngay sang Tư vấn viên trực ca (kèm tóm tắt)",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Trích dẫn nguồn tham khảo Hybrid RAG (phân biệt nguồn Kế thừa vs Tài liệu chính thức)
                if (message.citations.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Nguồn đối soát & kế thừa tri thức:",
                        color = NeonTeal,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        message.citations.forEach { citation ->
                            val isInherited = citation.sourceType == "INHERITED_MEMORY"
                            val pillBg = if (isInherited) Color(0xFFF3E8FF) else Color(0xFFE3F6EC)
                            val pillBorder = if (isInherited) NeonPurple.copy(alpha = 0.45f) else NeonTeal.copy(alpha = 0.45f)
                            val accentColor = if (isInherited) NeonPurple else NeonTeal
                            val tagPrefix = if (isInherited) {
                                "🧠 Kế thừa • ${citation.contributorName.ifBlank { citation.section }}"
                            } else {
                                "📘 Chính sách chính thức • ${citation.section}"
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(pillBg)
                                    .border(0.6.dp, pillBorder, RoundedCornerShape(8.dp))
                                    .clickable(enabled = !isInherited && onArticleClick != null) {
                                        val article = MockData.knowledgeBase.find {
                                            it.title.contains(citation.title, ignoreCase = true) ||
                                                citation.title.contains(it.title, ignoreCase = true) ||
                                                it.tags.any { tag -> citation.title.contains(tag, ignoreCase = true) }
                                        } ?: MockData.knowledgeBase.firstOrNull()
                                        if (article != null) {
                                            onArticleClick?.invoke(article)
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (isInherited) Icons.Default.Psychology else Icons.AutoMirrored.Filled.MenuBook,
                                            contentDescription = null,
                                            tint = accentColor,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Column {
                                            Text(
                                                text = citation.title,
                                                color = TextWhite,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = tagPrefix,
                                                color = accentColor,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${(citation.score * 100).toInt()}% khớp",
                                        color = accentColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                // Thanh phản hồi chất lượng 👍 / 👎 (Active Feedback Loop)
                if (!message.isUser && message.queryLogId.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Câu trả lời có hữu ích?",
                            color = TextDim,
                            fontSize = 10.5.sp
                        )
                        val helpfulSelected = message.feedbackState == "HELPFUL"
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (helpfulSelected) Color(0xFFDCFCE7) else Color(0xFFF1F5F9))
                                .border(0.7.dp, if (helpfulSelected) Color(0xFF16A34A) else Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
                                .clickable { onSubmitFeedback(message.id, message.queryLogId, true) }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.ThumbUp,
                                    contentDescription = "Hữu ích",
                                    tint = if (helpfulSelected) Color(0xFF15803D) else TextMuted,
                                    modifier = Modifier.size(11.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Hữu ích",
                                    color = if (helpfulSelected) Color(0xFF15803D) else TextMuted,
                                    fontSize = 10.sp,
                                    fontWeight = if (helpfulSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                        val unhelpfulSelected = message.feedbackState == "UNHELPFUL"
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (unhelpfulSelected) Color(0xFFFEE2E2) else Color(0xFFF1F5F9))
                                .border(0.7.dp, if (unhelpfulSelected) Color(0xFFDC2626) else Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
                                .clickable { onSubmitFeedback(message.id, message.queryLogId, false) }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.ThumbDown,
                                    contentDescription = "Chưa chuẩn",
                                    tint = if (unhelpfulSelected) Color(0xFFB91C1C) else TextMuted,
                                    modifier = Modifier.size(11.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Chưa chuẩn",
                                    color = if (unhelpfulSelected) Color(0xFFB91C1C) else TextMuted,
                                    fontSize = 10.sp,
                                    fontWeight = if (unhelpfulSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = message.timestamp,
            color = TextDim,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}
