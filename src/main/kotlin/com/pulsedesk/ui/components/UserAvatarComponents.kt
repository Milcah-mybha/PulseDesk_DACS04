package com.pulsedesk.ui.components

import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pulsedesk.ui.theme.*
import org.jetbrains.skia.Image as SkiaImage
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

val AvatarPresetIcons = listOf("INITIALS", "👨‍💻", "👩‍💼", "🛡️", "🚀", "🎧", "⚡", "🤖", "👑")

object AvatarBitmapCache {
    private val cache = ConcurrentHashMap<String, ImageBitmap>()

    fun loadBitmap(path: String): ImageBitmap? {
        if (path.isBlank()) return null
        cache[path]?.let { return it }
        return runCatching {
            val file = File(path)
            if (!file.exists() || !file.isFile || file.length() > 10L * 1024L * 1024L) {
                return null
            }
            val bytes = file.readBytes()
            val bmp = SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
            cache[path] = bmp
            bmp
        }.getOrNull()
    }
}

fun extractInitials(name: String): String {
    val cleaned = name.replace(Regex("\\([^)]*\\)"), "").trim()
    if (cleaned.isEmpty()) return "PD"
    val parts = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.size >= 2 -> "${parts.first().first().uppercaseChar()}${parts.last().first().uppercaseChar()}"
        parts.first().length >= 2 -> parts.first().take(2).uppercase()
        else -> parts.first().uppercase()
    }
}

fun stableAvatarColorIndex(name: String): Int {
    if (name.isBlank()) return 0
    return abs(name.hashCode()) % AvatarColors.size
}

/**
 * Huy hiệu Avatar dùng chung cho Profile Capsule và từng tin nhắn Chat / Chat Nhóm.
 * Hỗ trợ:
 * - "file:<absolutePath>": Ảnh đại diện PNG/JPG từ máy người dùng.
 * - "preset:<colorIdx>:<label>": Emoji hoặc chữ cái viết tắt trên nền Gradient.
 * - Chuỗi rỗng: Tự động sinh màu Gradient và chữ cái đầu từ fallbackName.
 */
@Composable
fun UserAvatarBadge(
    avatarSpec: String,
    fallbackName: String,
    size: Dp = 34.dp,
    borderColor: Color = Color.White.copy(alpha = 0.45f),
    modifier: Modifier = Modifier
) {
    val fileBitmap = remember(avatarSpec) {
        if (avatarSpec.startsWith("file:")) {
            AvatarBitmapCache.loadBitmap(avatarSpec.removePrefix("file:"))
        } else null
    }

    if (fileBitmap != null) {
        Image(
            bitmap = fileBitmap,
            contentDescription = fallbackName,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .border(1.dp, borderColor, CircleShape)
        )
        return
    }

    val (colorIdx, label) = remember(avatarSpec, fallbackName) {
        if (avatarSpec.startsWith("preset:")) {
            val parts = avatarSpec.split(":", limit = 3)
            val idx = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, AvatarColors.lastIndex)
                ?: stableAvatarColorIndex(fallbackName)
            val lbl = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                ?: extractInitials(fallbackName)
            idx to lbl
        } else {
            stableAvatarColorIndex(fallbackName) to extractInitials(fallbackName)
        }
    }

    val gradientColors = AvatarColors[colorIdx]
    val isEmoji = label.any { Character.getType(it) == Character.OTHER_SYMBOL.toInt() || it.code > 255 && !it.isLetterOrDigit() }
    val computedFontSize = if (isEmoji) (size.value * 0.46f).sp else (size.value * 0.36f).sp

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.linearGradient(gradientColors))
            .border(1.2.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = computedFontSize,
            lineHeight = computedFontSize,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style = TextStyle(
                color = Color.White,
                fontSize = computedFontSize,
                lineHeight = computedFontSize,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center
            )
        )
    }
}

/**
 * Hộp thoại tùy chỉnh Avatar cá nhân & Tên hiển thị khi nhấn vào cụm Profile góc trên trái.
 */
