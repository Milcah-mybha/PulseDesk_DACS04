package com.pulsedesk.client.ui;

import javafx.animation.PauseTransition;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.Circle;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.util.Duration;

import java.util.WeakHashMap;

/**
 * Thư viện thành phần UI/UX Pro Max cho giao diện PulseDesk kiểu Zalo kính mờ ánh sáng:
 * - Nền ambient gradient kèm light orbs mờ (GaussianBlur) tạo hiệu ứng kính mờ chiều sâu.
 * - Bộ icon vector SVGPath sắc nét ở mọi DPI (không phụ thuộc emoji hệ thống).
 * - Avatar tròn gradient kèm chấm trạng thái trực tuyến.
 */
public final class UiKit {

    // Clean 24x24 vector SVG paths
    public static final String ICON_CHAT = "M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm0 14H5.2L4 17.2V4h16v12z";
    public static final String ICON_AI_SPARKLE = "M12 2l2.2 6.3L20.5 10l-6.3 2.2L12 18.5l-2.2-6.3L3.5 10l6.3-1.7L12 2zm6.5 12l1.1 3 3 1.1-3 1.1-1.1 3-1.1-3-3-1.1 3-1.1 1.1-3z";
    public static final String ICON_KNOWLEDGE = "M18 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zM6 4h5v8l-2.5-1.5L6 12V4zm0 16v-5.5l2.5-1.5 2.5 1.5V4h7v16H6z";
    public static final String ICON_POLICY = "M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm0 2.2l7 3.1V11c0 4.5-3 8.7-7 9.9-4-1.2-7-5.4-7-9.9V6.3l7-3.1zm-1 11.4l5.3-5.3-1.4-1.4L11 11.8 9.1 9.9l-1.4 1.4L11 14.6z";
    public static final String ICON_SETTINGS = "M19.14 12.94c.04-.31.06-.63.06-.94s-.02-.63-.06-.94l2.03-1.58a.5.5 0 0 0 .12-.64l-1.92-3.32a.5.5 0 0 0-.6-.22l-2.39.96a7.02 7.02 0 0 0-1.63-.94l-.36-2.54a.5.5 0 0 0-.49-.42h-3.84a.5.5 0 0 0-.49.42l-.36 2.54c-.58.23-1.13.54-1.63.94l-2.39-.96a.5.5 0 0 0-.6.22L2.71 8.84a.5.5 0 0 0 .12.64l2.03 1.58c-.04.31-.06.63-.06.94s.02.63.06.94l-2.03 1.58a.5.5 0 0 0-.12.64l1.92 3.32c.13.22.39.3.6.22l2.39-.96c.5.4 1.05.71 1.63.94l.36 2.54c.04.24.25.42.49.42h3.84c.24 0 .45-.18.49-.42l.36-2.54c.58-.23 1.13-.54 1.63-.94l2.39.96c.22.08.47 0 .6-.22l1.92-3.32a.5.5 0 0 0-.12-.64l-2.03-1.58zM12 15.5a3.5 3.5 0 1 1 0-7 3.5 3.5 0 0 1 0 7z";
    public static final String ICON_LOGOUT = "M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5-5-5zM4 5h8V3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h8v-2H4V5z";
    public static final String ICON_SEARCH = "M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 5 1.49-1.49-5-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z";
    public static final String ICON_GROUP_ADD = "M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z";
    public static final String ICON_GROUP_JOIN = "M11 7L9.6 8.4l2.6 2.6H2v2h10.2l-2.6 2.6L11 17l5-5-5-5zm9 12h-8v2h8c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2h-8v2h8v14z";
    public static final String ICON_ATTACH = "M16.5 6v11.5c0 2.21-1.79 4-4 4s-4-1.79-4-4V5a2.5 2.5 0 0 1 5 0v10.5c0 .55-.45 1-1 1s-1-.45-1-1V6H10v9.5a2.5 2.5 0 0 0 5 0V5c0-2.21-1.79-4-4-4S7 2.79 7 5v12.5c0 3.04 2.46 5.5 5.5 5.5s5.5-2.46 5.5-5.5V6h-1.5z";
    public static final String ICON_SEND = "M2.01 21L23 12 2.01 3 2 10l15 2-15 2z";
    public static final String ICON_MORE_DOTS = "M6 10c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm12 0c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm-6 0c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z";
    public static final String ICON_INVOICE = "M14 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z";
    public static final String ICON_CHECK_SHIELD = "M12 2L4 5v6.09c0 5.05 3.41 9.76 8 10.91 4.59-1.15 8-5.86 8-10.91V5l-8-3zm-1.06 13.54L7.4 12l1.41-1.41 2.12 2.12 4.24-4.24 1.41 1.41-5.64 5.66z";
    public static final String ICON_CLOSE = "M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z";
    public static final String ICON_REFRESH = "M17.65 6.35A7.96 7.96 0 0 0 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z";
    public static final String ICON_GROUP_USERS = "M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z";
    public static final String ICON_COPY = "M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z";
    public static final String ICON_FILE = "M14 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V8l-6-6zm4 18H6V4h7v5h5v11z";
    public static final String ICON_USER_PLUS = "M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z";
    public static final String ICON_BELL = "M12 22c1.1 0 2-.9 2-2h-4c0 1.1.9 2 2 2zm6-6v-5c0-3.07-1.63-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.64 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z";
    public static final String ICON_BELL_OFF = "M20 18.69L7.84 6.14 5.27 3.49 4 4.76l2.8 2.8v.01c-.52.99-.8 2.16-.8 3.42v5l-2 2v1h13.73l2 2L21 19.72l-1-1.03zM12 22c1.11 0 2-.89 2-2h-4c0 1.11.89 2 2 2zm6-7.32V11c0-3.08-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68c-.15.03-.29.08-.42.12-.1.03-.2.07-.3.11h-.01c-.01 0-.01 0-.02.01-.23.09-.46.2-.68.31 0 0-.01 0-.01.01L18 14.68z";
    public static final String ICON_PIN = "M16 12V4h1V2H7v2h1v8l-2 2v2h5.2v6h1.6v-6H18v-2l-2-2z";
    public static final String ICON_EDIT = "M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a1 1 0 0 0 0-1.41l-2.34-2.34a1 1 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z";
    public static final String ICON_TRASH = "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z";
    public static final String ICON_WARNING = "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z";
    public static final String ICON_DOWNLOAD = "M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z";
    public static final String ICON_REPLY = "M10 9V5l-7 7 7 7v-4.1c5 0 8.5 1.6 11 5.1-1-5-4-10-11-11z";
    public static final String ICON_FORWARD = "M14 9V5l7 7-7 7v-4.1c-5 0-8.5 1.6-11 5.1 1-5 4-10 11-11z";
    public static final String ICON_UNDO = "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z";
    public static final String ICON_SHIELD_ADMIN = "M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm0 10.99h7c-.53 4.12-3.28 7.79-7 8.94V12H5V6.3l7-3.11v8.8z";
    public static final String ICON_LOCK = "M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zM9 6c0-1.66 1.34-3 3-3s3 1.34 3 3v2H9V6zm9 14H6V10h12v10zm-6-3c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2z";
    public static final String ICON_BAN = "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zM4 12c0-4.42 3.58-8 8-8 1.85 0 3.55.63 4.9 1.69L5.69 16.9C4.63 15.55 4 13.85 4 12zm8 8c-1.85 0-3.55-.63-4.9-1.69L18.31 7.1C19.37 8.45 20 10.15 20 12c0 4.42-3.58 8-8 8z";

