package com.pulsedesk.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pulsedesk.ui.theme.*

// Modifier kính mờ (Light Frosted Glass) cho Compose Desktop
fun Modifier.glassmorphism(
    shape: Shape = RoundedCornerShape(20.dp),
    backgroundColor: Color = GlassSurface,
    borderWidth: Dp = 1.dp,
    shadowElevation: Dp = 14.dp,
    shadowColor: Color = GlassShadow
): Modifier = this
    .shadow(
        elevation = shadowElevation,
        shape = shape,
        clip = false,
        ambientColor = Color(0x140F172A),
        spotColor = Color(0x1C0F172A)
    )
    .clip(shape)
    .background(
        brush = Brush.linearGradient(
            colors = listOf(
                Color(0xFAFFFFFF).let { if (backgroundColor == GlassSurface) it else backgroundColor.copy(alpha = 0.96f) },
                Color(0xF2FFFFFF).let { if (backgroundColor == GlassSurface) it else backgroundColor.copy(alpha = 0.90f) }
            )
        )
    )
    .border(
        width = borderWidth,
        brush = Brush.linearGradient(
            colors = listOf(
                Color(0xFFE2E8F0),
                Color(0xFFD5E3EC)
            )
        ),
        shape = shape
    )

// Modifier bề mặt hộp thoại Modal (Nền trắng đặc chống xuyên thấu, tương phản cao)
fun Modifier.modalSurface(
    shape: Shape = RoundedCornerShape(22.dp),
    accentColor: Color = NeonTeal,
    shadowElevation: Dp = 28.dp
): Modifier = this
    .shadow(
        elevation = shadowElevation,
        shape = shape,
        clip = false,
        ambientColor = Color(0x180F172A),
        spotColor = Color(0x260F172A)
    )
    .clip(shape)
    .background(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color(0xFFFFFFFF),
                Color(0xFFF8FAFC)
            )
        )
    )
    .border(
        width = 1.dp,
        brush = Brush.linearGradient(
            colors = listOf(
                Color(0xFFCBD5E1),
                accentColor.copy(alpha = 0.35f),
                Color(0xFFCBD5E1)
            )
        ),
        shape = shape
    )

// Nền tổng thể chuyển sắc Light Pastel (Mint-Aqua, Ice-White, Lavender-Pink) với các mảng sáng dịu
@Composable
fun PulseDeskRootBackground(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgNavy)
            .background(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFE4F7F3),
                        Color(0xFFF7FAFC),
                        Color(0xFFF8EFFA)
                    )
                )
            )
    ) {
        // Vùng sáng xanh ngọc nhạt góc trên trái / phải
        Canvas(
            modifier = Modifier
                .size(650.dp)
                .align(Alignment.TopEnd)
                .offset(x = 120.dp, y = (-100).dp)
        ) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x36A7F3D0), Color(0x12CCFBF1), Color.Transparent),
                    radius = size.width / 2
                )
            )
        }

        // Vùng sáng xanh lam nhạt giữa trái
        Canvas(
            modifier = Modifier
                .size(680.dp)
                .align(Alignment.CenterStart)
                .offset(x = (-180).dp, y = 40.dp)
        ) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x28BAE6FD), Color(0x10E0F2FE), Color.Transparent),
                    radius = size.width / 2
                )
            )
        }

        // Vùng sáng hồng tím pastel dịu góc dưới phải
        Canvas(
            modifier = Modifier
                .size(560.dp)
                .align(Alignment.BottomEnd)
                .offset(x = 100.dp, y = 140.dp)
        ) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x24FBCFE8), Color(0x10FCE7F3), Color.Transparent),
                    radius = size.width / 2
                )
            )
        }

        content()
    }
}
