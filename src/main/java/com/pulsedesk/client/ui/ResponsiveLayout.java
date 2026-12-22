package com.pulsedesk.client.ui;

/**
 * Bộ tính toán kích thước thích ứng (Responsive Breakpoints & Clamping)
 * cho toàn bộ giao diện JavaFX Desktop khi người dùng co giãn màn hình tự do.
 */
public final class ResponsiveLayout {

    public enum Breakpoint {
        COMPACT,
        MEDIUM,
        WIDE
    }

    public static final double COMPACT_MAX_WIDTH = 780.0;
    public static final double MEDIUM_MAX_WIDTH = 1060.0;

    private ResponsiveLayout() {
    }

    // Phân loại kích thước cửa sổ thành 3 ngưỡng (COMPACT / MEDIUM / WIDE) để tự co giãn bố cục
    public static Breakpoint breakpointForWidth(double width) {
        if (width > 0 && width < COMPACT_MAX_WIDTH) {
            return Breakpoint.COMPACT;
        }
        if (width > 0 && width < MEDIUM_MAX_WIDTH) {
            return Breakpoint.MEDIUM;
        }
        return Breakpoint.WIDE;
    }

    // Tính bề rộng cột danh sách hội thoại theo kích thước cửa sổ (tự ẩn về 0 ở chế độ COMPACT)
    public static double sidebarWidthFor(double totalWidth) {
        Breakpoint bp = breakpointForWidth(totalWidth);
        return switch (bp) {
            case COMPACT -> 0.0;
            case MEDIUM -> clamp(totalWidth * 0.27, 210.0, 265.0);
            case WIDE -> clamp(totalWidth * 0.24, 255.0, 340.0);
        };
    }

    public static double dockTabWidthFor(double totalWidth) {
        if (totalWidth > 0 && totalWidth < 520.0) {
            return 58.0;
        }
        if (totalWidth > 0 && totalWidth < COMPACT_MAX_WIDTH) {
            return 68.0;
        }
        return 78.0;
    }

    public static double bubbleMaxWidthFor(double containerWidth, double ratio, double minW, double maxW) {
        if (containerWidth <= 0) {
            return minW + (maxW - minW) * 0.5;
        }
        return clamp(containerWidth * ratio, minW, maxW);
    }

    public static double drawerWidthFor(double viewWidth) {
        if (viewWidth <= 0) {
            return 310.0;
        }
        return clamp(viewWidth * 0.34, 260.0, 360.0);
    }

    public static boolean shouldOverlayDrawer(double viewWidth, double threshold) {
        return viewWidth > 0 && viewWidth < threshold;
    }

    public static double[] clampModalSize(double reqW, double reqH, double screenW, double screenH) {
        double w = reqW;
        double h = reqH;
        if (screenW > 0) {
            w = Math.min(w, Math.max(320.0, screenW * 0.92));
        }
        if (screenH > 0) {
            h = Math.min(h, Math.max(260.0, screenH * 0.90));
        }
        return new double[]{w, h};
    }

    public static double clamp(double value, double min, double max) {
        if (max < min) return min;
        return Math.max(min, Math.min(max, value));
    }
}