    private static final String[][] AVATAR_PALETTES = {
            {"#0068FF", "#3B82F6"},
            {"#0EA5E9", "#06B6D4"},
            {"#6366F1", "#818CF8"},
            {"#059669", "#10B981"},
            {"#D97706", "#F59E0B"},
            {"#DB2777", "#EC4899"}
    };

    private static final String TIP_TEXT_KEY = "pulsedesk.tipText";
    private static final String TIP_BOUND_KEY = "pulsedesk.tipBound";
    private static final String TIP_OVERLAY_KEY = "pulsedesk.tipOverlay";
    private static final WeakHashMap<Scene, TooltipOverlay> SCENE_TOOLTIPS = new WeakHashMap<>();

    private static final class TooltipOverlay {
        final Pane layer = new Pane();
        final Label label = new Label();
        final PauseTransition delay = new PauseTransition(Duration.millis(220));
        Node activeTarget;

        TooltipOverlay() {
            layer.setMouseTransparent(true);
            layer.setPickOnBounds(false);
            layer.setManaged(true);

            label.getStyleClass().add("in-scene-tooltip");
            label.setMouseTransparent(true);
            label.setWrapText(true);
            label.setMaxWidth(260);
            label.setVisible(false);
            label.setManaged(false);
            layer.getChildren().add(label);
        }

        void hide() {
            delay.stop();
            activeTarget = null;
            label.setVisible(false);
        }