@Composable
fun AvatarProfileDialog(
    currentDisplayName: String,
    currentAvatarSpec: String,
    onDismiss: () -> Unit,
    onSaveProfile: (newDisplayName: String, newAvatarSpec: String) -> Unit
) {
    var displayName by remember { mutableStateOf(currentDisplayName) }
    var selectedSpec by remember { mutableStateOf(currentAvatarSpec) }
    var selectedColorIdx by remember {
        mutableStateOf(
            if (currentAvatarSpec.startsWith("preset:")) {
                currentAvatarSpec.split(":").getOrNull(1)?.toIntOrNull()?.coerceIn(0, AvatarColors.lastIndex)
                    ?: stableAvatarColorIndex(currentDisplayName)
            } else {
                stableAvatarColorIndex(currentDisplayName)
            }
        )
    }
    var selectedIconToken by remember {
        mutableStateOf(
            if (currentAvatarSpec.startsWith("preset:")) {
                val lbl = currentAvatarSpec.split(":", limit = 3).getOrNull(2) ?: ""
                if (lbl in AvatarPresetIcons) lbl else "INITIALS"
            } else {
                "INITIALS"
            }
        )
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun rebuildPresetSpec(colorIdx: Int, iconToken: String, name: String): String {
        val label = if (iconToken == "INITIALS") extractInitials(name) else iconToken
        return "preset:$colorIdx:$label"
    }

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(480.dp)
                .modalSurface(shape = RoundedCornerShape(22.dp), accentColor = NeonCyan, shadowElevation = 32.dp)
                .padding(24.dp)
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
                                .background(NeonCyan.copy(alpha = 0.2f))
                                .border(1.dp, NeonCyan, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Tùy chỉnh Hồ sơ & Avatar",
                                color = TextWhite,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Avatar và Tên sẽ hiển thị rõ trong Chat 1-1 & Chat Nhóm",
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
                        Icon(Icons.Default.Close, contentDescription = "Đóng", tint = TextMuted, modifier = Modifier.size(15.dp))
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Preview trực tiếp Avatar + Tên
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(0.9.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    UserAvatarBadge(
                        avatarSpec = selectedSpec,
                        fallbackName = displayName,
                        size = 54.dp,
                        borderColor = NeonCyan.copy(alpha = 0.7f)
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayName.ifBlank { "Nhân viên CSKH" },
                            color = TextWhite,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (selectedSpec.startsWith("file:")) "Ảnh đại diện cá nhân từ máy" else "Avatar biểu tượng Cyber-Glass",
                            color = NeonTeal,
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Chỉnh sửa Tên hiển thị
                Text("Tên hiển thị khi nhắn tin *", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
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
                    if (displayName.isEmpty()) {
                        Text("Ví dụ: Nguyễn Văn Vũ hoặc Leo Bui", color = TextDim, fontSize = 12.5.sp)
                    }
                    BasicTextField(
                        value = displayName,
                        onValueChange = {
                            displayName = it
                            errorMsg = null
                            if (!selectedSpec.startsWith("file:")) {
                                selectedSpec = rebuildPresetSpec(selectedColorIdx, selectedIconToken, it)
                            }
                        },
                        textStyle = TextStyle(color = TextWhite, fontSize = 13.sp),
                        cursorBrush = SolidColor(NeonCyan),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Bộ chọn biểu tượng nhanh
                Text("Chọn biểu tượng Avatar nhanh", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AvatarPresetIcons.forEach { token ->
                        val isChosen = !selectedSpec.startsWith("file:") && selectedIconToken == token
                        val label = if (token == "INITIALS") extractInitials(displayName) else token
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isChosen) Brush.linearGradient(AvatarColors[selectedColorIdx])
                                    else Brush.linearGradient(listOf(Color(0xFFE2E8F0), Color(0xFFCBD5E1)))
                                )
                                .border(
                                    width = if (isChosen) 1.5.dp else 0.8.dp,
                                    color = if (isChosen) NeonCyan else Color(0xFF94A3B8),
                                    shape = CircleShape
                                )
                                .clickable {
                                    selectedIconToken = token
                                    selectedSpec = rebuildPresetSpec(selectedColorIdx, token, displayName)
                                    errorMsg = null
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = if (isChosen) Color.White else TextWhite,
                                fontSize = if (token == "INITIALS") 13.sp else 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Bộ chọn màu nền Gradient
                Text("Chọn màu nền Avatar", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AvatarColors.forEachIndexed { idx, colors ->
                        val isSelectedColor = !selectedSpec.startsWith("file:") && selectedColorIdx == idx
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Brush.linearGradient(colors))
                                .border(
                                    width = if (isSelectedColor) 2.dp else 0.8.dp,
                                    color = if (isSelectedColor) Color(0xFF0F172A) else Color(0xFFCBD5E1),
                                    shape = CircleShape
                                )
                                .clickable {
                                    selectedColorIdx = idx
                                    selectedSpec = rebuildPresetSpec(idx, selectedIconToken, displayName)
                                    errorMsg = null
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelectedColor) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Nút chọn ảnh đại diện thực tế từ máy tính
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(NeonTeal.copy(alpha = 0.16f))
                        .border(0.9.dp, NeonTeal.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                        .clickable {
                            val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Chọn ảnh đại diện (PNG, JPG)", java.awt.FileDialog.LOAD)
                            dialog.setFilenameFilter { _, name ->
                                val lower = name.lowercase()
                                lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")
                            }
                            dialog.isVisible = true
                            val fileName = dialog.file
                            val dir = dialog.directory
                            if (fileName != null && dir != null) {
                                val chosen = File(dir, fileName)
                                val bmp = AvatarBitmapCache.loadBitmap(chosen.absolutePath)
                                if (bmp != null) {
                                    selectedSpec = "file:${chosen.absolutePath}"
                                    errorMsg = null
                                } else {
                                    errorMsg = "Tệp '$fileName' không phải ảnh hợp lệ hoặc dung lượng quá 10MB!"
                                }
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "🖼️ Tải ảnh PNG/JPG từ máy tính làm Avatar",
                        color = NeonTeal,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                errorMsg?.let { err ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = "⚠️ $err", color = StatusError, fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Nút Hủy / Lưu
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
                                if (displayName.isBlank()) {
                                    errorMsg = "Vui lòng nhập Tên hiển thị!"
                                } else {
                                    val finalSpec = if (selectedSpec.startsWith("file:")) {
                                        selectedSpec
                                    } else {
                                        rebuildPresetSpec(selectedColorIdx, selectedIconToken, displayName.trim())
                                    }
                                    onSaveProfile(displayName.trim(), finalSpec)
                                    onDismiss()
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 9.dp)
                    ) {
                        Text("Lưu thay đổi", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
