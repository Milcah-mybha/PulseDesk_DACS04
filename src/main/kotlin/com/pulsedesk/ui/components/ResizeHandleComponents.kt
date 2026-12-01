package com.pulsedesk.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsedesk.ui.theme.NeonCyan
import com.pulsedesk.ui.theme.NeonTeal
import com.pulsedesk.ui.theme.TextMuted
import com.pulsedesk.ui.theme.TextWhite
import java.awt.Cursor
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import kotlin.math.roundToInt

private enum class ResizeDirection(val cursorType: Int) {
    TOP(Cursor.N_RESIZE_CURSOR),
    BOTTOM(Cursor.S_RESIZE_CURSOR),
    LEFT(Cursor.W_RESIZE_CURSOR),
    RIGHT(Cursor.E_RESIZE_CURSOR),
    TOP_LEFT(Cursor.NW_RESIZE_CURSOR),
    TOP_RIGHT(Cursor.NE_RESIZE_CURSOR),
    BOTTOM_LEFT(Cursor.SW_RESIZE_CURSOR),
    BOTTOM_RIGHT(Cursor.SE_RESIZE_CURSOR)
}

/**
 * 8 vùng kéo giãn (4 cạnh + 4 góc) cho cửa sổ undecorated trên Desktop.
 * Giúp người dùng tự do kéo thay đổi chiều dài & chiều rộng toàn ứng dụng mượt mà.
 */
@Composable
fun BoxScope.WindowResizeHandles(
    window: Window,
    isMaximized: Boolean,
    minWidth: Int = 760,
    minHeight: Int = 480
) {
    if (isMaximized) return

    val edgeThickness = 6.dp
    val cornerSize = 14.dp

    @Composable
    fun HandleStrip(
        direction: ResizeDirection,
        modifier: Modifier
    ) {
        Box(
            modifier = modifier
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(direction.cursorType)))
                .pointerInput(window, direction) {
                    var startMouse = Point(0, 0)
                    var startBounds = Rectangle()
                    detectDragGestures(
                        onDragStart = {
                            startMouse = MouseInfo.getPointerInfo()?.location ?: Point(0, 0)
                            startBounds = Rectangle(window.bounds)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val currentMouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                            val dx = currentMouse.x - startMouse.x
                            val dy = currentMouse.y - startMouse.y

                            var newX = startBounds.x
                            var newY = startBounds.y
                            var newW = startBounds.width
                            var newH = startBounds.height

                            when (direction) {
                                ResizeDirection.RIGHT, ResizeDirection.TOP_RIGHT, ResizeDirection.BOTTOM_RIGHT -> {
                                    newW = (startBounds.width + dx).coerceAtLeast(minWidth)
                                }
                                ResizeDirection.LEFT, ResizeDirection.TOP_LEFT, ResizeDirection.BOTTOM_LEFT -> {
                                    val candidateW = (startBounds.width - dx).coerceAtLeast(minWidth)
                                    newX = startBounds.x + (startBounds.width - candidateW)
                                    newW = candidateW
                                }
                                else -> {}
                            }

                            when (direction) {
                                ResizeDirection.BOTTOM, ResizeDirection.BOTTOM_LEFT, ResizeDirection.BOTTOM_RIGHT -> {
                                    newH = (startBounds.height + dy).coerceAtLeast(minHeight)
                                }
                                ResizeDirection.TOP, ResizeDirection.TOP_LEFT, ResizeDirection.TOP_RIGHT -> {
                                    val candidateH = (startBounds.height - dy).coerceAtLeast(minHeight)
                                    newY = startBounds.y + (startBounds.height - candidateH)
                                    newH = candidateH
                                }
                                else -> {}
                            }

                            window.setBounds(newX, newY, newW, newH)
                        }
                    )
                }
        )
    }

    // 4 cạnh
    HandleStrip(
        direction = ResizeDirection.TOP,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .padding(horizontal = cornerSize)
            .height(edgeThickness)
    )
    HandleStrip(
        direction = ResizeDirection.BOTTOM,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(horizontal = cornerSize)
            .height(edgeThickness)
    )
    HandleStrip(
        direction = ResizeDirection.LEFT,
        modifier = Modifier
            .align(Alignment.CenterStart)
            .fillMaxHeight()
            .padding(vertical = cornerSize)
            .width(edgeThickness)
    )
    HandleStrip(
        direction = ResizeDirection.RIGHT,
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .padding(vertical = cornerSize)
            .width(edgeThickness)
    )

    // 4 góc
    HandleStrip(
        direction = ResizeDirection.TOP_LEFT,
        modifier = Modifier.align(Alignment.TopStart).size(cornerSize)
    )
    HandleStrip(
        direction = ResizeDirection.TOP_RIGHT,
        modifier = Modifier.align(Alignment.TopEnd).size(cornerSize)
    )
    HandleStrip(
        direction = ResizeDirection.BOTTOM_LEFT,
        modifier = Modifier.align(Alignment.BottomStart).size(cornerSize)
    )
    HandleStrip(
        direction = ResizeDirection.BOTTOM_RIGHT,
        modifier = Modifier.align(Alignment.BottomEnd).size(cornerSize)
    )
}

