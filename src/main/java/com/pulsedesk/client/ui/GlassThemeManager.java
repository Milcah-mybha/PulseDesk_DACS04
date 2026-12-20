package com.pulsedesk.client.ui;

import com.pulsedesk.client.service.LocalClientConfig;
import com.pulsedesk.client.service.ServerEndpointConfig;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.Image;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Quản lý trạng thái Theme Liquid Glass, ảnh nền tùy ý (tự đo luminance thích nghi),
 * tỷ lệ phóng to/thu nhỏ giao diện (UI Scale) và chế độ Accessibility giảm độ trong suốt,
 * lưu bền vững trong LocalClientConfig.
 */
public final class GlassThemeManager {

    public static final String KEY_THEME = "appearance.theme";
    public static final String KEY_WALLPAPER = "appearance.customWallpaper";
    public static final String KEY_REDUCE_TRANSPARENCY = "appearance.reduceTransparency";
    public static final String KEY_UI_SCALE = "appearance.fontScale";

    public static final double BASE_FONT_SIZE_PX = 13.0;
    public static final double MIN_UI_SCALE = 0.80;
    public static final double MAX_UI_SCALE = 1.40;
    public static final double DEFAULT_UI_SCALE = 1.00;
    public static final double UI_SCALE_STEP = 0.05;

    public record ThemeState(
            GlassTheme theme,
            String customWallpaperPath,
            boolean effectiveDark,
            double wallpaperLuminance,
            boolean reduceTransparency
    ) {}

    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static final List<Runnable> SCALE_LISTENERS = new CopyOnWriteArrayList<>();
    private static final List<WeakReference<Scene>> REGISTERED_SCENES = new CopyOnWriteArrayList<>();
    private static volatile double cachedWallpaperLuminance = -1.0;
    private static volatile String cachedWallpaperPath = "";

    private GlassThemeManager() {}

    public static void registerScene(Scene scene) {
        if (scene == null) return;
        REGISTERED_SCENES.removeIf(ref -> ref.get() == null || ref.get() == scene);
        REGISTERED_SCENES.add(new WeakReference<>(scene));
        if (scene.getRoot() != null) {
            applyClasses(scene.getRoot());
            applyFontSize(scene.getRoot(), getUiScale());
        }
    }

    public static double baseFontSizePx(double scale) {
        return Math.round(BASE_FONT_SIZE_PX * clampAndSnapScale(scale) * 100.0) / 100.0;
    }

    public static void applyFontSize(Parent root, double scale) {
        if (root == null) return;
        double basePx = baseFontSizePx(scale);
        String current = root.getStyle() == null ? "" : root.getStyle();
        String cleaned = current.replaceAll("-fx-font-size\\s*:\\s*[^;]+;?", "").trim();
        String rule = String.format(Locale.ROOT, "-fx-font-size: %.2fpx;", basePx);
        root.setStyle(cleaned.isEmpty() ? rule : cleaned + " " + rule);
    }