        void scheduleShow(Node target) {
            delay.stop();
            activeTarget = target;
            label.setVisible(false);
            delay.setOnFinished(ev -> {
                if (activeTarget != target || !target.isHover()) return;
                Scene sc = target.getScene();
                if (sc == null) return;
                Object raw = target.getProperties().get(TIP_TEXT_KEY);
                String text = raw == null ? "" : String.valueOf(raw).trim();
                if (text.isEmpty()) return;

                label.setText(text);
                label.applyCss();
                label.autosize();
                double tipW = label.prefWidth(-1);
                if (tipW > 260) tipW = 260;
                double tipH = label.prefHeight(tipW);
                label.resize(tipW, tipH);

                Bounds b = target.localToScene(target.getBoundsInLocal());
                if (b == null) return;
                double sceneW = sc.getWidth();
                double sceneH = sc.getHeight();
                double x;
                double y;
                if (b.getMinX() < 90) {
                    // Cột icon Zalo bên trái -> hiện tooltip bên phải nút
                    x = b.getMaxX() + 10;
                    y = b.getMinY() + (b.getHeight() - tipH) / 2.0;
                } else {
                    x = b.getMinX() + (b.getWidth() - tipW) / 2.0;
                    y = b.getMaxY() + 8;
                    if (y + tipH > sceneH - 8) {
                        y = b.getMinY() - tipH - 8;
                    }
                }
                x = Math.max(8, Math.min(x, Math.max(8, sceneW - tipW - 8)));
                y = Math.max(8, Math.min(y, Math.max(8, sceneH - tipH - 8)));

                label.relocate(Math.round(x), Math.round(y));
                label.toFront();
                label.setVisible(true);
            });
            delay.playFromStart();
        }
    }

    private static TooltipOverlay getOrCreateOverlay(Scene scene) {
        if (scene == null) return null;
        Parent root = scene.getRoot();
        if (root instanceof StackPane sp) {
            Object existing = sp.getProperties().get(TIP_OVERLAY_KEY);
            if (existing instanceof TooltipOverlay ov) {
                return ov;
            }
            TooltipOverlay ov = new TooltipOverlay();
            sp.getProperties().put(TIP_OVERLAY_KEY, ov);
            sp.getChildren().add(ov.layer);
            ov.layer.toFront();
            SCENE_TOOLTIPS.put(scene, ov);
            return ov;
        }
        return SCENE_TOOLTIPS.get(scene);
    }

    private UiKit() {}

    /**
     * Bọc nội dung trong nền gradient sáng dịu kèm 3 luồng sáng mờ (ambient light orbs)
     * để xuyên qua các khối kính mờ phía trên và lớp tooltip nội bộ (không tạo PopupWindow).
     */
    public static StackPane wrapAmbientBackdrop(Node content) {
        StackPane root = new StackPane();
        root.getStyleClass().add("ambient-backdrop");

        Pane orbLayer = createOrbLayer(root);
        TooltipOverlay overlay = new TooltipOverlay();
        root.getProperties().put(TIP_OVERLAY_KEY, overlay);
        root.getChildren().addAll(orbLayer, content, overlay.layer);
        return root;
    }

    public static Pane createOrbLayer(Pane parentToBind) {
        Pane orbs = new Pane();
        orbs.setMouseTransparent(true);
        orbs.setPickOnBounds(false);

        Circle blueOrb = makeOrb(260, Color.web("#3B82F6", 0.22));
        Circle cyanOrb = makeOrb(230, Color.web("#38BDF8", 0.20));
        Circle indigoOrb = makeOrb(200, Color.web("#818CF8", 0.16));

        blueOrb.centerXProperty().bind(parentToBind.widthProperty().multiply(0.14));
        blueOrb.centerYProperty().bind(parentToBind.heightProperty().multiply(0.18));

        cyanOrb.centerXProperty().bind(parentToBind.widthProperty().multiply(0.86));
        cyanOrb.centerYProperty().bind(parentToBind.heightProperty().multiply(0.22));

        indigoOrb.centerXProperty().bind(parentToBind.widthProperty().multiply(0.68));
        indigoOrb.centerYProperty().bind(parentToBind.heightProperty().multiply(0.88));

        orbs.getChildren().addAll(blueOrb, cyanOrb, indigoOrb);
        return orbs;
    }

    private static Circle makeOrb(double radius, Color color) {
        Circle c = new Circle(radius, color);
        c.setEffect(new GaussianBlur(95));
        c.setMouseTransparent(true);
        return c;
    }

    public static SVGPath icon(String pathData, double size, String fillHex) {
        SVGPath svg = new SVGPath();
        svg.setContent(pathData);
        svg.setFill(Color.web(fillHex));
        svg.setStrokeLineCap(StrokeLineCap.ROUND);
        svg.setStrokeLineJoin(StrokeLineJoin.ROUND);
        double scale = size / 24.0;
        svg.setScaleX(scale);
        svg.setScaleY(scale);
        svg.setMouseTransparent(true);
        return svg;
    }

    public static StackPane iconBox(String pathData, double size, String fillHex) {
        SVGPath svg = icon(pathData, size, fillHex);
        StackPane box = new StackPane(svg);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        box.setMouseTransparent(true);
        return box;
    }

