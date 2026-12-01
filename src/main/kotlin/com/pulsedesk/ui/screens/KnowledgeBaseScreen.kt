package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsedesk.model.KnowledgeItem
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.theme.*

@Composable
fun KnowledgeBaseScreen(
    articles: List<KnowledgeItem>,
    searchQuery: String,
    onArticleClick: (KnowledgeItem) -> Unit,
    onApplyToChat: (KnowledgeItem) -> Unit = {},
    onCreateClick: () -> Unit = {},
    canCreateArticle: Boolean = true,
    canApplyToChat: Boolean = true,
    modifier: Modifier = Modifier
) {
    val filtered = remember(articles.toList(), searchQuery) {
        articles.filter {
            searchQuery.isBlank() ||
                    it.title.contains(searchQuery, true) ||
                    it.summary.contains(searchQuery, true) ||
                    it.category.contains(searchQuery, true) ||
                    it.tags.any { tag -> tag.contains(searchQuery, true) }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Thanh công cụ trên đầu danh sách Tài liệu RAG
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (canApplyToChat) "Kho tri thức RAG (${filtered.size})" else "Cẩm nang & Chính sách CSKH (${filtered.size})",
                color = TextDim,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )

            if (canCreateArticle) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(NeonTeal.copy(alpha = 0.2f))
                        .border(0.8.dp, NeonTeal.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .clickable { onCreateClick() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            tint = NeonTeal,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Thêm tài liệu",
                            color = NeonTeal,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (filtered.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Không tìm thấy tài liệu RAG phù hợp.",
                            color = TextDim,
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                items(items = filtered, key = { it.id }) { item ->
                    KnowledgeArticleCard(
                        item = item,
                        canApplyToChat = canApplyToChat,
                        onClick = { onArticleClick(item) },
                        onApplyToChat = { onApplyToChat(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun KnowledgeArticleCard(
    item: KnowledgeItem,
    canApplyToChat: Boolean = true,
    onClick: () -> Unit,
    onApplyToChat: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glassmorphism(shape = RoundedCornerShape(16.dp), shadowElevation = 8.dp)
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Category pill
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(NeonTeal.copy(alpha = 0.2f))
                        .border(0.8.dp, NeonTeal.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = item.category,
                        color = NeonTeal,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Visibility,
                        contentDescription = null,
                        tint = TextDim,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${item.viewsCount}",
                        color = TextDim,
                        fontSize = 10.5.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = item.title,
                color = TextWhite,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = item.summary,
                color = TextMuted,
                fontSize = 11.5.sp,
                lineHeight = 16.5.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Tags
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item.tags.take(3).forEach { tag ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFFF1F5F9))
                            .border(0.6.dp, Color(0xFFCBD5E1), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(text = "#$tag", color = TextDim, fontSize = 9.5.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Hàng thao tác trực tiếp để người dùng thấy rõ chức năng
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(9.dp))
                        .clickable(onClick = onClick)
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Xem chi tiết",
                        color = TextWhite,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (canApplyToChat) {
                    Box(
                        modifier = Modifier
                            .weight(1.15f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(NeonCyan.copy(alpha = 0.18f))
                            .border(0.7.dp, NeonCyan.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                            .clickable(onClick = onApplyToChat)
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(11.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Chèn vào chat",
                                color = NeonCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}