    public static void addListener(Runnable listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    public static void addScaleListener(Runnable listener) {
        if (listener != null) SCALE_LISTENERS.add(listener);
    }

    public static void removeScaleListener(Runnable listener) {
        SCALE_LISTENERS.remove(listener);
    }

    public static double clampAndSnapScale(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw)) {
            return DEFAULT_UI_SCALE;
        }
        double clamped = Math.max(MIN_UI_SCALE, Math.min(MAX_UI_SCALE, raw));
        double snapped = Math.round(clamped / UI_SCALE_STEP) * UI_SCALE_STEP;
        return Math.round(Math.max(MIN_UI_SCALE, Math.min(MAX_UI_SCALE, snapped)) * 100.0) / 100.0;
    }

    public static double getUiScale() {
        String raw = ServerEndpointConfig.getLocalConfig().get(KEY_UI_SCALE, "");
        if (raw == null || raw.isBlank()) {
            return DEFAULT_UI_SCALE;
        }
        try {
            return clampAndSnapScale(Double.parseDouble(raw.trim()));
        } catch (NumberFormatException ignored) {
            return DEFAULT_UI_SCALE;
        }
    }

    public static void setUiScale(double rawScale) {
        double next = clampAndSnapScale(rawScale);
        double cur = getUiScale();
        if (Math.abs(next - cur) < 0.001) {
            return;
        }
        ServerEndpointConfig.getLocalConfig().set(KEY_UI_SCALE, String.format(Locale.ROOT, "%.2f", next));
        notifyScaleListeners(next);
    }

    public static void stepUiScale(double delta) {
        setUiScale(getUiScale() + delta);
    }

    public static GlassTheme getTheme() {
        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        return GlassTheme.fromId(cfg.get(KEY_THEME, GlassTheme.PEARL_AURORA.id()));
    }

    public static String getCustomWallpaperPath() {
        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        String path = cfg.get(KEY_WALLPAPER, "");
        if (path == null || path.isBlank()) return "";
        File f = new File(path);
        return (f.exists() && f.isFile()) ? f.getAbsolutePath() : "";
    }

    public static boolean isReduceTransparency() {
        return ServerEndpointConfig.getLocalConfig().getBoolean(KEY_REDUCE_TRANSPARENCY, false);
    }

    public static ThemeState getState() {
        GlassTheme theme = getTheme();
        String wp = getCustomWallpaperPath();
        boolean reduce = isReduceTransparency();
        double lum = -1.0;
        boolean effectiveDark = theme.isDark();
        if (!wp.isEmpty()) {
            lum = ensureWallpaperLuminance(wp);
            if (lum >= 0.0) {
                effectiveDark = GlassTheme.isLuminanceDark(lum);
            }
        }
        return new ThemeState(theme, wp, effectiveDark, lum, reduce);
    }

    public static void setTheme(GlassTheme theme) {
        if (theme == null) return;
        ServerEndpointConfig.getLocalConfig().set(KEY_THEME, theme.id());
        notifyListeners();
    }

    public static void toggleLightDark() {
        setTheme(getTheme().toggledPartner());
    }

    public static void setCustomWallpaperPath(String absolutePath) {
        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        if (absolutePath == null || absolutePath.isBlank()) {
            cfg.set(KEY_WALLPAPER, null);
            cachedWallpaperPath = "";
            cachedWallpaperLuminance = -1.0;
        } else {
            File f = new File(absolutePath);
            if (!f.exists() || !f.isFile()) return;
            String abs = f.getAbsolutePath();
            cfg.set(KEY_WALLPAPER, abs);
            cachedWallpaperPath = abs;
            cachedWallpaperLuminance = computeLuminanceFromFile(abs);
        }
        notifyListeners();
    }

    public static void setReduceTransparency(boolean reduce) {
        ServerEndpointConfig.getLocalConfig().setBoolean(KEY_REDUCE_TRANSPARENCY, reduce);
        notifyListeners();
    }

    public static void applyClasses(Parent root) {
        if (root == null) return;
        ThemeState st = getState();
        List<String> cls = root.getStyleClass();
        cls.removeAll(List.of(
                "theme-light", "theme-dark", "reduce-transparency", "has-wallpaper",
                GlassTheme.PEARL_AURORA.cssClass(),
                GlassTheme.MATCHA_MIST.cssClass(),
                GlassTheme.SUNSET_LINEN.cssClass(),
                GlassTheme.OBSIDIAN_PRISM.cssClass(),
                GlassTheme.DEEP_OCEAN.cssClass(),
                GlassTheme.GRAPHITE_EMBER.cssClass()
        ));
        cls.add(st.effectiveDark() ? "theme-dark" : "theme-light");
        cls.add(st.theme().cssClass());
        if (st.reduceTransparency()) {
            cls.add("reduce-transparency");
        }
        if (!st.customWallpaperPath().isEmpty()) {
            cls.add("has-wallpaper");
        }
    }

    private static double ensureWallpaperLuminance(String path) {
        if (path.equals(cachedWallpaperPath) && cachedWallpaperLuminance >= 0.0) {
            return cachedWallpaperLuminance;
        }
        double lum = computeLuminanceFromFile(path);
        cachedWallpaperPath = path;
        cachedWallpaperLuminance = lum;
        return lum;
    }

    private static double computeLuminanceFromFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile()) return -1.0;
            Image img = new Image(f.toURI().toString(), 64, 64, true, true, false);
            if (img.isError()) return -1.0;
            return UiKit.computeImageLuminance(img);
        } catch (Throwable ignored) {
            return -1.0;
        }
    }

    private static void notifyListeners() {
        Runnable run = () -> {
            for (WeakReference<Scene> ref : REGISTERED_SCENES) {
                Scene sc = ref.get();
                if (sc != null && sc.getRoot() != null) {
                    applyClasses(sc.getRoot());
                }
            }
            REGISTERED_SCENES.removeIf(ref -> ref.get() == null);
            for (Runnable l : LISTENERS) {
                try {
                    l.run();
                } catch (Throwable ignored) {
                }
            }
        };
        if (Platform.isFxApplicationThread()) {
            run.run();
        } else {
            Platform.runLater(run);
        }
    }

    private static void notifyScaleListeners(double scale) {
        Runnable run = () -> {
            for (WeakReference<Scene> ref : REGISTERED_SCENES) {
                Scene sc = ref.get();
                if (sc != null && sc.getRoot() != null) {
                    applyFontSize(sc.getRoot(), scale);
                }
            }
            REGISTERED_SCENES.removeIf(ref -> ref.get() == null);
            for (Runnable l : SCALE_LISTENERS) {
                try {
                    l.run();
                } catch (Throwable ignored) {
                }
            }
        };
        if (Platform.isFxApplicationThread()) {
            run.run();
        } else {
            Platform.runLater(run);
        }
    }
}
