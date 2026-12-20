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
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Quản lý trạng thái Theme Liquid Glass, ảnh nền tùy ý (tự đo luminance thích nghi)
 * và chế độ Accessibility giảm độ trong suốt, lưu bền vững trong LocalClientConfig.
 */
public final class GlassThemeManager {

    public static final String KEY_THEME = "appearance.theme";
    public static final String KEY_WALLPAPER = "appearance.customWallpaper";
    public static final String KEY_REDUCE_TRANSPARENCY = "appearance.reduceTransparency";

    public record ThemeState(
            GlassTheme theme,
            String customWallpaperPath,
            boolean effectiveDark,
            double wallpaperLuminance,
            boolean reduceTransparency
    ) {}

    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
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
        }
    }

    public static void addListener(Runnable listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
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
}
