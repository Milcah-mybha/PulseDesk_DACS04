package com.pulsedesk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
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
import com.pulsedesk.network.BackendStatus
import com.pulsedesk.network.EmbeddedServerManager
import com.pulsedesk.network.ServerEndpointConfig
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    initialHost: String = "127.0.0.1",
    initialPort: String = "8888",
    isAdmin: Boolean = true,
    isTcpOnline: Boolean = true,
    onSaveSettings: (host: String, port: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    var serverHost by remember(initialHost) { mutableStateOf(initialHost) }
    var serverPort by remember(initialPort) { mutableStateOf(initialPort) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var isTestSuccess by remember { mutableStateOf(true) }
    var isCheckingHealth by remember { mutableStateOf(false) }
    val serverState by EmbeddedServerManager.state.collectAsState()
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxSize()
            .glassmorphism(shape = RoundedCornerShape(22.dp))
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(NeonCyan.copy(alpha = 0.2f))
                    .border(1.dp, NeonCyan, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Router,
                    contentDescription = null,
                    tint = NeonCyan,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = "Cài đặt hệ thống",
                    color = TextWhite,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Quản lý cấu hình kết nối và trạng thái hoạt động của PulseDesk",
                    color = TextDim,
                    fontSize = 12.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Cấu hình kết nối
        Text(
            text = "CẤU HÌNH KẾT NỐI MÁY CHỦ",
            color = NeonCyan,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp
        )

        if (!isAdmin) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "ℹ️ Bạn có thể tự tìm máy chủ trong mạng LAN hoặc nhập IP máy chủ PulseDesk để kết nối từ máy trạm này.",
                color = TextMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Server Host
            Column(modifier = Modifier.weight(2f)) {
                Text("Địa chỉ IP Server Host", color = TextMuted, fontSize = 12.5.sp)
                Spacer(modifier = Modifier.height(6.dp))
                SettingsTextField(
                    value = serverHost,
                    onValueChange = { serverHost = it },
                    readOnly = false
                )
            }

            // Server Port
            Column(modifier = Modifier.weight(1f)) {
                Text("Cổng Port", color = TextMuted, fontSize = 12.5.sp)
                Spacer(modifier = Modifier.height(6.dp))
                SettingsTextField(
                    value = serverPort,
                    onValueChange = { serverPort = it },
                    readOnly = false
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Nút Áp dụng & Kết nối lại Socket
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .shadow(8.dp, RoundedCornerShape(12.dp), spotColor = Color(0x400284C7))
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                    .clickable {
                        val trimmedHost = serverHost.trim()
                        val trimmedPort = serverPort.trim()
                        val portNum = trimmedPort.toIntOrNull()
                        if (trimmedHost.isBlank()) {
                            isTestSuccess = false
                            testResult = "Vui lòng nhập địa chỉ máy chủ TCP hợp lệ!"
                        } else if (portNum == null || portNum !in 1..65535) {
                            isTestSuccess = false
                            testResult = "Cổng kết nối (Port) không hợp lệ (1-65535)!"
                        } else {
                            onSaveSettings(trimmedHost, trimmedPort)
                            isTestSuccess = true
                            testResult = "Đã áp dụng cấu hình kết nối tới $trimmedHost:$trimmedPort"
                        }
                    }
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Áp dụng & Kết nối lại",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFE0F2FE))
                    .border(0.8.dp, Color(0xFF7DD3FC), RoundedCornerShape(12.dp))
                    .clickable {
                        testResult = "Đang tìm máy chủ PulseDesk trong mạng LAN..."
                        isTestSuccess = true
                        EmbeddedServerManager.rediscoverLanAndConnect { found ->
                            java.awt.EventQueue.invokeLater {
                                if (found != null) {
                                    serverHost = found.host
                                    serverPort = found.tcpPort.toString()
                                    isTestSuccess = true
                                    testResult = "Đã tìm thấy & kết nối máy chủ ${found.host}:${found.tcpPort}"
                                } else {
                                    isTestSuccess = false
                                    testResult = "Chưa tìm thấy PulseDesk Server trong mạng LAN."
                                }
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Tự tìm trong LAN",
                    color = Color(0xFF0369A1),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            testResult?.let { res ->
                val resultColor = if (isTestSuccess) NeonGreen else StatusError
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isTestSuccess) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = null,
                        tint = resultColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = res, color = resultColor, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        // Bảng Giám sát trạng thái thực tế của Backend Server & Kết nối
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "TRẠNG THÁI HỆ THỐNG THỰC TẾ",
                color = NeonTeal,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp
            )

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFF1F5F9))
                    .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(10.dp))
                    .clickable(enabled = !isCheckingHealth) {
                        scope.launch {
                            isCheckingHealth = true
                            EmbeddedServerManager.recheckMongoNow()
                            isCheckingHealth = false
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Làm mới",
                        tint = NeonCyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isCheckingHealth) "Đang kiểm tra..." else "Làm mới",
                        color = NeonCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val (httpBadgeText, httpBadgeColor) = when (serverState.status) {
                BackendStatus.READY_CLOUD -> "ĐANG HOẠT ĐỘNG" to NeonGreen
                BackendStatus.READY_DB_OFFLINE -> "CHƯA KẾT NỐI DB" to AmberVip
                BackendStatus.STARTING -> "ĐANG KHỞI ĐỘNG" to NeonCyan
                BackendStatus.FAILED -> "LỖI KHỞI ĐỘNG" to StatusError
            }
            MonitorCard(
                icon = Icons.Default.Router,
                iconColor = httpBadgeColor,
                title = "Dịch vụ hệ thống",
                subtitle = if (serverState.status == BackendStatus.READY_CLOUD) "Hệ thống đang hoạt động ổn định" else "Đang kiểm tra trạng thái kết nối dịch vụ",
                badgeText = httpBadgeText,
                badgeColor = httpBadgeColor
            )

            val tcpBadgeText = if (isTcpOnline) "ĐANG KẾT NỐI" else "MẤT KẾT NỐI"
            val tcpBadgeColor = if (isTcpOnline) NeonGreen else StatusError
            MonitorCard(
                icon = Icons.Default.Speed,
                iconColor = tcpBadgeColor,
                title = "Kênh nhắn tin thời gian thực",
                subtitle = if (isTcpOnline) "Đồng bộ tin nhắn, khóa hội thoại & ca trực đang sẵn sàng" else "Chưa kết nối được tới máy chủ nhắn tin",
                badgeText = tcpBadgeText,
                badgeColor = tcpBadgeColor
            )

            val dbBadgeText = if (serverState.isMongoConnected) "ĐÃ KẾT NỐI" else "NGOẠI TUYẾN / DỰ PHÒNG"
            val dbBadgeColor = if (serverState.isMongoConnected) NeonGreen else AmberVip
            MonitorCard(
                icon = Icons.Default.CloudDone,
                iconColor = dbBadgeColor,
                title = "Đồng bộ dữ liệu & Tri thức AI",
                subtitle = if (serverState.isMongoConnected) {
                    "Đồng bộ dữ liệu hội thoại, người dùng và Tri thức Tổ chức trực tuyến"
                } else {
                    "Đang chạy ở chế độ dữ liệu dự phòng và chờ kết nối lại"
                },
                badgeText = dbBadgeText,
                badgeColor = dbBadgeColor
            )
        }
    }
}

@Composable
private fun MonitorCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconColor: Color,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeColor: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF8FAFC))
            .border(0.9.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(iconColor.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(16.dp))
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = TextWhite, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(2.dp))
            Text(subtitle, color = TextDim, fontSize = 10.5.sp)
        }

        Spacer(modifier = Modifier.width(8.dp))

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(badgeColor.copy(alpha = 0.2f))
                .border(0.8.dp, badgeColor.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(badgeText, color = badgeColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    readOnly: Boolean = false
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (readOnly) Color(0xFFE2E8F0) else Color(0xFFF1F5F9))
            .border(1.dp, if (readOnly) Color(0xFFCBD5E1) else Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = readOnly,
            textStyle = TextStyle(color = if (readOnly) TextDim else TextWhite, fontSize = 13.5.sp),
            cursorBrush = SolidColor(NeonCyan),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