    public static void installTooltip(Node node, String text) {
        if (node == null) return;
        if (node instanceof Control c) {
            // Tắt hẳn Tooltip PopupWindow gốc của JavaFX để tránh nháy/mất click trên Wayland
            c.setTooltip(null);
        }
        if (text == null || text.isBlank()) {
            node.getProperties().remove(TIP_TEXT_KEY);
            return;
        }
        node.getProperties().put(TIP_TEXT_KEY, text);
        if (Boolean.TRUE.equals(node.getProperties().get(TIP_BOUND_KEY))) {
            return;
        }
        node.getProperties().put(TIP_BOUND_KEY, Boolean.TRUE);
        node.addEventHandler(MouseEvent.MOUSE_ENTERED, e -> {
            TooltipOverlay ov = getOrCreateOverlay(node.getScene());
            if (ov != null) ov.scheduleShow(node);
        });
        node.addEventHandler(MouseEvent.MOUSE_EXITED, e -> {
            TooltipOverlay ov = getOrCreateOverlay(node.getScene());
            if (ov != null && ov.activeTarget == node) ov.hide();
        });
        node.addEventHandler(MouseEvent.MOUSE_PRESSED, e -> {
            TooltipOverlay ov = getOrCreateOverlay(node.getScene());
            if (ov != null) ov.hide();
        });
        node.addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            TooltipOverlay ov = getOrCreateOverlay(node.getScene());
            if (ov != null) ov.hide();
        });
    }

    public static StackPane createGroupAvatar(String name, double size) {
        StackPane wrap = new StackPane();
        wrap.setMinSize(size, size);
        wrap.setPrefSize(size, size);
        wrap.setMaxSize(size, size);

        Circle bg = new Circle(size / 2.0);
        bg.setFill(new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#4F46E5")),
                new Stop(1, Color.web("#0EA5E9"))));
        bg.setStroke(Color.rgb(255, 255, 255, 0.88));
        bg.setStrokeWidth(Math.max(1.2, size * 0.04));

        wrap.getChildren().addAll(bg, iconBox(ICON_GROUP_USERS, size * 0.56, "#FFFFFF"));
        return wrap;
    }

    /**
     * Avatar tròn kiểu Zalo với gradient theo tên và chấm trực tuyến xanh ngọc (tùy chọn).
     */
    public static StackPane createAvatar(String name, double size, boolean showOnlineDot) {
        return createAvatar(name, size, showOnlineDot, false);
    }

    public static StackPane createAvatar(String name, double size, boolean showOnlineDot, boolean isAi) {
        StackPane wrap = new StackPane();
        wrap.setMinSize(size, size);
        wrap.setPrefSize(size, size);
        wrap.setMaxSize(size, size);

        Circle bg = new Circle(size / 2.0);
        if (isAi) {
            bg.setFill(new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.web("#0068FF")),
                    new Stop(1, Color.web("#06B6D4"))));
        } else {
            int idx = Math.abs((name == null ? "" : name).hashCode()) % AVATAR_PALETTES.length;
            bg.setFill(new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.web(AVATAR_PALETTES[idx][0])),
                    new Stop(1, Color.web(AVATAR_PALETTES[idx][1]))));
        }
        bg.setStroke(Color.rgb(255, 255, 255, 0.85));
        bg.setStrokeWidth(Math.max(1.2, size * 0.04));

        if (isAi) {
            wrap.getChildren().addAll(bg, iconBox(ICON_AI_SPARKLE, size * 0.54, "#FFFFFF"));
        } else {
            Label initials = new Label(extractInitials(name));
            initials.setStyle("-fx-text-fill: #FFFFFF; -fx-font-weight: bold; -fx-font-size: " + Math.round(size * 0.36) + "px;");
            wrap.getChildren().addAll(bg, initials);
        }

        if (showOnlineDot) {
            double dotR = Math.max(4.0, size * 0.14);
            Circle dot = new Circle(dotR, Color.web("#10B981"));
            dot.setStroke(Color.WHITE);
            dot.setStrokeWidth(1.8);
            StackPane.setAlignment(dot, Pos.BOTTOM_RIGHT);
            wrap.getChildren().add(dot);
        }
        return wrap;
    }

    public static String extractInitials(String name) {
        if (name == null || name.isBlank()) return "P";
        String cleaned = name.replaceAll("\\([^)]*\\)", "").trim();
        if (cleaned.isEmpty()) cleaned = name.trim();
        String[] parts = cleaned.split("\\s+");
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        }
        String first = parts[0].substring(0, 1);
        String last = parts[parts.length - 1].substring(0, 1);
        return (first + last).toUpperCase();
    }
}
