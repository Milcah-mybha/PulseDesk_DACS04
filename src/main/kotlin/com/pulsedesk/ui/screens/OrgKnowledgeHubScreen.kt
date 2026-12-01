package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pulsedesk.model.*
import com.pulsedesk.network.PulseAiApiClient
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.components.modalSurface
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.launch
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import kotlin.math.roundToInt

enum class OrgKnowledgeSubTab {
    APPROVED_MEMORIES,
    REVIEW_QUEUE,
    OFFICIAL_DOCS,
    ANALYTICS
}

private enum class MemorySortMode(val label: String) {
    RECENT("Mới nhất"),
    MOST_REUSED("Dùng nhiều"),
    TOP_RATED("Hài lòng 👍")
}

private val QUICK_CATEGORIES = listOf(
    "Hóa đơn & Chứng từ VAT",
    "Thanh toán & Hoàn tiền",
    "Bảo hành & Kỹ thuật",
    "Giao nhận & Vận chuyển",
    "Tài khoản & Bảo mật",
    "Chính sách Giá & Ưu đãi",
    "Kinh nghiệm Tư vấn CSKH"
)

private val PII_PLACEHOLDER_MARKERS = listOf("<MÃ_ĐƠN>", "<SĐT>", "<EMAIL>", "<KHÁCH_HÀNG>", "<SỐ_TÀI_KHOẢN>")