/**
 * Thanh kéo dọc ngăn cách giữa Sidebar trái và Khung Chat bên phải.
 * Hỗ trợ kéo tự do độ rộng Sidebar / Khung Chat và nút thu gọn nhanh Sidebar.
 */
@Composable
fun VerticalPaneSplitter(
    isSidebarCollapsed: Boolean,
    onDragWidthTo: (Float) -> Unit,
    currentSidebarWidthDp: Float,
    onToggleSidebar: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverSource = remember { MutableInteractionSource() }
    val isHovered by hoverSource.collectIsHoveredAsState()
    var isDragging by remember { mutableStateOf(false) }

    val latestWidth by rememberUpdatedState(currentSidebarWidthDp)
    val latestOnDragWidthTo by rememberUpdatedState(onDragWidthTo)

    Column(
        modifier = modifier
            .width(14.dp)
            .fillMaxHeight()
            .hoverable(hoverSource)
            .then(
                if (!isSidebarCollapsed) {
                    Modifier
                        .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                        .pointerInput(isSidebarCollapsed) {
                            var startMouseX = 0
                            var startWidth = 310f
                            detectDragGestures(
                                onDragStart = {
                                    isDragging = true
                                    startMouseX = MouseInfo.getPointerInfo()?.location?.x ?: 0
                                    startWidth = latestWidth
                                },
                                onDragEnd = { isDragging = false },
                                onDragCancel = { isDragging = false },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val nowX = MouseInfo.getPointerInfo()?.location?.x ?: return@detectDragGestures
                                    val dx = (nowX - startMouseX).toFloat()
                                    latestOnDragWidthTo((startWidth + dx).coerceIn(220f, 540f))
                                }
                            )
                        }
                } else Modifier
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Nút thu gọn / mở rộng nhanh Sidebar
        Box(
            modifier = Modifier
                .size(14.dp, 26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(if (isHovered || isSidebarCollapsed) Color(0xFFE0F2FE) else Color(0xFFF1F5F9))
                .border(
                    0.7.dp,
                    if (isHovered || isSidebarCollapsed) NeonCyan.copy(alpha = 0.7f) else Color(0xFFCBD5E1),
                    RoundedCornerShape(7.dp)
                )
                .clickable { onToggleSidebar() },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (isSidebarCollapsed) "»" else "«",
                color = if (isHovered || isSidebarCollapsed) NeonCyan else TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (!isSidebarCollapsed) {
            Spacer(modifier = Modifier.height(10.dp))
            // Thanh nắm kéo dọc trực quan
            Box(
                modifier = Modifier
                    .width(if (isHovered || isDragging) 4.5.dp else 3.dp)
                    .height(54.dp)
                    .clip(CircleShape)
                    .background(
                        if (isDragging) NeonTeal
                        else if (isHovered) NeonCyan.copy(alpha = 0.9f)
                        else Color(0xFFCBD5E1)
                    )
            )
        }
    }
}

/**
 * Vùng chứa Khung Chat cho phép người dùng kéo trực tiếp cạnh phải (độ rộng),
 * cạnh dưới (độ dài/cao) và góc dưới-phải (cả hai chiều) ngay bên trong cửa sổ.
 */
@Composable
fun ResizableChatFrameBox(
    modifier: Modifier = Modifier,
    minWidth: Dp = 440.dp,
    minHeight: Dp = 340.dp,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.TopStart
    ) {
        val safeMinW = minWidth.coerceAtMost(maxWidth)
        val safeMinH = minHeight.coerceAtMost(maxHeight)
        val availableWidth = maxWidth
        val availableHeight = maxHeight

        var customWidthDp by remember { mutableStateOf<Float?>(null) }
        var customHeightDp by remember { mutableStateOf<Float?>(null) }

        val activeWidth = (customWidthDp?.dp ?: availableWidth).coerceIn(safeMinW, availableWidth)
        val activeHeight = (customHeightDp?.dp ?: availableHeight).coerceIn(safeMinH, availableHeight)
        val isCustomSized = (customWidthDp != null && activeWidth < availableWidth - 4.dp) ||
                (customHeightDp != null && activeHeight < availableHeight - 4.dp)

        val latestActiveW by rememberUpdatedState(activeWidth.value)
        val latestActiveH by rememberUpdatedState(activeHeight.value)
        val latestMaxW by rememberUpdatedState(availableWidth.value)
        val latestMaxH by rememberUpdatedState(availableHeight.value)
        val latestMinW by rememberUpdatedState(safeMinW.value)
        val latestMinH by rememberUpdatedState(safeMinH.value)

        val rightHover = remember { MutableInteractionSource() }
        val isRightHovered by rightHover.collectIsHoveredAsState()
        val bottomHover = remember { MutableInteractionSource() }
        val isBottomHovered by bottomHover.collectIsHoveredAsState()
        val cornerHover = remember { MutableInteractionSource() }
        val isCornerHovered by cornerHover.collectIsHoveredAsState()

        Box(
            modifier = Modifier
                .width(activeWidth)
                .height(activeHeight)
        ) {
            content()

            // Kéo cạnh phải: chỉnh độ rộng khung chat
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(8.dp)
                    .fillMaxHeight()
                    .padding(vertical = 24.dp)
                    .hoverable(rightHover)
                    .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                    .pointerInput(Unit) {
                        var startMouseX = 0
                        var startW = 0f
                        detectDragGestures(
                            onDragStart = {
                                startMouseX = MouseInfo.getPointerInfo()?.location?.x ?: 0
                                startW = latestActiveW
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val nowX = MouseInfo.getPointerInfo()?.location?.x ?: return@detectDragGestures
                                val nextW = (startW + (nowX - startMouseX)).coerceIn(latestMinW, latestMaxW)
                                customWidthDp = if (nextW >= latestMaxW - 6f) null else nextW
                            }
                        )
                    },
                contentAlignment = Alignment.CenterEnd
            ) {
                if (isRightHovered) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(64.dp)
                            .clip(CircleShape)
                            .background(NeonCyan.copy(alpha = 0.85f))
                    )
                }
            }

            // Kéo cạnh dưới: chỉnh độ dài (chiều cao) khung chat
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .height(8.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .hoverable(bottomHover)
                    .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.S_RESIZE_CURSOR)))
                    .pointerInput(Unit) {
                        var startMouseY = 0
                        var startH = 0f
                        detectDragGestures(
                            onDragStart = {
                                startMouseY = MouseInfo.getPointerInfo()?.location?.y ?: 0
                                startH = latestActiveH
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val nowY = MouseInfo.getPointerInfo()?.location?.y ?: return@detectDragGestures
                                val nextH = (startH + (nowY - startMouseY)).coerceIn(latestMinH, latestMaxH)
                                customHeightDp = if (nextH >= latestMaxH - 6f) null else nextH
                            }
                        )
                    },
                contentAlignment = Alignment.BottomCenter
            ) {
                if (isBottomHovered) {
                    Box(
                        modifier = Modifier
                            .height(3.dp)
                            .width(72.dp)
                            .clip(CircleShape)
                            .background(NeonCyan.copy(alpha = 0.85f))
                    )
                }
            }

            // Tay nắm góc dưới-phải: kéo đồng thời cả độ dài & độ rộng khung chat
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(22.dp)
                    .padding(4.dp)
                    .hoverable(cornerHover)
                    .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR)))
                    .pointerInput(Unit) {
                        var startMouse = Point(0, 0)
                        var startW = 0f
                        var startH = 0f
                        detectDragGestures(
                            onDragStart = {
                                startMouse = MouseInfo.getPointerInfo()?.location ?: Point(0, 0)
                                startW = latestActiveW
                                startH = latestActiveH
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val now = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                val nextW = (startW + (now.x - startMouse.x)).coerceIn(latestMinW, latestMaxW)
                                val nextH = (startH + (now.y - startMouse.y)).coerceIn(latestMinH, latestMaxH)
                                customWidthDp = if (nextW >= latestMaxW - 6f) null else nextW
                                customHeightDp = if (nextH >= latestMaxH - 6f) null else nextH
                            }
                        )
                    }
            ) {
                val gripColor = if (isCornerHovered || isCustomSized) NeonCyan else Color(0xFF94A3B8)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawLine(
                        color = gripColor,
                        start = Offset(size.width * 0.35f, size.height),
                        end = Offset(size.width, size.height * 0.35f),
                        strokeWidth = 1.6f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = gripColor,
                        start = Offset(size.width * 0.65f, size.height),
                        end = Offset(size.width, size.height * 0.65f),
                        strokeWidth = 1.6f,
                        cap = StrokeCap.Round
                    )
                }
            }

            // Nút khôi phục toàn khung khi người dùng đang thu kích thước tùy chỉnh
            if (isCustomSized) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 26.dp, bottom = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xF5FFFFFF))
                        .border(0.8.dp, NeonCyan.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .clickable {
                            customWidthDp = null
                            customHeightDp = null
                        }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "⤢ ${activeWidth.value.roundToInt()}×${activeHeight.value.roundToInt()} • Khớp toàn khung",
                        color = TextWhite,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

/**
 * Thanh kéo ngang mảnh giúp điều chỉnh chiều cao vùng nhập tin nhắn.
 */
@Composable
fun HorizontalInputResizeHandle(
    currentHeightDp: Float,
    onHeightChange: (Float) -> Unit,
    minHeightDp: Float = 44f,
    maxHeightDp: Float = 150f
) {
    val hoverSource = remember { MutableInteractionSource() }
    val isHovered by hoverSource.collectIsHoveredAsState()
    var isDragging by remember { mutableStateOf(false) }

    val latestHeight by rememberUpdatedState(currentHeightDp)
    val latestOnChange by rememberUpdatedState(onHeightChange)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .hoverable(hoverSource)
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                var startMouseY = 0
                var startH = 44f
                detectDragGestures(
                    onDragStart = {
                        isDragging = true
                        startMouseY = MouseInfo.getPointerInfo()?.location?.y ?: 0
                        startH = latestHeight
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onDrag = { change, _ ->
                        change.consume()
                        val nowY = MouseInfo.getPointerInfo()?.location?.y ?: return@detectDragGestures
                        // Kéo lên trên -> tăng chiều cao khung nhập
                        val dy = (startMouseY - nowY).toFloat()
                        latestOnChange((startH + dy).coerceIn(minHeightDp, maxHeightDp))
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(if (isHovered || isDragging) 58.dp else 36.dp)
                .height(3.dp)
                .clip(CircleShape)
                .background(
                    if (isDragging) NeonTeal
                    else if (isHovered) NeonCyan.copy(alpha = 0.85f)
                    else Color(0xFFCBD5E1)
                )
        )
    }
}
