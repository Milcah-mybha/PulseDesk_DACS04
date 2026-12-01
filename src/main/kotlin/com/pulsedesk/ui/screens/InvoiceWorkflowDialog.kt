package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pulsedesk.model.ChatMessage
import com.pulsedesk.model.Conversation
import com.pulsedesk.model.MessageSenderType
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

/**
 * Hộp thoại Quy trình Xuất Hóa đơn Bản mềm (PDF / VAT) có phân quyền chặt chẽ:
 * - Nhân viên CSKH (STAFF): Dùng AI bóc tách thông tin từ chat -> tạo yêu cầu PENDING_ADMIN chờ Quản trị viên duyệt.
 * - Quản trị viên (ADMIN): Duyệt yêu cầu của nhân viên (hoặc tự lập & xuất trực tiếp) -> sinh file PDF thật
 *   có mã băm SHA-256 và gửi thẳng vào khung chat khách hàng.
 */
@Composable
fun InvoiceWorkflowDialog(
    conversation: Conversation,
    messages: List<ChatMessage>,
    isAdminRole: Boolean,
    onDismiss: () -> Unit,
    onFeedbackMessage: (String) -> Unit,
    initialTab: Int = if (isAdminRole) 0 else 1,
    initialRequests: List<PulseAuthApiClient.InvoiceRequestDto> = emptyList(),
    initialDraft: PulseAuthApiClient.InvoiceDraftDto? = null,
    initialStatusNotice: String? = null,
    skipRemoteLoad: Boolean = false
) {
    val scope = rememberCoroutineScope()
    val vnFormat = remember { NumberFormat.getInstance(Locale("vi", "VN")) }

    var activeTab by remember { mutableStateOf(initialTab) } // 0 = Danh sách / Duyệt, 1 = Lập mới bằng AI
    var requests by remember { mutableStateOf(initialRequests) }
    var pendingCount by remember { mutableStateOf(initialRequests.count { it.status == "PENDING_ADMIN" }) }
    var isBusy by remember { mutableStateOf(false) }
    var statusNotice by remember { mutableStateOf(initialStatusNotice) }

    // Form fields
    var orderCode by remember { mutableStateOf(initialDraft?.orderCode ?: "#DH2026") }
    var buyerName by remember { mutableStateOf(initialDraft?.buyerName ?: conversation.customerName) }
    var taxCode by remember { mutableStateOf(initialDraft?.taxCode ?: "") }
    var buyerEmail by remember { mutableStateOf(initialDraft?.buyerEmail ?: conversation.customerEmail) }
    var itemSummary by remember { mutableStateOf(initialDraft?.itemSummary ?: "") }
    var subtotalText by remember { mutableStateOf((initialDraft?.subtotalVnd ?: 1500000L).toString()) }
    var vatPercent by remember { mutableStateOf(initialDraft?.vatPercent ?: 10) }
    var aiNote by remember { mutableStateOf(initialDraft?.aiNote) }

    suspend fun reloadRequests() {
        val (pending, list) = PulseAuthApiClient.fetchInvoiceRequests(
            conversationId = if (isAdminRole) null else conversation.id,
            status = "ALL"
        )
        pendingCount = pending
        requests = list
    }

    LaunchedEffect(Unit) {
        if (skipRemoteLoad) return@LaunchedEffect
        reloadRequests()
        // Tự động nhờ AI bóc tách sẵn từ tin nhắn gần nhất của khách hàng
        val recentCustomerText = messages
            .filter { it.senderType == MessageSenderType.CUSTOMER && it.message.isNotBlank() }
            .takeLast(4)
            .joinToString(" | ") { it.message.trim() }
        if (recentCustomerText.isNotBlank()) {
            val draft = PulseAuthApiClient.extractInvoiceDraft(
                text = recentCustomerText,
                customerName = conversation.customerName,
                customerEmail = conversation.customerEmail
            )
            if (draft != null) {
                orderCode = draft.orderCode
                buyerName = draft.buyerName
                taxCode = draft.taxCode
                buyerEmail = draft.buyerEmail
                itemSummary = draft.itemSummary
                subtotalText = draft.subtotalVnd.toString()
                vatPercent = draft.vatPercent
                aiNote = draft.aiNote
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        InvoiceWorkflowCardContent(
            conversation = conversation,
            messages = messages,
            isAdminRole = isAdminRole,
            onDismiss = onDismiss,
            onFeedbackMessage = onFeedbackMessage,
            initialTab = initialTab,
            initialRequests = initialRequests,
            initialDraft = initialDraft,
            initialStatusNotice = initialStatusNotice,
            skipRemoteLoad = skipRemoteLoad
        )
    }
}

@Composable
internal fun InvoiceWorkflowCardContent(
    conversation: Conversation,
    messages: List<ChatMessage>,
    isAdminRole: Boolean,
    onDismiss: () -> Unit,
    onFeedbackMessage: (String) -> Unit,
    initialTab: Int = if (isAdminRole) 0 else 1,
    initialRequests: List<PulseAuthApiClient.InvoiceRequestDto> = emptyList(),
    initialDraft: PulseAuthApiClient.InvoiceDraftDto? = null,
    initialStatusNotice: String? = null,
    skipRemoteLoad: Boolean = false
) {
    val scope = rememberCoroutineScope()
    val vnFormat = remember { NumberFormat.getInstance(Locale("vi", "VN")) }

    var activeTab by remember { mutableStateOf(initialTab) }
    var requests by remember { mutableStateOf(initialRequests) }
    var pendingCount by remember { mutableStateOf(initialRequests.count { it.status == "PENDING_ADMIN" }) }
    var isBusy by remember { mutableStateOf(false) }
    var statusNotice by remember { mutableStateOf(initialStatusNotice) }

    var orderCode by remember { mutableStateOf(initialDraft?.orderCode ?: "#DH2026") }
    var buyerName by remember { mutableStateOf(initialDraft?.buyerName ?: conversation.customerName) }
    var taxCode by remember { mutableStateOf(initialDraft?.taxCode ?: "") }
    var buyerEmail by remember { mutableStateOf(initialDraft?.buyerEmail ?: conversation.customerEmail) }
    var itemSummary by remember { mutableStateOf(initialDraft?.itemSummary ?: "") }
    var subtotalText by remember { mutableStateOf((initialDraft?.subtotalVnd ?: 1500000L).toString()) }
    var vatPercent by remember { mutableStateOf(initialDraft?.vatPercent ?: 10) }
    var aiNote by remember { mutableStateOf(initialDraft?.aiNote) }

    suspend fun reloadRequests() {
        val (pending, list) = PulseAuthApiClient.fetchInvoiceRequests(
            conversationId = if (isAdminRole) null else conversation.id,
            status = "ALL"
        )
        pendingCount = pending
        requests = list
    }

    LaunchedEffect(Unit) {
        if (skipRemoteLoad) return@LaunchedEffect
        reloadRequests()
        val recentCustomerText = messages
            .filter { it.senderType == MessageSenderType.CUSTOMER && it.message.isNotBlank() }
            .takeLast(4)
            .joinToString(" | ") { it.message.trim() }
        if (recentCustomerText.isNotBlank()) {
            val draft = PulseAuthApiClient.extractInvoiceDraft(
                text = recentCustomerText,
                customerName = conversation.customerName,
                customerEmail = conversation.customerEmail
            )
            if (draft != null) {
                orderCode = draft.orderCode
                buyerName = draft.buyerName
                taxCode = draft.taxCode
                buyerEmail = draft.buyerEmail
                itemSummary = draft.itemSummary
                subtotalText = draft.subtotalVnd.toString()
                vatPercent = draft.vatPercent
                aiNote = draft.aiNote
            }
        }
    }

        Column(
            modifier = Modifier
                .width(620.dp)
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(20.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isAdminRole) "🧾 Quản lý & Xuất Hóa đơn Bản mềm (PDF)" else "🧾 Yêu cầu Xuất Hóa đơn Bản mềm (PDF)",
                        color = TextWhite,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isAdminRole) {
                            "Quyền Quản trị viên: Phê duyệt và gửi trực tiếp hóa đơn PDF vào khung chat khách hàng."
                        } else {
                            "Quyền Nhân viên: Dùng AI bóc tách thông tin và gửi Quản trị viên phê duyệt."
                        },
                        color = TextMuted,
                        fontSize = 11.5.sp
                    )
                }
                Text(
                    text = "✕",
                    color = TextDim,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            // Tab switcher
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val tab0Label = if (isAdminRole) "⏳ Chờ duyệt & Lịch sử ($pendingCount)" else "📋 Yêu cầu đã gửi (${requests.size})"
                val tab1Label = if (isAdminRole) "✨ AI bóc tách & Xuất ngay" else "✨ AI bóc tách & Gửi duyệt"
                listOf(0 to tab0Label, 1 to tab1Label).forEach { (idx, label) ->
                    val selected = activeTab == idx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) NeonCyan.copy(alpha = 0.16f) else Color(0xFFF1F5F9))
                            .border(0.9.dp, if (selected) NeonCyan else Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                            .clickable { activeTab = idx }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) NeonCyan else TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (!statusNotice.isNullOrBlank()) {
                val ok = statusNotice!!.startsWith("✅")
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (ok) Color(0xFFDCFCE7) else Color(0xFFFEE2E2))
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = statusNotice!!,
                        color = if (ok) Color(0xFF15803D) else StatusError,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (activeTab == 0) {
                if (requests.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Chưa có yêu cầu xuất hóa đơn nào.\nChuyển sang tab '✨ AI bóc tách' để tạo yêu cầu mới.",
                            color = TextDim,
                            fontSize = 12.5.sp
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false).heightIn(max = 390.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(requests, key = { it.id }) { req ->
                            val isPending = req.status == "PENDING_ADMIN"
                            val isIssued = req.status == "ISSUED"
                            val statusColor = when {
                                isIssued -> Color(0xFF15803D)
                                isPending -> AmberVip
                                else -> StatusError
                            }
                            val statusLabel = when {
                                isIssued -> "✅ Đã xuất PDF (${req.invoiceNumber})"
                                isPending -> "⏳ Chờ Admin phê duyệt"
                                else -> "❌ Đã từ chối"
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFFF8FAFC))
                                    .border(0.9.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${req.orderCode} · ${req.buyerName}",
                                        color = TextWhite,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = statusLabel,
                                        color = statusColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = "MST: ${req.taxCode.ifBlank { "Cá nhân" }} · Email: ${req.buyerEmail.ifBlank { "Gửi qua Chat" }} · Người lập: ${req.requestedByName}",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = "Nội dung: ${req.itemSummary}",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = "Tổng thanh toán: ${vnFormat.format(req.totalVnd)} VNĐ (gồm VAT ${req.vatPercent}%)",
                                    color = TextWhite,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (isPending && isAdminRole) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xFF16A34A))
                                                .clickable(enabled = !isBusy) {
                                                    isBusy = true
                                                    scope.launch {
                                                        val (ok, msg) = PulseAuthApiClient.approveAndIssueInvoice(req.id)
                                                        statusNotice = if (ok) "✅ $msg" else "⚠️ $msg"
                                                        if (ok) onFeedbackMessage("✅ $msg")
                                                        reloadRequests()
                                                        isBusy = false
                                                    }
                                                }
                                                .padding(horizontal = 14.dp, vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("✅ Duyệt & Xuất PDF vào Chat", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xFFFEE2E2))
                                                .border(0.8.dp, StatusError.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                                .clickable(enabled = !isBusy) {
                                                    isBusy = true
                                                    scope.launch {
                                                        val (ok, msg) = PulseAuthApiClient.rejectInvoiceRequest(req.id, "Cần bổ sung thêm thông tin MST/đơn hàng")
                                                        statusNotice = if (ok) "✅ $msg" else "⚠️ $msg"
                                                        reloadRequests()
                                                        isBusy = false
                                                    }
                                                }
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("❌ Từ chối", color = StatusError, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Tab 1: Form lập mới + AI bóc tách (nút gửi cố định gọn gàng ở đáy hộp thoại)
                val subVal = subtotalText.toLongOrNull() ?: 0L
                val totalVal = subVal + Math.round(subVal * (vatPercent / 100.0))
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!aiNote.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(NeonPurple.copy(alpha = 0.09f))
                                .border(0.8.dp, NeonPurple.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("✨ $aiNote", color = NeonPurple, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = orderCode,
                            onValueChange = { orderCode = it },
                            label = { Text("Mã đơn hàng", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = taxCode,
                            onValueChange = { taxCode = it },
                            label = { Text("Mã số thuế (MST)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = buyerName,
                            onValueChange = { buyerName = it },
                            label = { Text("Tên khách hàng / Công ty", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = buyerEmail,
                            onValueChange = { buyerEmail = it },
                            label = { Text("Email nhận hóa đơn", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = itemSummary,
                        onValueChange = { itemSummary = it },
                        label = { Text("Nội dung hàng hóa / dịch vụ", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = subtotalText,
                            onValueChange = { subtotalText = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Tiền hàng trước thuế (VNĐ)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.3f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("VAT:", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            listOf(0, 8, 10).forEach { pct ->
                                val sel = vatPercent == pct
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (sel) NeonCyan else Color(0xFFF1F5F9))
                                        .clickable { vatPercent = pct }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("$pct%", color = if (sel) Color.White else TextWhite, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "💰 Tổng cộng: ${vnFormat.format(totalVal)} VNĐ (VAT $vatPercent%)",
                        color = NeonTeal,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isAdminRole) Color(0xFF16A34A) else NeonCyan)
                            .clickable(enabled = !isBusy) {
                                isBusy = true
                                scope.launch {
                                    val (ok, msg, createdId) = PulseAuthApiClient.createInvoiceRequest(
                                        conversationId = conversation.id,
                                        orderCode = orderCode,
                                        buyerName = buyerName,
                                        taxCode = taxCode,
                                        buyerEmail = buyerEmail,
                                        itemSummary = itemSummary,
                                        subtotalVnd = subVal,
                                        vatPercent = vatPercent
                                    )
                                    if (ok && isAdminRole && !createdId.isNullOrBlank()) {
                                        val (issuedOk, issuedMsg) = PulseAuthApiClient.approveAndIssueInvoice(createdId)
                                        statusNotice = if (issuedOk) "✅ $issuedMsg" else "⚠️ $issuedMsg"
                                        if (issuedOk) onFeedbackMessage("✅ $issuedMsg")
                                    } else {
                                        statusNotice = if (ok) "✅ $msg" else "⚠️ $msg"
                                        if (ok) onFeedbackMessage("✅ $msg")
                                    }
                                    reloadRequests()
                                    activeTab = 0
                                    isBusy = false
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isAdminRole) "✅ Ký & Xuất PDF vào Chat" else "📨 Gửi Admin duyệt xuất PDF",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
}