@Composable
fun OrgKnowledgeHubScreen(
    userId: String,
    userDisplayName: String,
    userRole: String,
    isAdmin: Boolean,
    officialArticles: List<KnowledgeItem> = emptyList(),
    onOfficialArticleClick: (KnowledgeItem) -> Unit = {},
    onApplyOfficialArticleToChat: (KnowledgeItem) -> Unit = {},
    onCreateOfficialArticleClick: () -> Unit = {},
    onOfficialDocImported: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    initialTab: OrgKnowledgeSubTab = OrgKnowledgeSubTab.APPROVED_MEMORIES,
    initialMemories: List<OrgMemoryItem> = emptyList(),
    initialServerDocs: List<OfficialDocItem> = emptyList(),
    initialAnalytics: OrgKnowledgeAnalytics? = null,
    skipRemoteLoad: Boolean = false
) {
    var activeTab by remember { mutableStateOf(initialTab) }
    var searchQuery by remember { mutableStateOf("") }
    var scopeFilter by remember { mutableStateOf("ALL") }
    var categoryFilter by remember { mutableStateOf("ALL") }
    var sortMode by remember { mutableStateOf(MemorySortMode.RECENT) }

    var memories by remember { mutableStateOf<List<OrgMemoryItem>>(initialMemories) }
    var serverDocs by remember { mutableStateOf<List<OfficialDocItem>>(initialServerDocs) }
    var analytics by remember { mutableStateOf<OrgKnowledgeAnalytics?>(initialAnalytics) }
    var isLoading by remember { mutableStateOf(false) }
    var toastMessage by remember { mutableStateOf<String?>(null) }

    var showCaptureDialog by remember { mutableStateOf(false) }
    var prefillGapQuestion by remember { mutableStateOf("") }
    var editingMemory by remember { mutableStateOf<OrgMemoryItem?>(null) }
    var editingPrefillPolish by remember { mutableStateOf<KnowledgePolishResult?>(null) }
    var showImportDocDialog by remember { mutableStateOf(false) }
    var showSimulateDialog by remember { mutableStateOf(false) }
    var simulateInitialQuestion by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()
    val roleTag = if (isAdmin) "ADMIN" else "STAFF"

    fun reloadAll() {
        scope.launch {
            isLoading = true
            memories = PulseAiApiClient.fetchOrgMemories(status = "ALL", role = roleTag)
            serverDocs = PulseAiApiClient.fetchOfficialDocs()
            analytics = PulseAiApiClient.fetchOrgAnalytics()
            isLoading = false
        }
    }

    LaunchedEffect(userId, isAdmin) {
        if (!skipRemoteLoad) {
            reloadAll()
        }
    }

    val availableCategories = remember(memories) {
        val fromItems = memories.filter { it.approvalStatus == "APPROVED" }
            .map { it.category.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        listOf("ALL") + fromItems
    }

    val approvedList = remember(memories, searchQuery, scopeFilter, categoryFilter, sortMode) {
        val filtered = memories.filter { it.approvalStatus == "APPROVED" }
            .filter { scopeFilter == "ALL" || it.scope == scopeFilter }
            .filter { categoryFilter == "ALL" || it.category.equals(categoryFilter, ignoreCase = true) }
            .filter {
                searchQuery.isBlank() ||
                    it.canonicalQuestion.contains(searchQuery, true) ||
                    it.verifiedAnswer.contains(searchQuery, true) ||
                    it.contributorName.contains(searchQuery, true) ||
                    it.category.contains(searchQuery, true) ||
                    it.tags.any { tag -> tag.contains(searchQuery, true) }
            }
        when (sortMode) {
            MemorySortMode.RECENT -> filtered.sortedByDescending { it.updatedAt }
            MemorySortMode.MOST_REUSED -> filtered.sortedByDescending { it.reuseCount }
            MemorySortMode.TOP_RATED -> filtered.sortedByDescending { (it.helpfulCount * 2) - it.unhelpfulCount }
        }
    }

    val reviewQueueList = remember(memories, searchQuery) {
        memories.filter { it.approvalStatus == "PENDING_REVIEW" || it.approvalStatus == "NEEDS_REVIEW" }
            .filter {
                searchQuery.isBlank() ||
                    it.canonicalQuestion.contains(searchQuery, true) ||
                    it.verifiedAnswer.contains(searchQuery, true) ||
                    it.contributorName.contains(searchQuery, true) ||
                    it.category.contains(searchQuery, true) ||
                    it.tags.any { tag -> tag.contains(searchQuery, true) }
            }
    }

    // Hợp nhất tài liệu đồng bộ từ Backend + fallback từ SQLite/Mock nếu offline
    val unifiedOfficialDocs = remember(serverDocs, officialArticles, searchQuery) {
        val backendMapped = serverDocs.map { doc ->
            UnifiedOfficialDocEntry(
                id = doc.id,
                title = doc.title,
                category = doc.category,
                content = doc.content,
                tags = doc.tags,
                internalOnly = doc.internalOnly,
                source = doc.source,
                viewCount = doc.viewCount,
                updatedAt = doc.updatedAt.take(10).ifBlank { "Đã đồng bộ" },
                isBackendBacked = true
            )
        }
        val backendTitles = backendMapped.map { it.title.trim().lowercase() }.toSet()
        val localFallbacks = officialArticles
            .filter { it.title.trim().lowercase() !in backendTitles }
            .map { item ->
                UnifiedOfficialDocEntry(
                    id = item.id,
                    title = item.title,
                    category = item.category,
                    content = item.summary,
                    tags = item.tags,
                    internalOnly = false,
                    source = "Kho chuẩn mặc định",
                    viewCount = item.viewsCount,
                    updatedAt = item.lastUpdated,
                    isBackendBacked = false
                )
            }
        (backendMapped + localFallbacks).filter { doc ->
            searchQuery.isBlank() ||
                doc.title.contains(searchQuery, true) ||
                doc.content.contains(searchQuery, true) ||
                doc.category.contains(searchQuery, true) ||
                doc.tags.any { t -> t.contains(searchQuery, true) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .glassmorphism(shape = RoundedCornerShape(22.dp))
            .padding(18.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .shadow(8.dp, CircleShape, spotColor = NeonPurple)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(NeonPurple, NeonCyan))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Psychology,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Trung tâm Tri thức AI",
                        color = TextWhite,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Dạy AI từ kinh nghiệm tư vấn thật • Tự động che dữ liệu nhạy cảm • Thử nghiệm trực tiếp",
                        color = TextDim,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ActionPillButton(
                    label = "🧪 Thử hỏi AI",
                    bg = Color(0xFFF3E8FF),
                    fg = NeonPurple,
                    border = NeonPurple.copy(alpha = 0.5f),
                    onClick = {
                        simulateInitialQuestion = ""
                        showSimulateDialog = true
                    }
                )

                ActionPillButton(
                    label = "+ Dạy AI mới",
                    bg = NeonTeal.copy(alpha = 0.16f),
                    fg = NeonTeal,
                    border = NeonTeal.copy(alpha = 0.55f),
                    onClick = {
                        prefillGapQuestion = ""
                        showCaptureDialog = true
                    }
                )

                if (isAdmin) {
                    ActionPillButton(
                        label = "📄 Nạp tài liệu",
                        bg = NeonCyan.copy(alpha = 0.16f),
                        fg = NeonCyan,
                        border = NeonCyan.copy(alpha = 0.55f),
                        onClick = { showImportDocDialog = true }
                    )
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFF1F5F9))
                        .border(0.8.dp, Color(0xFFCBD5E1), CircleShape)
                        .clickable { reloadAll() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Làm mới",
                        tint = TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        if (toastMessage != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFE3F6EC))
                    .border(0.8.dp, Color(0xFF86EFAC), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        toastMessage ?: "",
                        color = Color(0xFF15803D),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(
                        "Đóng",
                        color = TextMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { toastMessage = null }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 4 Sub-tabs + Search
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OrgSubTabButton(
                label = "✅ Đang hoạt động (${memories.count { it.approvalStatus == "APPROVED" }})",
                selected = activeTab == OrgKnowledgeSubTab.APPROVED_MEMORIES,
                accentColor = NeonTeal,
                onClick = { activeTab = OrgKnowledgeSubTab.APPROVED_MEMORIES }
            )
            val queueCount = memories.count { it.approvalStatus == "PENDING_REVIEW" || it.approvalStatus == "NEEDS_REVIEW" }
            OrgSubTabButton(
                label = "⏳ Chờ duyệt ($queueCount)",
                selected = activeTab == OrgKnowledgeSubTab.REVIEW_QUEUE,
                accentColor = if (queueCount > 0) Color(0xFFD97706) else NeonCyan,
                onClick = { activeTab = OrgKnowledgeSubTab.REVIEW_QUEUE }
            )
            OrgSubTabButton(
                label = "📚 Tài liệu chuẩn (${unifiedOfficialDocs.size})",
                selected = activeTab == OrgKnowledgeSubTab.OFFICIAL_DOCS,
                accentColor = NeonCyan,
                onClick = { activeTab = OrgKnowledgeSubTab.OFFICIAL_DOCS }
            )
            OrgSubTabButton(
                label = "📊 Hiệu quả & Lỗ hổng",
                selected = activeTab == OrgKnowledgeSubTab.ANALYTICS,
                accentColor = NeonPurple,
                onClick = { activeTab = OrgKnowledgeSubTab.ANALYTICS }
            )

            Spacer(modifier = Modifier.weight(1f))

            if (activeTab != OrgKnowledgeSubTab.ANALYTICS) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 175.dp, max = 230.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = TextDim, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                val ph = if (activeTab == OrgKnowledgeSubTab.OFFICIAL_DOCS) {
                                    "Tìm tài liệu, #tag..."
                                } else {
                                    "Tìm câu hỏi, trả lời, #tag..."
                                }
                                Text(ph, color = TextDim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Xóa tìm kiếm",
                                tint = TextDim,
                                modifier = Modifier.size(14.dp).clickable { searchQuery = "" }
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (activeTab) {
            OrgKnowledgeSubTab.APPROVED_MEMORIES -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Phạm vi:", color = TextDim, fontSize = 11.sp)
                            listOf(
                                "ALL" to "Tất cả",
                                "PUBLIC_CUSTOMER" to "🌐 Công khai (Khách & NV)",
                                "INTERNAL_ONLY" to "🔒 Chỉ Nội bộ"
                            ).forEach { (key, title) ->
                                FilterChipPill(
                                    label = title,
                                    selected = scopeFilter == key,
                                    accent = if (key == "INTERNAL_ONLY") Color(0xFFD97706) else NeonCyan,
                                    onClick = { scopeFilter = key }
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Sắp xếp:", color = TextDim, fontSize = 11.sp)
                            MemorySortMode.entries.forEach { mode ->
                                FilterChipPill(
                                    label = mode.label,
                                    selected = sortMode == mode,
                                    accent = NeonPurple,
                                    onClick = { sortMode = mode }
                                )
                            }
                        }
                    }

                    if (availableCategories.size > 2) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Danh mục:", color = TextDim, fontSize = 11.sp)
                            availableCategories.forEach { cat ->
                                FilterChipPill(
                                    label = if (cat == "ALL") "Tất cả danh mục" else cat,
                                    selected = categoryFilter == cat,
                                    accent = NeonTeal,
                                    onClick = { categoryFilter = cat }
                                )
                            }
                        }
                    }
                }

                if (approvedList.isEmpty()) {
                    EmptyKnowledgePlaceholder(
                        text = if (isLoading) {
                            "Đang tải Trí nhớ Tổ chức..."
                        } else if (searchQuery.isNotBlank() || scopeFilter != "ALL" || categoryFilter != "ALL") {
                            "Không tìm thấy tri thức phù hợp với bộ lọc hiện tại. Bạn có thể bấm xóa bộ lọc hoặc '+ Dạy AI mới'."
                        } else {
                            "Chưa có kinh nghiệm tư vấn nào được kích hoạt. Khi nhân viên bấm 'Hoàn tất' hội thoại, bấm 'Lưu làm tri thức chung' trong khung chat, hoặc nhấn '+ Dạy AI mới', tri thức đã ẩn danh PII sẽ hiển thị tại đây."
                        }
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(items = approvedList, key = { it.id }) { mem ->
                            OrgMemoryCard(
                                item = mem,
                                isAdmin = isAdmin,
                                showReviewActions = false,
                                onApprove = {},
                                onApproveReplace = {},
                                onEdit = {
                                    editingPrefillPolish = null
                                    editingMemory = mem
                                },
                                onAutoFixGenericTitle = {
                                    scope.launch {
                                        val polished = PulseAiApiClient.polishOrgMemory(
                                            question = mem.canonicalQuestion,
                                            answer = mem.verifiedAnswer,
                                            category = mem.category,
                                            excludeId = mem.id
                                        )
                                        editingPrefillPolish = polished
                                        editingMemory = mem
                                    }
                                },
                                onTestInSimulator = {
                                    simulateInitialQuestion = if (isGenericDisplayQuestion(mem.canonicalQuestion)) {
                                        mem.verifiedAnswer.take(80)
                                    } else {
                                        mem.canonicalQuestion
                                    }
                                    showSimulateDialog = true
                                },
                                onCopyAnswer = {
                                    copyToSystemClipboard(mem.verifiedAnswer)
                                    toastMessage = "📋 Đã sao chép câu trả lời chuẩn vào khay nhớ tạm!"
                                },
                                onTagClick = { clickedTag -> searchQuery = clickedTag },
                                onReject = {},
                                onDelete = {
                                    scope.launch {
                                        val (ok, msg) = PulseAiApiClient.reviewOrgMemory(mem.id, "DELETE", roleTag, userDisplayName)
                                        toastMessage = msg
                                        if (ok) reloadAll()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            OrgKnowledgeSubTab.REVIEW_QUEUE -> {
                if (reviewQueueList.isEmpty()) {
                    EmptyKnowledgePlaceholder(
                        text = "Hàng đợi trống! Tất cả kinh nghiệm đóng góp đều đã được Admin phê duyệt."
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(items = reviewQueueList, key = { it.id }) { mem ->
                            OrgMemoryCard(
                                item = mem,
                                isAdmin = isAdmin,
                                showReviewActions = true,
                                onApprove = {
                                    scope.launch {
                                        val (ok, msg) = PulseAiApiClient.reviewOrgMemory(mem.id, "APPROVE", roleTag, userDisplayName)
                                        toastMessage = msg
                                        if (ok) reloadAll()
                                    }
                                },
                                onApproveReplace = {
                                    scope.launch {
                                        val (ok, msg) = PulseAiApiClient.reviewOrgMemory(mem.id, "APPROVE_REPLACE_CONFLICT", roleTag, userDisplayName)
                                        toastMessage = msg
                                        if (ok) reloadAll()
                                    }
                                },
                                onEdit = {
                                    editingPrefillPolish = null
                                    editingMemory = mem
                                },
                                onAutoFixGenericTitle = {
                                    scope.launch {
                                        val polished = PulseAiApiClient.polishOrgMemory(
                                            question = mem.canonicalQuestion,
                                            answer = mem.verifiedAnswer,
                                            category = mem.category,
                                            excludeId = mem.id
                                        )
                                        editingPrefillPolish = polished
                                        editingMemory = mem
                                    }
                                },
                                onTestInSimulator = {
                                    simulateInitialQuestion = mem.canonicalQuestion
                                    showSimulateDialog = true
                                },
                                onCopyAnswer = {
                                    copyToSystemClipboard(mem.verifiedAnswer)
                                    toastMessage = "📋 Đã sao chép câu trả lời chuẩn!"
                                },
                                onTagClick = { clickedTag -> searchQuery = clickedTag },
                                onReject = {
                                    scope.launch {
                                        val (ok, msg) = PulseAiApiClient.reviewOrgMemory(mem.id, "REJECT", roleTag, userDisplayName)
                                        toastMessage = msg
                                        if (ok) reloadAll()
                                    }
                                },
                                onDelete = {
                                    scope.launch {
                                        val (ok, msg) = PulseAiApiClient.reviewOrgMemory(mem.id, "DELETE", roleTag, userDisplayName)
                                        toastMessage = msg
                                        if (ok) reloadAll()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            OrgKnowledgeSubTab.OFFICIAL_DOCS -> {
                UnifiedOfficialDocsList(
                    docs = unifiedOfficialDocs,
                    isAdmin = isAdmin,
                    onImportClick = { showImportDocDialog = true },
                    onViewClick = { doc ->
                        onOfficialArticleClick(
                            KnowledgeItem(
                                id = doc.id,
                                title = doc.title,
                                category = doc.category,
                                summary = doc.content,
                                tags = doc.tags,
                                lastUpdated = doc.updatedAt,
                                viewsCount = doc.viewCount
                            )
                        )
                    },
                    onApplyToChat = { doc ->
                        onApplyOfficialArticleToChat(
                            KnowledgeItem(
                                id = doc.id,
                                title = doc.title,
                                category = doc.category,
                                summary = doc.content,
                                tags = doc.tags,
                                lastUpdated = doc.updatedAt,
                                viewsCount = doc.viewCount
                            )
                        )
                    },
                    onDeleteDoc = { doc ->
                        scope.launch {
                            val ok = PulseAiApiClient.deleteOfficialDoc(doc.id)
                            toastMessage = if (ok) {
                                "🗑️ Đã xóa tài liệu \"${doc.title}\" khỏi kho Vector RAG."
                            } else {
                                "⚠️ Không thể xóa tài liệu này."
                            }
                            if (ok) reloadAll()
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }

            OrgKnowledgeSubTab.ANALYTICS -> {
                OrgAnalyticsView(
                    analytics = analytics,
                    onFillGapClick = { gapQuestion ->
                        prefillGapQuestion = gapQuestion
                        showCaptureDialog = true
                    },
                    onTestQuestionClick = { q ->
                        simulateInitialQuestion = q
                        showSimulateDialog = true
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    }

    if (showCaptureDialog) {
        CaptureMemoryDialog(
            initialQuestion = prefillGapQuestion,
            onDismiss = { showCaptureDialog = false },
            onSubmit = { q, a, cat, scopeStr ->
                scope.launch {
                    val (saved, err) = PulseAiApiClient.captureManualMemory(
                        question = q,
                        answer = a,
                        category = cat,
                        scope = scopeStr,
                        contributorId = userId,
                        contributorName = userDisplayName,
                        contributorRole = roleTag
                    )
                    if (saved != null) {
                        showCaptureDialog = false
                        toastMessage = if (saved.approvalStatus == "APPROVED") {
                            "✅ Đã lưu & kích hoạt ngay: \"${saved.canonicalQuestion}\""
                        } else {
                            "⏳ Đã gửi vào hàng đợi duyệt: \"${saved.canonicalQuestion}\""
                        }
                        reloadAll()
                    } else {
                        toastMessage = err
                    }
                }
            }
        )
    }

    editingMemory?.let { target ->
        EditAndApproveMemoryDialog(
            item = target,
            initialPolish = editingPrefillPolish,
            onDismiss = {
                editingMemory = null
                editingPrefillPolish = null
            },
            onSaveAndApprove = { q, a, cat, scopeStr, replaceConflict ->
                scope.launch {
                    val action = if (replaceConflict && target.conflictWithMemoryId.isNotBlank()) {
                        "APPROVE_REPLACE_CONFLICT"
                    } else {
                        "APPROVE"
                    }
                    val (ok, msg) = PulseAiApiClient.reviewOrgMemory(
                        id = target.id,
                        action = action,
                        reviewerRole = roleTag,
                        reviewerName = userDisplayName,
                        question = q,
                        answer = a,
                        category = cat,
                        scope = scopeStr
                    )
                    editingMemory = null
                    editingPrefillPolish = null
                    toastMessage = msg
                    if (ok) reloadAll()
                }
            }
        )
    }

    if (showImportDocDialog) {
        ImportOfficialDocumentDialog(
            onDismiss = { showImportDocDialog = false },
            onImport = { title, category, content, tags, internalOnly ->
                scope.launch {
                    val (ok, chunks) = PulseAiApiClient.importOfficialKnowledgeDoc(
                        title = title,
                        category = category,
                        content = content,
                        tags = tags,
                        internalOnly = internalOnly,
                        role = roleTag,
                        authorName = userDisplayName
                    )
                    showImportDocDialog = false
                    toastMessage = if (ok) {
                        "✅ Đã nạp tài liệu chuẩn ($chunks đoạn chunk + Vector Embedding) vào Hybrid RAG!"
                    } else {
                        "⚠️ Không thể nạp tài liệu chính thức."
                    }
                    if (ok) {
                        onOfficialDocImported?.invoke()
                        activeTab = OrgKnowledgeSubTab.OFFICIAL_DOCS
                        reloadAll()
                    }
                }
            }
        )
    }

    if (showSimulateDialog) {
        SimulateKnowledgeDialog(
            initialQuestion = simulateInitialQuestion,
            onDismiss = { showSimulateDialog = false },
            onTeachGap = { gapQ ->
                showSimulateDialog = false
                prefillGapQuestion = gapQ
                showCaptureDialog = true
            }
        )
    }
}

private data class UnifiedOfficialDocEntry(
    val id: String,
    val title: String,
    val category: String,
    val content: String,
    val tags: List<String>,
    val internalOnly: Boolean,
    val source: String,
    val viewCount: Int,
    val updatedAt: String,
    val isBackendBacked: Boolean
)

private fun isGenericDisplayQuestion(question: String): Boolean {
    val clean = question.trim().lowercase()
    if (clean.length < 10) return true
    return clean == "tư vấn cskh" ||
        clean == "kinh nghiệm tư vấn cskh" ||
        clean == "hỗ trợ khách hàng" ||
        clean.startsWith("khách hàng · hỗ trợ cskh") ||
        clean.startsWith("hỗ trợ cskh trực tuyến") ||
        clean.startsWith("trao đổi nội bộ")
}

private fun copyToSystemClipboard(text: String) {
    runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }
}

@Composable
private fun FilterChipPill(label: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent.copy(alpha = 0.16f) else Color(0xFFF1F5F9))
            .border(0.8.dp, if (selected) accent else Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = if (selected) accent else TextMuted,
            fontSize = 10.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun OrgSubTabButton(label: String, selected: Boolean, accentColor: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) accentColor.copy(alpha = 0.16f) else Color(0xFFF1F5F9))
            .border(0.9.dp, if (selected) accentColor else Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = if (selected) accentColor else TextMuted,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun EmptyKnowledgePlaceholder(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFF8FAFC))
            .border(0.8.dp, Color(0xFFE2E8F0), RoundedCornerShape(16.dp))
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, color = TextMuted, fontSize = 12.5.sp, lineHeight = 19.sp)
    }
}

@Composable
private fun OrgMemoryCard(
    item: OrgMemoryItem,
    isAdmin: Boolean,
    showReviewActions: Boolean,
    onApprove: () -> Unit,
    onApproveReplace: () -> Unit,
    onEdit: () -> Unit,
    onAutoFixGenericTitle: () -> Unit,
    onTestInSimulator: () -> Unit,
    onCopyAnswer: () -> Unit,
    onTagClick: (String) -> Unit,
    onReject: () -> Unit,
    onDelete: () -> Unit
) {
    var confirmDelete by remember(item.id) { mutableStateOf(false) }
    val hasConflict = item.conflictWithMemoryId.isNotBlank()
    val isNeedsReview = item.approvalStatus == "NEEDS_REVIEW"
    val isGenericTitle = isGenericDisplayQuestion(item.canonicalQuestion)
    val containsPiiTokens = remember(item.canonicalQuestion, item.verifiedAnswer) {
        PII_PLACEHOLDER_MARKERS.any { marker ->
            item.canonicalQuestion.contains(marker) || item.verifiedAnswer.contains(marker)
        }
    }

    val borderColor = when {
        hasConflict -> Color(0xFFF59E0B)
        isNeedsReview -> Color(0xFFEF4444)
        isGenericTitle -> Color(0xFFFB923C)
        item.approvalStatus == "APPROVED" -> Color(0xFFA7F3D0)
        else -> Color(0xFFCBD5E1)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.94f))
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmallPill(text = item.category, bg = Color(0xFFE0F2FE), fg = NeonCyan)
                    SmallPill(text = "v${item.version}", bg = Color(0xFFF3E8FF), fg = NeonPurple)
                    SmallPill(
                        text = if (item.scope == "INTERNAL_ONLY") "🔒 Chỉ Nội bộ" else "🌐 Khách hàng & NV",
                        bg = if (item.scope == "INTERNAL_ONLY") Color(0xFFFEF3C7) else Color(0xFFE3F6EC),
                        fg = if (item.scope == "INTERNAL_ONLY") Color(0xFFB45309) else Color(0xFF15803D)
                    )
                    if (item.piiRedacted) {
                        SmallPill(text = "🛡️ Ẩn danh PII", bg = Color(0xFFF1F5F9), fg = TextMuted)
                    }
                }

                Text(
                    text = "👤 ${item.contributorName} (${item.department})",
                    color = TextDim,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            if (isGenericTitle) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFFF7ED))
                        .border(0.7.dp, Color(0xFFFDBA74), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "💡 Tiêu đề câu hỏi còn chung chung — nên đặt lại thành câu hỏi cụ thể để AI bắt ý chính xác hơn.",
                            color = Color(0xFFC2410C),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        if (isAdmin) {
                            ActionPillButton(
                                label = "✨ AI đặt lại câu hỏi",
                                bg = Color(0xFFFFEDD5),
                                fg = Color(0xFFC2410C),
                                border = Color(0xFFFB923C),
                                onClick = onAutoFixGenericTitle
                            )
                        }
                    }
                }
            }

            if (isNeedsReview) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFEE2E2))
                        .border(0.7.dp, Color(0xFFFCA5A5), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "⚠️ Cảnh báo chất lượng: Tri thức này nhận nhiều đánh giá '👎 Chưa chuẩn' (${item.unhelpfulCount} 👎 vs ${item.helpfulCount} 👍) — cần Admin rà soát trước khi Chatbot dùng tiếp.",
                        color = Color(0xFFB91C1C),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (hasConflict) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFEF3C7))
                        .border(0.7.dp, Color(0xFFFCD34D), RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "⚠️ Phát hiện tri thức tương đồng ${(item.conflictSimilarity * 100).toInt()}% (ID: ${item.conflictWithMemoryId}):",
                            color = Color(0xFFB45309),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.8f))
                                    .padding(8.dp)
                            ) {
                                Text("Bản đang chạy:", color = TextDim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                if (item.conflictOldQuestion.isNotBlank()) {
                                    Text(item.conflictOldQuestion, color = TextWhite, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(item.conflictOldAnswer.ifBlank { "(Không có nội dung)" }, color = TextMuted, fontSize = 10.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFE3F6EC).copy(alpha = 0.7f))
                                    .padding(8.dp)
                            ) {
                                Text("Bản mới đề xuất:", color = Color(0xFF15803D), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(item.canonicalQuestion, color = TextWhite, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.verifiedAnswer, color = TextMuted, fontSize = 10.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("❓ Khi khách hỏi / Tình huống:", color = TextDim, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = item.canonicalQuestion,
                    color = TextWhite,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("💬 Cách trả lời chuẩn:", color = TextDim, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(0.7.dp, Color(0xFFE2E8F0), RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = item.verifiedAnswer,
                        color = TextWhite,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
                if (containsPiiTokens) {
                    Text(
                        text = "ℹ️ Các thẻ như <MÃ_ĐƠN>, <SĐT>, <EMAIL> đã tự động che thông tin cá nhân thật để dùng chung an toàn.",
                        color = TextDim,
                        fontSize = 10.sp
                    )
                }
            }

            if (item.tags.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item.tags.forEach { tag ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFFF1F5F9))
                                .clickable { onTagClick(tag) }
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text("#$tag", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tái sử dụng: ${item.reuseCount} lượt  •  👍 ${item.helpfulCount}  •  👎 ${item.unhelpfulCount}",
                    color = TextDim,
                    fontSize = 11.sp
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionPillButton(
                        label = "🧪 Thử AI",
                        bg = Color(0xFFF3E8FF),
                        fg = NeonPurple,
                        border = NeonPurple.copy(alpha = 0.45f),
                        onClick = onTestInSimulator
                    )
                    ActionPillButton(
                        label = "📋 Chép",
                        bg = Color(0xFFF1F5F9),
                        fg = TextMuted,
                        border = Color(0xFFCBD5E1),
                        onClick = onCopyAnswer
                    )

                    if (isAdmin) {
                        if (showReviewActions) {
                            if (hasConflict) {
                                ActionPillButton(
                                    label = "🔄 Thay bản cũ (v${item.version + 1})",
                                    bg = Color(0xFFFEF3C7),
                                    fg = Color(0xFFB45309),
                                    border = Color(0xFFF59E0B),
                                    onClick = onApproveReplace
                                )
                            } else {
                                ActionPillButton(
                                    label = "✅ Duyệt",
                                    bg = Color(0xFFE3F6EC),
                                    fg = Color(0xFF15803D),
                                    border = Color(0xFF86EFAC),
                                    onClick = onApprove
                                )
                            }
                            ActionPillButton(
                                label = "✏️ Sửa & Duyệt",
                                bg = Color(0xFFE0F2FE),
                                fg = NeonCyan,
                                border = Color(0xFF7DD3FC),
                                onClick = onEdit
                            )
                            ActionPillButton(
                                label = "❌ Từ chối",
                                bg = Color(0xFFFEE2E2),
                                fg = Color(0xFFB91C1C),
                                border = Color(0xFFFCA5A5),
                                onClick = onReject
                            )
                        } else {
                            ActionPillButton(
                                label = "✏️ Chỉnh sửa",
                                bg = Color(0xFFE0F2FE),
                                fg = NeonCyan,
                                border = Color(0xFF7DD3FC),
                                onClick = onEdit
                            )
                            if (confirmDelete) {
                                ActionPillButton(
                                    label = "Xác nhận xóa?",
                                    bg = Color(0xFFEF4444),
                                    fg = Color.White,
                                    border = Color(0xFFDC2626),
                                    onClick = {
                                        confirmDelete = false
                                        onDelete()
                                    }
                                )
                                ActionPillButton(
                                    label = "Hủy",
                                    bg = Color(0xFFF1F5F9),
                                    fg = TextMuted,
                                    border = Color(0xFFCBD5E1),
                                    onClick = { confirmDelete = false }
                                )
                            } else {
                                ActionPillButton(
                                    label = "🗑️ Xóa",
                                    bg = Color(0xFFFEE2E2),
                                    fg = Color(0xFFB91C1C),
                                    border = Color(0xFFFCA5A5),
                                    onClick = { confirmDelete = true }
                                )
                            }
                        }
                    } else if (showReviewActions) {
                        SmallPill(text = "⏳ Chờ Admin duyệt", bg = Color(0xFFFEF3C7), fg = Color(0xFFB45309))
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedOfficialDocsList(
    docs: List<UnifiedOfficialDocEntry>,
    isAdmin: Boolean,
    onImportClick: () -> Unit,
    onViewClick: (UnifiedOfficialDocEntry) -> Unit,
    onApplyToChat: (UnifiedOfficialDocEntry) -> Unit,
    onDeleteDoc: (UnifiedOfficialDocEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Tài liệu quy chuẩn & Chính sách SME (${docs.size}) — Ưu tiên trích dẫn cao nhất cho AI",
                color = TextDim,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
            if (isAdmin) {
                ActionPillButton(
                    label = "+ Nạp tài liệu mới",
                    bg = NeonTeal.copy(alpha = 0.16f),
                    fg = NeonTeal,
                    border = NeonTeal.copy(alpha = 0.55f),
                    onClick = onImportClick
                )
            }
        }

        if (docs.isEmpty()) {
            EmptyKnowledgePlaceholder("Chưa có tài liệu quy chuẩn phù hợp từ khóa tìm kiếm.")
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items = docs, key = { "${it.isBackendBacked}_${it.id}_${it.title}" }) { doc ->
                    var confirmDeleteDoc by remember(doc.id) { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.94f))
                            .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(16.dp))
                            .clickable { onViewClick(doc) }
                            .padding(14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    SmallPill(text = doc.category, bg = Color(0xFFE0F2FE), fg = NeonCyan)
                                    SmallPill(
                                        text = if (doc.internalOnly) "🔒 Nội bộ" else "🌐 Công khai",
                                        bg = if (doc.internalOnly) Color(0xFFFEF3C7) else Color(0xFFE3F6EC),
                                        fg = if (doc.internalOnly) Color(0xFFB45309) else Color(0xFF15803D)
                                    )
                                }
                                Text(
                                    text = "${doc.source} • ${doc.updatedAt}",
                                    color = TextDim,
                                    fontSize = 10.5.sp
                                )
                            }

                            Text(doc.title, color = TextWhite, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = doc.content,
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
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    doc.tags.take(4).forEach { tag ->
                                        SmallPill(text = "#$tag", bg = Color(0xFFF1F5F9), fg = TextMuted)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ActionPillButton(
                                        label = "💬 Chèn vào Chat",
                                        bg = Color(0xFFE3F6EC),
                                        fg = Color(0xFF15803D),
                                        border = Color(0xFF86EFAC),
                                        onClick = { onApplyToChat(doc) }
                                    )
                                    if (isAdmin && doc.isBackendBacked) {
                                        if (confirmDeleteDoc) {
                                            ActionPillButton(
                                                label = "Xác nhận xóa?",
                                                bg = Color(0xFFEF4444),
                                                fg = Color.White,
                                                border = Color(0xFFDC2626),
                                                onClick = {
                                                    confirmDeleteDoc = false
                                                    onDeleteDoc(doc)
                                                }
                                            )
                                            ActionPillButton(
                                                label = "Hủy",
                                                bg = Color(0xFFF1F5F9),
                                                fg = TextMuted,
                                                border = Color(0xFFCBD5E1),
                                                onClick = { confirmDeleteDoc = false }
                                            )
                                        } else {
                                            ActionPillButton(
                                                label = "🗑️ Xóa",
                                                bg = Color(0xFFFEE2E2),
                                                fg = Color(0xFFB91C1C),
                                                border = Color(0xFFFCA5A5),
                                                onClick = { confirmDeleteDoc = true }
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
    }
}

@Composable
private fun SmallPill(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(text = text, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ActionPillButton(label: String, bg: Color, fg: Color, border: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(0.8.dp, border, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun OrgAnalyticsView(
    analytics: OrgKnowledgeAnalytics?,
    onFillGapClick: (String) -> Unit,
    onTestQuestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val stats = analytics ?: OrgKnowledgeAnalytics()
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AnalyticsKpiCard(
                    title = "Tri thức hoạt động",
                    value = "${stats.approvedMemories}",
                    sub = "${stats.supersededCount} bản cũ đã nâng cấp",
                    accent = NeonTeal,
                    modifier = Modifier.weight(1f)
                )
                AnalyticsKpiCard(
                    title = "AI tự giải quyết",
                    value = "${stats.deflectionRatePercent}%",
                    sub = "${stats.autoAnsweredCount}/${stats.totalQueries} lượt hỏi",
                    accent = NeonCyan,
                    modifier = Modifier.weight(1f)
                )
                AnalyticsKpiCard(
                    title = "Tỷ lệ hài lòng 👍",
                    value = "${stats.satisfactionRatePercent}%",
                    sub = "${stats.helpfulFeedbackCount} 👍 / ${stats.unhelpfulFeedbackCount} 👎",
                    accent = NeonPurple,
                    modifier = Modifier.weight(1f)
                )
                AnalyticsKpiCard(
                    title = "Chờ duyệt / Cần sửa",
                    value = "${stats.pendingReviewCount + stats.needsReviewCount}",
                    sub = "${stats.escalatedCount} ca chuyển nhân viên",
                    accent = Color(0xFFD97706),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.94f))
                    .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "🏆 Bảng đóng góp Tri thức theo Tư vấn viên",
                        color = TextWhite,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (stats.topContributors.isEmpty()) {
                        Text("Chưa có dữ liệu đóng góp đã duyệt.", color = TextDim, fontSize = 12.sp)
                    } else {
                        stats.topContributors.forEachIndexed { idx, c ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFF8FAFC))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#${idx + 1} ${c.contributorName} • ${c.department}",
                                    color = TextWhite,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${c.approvedCount} bài chuẩn • ${c.totalReuses} lượt tái sử dụng • ${c.helpfulCount} 👍",
                                    color = NeonTeal,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.94f))
                    .border(0.9.dp, Color(0xFFFCA5A5), RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "🔍 Câu hỏi AI chưa trả lời được (tự động ẩn khi bạn đã dạy xong)",
                        color = Color(0xFFB91C1C),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (stats.knowledgeGaps.isEmpty()) {
                        Text("Tuyệt vời! Mọi câu hỏi thường gặp đều đã có tri thức bao phủ.", color = TextDim, fontSize = 12.sp)
                    } else {
                        stats.knowledgeGaps.forEach { gap ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFFEF2F2))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                    Text(gap.question, color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Hỏi ${gap.askCount} lần • Độ khớp TB ${gap.avgConfidence}% • Gần nhất ${gap.lastAskedAt}",
                                        color = TextDim,
                                        fontSize = 10.5.sp
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ActionPillButton(
                                        label = "🧪 Thử",
                                        bg = Color(0xFFF3E8FF),
                                        fg = NeonPurple,
                                        border = NeonPurple.copy(alpha = 0.4f),
                                        onClick = { onTestQuestionClick(gap.question) }
                                    )
                                    ActionPillButton(
                                        label = "💡 Dạy AI câu này",
                                        bg = Color(0xFFE3F6EC),
                                        fg = Color(0xFF15803D),
                                        border = Color(0xFF86EFAC),
                                        onClick = { onFillGapClick(gap.question) }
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
private fun AnalyticsKpiCard(title: String, value: String, sub: String, accent: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.94f))
            .border(0.9.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = TextDim, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Text(value, color = accent, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
            Text(sub, color = TextMuted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CaptureMemoryDialog(
    initialQuestion: String,
    onDismiss: () -> Unit,
    onSubmit: (question: String, answer: String, category: String, scope: String) -> Unit
) {
    var question by remember { mutableStateOf(initialQuestion) }
    var answer by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Kinh nghiệm Tư vấn CSKH") }
    var scopeChoice by remember { mutableStateOf("PUBLIC_CUSTOMER") }
    var isPolishing by remember { mutableStateOf(false) }
    var polishResult by remember { mutableStateOf<KnowledgePolishResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val dialogScope = rememberCoroutineScope()

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(560.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonTeal, shadowElevation = 24.dp)
                .padding(22.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("💡 Dạy AI Kinh nghiệm Tư vấn Mới", color = TextWhite, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                Text("Mọi SĐT, email, mã đơn (#) sẽ tự động ẩn danh PII. Nếu bạn chưa nghĩ ra câu hỏi, cứ nhập câu trả lời rồi bấm 'AI Chuẩn hóa' nhé!", color = TextDim, fontSize = 11.sp)

                OrgDialogInputField(
                    label = "Khi khách hỏi / Tình huống thường gặp (có thể bỏ trống để AI tự đặt)",
                    value = question,
                    onValueChange = { question = it; errorMsg = null },
                    minHeightDp = 52,
                    placeholder = "VD: Yêu cầu xuất hóa đơn VAT điện tử cho đơn hàng như thế nào?"
                )
                OrgDialogInputField(
                    label = "Cách xử lý & Trả lời chuẩn xác *",
                    value = answer,
                    onValueChange = { answer = it; errorMsg = null },
                    minHeightDp = 92,
                    placeholder = "VD: Khách hàng cung cấp mã số thuế công ty + email nhận hóa đơn, bộ phận Kế toán sẽ gửi hóa đơn PDF VAT trong 24 giờ."
                )

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Chọn nhanh danh mục:", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        QUICK_CATEGORIES.forEach { cat ->
                            FilterChipPill(
                                label = cat,
                                selected = category == cat,
                                accent = NeonCyan,
                                onClick = { category = cat }
                            )
                        }
                    }
                    OrgDialogInputField(label = "Hoặc nhập tên danh mục khác", value = category, onValueChange = { category = it }, minHeightDp = 38)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OrgSubTabButton(
                            label = "🌐 Khách & NV",
                            selected = scopeChoice == "PUBLIC_CUSTOMER",
                            accentColor = NeonTeal,
                            onClick = { scopeChoice = "PUBLIC_CUSTOMER" }
                        )
                        OrgSubTabButton(
                            label = "🔒 Chỉ Nội bộ",
                            selected = scopeChoice == "INTERNAL_ONLY",
                            accentColor = Color(0xFFD97706),
                            onClick = { scopeChoice = "INTERNAL_ONLY" }
                        )
                    }

                    ActionPillButton(
                        label = if (isPolishing) "Đang chuẩn hóa..." else "✨ AI Chuẩn hóa & Kiểm trùng",
                        bg = Color(0xFFF3E8FF),
                        fg = NeonPurple,
                        border = NeonPurple.copy(alpha = 0.55f),
                        onClick = {
                            if (isPolishing) return@ActionPillButton
                            if (question.isBlank() && answer.isBlank()) {
                                errorMsg = "Vui lòng nhập nội dung câu trả lời hoặc câu hỏi để AI chuẩn hóa."
                                return@ActionPillButton
                            }
                            dialogScope.launch {
                                isPolishing = true
                                errorMsg = null
                                val res = PulseAiApiClient.polishOrgMemory(question, answer, category)
                                isPolishing = false
                                if (res != null) {
                                    polishResult = res
                                    if (res.question.isNotBlank()) question = res.question
                                    if (res.answer.isNotBlank()) answer = res.answer
                                    if (res.category.isNotBlank()) category = res.category
                                    scopeChoice = res.suggestedScope
                                } else {
                                    errorMsg = "Không thể kết nối Backend để chuẩn hóa. Bạn vẫn có thể lưu trực tiếp."
                                }
                            }
                        }
                    )
                }

                polishResult?.let { p ->
                    PolishPreviewBanner(p)
                }

                if (errorMsg != null) {
                    Text(errorMsg ?: "", color = Color(0xFFDC2626), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionPillButton("Hủy", Color(0xFFF1F5F9), TextMuted, Color(0xFFCBD5E1), onDismiss)
                    Spacer(modifier = Modifier.width(8.dp))
                    ActionPillButton("Lưu vào Trí nhớ AI", Color(0xFFE3F6EC), Color(0xFF15803D), NeonTeal) {
                        if (answer.isBlank()) {
                            errorMsg = "Vui lòng nhập Cách xử lý & Trả lời chuẩn xác!"
                        } else {
                            onSubmit(question, answer, category, scopeChoice)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditAndApproveMemoryDialog(
    item: OrgMemoryItem,
    initialPolish: KnowledgePolishResult? = null,
    onDismiss: () -> Unit,
    onSaveAndApprove: (question: String, answer: String, category: String, scope: String, replaceConflict: Boolean) -> Unit
) {
    var question by remember(item.id, initialPolish) {
        mutableStateOf(initialPolish?.question?.ifBlank { null } ?: item.canonicalQuestion)
    }
    var answer by remember(item.id, initialPolish) {
        mutableStateOf(initialPolish?.answer?.ifBlank { null } ?: item.verifiedAnswer)
    }
    var category by remember(item.id, initialPolish) {
        mutableStateOf(initialPolish?.category?.ifBlank { null } ?: item.category)
    }
    var scopeChoice by remember(item.id) { mutableStateOf(item.scope) }
    var replaceConflict by remember(item.id) { mutableStateOf(item.conflictWithMemoryId.isNotBlank()) }
    var isPolishing by remember { mutableStateOf(false) }
    var polishResult by remember(item.id, initialPolish) { mutableStateOf(initialPolish) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val dialogScope = rememberCoroutineScope()

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(560.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonCyan, shadowElevation = 24.dp)
                .padding(22.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("✏️ Chuẩn hóa & Phê duyệt Tri thức Tổ chức", color = TextWhite, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                OrgDialogInputField("Câu hỏi chuẩn", question, { question = it; errorMsg = null }, minHeightDp = 52)
                OrgDialogInputField("Nội dung tư vấn chuẩn", answer, { answer = it; errorMsg = null }, minHeightDp = 96)

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    QUICK_CATEGORIES.forEach { cat ->
                        FilterChipPill(
                            label = cat,
                            selected = category == cat,
                            accent = NeonCyan,
                            onClick = { category = cat }
                        )
                    }
                }
                OrgDialogInputField("Danh mục", category, { category = it }, minHeightDp = 38)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OrgSubTabButton(
                            label = "🌐 Khách & NV",
                            selected = scopeChoice == "PUBLIC_CUSTOMER",
                            accentColor = NeonTeal,
                            onClick = { scopeChoice = "PUBLIC_CUSTOMER" }
                        )
                        OrgSubTabButton(
                            label = "🔒 Nội bộ",
                            selected = scopeChoice == "INTERNAL_ONLY",
                            accentColor = Color(0xFFD97706),
                            onClick = { scopeChoice = "INTERNAL_ONLY" }
                        )
                        if (item.conflictWithMemoryId.isNotBlank()) {
                            OrgSubTabButton(
                                label = if (replaceConflict) "🔄 Thay thế bản cũ" else "Giữ song song",
                                selected = replaceConflict,
                                accentColor = Color(0xFFD97706),
                                onClick = { replaceConflict = !replaceConflict }
                            )
                        }
                    }

                    ActionPillButton(
                        label = if (isPolishing) "Đang chuẩn hóa..." else "✨ AI Chuẩn hóa",
                        bg = Color(0xFFF3E8FF),
                        fg = NeonPurple,
                        border = NeonPurple.copy(alpha = 0.55f),
                        onClick = {
                            if (isPolishing) return@ActionPillButton
                            dialogScope.launch {
                                isPolishing = true
                                val res = PulseAiApiClient.polishOrgMemory(question, answer, category, excludeId = item.id)
                                isPolishing = false
                                if (res != null) {
                                    polishResult = res
                                    if (res.question.isNotBlank()) question = res.question
                                    if (res.answer.isNotBlank()) answer = res.answer
                                    if (res.category.isNotBlank()) category = res.category
                                }
                            }
                        }
                    )
                }

                polishResult?.let { p ->
                    PolishPreviewBanner(p)
                }

                if (errorMsg != null) {
                    Text(errorMsg ?: "", color = Color(0xFFDC2626), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionPillButton("Đóng", Color(0xFFF1F5F9), TextMuted, Color(0xFFCBD5E1), onDismiss)
                    Spacer(modifier = Modifier.width(8.dp))
                    ActionPillButton("✅ Lưu & Phê duyệt", Color(0xFFE3F6EC), Color(0xFF15803D), NeonTeal) {
                        if (question.isBlank() || answer.isBlank()) {
                            errorMsg = "Vui lòng nhập đầy đủ Câu hỏi chuẩn và Nội dung tư vấn!"
                        } else {
                            onSaveAndApprove(question, answer, category, scopeChoice, replaceConflict)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PolishPreviewBanner(p: KnowledgePolishResult) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFE3F6EC))
                .border(0.7.dp, Color(0xFF86EFAC), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (p.usedGemini) {
                        "✨ AI đã gợi ý lại câu hỏi và chuẩn hóa nội dung (đã tự động ẩn ${p.piiRedactedCount} thông tin nhạy cảm)"
                    } else {
                        "✨ Đã chuẩn hóa câu hỏi tự động & kiểm tra từ khóa (ẩn danh ${p.piiRedactedCount} PII)"
                    },
                    color = Color(0xFF15803D),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (p.tags.isNotEmpty()) {
                    Text(
                        text = "Tags gợi ý: ${p.tags.joinToString(" ") { "#$it" }}",
                        color = TextMuted,
                        fontSize = 10.5.sp
                    )
                }
            }
        }

        if (p.conflictId.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFFEF3C7))
                    .border(0.7.dp, Color(0xFFF59E0B), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "⚠️ Cảnh báo trùng lặp (${(p.conflictSimilarity * 100).roundToInt()}% với tri thức ID ${p.conflictId}):",
                        color = Color(0xFFB45309),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (p.conflictQuestion.isNotBlank()) {
                        Text("Câu hỏi cũ: ${p.conflictQuestion}", color = Color(0xFF78350F), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (p.conflictAnswer.isNotBlank()) {
                        Text("Trả lời cũ: ${p.conflictAnswer}", color = TextMuted, fontSize = 10.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulateKnowledgeDialog(
    initialQuestion: String,
    onDismiss: () -> Unit,
    onTeachGap: (String) -> Unit
) {
    var queryText by remember { mutableStateOf(initialQuestion) }
    var asCustomer by remember { mutableStateOf(true) }
    var isRunning by remember { mutableStateOf(false) }
    var simResult by remember { mutableStateOf<KnowledgeSimulationResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val simScope = rememberCoroutineScope()

    val quickSamples = listOf(
        "Xuất hóa đơn VAT cho đơn hàng thế nào?",
        "Laptop bị sọc màn hình có đổi mới 1-1 không?",
        "Bị trừ tiền 2 lần qua QR hoàn tiền thế nào?"
    )

    fun runSim(text: String) {
        if (text.isBlank()) {
            errorMsg = "Hãy nhập 1 câu hỏi bất kỳ để thử nghiệm bộ não AI."
            return
        }
        simScope.launch {
            isRunning = true
            errorMsg = null
            val res = PulseAiApiClient.simulateOrgKnowledge(text, asCustomer = asCustomer)
            isRunning = false
            if (res != null) {
                simResult = res
            } else {
                errorMsg = "Không thể chạy thử hỏi AI lúc này, vui lòng thử lại sau."
            }
        }
    }

    LaunchedEffect(initialQuestion) {
        if (initialQuestion.isNotBlank()) {
            runSim(initialQuestion)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(600.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonPurple, shadowElevation = 24.dp)
                .padding(22.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("🧪 Thử hỏi Bộ não Tri thức AI (Sandbox)", color = TextWhite, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                Text("Kiểm tra AI sẽ trả lời khách hay nhân viên như thế nào, khớp nguồn tri thức nào (%) — không ghi vào thống kê.", color = TextDim, fontSize = 11.sp)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OrgSubTabButton(
                        label = "👤 Vai Khách hàng (Chỉ Công khai)",
                        selected = asCustomer,
                        accentColor = NeonTeal,
                        onClick = { asCustomer = true }
                    )
                    OrgSubTabButton(
                        label = "🎧 Vai Nhân viên (Cả Nội bộ)",
                        selected = !asCustomer,
                        accentColor = Color(0xFFD97706),
                        onClick = { asCustomer = false }
                    )
                }

                OrgDialogInputField(
                    label = "Câu hỏi thử nghiệm",
                    value = queryText,
                    onValueChange = { queryText = it; errorMsg = null },
                    minHeightDp = 50,
                    placeholder = "Nhập câu hỏi giống cách khách hàng hay hỏi..."
                )

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quickSamples.forEach { sample ->
                        FilterChipPill(
                            label = "Thử: ${sample.take(28)}...",
                            selected = queryText == sample,
                            accent = NeonPurple,
                            onClick = {
                                queryText = sample
                                runSim(sample)
                            }
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionPillButton(
                        label = if (isRunning) "⏳ Đang truy xuất & chấm điểm..." else "▶️ Chạy thử ngay",
                        bg = Color(0xFFF3E8FF),
                        fg = NeonPurple,
                        border = NeonPurple,
                        onClick = { if (!isRunning) runSim(queryText) }
                    )
                }

                if (errorMsg != null) {
                    Text(errorMsg ?: "", color = Color(0xFFDC2626), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                simResult?.let { res ->
                    val pct = (res.confidenceScore * 100).roundToInt().coerceIn(0, 100)
                    val (routeLabel, routeBg, routeFg) = when {
                        res.isSecurityBlocked -> Triple("🛡️ Bị chặn bảo mật", Color(0xFFFEE2E2), Color(0xFFB91C1C))
                        res.confidenceScore >= 0.65 -> Triple("✅ Tự trả lời khách ($pct%)", Color(0xFFE3F6EC), Color(0xFF15803D))
                        res.confidenceScore >= 0.38 -> Triple("💡 Gợi ý Copilot ($pct%)", Color(0xFFE0F2FE), NeonCyan)
                        else -> Triple("🤝 Độ khớp thấp ($pct%) — Chuyển NV", Color(0xFFFEF3C7), Color(0xFFB45309))
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFFF8FAFC))
                            .border(0.9.dp, routeFg.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SmallPill(text = routeLabel, bg = routeBg, fg = routeFg)
                                Text("Ngưỡng tự trả lời: ≥ 65%", color = TextDim, fontSize = 10.sp)
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFFE2E8F0))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(pct / 100f)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(routeFg)
                                )
                            }

                            Text(
                                text = res.answer,
                                color = TextWhite,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp
                            )

                            if (res.matchedMemories.isNotEmpty() || res.matchedDocs.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Nguồn tri thức khớp:", color = TextDim, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    res.matchedMemories.forEach { m ->
                                        Text(
                                            "• 🧠 ${(m.score * 100).roundToInt()}% — ${m.title} (${m.contributorName})",
                                            color = NeonTeal,
                                            fontSize = 11.sp
                                        )
                                    }
                                    res.matchedDocs.forEach { d ->
                                        Text(
                                            "• 📘 ${(d.score * 100).roundToInt()}% — ${d.title}",
                                            color = NeonCyan,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }

                            if (res.confidenceScore < 0.55) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    ActionPillButton(
                                        label = "💡 Dạy AI trả lời câu này ngay",
                                        bg = Color(0xFFE3F6EC),
                                        fg = Color(0xFF15803D),
                                        border = Color(0xFF86EFAC),
                                        onClick = { onTeachGap(queryText) }
                                    )
                                }
                            }
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionPillButton("Đóng", Color(0xFFF1F5F9), TextMuted, Color(0xFFCBD5E1), onDismiss)
                }
            }
        }
    }
}

@Composable
private fun ImportOfficialDocumentDialog(
    onDismiss: () -> Unit,
    onImport: (title: String, category: String, content: String, tags: List<String>, internalOnly: Boolean) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Quy trình & Chính sách SME") }
    var tagsRaw by remember { mutableStateOf("baohanh, quytrinh") }
    var content by remember { mutableStateOf("") }
    var internalOnly by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(560.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonCyan, shadowElevation = 24.dp)
                .padding(22.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("📄 Nạp Tài liệu Chuẩn SME (Vector RAG)", color = TextWhite, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    ActionPillButton("Chọn file .txt/.md", Color(0xFFE0F2FE), NeonCyan, NeonCyan) {
                        val picker = java.awt.FileDialog(null as java.awt.Frame?, "Chọn tài liệu văn bản (.txt, .md)", java.awt.FileDialog.LOAD)
                        picker.setFilenameFilter { _, name ->
                            val lower = name.lowercase()
                            lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".csv")
                        }
                        picker.isVisible = true
                        val fileName = picker.file
                        val dir = picker.directory
                        if (fileName != null && dir != null) {
                            val chosen = File(dir, fileName)
                            if (chosen.exists() && chosen.isFile) {
                                if (title.isBlank()) title = chosen.nameWithoutExtension
                                content = runCatching { chosen.readText(Charsets.UTF_8) }.getOrDefault(content)
                            }
                        }
                    }
                }
                OrgDialogInputField("Tiêu đề tài liệu *", title, { title = it; errorMsg = null }, minHeightDp = 40)
                OrgDialogInputField("Danh mục", category, { category = it }, minHeightDp = 40)
                OrgDialogInputField("Tags (phân cách dấu phẩy)", tagsRaw, { tagsRaw = it }, minHeightDp = 38)
                OrgDialogInputField("Nội dung tài liệu (tự động chia chunk nếu dài > 800 ký tự) *", content, { content = it; errorMsg = null }, minHeightDp = 115)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OrgSubTabButton(
                        label = "🌐 Công khai (Khách hàng thấy)",
                        selected = !internalOnly,
                        accentColor = NeonTeal,
                        onClick = { internalOnly = false }
                    )
                    OrgSubTabButton(
                        label = "🔒 Tuyệt mật Nội bộ (Chỉ Staff/Admin)",
                        selected = internalOnly,
                        accentColor = Color(0xFFD97706),
                        onClick = { internalOnly = true }
                    )
                }

                if (errorMsg != null) {
                    Text(errorMsg ?: "", color = Color(0xFFDC2626), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionPillButton("Hủy", Color(0xFFF1F5F9), TextMuted, Color(0xFFCBD5E1), onDismiss)
                    Spacer(modifier = Modifier.width(8.dp))
                    ActionPillButton("Nạp & Vector hóa", Color(0xFFE0F2FE), NeonCyan, NeonCyan) {
                        if (title.isBlank() || content.isBlank()) {
                            errorMsg = "Vui lòng nhập đầy đủ Tiêu đề và Nội dung tài liệu!"
                        } else {
                            val tags = tagsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            onImport(title, category, content, tags, internalOnly)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrgDialogInputField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    minHeightDp: Int,
    placeholder: String = ""
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeightDp.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFF8FAFC))
                .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                .padding(10.dp)
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, color = TextDim.copy(alpha = 0.7f), fontSize = 12.sp, lineHeight = 17.sp)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = TextStyle(color = TextWhite, fontSize = 12.5.sp, lineHeight = 18.sp),
                cursorBrush = SolidColor(NeonCyan),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
