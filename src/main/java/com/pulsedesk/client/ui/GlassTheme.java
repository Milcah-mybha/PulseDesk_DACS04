package com.pulsedesk.client.ui;

import java.util.Locale;

/**
 * 6 bảng màu nền Liquid Glass (iOS 26 style) dành cho PulseDesk:
 * - 3 theme Sáng (vật liệu REGULAR ngọc trai mờ, chữ tối)
 * - 3 theme Tối (vật liệu REGULAR/CLEAR khói mỏng viền specular sắc, chữ sáng)
 * Mỗi theme có 4 khối ánh sáng aurora riêng + màu nhấn + màu phụ trợ cho Trợ lý AI.
 */
public enum GlassTheme {
    PEARL_AURORA(
            "PEARL_AURORA",
            "Pearl Aurora",
            "Ngọc trai cực quang dịu",
            "theme-pearl",
            false,
            "#0A84FF",
            "#5E5CE6",
            "#EFF5FF", "#E9EEFF",
            "#38BDF8", 0.34,
            "#A78BFA", 0.28,
            "#0EA5E9", 0.24,
            "#F472B6", 0.16,
            "linear-gradient(to bottom right, #F4F9FF 0%, #E7F4FF 38%, #EFEAFE 72%, #FDEEF6 100%)"
    ),
    MATCHA_MIST(
            "MATCHA_MIST",
            "Matcha Mist",
            "Kem ấm & xanh ngọc sage",
            "theme-matcha",
            false,
            "#0D9488",
            "#059669",
            "#F6F7F0", "#EBF3EC",
            "#6EE7B7", 0.32,
            "#A3E635", 0.22,
            "#2DD4BF", 0.24,
            "#FDE68A", 0.24,
            "linear-gradient(to bottom right, #FAFBF5 0%, #EBF5EC 40%, #E4F4F0 72%, #FAF5E4 100%)"
    ),
    SUNSET_LINEN(
            "SUNSET_LINEN",
            "Sunset Linen",
            "Be đào & san hô hoàng hôn",
            "theme-sunset",
            false,
            "#E11D48",
            "#EA580C",
            "#FDF5F0", "#F8ECF2",
            "#FB7185", 0.28,
            "#FDBA74", 0.32,
            "#7DD3FC", 0.22,
            "#F9A8D4", 0.22,
            "linear-gradient(to bottom right, #FFF6EE 0%, #FDECEB 42%, #F7ECF9 74%, #E6F2FC 100%)"
    ),
    OBSIDIAN_PRISM(
            "OBSIDIAN_PRISM",
            "Obsidian Prism",
            "Đen xanh & cực quang tím",
            "theme-obsidian",
            true,
            "#6366F1",
            "#22D3EE",
            "#070A12", "#0D1326",
            "#6366F1", 0.44,
            "#22D3EE", 0.36,
            "#A855F7", 0.30,
            "#2563EB", 0.32,
            "linear-gradient(to bottom right, #060912 0%, #111834 38%, #1E1342 68%, #072235 100%)"
    ),
    DEEP_OCEAN(
            "DEEP_OCEAN",
            "Deep Ocean",
            "Biển đêm & ngọc bích phát sáng",
            "theme-ocean",
            true,
            "#14B8A6",
            "#38BDF8",
            "#04151F", "#072130",
            "#14B8A6", 0.42,
            "#0EA5E9", 0.36,
            "#10B981", 0.28,
            "#0284C7", 0.30,
            "linear-gradient(to bottom right, #03111A 0%, #062535 42%, #07383B 72%, #051F33 100%)"
    ),
    GRAPHITE_EMBER(
            "GRAPHITE_EMBER",
            "Graphite Ember",
            "Than chì & ánh hổ phách ấm",
            "theme-graphite",
            true,
            "#F59E0B",
            "#FB7185",
            "#0D0D11", "#18151A",
            "#F59E0B", 0.34,
            "#D97706", 0.30,
            "#EA580C", 0.24,
            "#FDE68A", 0.16,
            "linear-gradient(to bottom right, #0C0C10 0%, #1F1915 44%, #2B1C12 72%, #14141A 100%)"
    );

