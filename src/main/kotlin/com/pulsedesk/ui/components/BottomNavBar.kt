package com.pulsedesk.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector

enum class DesktopNavTab(val title: String, val icon: ImageVector) {
    CHATS("Chats", Icons.Default.ChatBubble),
    AI_ASSISTANT("AI Assistant", Icons.Default.AutoAwesome),
    ORG_KNOWLEDGE("Tri thức AI", Icons.Default.Psychology),
    SETTINGS("Settings", Icons.Default.Settings)
}