    private final String id;
    private final String displayName;
    private final String subtitle;
    private final String cssClass;
    private final boolean dark;
    private final String accentHex;
    private final String aiAccentHex;
    private final String baseStartHex;
    private final String baseEndHex;
    private final String orb1Hex;
    private final double orb1Alpha;
    private final String orb2Hex;
    private final double orb2Alpha;
    private final String orb3Hex;
    private final double orb3Alpha;
    private final String orb4Hex;
    private final double orb4Alpha;
    private final String swatchGradientCss;

    GlassTheme(
            String id,
            String displayName,
            String subtitle,
            String cssClass,
            boolean dark,
            String accentHex,
            String aiAccentHex,
            String baseStartHex,
            String baseEndHex,
            String orb1Hex, double orb1Alpha,
            String orb2Hex, double orb2Alpha,
            String orb3Hex, double orb3Alpha,
            String orb4Hex, double orb4Alpha,
            String swatchGradientCss
    ) {
        this.id = id;
        this.displayName = displayName;
        this.subtitle = subtitle;
        this.cssClass = cssClass;
        this.dark = dark;
        this.accentHex = accentHex;
        this.aiAccentHex = aiAccentHex;
        this.baseStartHex = baseStartHex;
        this.baseEndHex = baseEndHex;
        this.orb1Hex = orb1Hex;
        this.orb1Alpha = orb1Alpha;
        this.orb2Hex = orb2Hex;
        this.orb2Alpha = orb2Alpha;
        this.orb3Hex = orb3Hex;
        this.orb3Alpha = orb3Alpha;
        this.orb4Hex = orb4Hex;
        this.orb4Alpha = orb4Alpha;
        this.swatchGradientCss = swatchGradientCss;
    }

    public String id() { return id; }
    public String displayName() { return displayName; }
    public String subtitle() { return subtitle; }
    public String cssClass() { return cssClass; }
    public boolean isDark() { return dark; }
    public String accentHex() { return accentHex; }
    public String aiAccentHex() { return aiAccentHex; }
    public String baseStartHex() { return baseStartHex; }
    public String baseEndHex() { return baseEndHex; }
    public String orb1Hex() { return orb1Hex; }
    public double orb1Alpha() { return orb1Alpha; }
    public String orb2Hex() { return orb2Hex; }
    public double orb2Alpha() { return orb2Alpha; }
    public String orb3Hex() { return orb3Hex; }
    public double orb3Alpha() { return orb3Alpha; }
    public String orb4Hex() { return orb4Hex; }
    public double orb4Alpha() { return orb4Alpha; }
    public String swatchGradientCss() { return swatchGradientCss; }

    public static GlassTheme fromId(String raw) {
        if (raw == null || raw.isBlank()) return PEARL_AURORA;
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        for (GlassTheme t : values()) {
            if (t.id.equals(norm) || t.name().equals(norm)) {
                return t;
            }
        }
        return PEARL_AURORA;
    }

    /**
     * Đảo nhanh giữa cặp theme Sáng/Tối tương ứng (giữ đồng điệu sắc độ).
     */
    public GlassTheme toggledPartner() {
        return switch (this) {
            case PEARL_AURORA -> OBSIDIAN_PRISM;
            case MATCHA_MIST -> DEEP_OCEAN;
            case SUNSET_LINEN -> GRAPHITE_EMBER;
            case OBSIDIAN_PRISM -> PEARL_AURORA;
            case DEEP_OCEAN -> MATCHA_MIST;
            case GRAPHITE_EMBER -> SUNSET_LINEN;
        };
    }

    /**
     * Ngưỡng xác định nền sáng/tối tự động cho ảnh nền tùy chỉnh (kiểu BackdropLuminanceMeter).
     */
    public static boolean isLuminanceDark(double relativeLuminance) {
        return relativeLuminance < 0.50;
    }
}
