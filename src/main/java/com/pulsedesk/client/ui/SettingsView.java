package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.EndpointSource;
import com.pulsedesk.client.model.HealthStatusDto;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.LocalClientConfig;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseRmiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import com.pulsedesk.client.service.ServerBootstrapManager;
import com.pulsedesk.client.service.ServerEndpointConfig;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Màn hình Cài đặt & Tùy chọn hệ thống toàn diện theo mô hình 4 tab:
 * 1. Tài khoản & Bảo mật (Hồ sơ, sửa tên/@username, đổi mật khẩu, ca trực CSKH, tiện ích KH, đăng xuất).
 * 2. Giao diện & Tin nhắn (Enter gửi, AI Copilot tự động, âm báo, cỡ chữ + xem trước, thư mục tải xuống, ghim/im lặng).
 * 3. Kết nối & Máy chủ (4 thẻ sức khỏe thời gian thực, form validation, LAN discovery, khôi phục mặc định).
 * 4. Quản trị hệ thống (chỉ Admin: nhúng trực tiếp AdminDashboardView).
 */
public class SettingsView extends BorderPane {

    private final Stage ownerStage;
    private UserSession session;
    private final PulseApiClient apiClient;
    private final PulseTcpClient tcpClient;
    private final Consumer<UserSession> onSessionUpdated;
    private final Runnable onPreferencesChanged;
    private final Consumer<String> onOpenConversation;
    private final Runnable onOpenPolicies;
    private final Runnable onLogout;

    // Tab 1: Account & Security
    private final StackPane profileAvatarSlot = new StackPane();
    private final Label profileNameLbl = new Label("");
    private final Label profileHandleLbl = new Label("");
    private final Label profileEmailLbl = new Label("");
    private final Label profileStaffIdLbl = new Label("");
    private final Label profileRoleChip = new Label("");

    private final TextField editNameField = new TextField();
    private final TextField editUsernameField = new TextField();
    private final Label profileFeedback = new Label("");

    private final PasswordField currentPwdField = new PasswordField();
    private final PasswordField newPwdField = new PasswordField();
    private final PasswordField confirmPwdField = new PasswordField();
    private final Label pwdFeedback = new Label("");

    private final ComboBox<String> shiftCodeBox = new ComboBox<>();
    private final Button shiftOnBtn = new Button("Đang trực");
    private final Button shiftBreakBtn = new Button("Giải lao");
    private final Button shiftOffBtn = new Button("Nghỉ ca");
    private final Label shiftPill = new Label("");
    private final Label shiftFeedback = new Label("");

    // Tab 2: Appearance & Messaging
    private final GridPane themeSwatchGrid = new GridPane();
    private final Label wallpaperStatusLabel = new Label("");
    private final CheckBox reduceTransparencyCb = new CheckBox("Giảm độ trong suốt (tăng độ tương phản, dễ đọc & nhẹ máy)");
    private final Slider uiScaleSlider = new Slider(GlassThemeManager.MIN_UI_SCALE, GlassThemeManager.MAX_UI_SCALE, GlassThemeManager.DEFAULT_UI_SCALE);
    private final Label uiScaleValueLabel = new Label("100%");
    private boolean syncingScaleUi = false;
    private final Label downloadDirLabel = new Label("");
    private final Label pinnedMutedSummary = new Label("");
    private final Label previewBubbleText = new Label("Dạ em đã tiếp nhận thông tin và đang kiểm tra ngay ạ!");
    private final Runnable themeListener = () -> Platform.runLater(this::refreshThemeControls);
    private final Runnable scaleListener = () -> Platform.runLater(this::syncScaleControls);

    // Tab 3: Connection & Server
    private final TextField hostField = new TextField();
    private final TextField httpPortField = new TextField();
    private final TextField tcpPortField = new TextField();
    private final TextField udpPortField = new TextField();
    private final TextField filePortField = new TextField();
    private final TextField rmiPortField = new TextField();
    private final Label endpointSummaryLabel = new Label("");
    private final Label feedbackLabel = new Label("");

    private final Label serverCardVal = new Label("—");
    private final Label tcpCardVal = new Label("—");
    private final Label sqliteCardVal = new Label("—");
    private final Label mlCardVal = new Label("—");
    private final Label rmiCardVal = new Label("—");

    // Tab 4: Admin
    private AdminDashboardView adminDashboardView;

    // Realtime listeners
    private final Consumer<HealthStatusDto> healthListener;
    private final PulseTcpClient.TcpListener tcpListener;

    public SettingsView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Consumer<UserSession> onSessionUpdated,
            Runnable onPreferencesChanged,
            Consumer<String> onOpenConversation,
            Runnable onOpenPolicies,
            Runnable onLogout
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.tcpClient = tcpClient;
        this.onSessionUpdated = onSessionUpdated != null ? onSessionUpdated : s -> {};
        this.onPreferencesChanged = onPreferencesChanged != null ? onPreferencesChanged : () -> {};
        this.onOpenConversation = onOpenConversation != null ? onOpenConversation : id -> {};
        this.onOpenPolicies = onOpenPolicies != null ? onOpenPolicies : () -> {};
        this.onLogout = onLogout != null ? onLogout : () -> {};

        setStyle("-fx-background-color: transparent;");

        setTop(buildHeader());

        TabPane tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getTabs().addAll(
                wrapTab("Tài khoản & Bảo mật", buildAccountTab()),
                wrapTab("Giao diện & Tin nhắn", buildPreferencesTab()),
                wrapTab("Kết nối & Máy chủ", buildConnectionTab())
        );

        if (session.isAdmin()) {
            adminDashboardView = new AdminDashboardView(
                    ownerStage,
                    session,
                    apiClient,
                    this.onOpenConversation,
                    null
            );
            Tab adminTab = new Tab("Quản trị hệ thống", adminDashboardView);
            tabs.getTabs().add(adminTab);
        }

        tabs.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (n != null && n.getContent() != null) UiKit.animateViewEnter(n.getContent());
        });
        setCenter(tabs);

        this.healthListener = res -> Platform.runLater(() -> updateHealthCards(res));
        ServerBootstrapManager.getInstance().addListener(healthListener);

        this.tcpListener = new PulseTcpClient.TcpListener() {
            @Override
            public void onConnectionChanged(boolean connected) {
                Platform.runLater(() -> updateHealthCards(ServerBootstrapManager.getInstance().getCurrentStatus()));
            }
        };
        tcpClient.addListener(tcpListener);
        GlassThemeManager.addListener(themeListener);
        GlassThemeManager.addScaleListener(scaleListener);

        refreshProfileDisplay();
        refreshPinnedMutedSummary();
        refreshDownloadDirLabel();
        fillFields();
        updateHealthCards(ServerBootstrapManager.getInstance().getCurrentStatus());
        ServerBootstrapManager.getInstance().checkHealthNow(res -> Platform.runLater(() -> updateHealthCards(res)));
    }

    public void onShown() {
        refreshProfileDisplay();
        refreshPinnedMutedSummary();
        refreshDownloadDirLabel();
        fillFields();
        updateHealthCards(ServerBootstrapManager.getInstance().getCurrentStatus());
        ServerBootstrapManager.getInstance().checkHealthNow(res -> Platform.runLater(() -> updateHealthCards(res)));
        if (adminDashboardView != null) {
            adminDashboardView.reloadAll();
        }
    }

    public void dispose() {
        ServerBootstrapManager.getInstance().removeListener(healthListener);
        tcpClient.removeListener(tcpListener);
        GlassThemeManager.removeListener(themeListener);
        GlassThemeManager.removeScaleListener(scaleListener);
        if (adminDashboardView != null) {
            adminDashboardView.dispose();
        }
    }

    public void onRealtimeShiftOrLockChanged() {
        if (adminDashboardView != null) {
            adminDashboardView.onRealtimeShiftOrLockChanged();
        }
    }

    private HBox buildHeader() {
        HBox header = new HBox(10);
        header.getStyleClass().add("glass-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(14, 18, 12, 18));

        VBox titles = new VBox(2);
        Label title = new Label("Cài đặt & Tùy chọn hệ thống");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Quản lý hồ sơ cá nhân, bảo mật, giao diện nhắn tin và kết nối máy chủ PulseDesk.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);
        header.getChildren().add(titles);
        return header;
    }

    private Tab wrapTab(String title, VBox content) {
        content.setPadding(new Insets(16, 18, 20, 18));
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        return new Tab(title, sp);
    }

    // ================= TAB 1: ACCOUNT & SECURITY =================

    private VBox buildAccountTab() {
        VBox root = new VBox(14);

        // Profile summary card
        VBox profileCard = new VBox(10);
        profileCard.getStyleClass().add("card");
        profileCard.setPadding(new Insets(16));

        HBox topRow = new HBox(14);
        topRow.setAlignment(Pos.CENTER_LEFT);

        VBox metaCol = new VBox(3);
        profileNameLbl.setStyle("-fx-font-size: 1.231em; -fx-font-weight: bold;");
        profileNameLbl.getStyleClass().add("lg-text-primary");
        HBox handleRow = new HBox(8);
        handleRow.setAlignment(Pos.CENTER_LEFT);
        profileHandleLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");
        profileHandleLbl.getStyleClass().add("lg-text-accent");
        Button copyHandleBtn = new Button("Sao chép @username");
        copyHandleBtn.getStyleClass().add("btn-ghost");
        copyHandleBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 3 9;");
        copyHandleBtn.setOnAction(e -> {
            String handle = session.displayHandle();
            if (!handle.isEmpty()) {
                ClipboardContent cc = new ClipboardContent();
                cc.putString(handle);
                Clipboard.getSystemClipboard().setContent(cc);
                copyHandleBtn.setText("Đã sao chép");
            }
        });
        handleRow.getChildren().addAll(profileHandleLbl, copyHandleBtn);
        profileEmailLbl.getStyleClass().add("muted");
        profileStaffIdLbl.getStyleClass().add("caption");
        metaCol.getChildren().addAll(profileNameLbl, handleRow, profileEmailLbl, profileStaffIdLbl);
        HBox.setHgrow(metaCol, Priority.ALWAYS);

        topRow.getChildren().addAll(profileAvatarSlot, metaCol, profileRoleChip);
        profileCard.getChildren().add(topRow);
        root.getChildren().add(profileCard);

        // Edit profile card
        VBox editCard = new VBox(10);
        editCard.getStyleClass().add("card");
        editCard.setPadding(new Insets(16));
        Label editTitle = new Label("Chỉnh sửa hồ sơ");
        editTitle.getStyleClass().add("title-md");

        editNameField.setPromptText("Nhập họ và tên hiển thị");
        VietnameseTelexIme.install(editNameField);
        editUsernameField.setPromptText("VD: nguyen_an (chữ, số, ., _, -)");

        GridPane editGrid = new GridPane();
        editGrid.setHgap(12);
        editGrid.setVgap(8);
        editGrid.add(fieldLbl("Họ và tên:"), 0, 0);
        editGrid.add(editNameField, 1, 0);
        editGrid.add(fieldLbl("Username (@handle):"), 0, 1);
        editGrid.add(editUsernameField, 1, 1);
        ColumnConstraints c0 = new ColumnConstraints(150);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        editGrid.getColumnConstraints().addAll(c0, c1);

        Button saveProfileBtn = new Button("Lưu thay đổi hồ sơ");
        saveProfileBtn.getStyleClass().add("btn-primary");
        saveProfileBtn.setOnAction(e -> handleSaveProfile(saveProfileBtn));

        profileFeedback.setWrapText(true);
        profileFeedback.getStyleClass().add("caption");
        editCard.getChildren().addAll(editTitle, editGrid, new HBox(10, saveProfileBtn), profileFeedback);
        root.getChildren().add(editCard);

        // Change password card
        VBox pwdCard = new VBox(10);
        pwdCard.getStyleClass().add("card");
        pwdCard.setPadding(new Insets(16));
        Label pwdTitle = new Label("Đổi mật khẩu");
        pwdTitle.getStyleClass().add("title-md");

        currentPwdField.setPromptText("Nhập mật khẩu hiện tại");
        newPwdField.setPromptText("Tối thiểu 4 ký tự");
        confirmPwdField.setPromptText("Nhập lại mật khẩu mới");

        GridPane pwdGrid = new GridPane();
        pwdGrid.setHgap(12);
        pwdGrid.setVgap(8);
        pwdGrid.add(fieldLbl("Mật khẩu hiện tại:"), 0, 0);
        pwdGrid.add(currentPwdField, 1, 0);
        pwdGrid.add(fieldLbl("Mật khẩu mới:"), 0, 1);
        pwdGrid.add(newPwdField, 1, 1);
        pwdGrid.add(fieldLbl("Xác nhận mật khẩu mới:"), 0, 2);
        pwdGrid.add(confirmPwdField, 1, 2);
        ColumnConstraints pwdC0 = new ColumnConstraints(150);
        ColumnConstraints pwdC1 = new ColumnConstraints();
        pwdC1.setHgrow(Priority.ALWAYS);
        pwdGrid.getColumnConstraints().addAll(pwdC0, pwdC1);

        Button savePwdBtn = new Button("Cập nhật mật khẩu");
        savePwdBtn.getStyleClass().add("btn-secondary");
        savePwdBtn.setOnAction(e -> handleChangePassword(savePwdBtn));

        pwdFeedback.setWrapText(true);
        pwdFeedback.getStyleClass().add("caption");
        pwdCard.getChildren().addAll(pwdTitle, pwdGrid, new HBox(10, savePwdBtn), pwdFeedback);
        root.getChildren().add(pwdCard);

        // Shift status card (Staff / Admin)
        if (session.isStaffOrAdmin()) {
            VBox shiftCard = new VBox(10);
            shiftCard.getStyleClass().add("card");
            shiftCard.setPadding(new Insets(16));

            HBox sHead = new HBox(10);
            sHead.setAlignment(Pos.CENTER_LEFT);
            Label sTitle = new Label("Trạng thái ca trực CSKH");
            sTitle.getStyleClass().add("title-md");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            sHead.getChildren().addAll(sTitle, sp, shiftPill);

            shiftCodeBox.getItems().setAll("Ca Sáng", "Ca Chiều", "Ca Tối");
            shiftCodeBox.setValue(shiftLabelFromCode(session.shiftCode()));

            HBox segBar = new HBox(6, shiftOnBtn, shiftBreakBtn, shiftOffBtn);
            segBar.getStyleClass().add("seg-group");
            for (Button b : List.of(shiftOnBtn, shiftBreakBtn, shiftOffBtn)) {
                b.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(b, Priority.ALWAYS);
            }
            shiftOnBtn.setOnAction(e -> updateShift("ON_DUTY"));
            shiftBreakBtn.setOnAction(e -> updateShift("BREAK"));
            shiftOffBtn.setOnAction(e -> updateShift("OFF_DUTY"));
            syncShiftUi();

            HBox shiftRow = new HBox(12, fieldLbl("Ca làm việc:"), shiftCodeBox, segBar);
            shiftRow.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(segBar, Priority.ALWAYS);

            shiftFeedback.setWrapText(true);
            shiftFeedback.getStyleClass().add("caption");
            shiftCard.getChildren().addAll(sHead, shiftRow, shiftFeedback);
            root.getChildren().add(shiftCard);
        }

        // Customer shortcuts card
        if (session.isCustomer()) {
            VBox custCard = new VBox(10);
            custCard.getStyleClass().add("card");
            custCard.setPadding(new Insets(16));
            Label cTitle = new Label("Tiện ích khách hàng");
            cTitle.getStyleClass().add("title-md");
            Label cSub = new Label("Tra cứu chính sách, quy định & hướng dẫn sử dụng hệ thống.");
            cSub.getStyleClass().add("muted");
            Button policyBtn = new Button("Chính sách & Hướng dẫn");
            policyBtn.getStyleClass().add("btn-secondary");
            policyBtn.setOnAction(e -> onOpenPolicies.run());
            custCard.getChildren().addAll(cTitle, cSub, new HBox(10, policyBtn));
            root.getChildren().add(custCard);
        }

        // Session / Logout card
        VBox sessCard = new VBox(8);
        sessCard.getStyleClass().add("card");
        sessCard.setPadding(new Insets(16));
        Label sessTitle = new Label("Phiên làm việc");
        sessTitle.getStyleClass().add("title-md");
        Label cfgPath = new Label("Tệp cấu hình cục bộ: " + ServerEndpointConfig.getLocalConfig().getFile().getAbsolutePath());
        cfgPath.getStyleClass().add("muted");
        cfgPath.setWrapText(true);
        Button logoutBtn = new Button("Đăng xuất");
        logoutBtn.getStyleClass().add("btn-danger-soft");
        logoutBtn.setOnAction(e -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            confirm.initOwner(ownerStage);
            confirm.setTitle("Xác nhận đăng xuất");
            confirm.setHeaderText("Đăng xuất khỏi tài khoản " + session.bestDisplayName() + "?");
            confirm.setContentText("Phiên làm việc hiện tại trên thiết bị này sẽ được đóng lại.");
            confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> onLogout.run());
        });
        sessCard.getChildren().addAll(sessTitle, cfgPath, logoutBtn);
        root.getChildren().add(sessCard);

        return root;
    }

    private void refreshThemeControls() {
        GlassThemeManager.ThemeState st = GlassThemeManager.getState();
        themeSwatchGrid.getChildren().clear();
        GlassTheme[] all = GlassTheme.values();
        for (int i = 0; i < all.length; i++) {
            GlassTheme t = all[i];
            boolean active = st.customWallpaperPath().isEmpty() && t == st.theme();
            VBox card = new VBox(6);
            card.getStyleClass().add("theme-swatch-card");
            if (active) card.getStyleClass().add("theme-swatch-card-active");
            card.setPrefWidth(210);

            StackPane preview = new StackPane();
            preview.setPrefHeight(54);
            preview.setMinHeight(54);
            preview.setStyle("-fx-background-color: " + t.swatchGradientCss()
                    + "; -fx-background-radius: 10; -fx-border-color: rgba(255,255,255,0.45); -fx-border-radius: 10; -fx-border-width: 1;");
            HBox mini = new HBox(5);
            mini.setAlignment(Pos.CENTER);
            mini.setMaxSize(112, 22);
            mini.setStyle("-fx-background-color: " + (t.isDark() ? "rgba(18,23,38,0.62)" : "rgba(255,255,255,0.74)")
                    + "; -fx-background-radius: 999; -fx-border-color: rgba(255,255,255,0.72); -fx-border-radius: 999; -fx-border-width: 0.9;");
            Circle dot = new Circle(5, Color.web(t.accentHex()));
            Region bar = new Region();
            bar.setPrefSize(56, 5);
            bar.setMaxSize(56, 5);
            bar.setStyle("-fx-background-color: " + (t.isDark() ? "rgba(255,255,255,0.58)" : "rgba(15,23,42,0.36)") + "; -fx-background-radius: 999;");
            mini.getChildren().addAll(dot, bar);
            preview.getChildren().add(mini);
            if (active) {
                StackPane check = UiKit.iconBox(UiKit.ICON_CHECK, 12, "#FFFFFF");
                check.setStyle("-fx-background-color: " + t.accentHex() + "; -fx-background-radius: 999; -fx-padding: 3;");
                StackPane.setAlignment(check, Pos.TOP_RIGHT);
                StackPane.setMargin(check, new Insets(5, 5, 0, 0));
                preview.getChildren().add(check);
            }

            Label name = new Label(t.displayName() + (t.isDark() ? "  •  Tối" : "  •  Sáng"));
            name.setStyle("-fx-font-size: 0.923em; -fx-font-weight: bold;");
            name.getStyleClass().add("lg-text-primary");
            Label desc = new Label(t.subtitle());
            desc.getStyleClass().add("caption");
            card.getChildren().addAll(preview, name, desc);
            UiKit.installLiquidPress(card);
            card.setOnMouseClicked(e -> {
                GlassThemeManager.setCustomWallpaperPath(null);
                GlassThemeManager.setTheme(t);
            });
            themeSwatchGrid.add(card, i % 3, i / 3);
            GridPane.setHgrow(card, Priority.ALWAYS);
        }

        if (st.customWallpaperPath().isEmpty()) {
            wallpaperStatusLabel.setText("Đang dùng nền cực quang: " + st.theme().displayName()
                    + (st.effectiveDark() ? " (Kính khói tối)" : " (Kính ngọc trai sáng)"));
        } else {
            String lumPct = st.wallpaperLuminance() >= 0.0
                    ? String.format(Locale.ROOT, " • độ sáng %.0f%%", st.wallpaperLuminance() * 100.0)
                    : "";
            wallpaperStatusLabel.setText("Đang dùng ảnh riêng: " + new File(st.customWallpaperPath()).getName()
                    + lumPct + (st.effectiveDark() ? " → tự chuyển Kính khói tối" : " → tự chuyển Kính ngọc trai sáng"));
        }
        reduceTransparencyCb.setSelected(st.reduceTransparency());
    }

    private static String formatScaleBadge(double scale) {
        return String.format(Locale.ROOT, "%d%% (%.1fpx)",
                Math.round(scale * 100.0), GlassThemeManager.baseFontSizePx(scale));
    }

    private void syncScaleControls() {
        double s = GlassThemeManager.getUiScale();
        syncingScaleUi = true;
        try {
            uiScaleSlider.setValue(s);
            uiScaleValueLabel.setText(formatScaleBadge(s));
        } finally {
            syncingScaleUi = false;
        }
    }

    private void refreshProfileDisplay() {
        profileAvatarSlot.getChildren().setAll(UiKit.createAvatar(session.bestDisplayName(), 52, true));
        profileNameLbl.setText(session.bestDisplayName());
        profileHandleLbl.setText(session.displayHandle().isEmpty() ? "(chưa đặt @username)" : session.displayHandle());
        profileEmailLbl.setText("Email: " + (session.email() == null || session.email().isBlank() ? "—" : session.email()));
        boolean hasStaff = session.staffId() != null && !session.staffId().isBlank();
        profileStaffIdLbl.setText(hasStaff ? "Mã tài khoản: " + session.staffId() : "");
        profileStaffIdLbl.setVisible(hasStaff);
        profileStaffIdLbl.setManaged(hasStaff);

        String roleText = session.isAdmin() ? "Quản trị viên" : (session.isStaff() ? "Nhân viên CSKH" : "Thành viên");
        profileRoleChip.setText(roleText);
        profileRoleChip.getStyleClass().setAll(session.isAdmin() ? "chip-blue" : (session.isStaff() ? "chip-green" : "chip-slate"));

        editNameField.setText(session.bestDisplayName());
        editUsernameField.setText(session.username() == null ? "" : session.username());
    }

    private void handleSaveProfile(Button btn) {
        String newName = editNameField.getText().trim();
        String newUser = editUsernameField.getText().trim();
        if (newName.isEmpty()) {
            setFeedback(profileFeedback, "Họ và tên không được để trống.", true);
            return;
        }
        btn.setDisable(true);
        setFeedback(profileFeedback, "Đang lưu thay đổi hồ sơ...", false);
        new Thread(() -> {
            var res = apiClient.updateMyProfile(newName, newUser, session);
            Platform.runLater(() -> {
                btn.setDisable(false);
                if (res.success() && res.session() != null) {
                    this.session = res.session();
                    refreshProfileDisplay();
                    setFeedback(profileFeedback, "Đã cập nhật hồ sơ thành công!", false);
                    onSessionUpdated.accept(this.session);
                } else {
                    setFeedback(profileFeedback, res.errorMessage(), true);
                }
            });
        }, "pulsedesk-profile-save").start();
    }

    private void handleChangePassword(Button btn) {
        String cur = currentPwdField.getText();
        String next = newPwdField.getText();
        String confirm = confirmPwdField.getText();
        if (cur.isEmpty() || next.isEmpty()) {
            setFeedback(pwdFeedback, "Vui lòng nhập đầy đủ mật khẩu hiện tại và mật khẩu mới.", true);
            return;
        }
        if (next.length() < 4) {
            setFeedback(pwdFeedback, "Mật khẩu mới cần tối thiểu 4 ký tự.", true);
            return;
        }
        if (!next.equals(confirm)) {
            setFeedback(pwdFeedback, "Mật khẩu xác nhận không khớp.", true);
            return;
        }
        btn.setDisable(true);
        setFeedback(pwdFeedback, "Đang cập nhật mật khẩu...", false);
        new Thread(() -> {
            var res = apiClient.changeMyPassword(cur, next);
            Platform.runLater(() -> {
                btn.setDisable(false);
                setFeedback(pwdFeedback, res.message(), !res.success());
                if (res.success()) {
                    currentPwdField.clear();
                    newPwdField.clear();
                    confirmPwdField.clear();
                }
            });
        }, "pulsedesk-pwd-change").start();
    }

    private void updateShift(String newStatus) {
        String code = shiftCodeFromLabel(shiftCodeBox.getValue());
        shiftFeedback.setText("Đang cập nhật trạng thái ca trực...");
        new Thread(() -> {
            var res = apiClient.updateShift(session, newStatus, code);
            Platform.runLater(() -> {
                if (res.success()) {
                    tcpClient.sendShiftStatus(session, newStatus, code);
                    this.session = session.withShift(newStatus, code);
                    syncShiftUi();
                    setFeedback(shiftFeedback, "Đã cập nhật ca trực: " + shiftStatusLabel(newStatus) + " (" + shiftLabelFromCode(code) + ").", false);
                    onSessionUpdated.accept(this.session);
                } else {
                    setFeedback(shiftFeedback, res.message(), true);
                }
            });
        }, "pulsedesk-shift-save").start();
    }

    private void syncShiftUi() {
        String st = session.shiftStatus() == null ? "OFF_DUTY" : session.shiftStatus().toUpperCase(Locale.ROOT);
        applySegActive(shiftOnBtn, "ON_DUTY".equals(st));
        applySegActive(shiftBreakBtn, "BREAK".equals(st));
        applySegActive(shiftOffBtn, "OFF_DUTY".equals(st));
        shiftPill.setText("● " + shiftStatusLabel(st));
        shiftPill.getStyleClass().setAll(switch (st) {
            case "ON_DUTY" -> "shift-pill-on";
            case "BREAK" -> "shift-pill-break";
            default -> "shift-pill-off";
        });
    }

    private static void applySegActive(Button btn, boolean active) {
        if (active) {
            btn.getStyleClass().setAll("button", "seg-btn", "seg-btn-active");
        } else {
            btn.getStyleClass().setAll("button", "seg-btn");
        }
    }

    // ================= TAB 2: APPEARANCE & MESSAGING =================

    private VBox buildPreferencesTab() {
        VBox root = new VBox(14);
        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();

        // Liquid Glass Backdrop Themes card (6 presets + custom wallpaper + accessibility)
        VBox themeCard = new VBox(10);
        themeCard.getStyleClass().add("card");
        themeCard.setPadding(new Insets(16));
        Label thTitle = new Label("Chủ đề Liquid Glass & Nền");
        thTitle.getStyleClass().add("title-md");
        Label thSub = new Label("Chọn 1 trong 6 nền cực quang (3 Sáng / 3 Tối) hoặc dùng ảnh nền riêng — tự động điều chỉnh kính sáng/tối theo độ sáng nền.");
        thSub.getStyleClass().add("caption");
        thSub.setWrapText(true);

        themeSwatchGrid.setHgap(10);
        themeSwatchGrid.setVgap(10);

        Button pickWpBtn = new Button("Chọn ảnh nền tùy ý...");
        pickWpBtn.getStyleClass().add("btn-secondary");
        pickWpBtn.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Chọn ảnh nền Liquid Glass");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Hình ảnh", "*.png", "*.jpg", "*.jpeg", "*.webp"));
            File chosen = fc.showOpenDialog(ownerStage);
            if (chosen != null) {
                GlassThemeManager.setCustomWallpaperPath(chosen.getAbsolutePath());
            }
        });
        Button clearWpBtn = new Button("Bỏ ảnh nền");
        clearWpBtn.getStyleClass().add("btn-ghost");
        clearWpBtn.setOnAction(e -> GlassThemeManager.setCustomWallpaperPath(null));

        wallpaperStatusLabel.getStyleClass().add("caption");
        wallpaperStatusLabel.setWrapText(true);

        reduceTransparencyCb.setOnAction(e -> GlassThemeManager.setReduceTransparency(reduceTransparencyCb.isSelected()));

        // Thanh chỉnh cỡ chữ giao diện toàn ứng dụng (80% – 140% = 10.4px – 18.2px)
        VBox scaleBox = new VBox(8);
        scaleBox.getStyleClass().add("lg-subcard");
        scaleBox.setPadding(new Insets(12));

        Label scaleTitle = new Label("Cỡ chữ giao diện");
        scaleTitle.setStyle("-fx-font-weight: bold;");
        scaleTitle.getStyleClass().add("lg-text-primary");
        uiScaleValueLabel.getStyleClass().add("chip-blue");
        Region scaleSpacer = new Region();
        HBox.setHgrow(scaleSpacer, Priority.ALWAYS);
        Button resetScaleBtn = new Button("Đặt lại 100%");
        resetScaleBtn.getStyleClass().add("btn-ghost");
        resetScaleBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 3 8;");
        resetScaleBtn.setOnAction(e -> GlassThemeManager.setUiScale(GlassThemeManager.DEFAULT_UI_SCALE));
        HBox scaleHeader = new HBox(8, scaleTitle, uiScaleValueLabel, scaleSpacer, resetScaleBtn);
        scaleHeader.setAlignment(Pos.CENTER_LEFT);

        uiScaleSlider.getStyleClass().add("lg-scale-slider");
        uiScaleSlider.setMaxWidth(Double.MAX_VALUE);
        uiScaleSlider.setBlockIncrement(GlassThemeManager.UI_SCALE_STEP);
        uiScaleSlider.setMajorTickUnit(0.15);
        uiScaleSlider.setMinorTickCount(2);
        uiScaleSlider.setShowTickLabels(true);
        uiScaleSlider.setLabelFormatter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(Double v) {
                return v == null ? "" : Math.round(v * 100.0) + "%";
            }

            @Override
            public Double fromString(String s) {
                return GlassThemeManager.DEFAULT_UI_SCALE;
            }
        });
        uiScaleSlider.valueProperty().addListener((obs, oldV, newV) -> {
            if (syncingScaleUi || newV == null) return;
            double snapped = GlassThemeManager.clampAndSnapScale(newV.doubleValue());
            uiScaleValueLabel.setText(formatScaleBadge(snapped));
            GlassThemeManager.setUiScale(snapped);
        });

        HBox presetRow = new HBox(6);
        presetRow.setAlignment(Pos.CENTER_LEFT);
        for (int pct : new int[]{85, 100, 115, 130}) {
            Button chip = new Button(pct + "%");
            chip.getStyleClass().add("ai-quick-task-btn");
            chip.setOnAction(e -> GlassThemeManager.setUiScale(pct / 100.0));
            presetRow.getChildren().add(chip);
        }
        Label scaleHint = new Label("Phím tắt: Ctrl + (phóng to) • Ctrl − (thu nhỏ) • Ctrl 0 (100%)");
        scaleHint.getStyleClass().add("caption");
        scaleBox.getChildren().addAll(scaleHeader, uiScaleSlider, presetRow, scaleHint);
        syncScaleControls();

        themeCard.getChildren().addAll(
                thTitle, thSub, themeSwatchGrid,
                new HBox(8, pickWpBtn, clearWpBtn),
                wallpaperStatusLabel,
                reduceTransparencyCb,
                scaleBox
        );
        root.getChildren().add(themeCard);
        refreshThemeControls();

        VBox chatPrefCard = new VBox(10);
        chatPrefCard.getStyleClass().add("card");
        chatPrefCard.setPadding(new Insets(16));
        Label cpTitle = new Label("Tùy chọn trò chuyện");
        cpTitle.getStyleClass().add("title-md");

        CheckBox enterCb = new CheckBox("Nhấn Enter để gửi tin nhắn");
        enterCb.setSelected(cfg.getBoolean(ChatPaneView.KEY_ENTER_TO_SEND, true));
        enterCb.setOnAction(e -> {
            cfg.setBoolean(ChatPaneView.KEY_ENTER_TO_SEND, enterCb.isSelected());
            onPreferencesChanged.run();
        });

        CheckBox copilotCb = new CheckBox("Tự động đề xuất tin nhắn theo Trí nhớ AI trong mỗi đoạn chat");
        copilotCb.setSelected(cfg.getBoolean(ChatPaneView.KEY_AUTO_COPILOT, true));
        copilotCb.setOnAction(e -> {
            cfg.setBoolean(ChatPaneView.KEY_AUTO_COPILOT, copilotCb.isSelected());
            onPreferencesChanged.run();
        });

        CheckBox soundCb = new CheckBox("Phát âm báo nhẹ khi có tin nhắn đến");
        soundCb.setSelected(cfg.getBoolean(ChatPaneView.KEY_SOUND_NOTIF, true));
        soundCb.setOnAction(e -> {
            cfg.setBoolean(ChatPaneView.KEY_SOUND_NOTIF, soundCb.isSelected());
            onPreferencesChanged.run();
        });

        ComboBox<String> fontBox = new ComboBox<>();
        fontBox.getItems().addAll("Nhỏ (12px)", "Mặc định (13.5px)", "Lớn (15.5px)");
        String curFont = cfg.get(ChatPaneView.KEY_CHAT_FONT_SIZE, "NORMAL").toUpperCase(Locale.ROOT);
        fontBox.setValue(switch (curFont) {
            case "SMALL" -> "Nhỏ (12px)";
            case "LARGE" -> "Lớn (15.5px)";
            default -> "Mặc định (13.5px)";
        });
        updatePreviewBubbleFont(curFont);
        fontBox.setOnAction(e -> {
            String sel = fontBox.getValue();
            String key = sel.startsWith("Nhỏ") ? "SMALL" : (sel.startsWith("Lớn") ? "LARGE" : "NORMAL");
            cfg.set(ChatPaneView.KEY_CHAT_FONT_SIZE, key);
            updatePreviewBubbleFont(key);
            onPreferencesChanged.run();
        });

        HBox fontRow = new HBox(10, fieldLbl("Cỡ chữ khung chat:"), fontBox);
        fontRow.setAlignment(Pos.CENTER_LEFT);

        HBox previewBubble = new HBox(previewBubbleText);
        previewBubble.getStyleClass().add("bubble-other");
        previewBubble.setMaxWidth(420);
        Label prevCap = new Label("Xem trước bong bóng tin nhắn:");
        prevCap.getStyleClass().add("caption");

        chatPrefCard.getChildren().addAll(cpTitle, enterCb, copilotCb, soundCb, fontRow, prevCap, previewBubble);
        root.getChildren().add(chatPrefCard);

        // Attachments & Downloads card
        VBox dlCard = new VBox(10);
        dlCard.getStyleClass().add("card");
        dlCard.setPadding(new Insets(16));
        Label dlTitle = new Label("Tệp đính kèm & Tải xuống");
        dlTitle.getStyleClass().add("title-md");
        downloadDirLabel.getStyleClass().add("caption");
        downloadDirLabel.setWrapText(true);

        Button pickDirBtn = new Button("Chọn thư mục...");
        pickDirBtn.getStyleClass().add("btn-secondary");
        pickDirBtn.setOnAction(e -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("Chọn thư mục lưu tệp tải về PulseDesk");
            File cur = FileTransferClient.defaultDownloadDir();
            if (cur.isDirectory()) dc.setInitialDirectory(cur);
            File chosen = dc.showDialog(ownerStage);
            if (chosen != null) {
                cfg.set("downloads.dir", chosen.getAbsolutePath());
                refreshDownloadDirLabel();
            }
        });

        Button openDirBtn = new Button("Mở thư mục");
        openDirBtn.getStyleClass().add("btn-ghost");
        openDirBtn.setOnAction(e -> {
            File dir = FileTransferClient.defaultDownloadDir();
            if (!dir.exists()) dir.mkdirs();
            FileTransferClient.openWithSystem(dir);
        });

        Button resetDirBtn = new Button("Khôi phục mặc định");
        resetDirBtn.getStyleClass().add("btn-ghost");
        resetDirBtn.setOnAction(e -> {
            cfg.set("downloads.dir", null);
            refreshDownloadDirLabel();
        });

        dlCard.getChildren().addAll(dlTitle, downloadDirLabel, new HBox(8, pickDirBtn, openDirBtn, resetDirBtn));
        root.getChildren().add(dlCard);

        // Pinned & Muted conversations card
        VBox pmCard = new VBox(10);
        pmCard.getStyleClass().add("card");
        pmCard.setPadding(new Insets(16));
        Label pmTitle = new Label("Quản lý hội thoại đã Ghim & Im lặng");
        pmTitle.getStyleClass().add("title-md");
        pinnedMutedSummary.getStyleClass().add("caption");

        Button clearPinnedBtn = new Button("Bỏ ghim tất cả");
        clearPinnedBtn.getStyleClass().add("btn-ghost");
        clearPinnedBtn.setOnAction(e -> {
            cfg.setStringSet(ChatPaneView.KEY_PINNED, List.of());
            refreshPinnedMutedSummary();
            onPreferencesChanged.run();
        });

        Button clearMutedBtn = new Button("Bật lại tất cả thông báo");
        clearMutedBtn.getStyleClass().add("btn-secondary");
        clearMutedBtn.setOnAction(e -> {
            cfg.setStringSet(ChatPaneView.KEY_MUTED, List.of());
            refreshPinnedMutedSummary();
            onPreferencesChanged.run();
        });

        pmCard.getChildren().addAll(pmTitle, pinnedMutedSummary, new HBox(8, clearPinnedBtn, clearMutedBtn));
        root.getChildren().add(pmCard);

        return root;
    }

    private void updatePreviewBubbleFont(String sizeKey) {
        String em = switch (sizeKey) {
            case "SMALL" -> "0.923em";
            case "LARGE" -> "1.192em";
            default -> "1.038em";
        };
        previewBubbleText.setStyle("-fx-font-size: " + em + ";");
        if (!previewBubbleText.getStyleClass().contains("lg-text-primary")) {
            previewBubbleText.getStyleClass().add("lg-text-primary");
        }
    }

    private void refreshDownloadDirLabel() {
        File cur = FileTransferClient.defaultDownloadDir();
        boolean isDefault = cur.getAbsolutePath().equals(FileTransferClient.systemDefaultDownloadDir().getAbsolutePath());
        downloadDirLabel.setText("Thư mục lưu tệp: " + cur.getAbsolutePath() + (isDefault ? " (mặc định)" : " (tùy chỉnh)"));
    }

    private void refreshPinnedMutedSummary() {
        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        Set<String> pinned = cfg.getStringSet(ChatPaneView.KEY_PINNED);
        Set<String> muted = cfg.getStringSet(ChatPaneView.KEY_MUTED);
        pinnedMutedSummary.setText("Đã ghim: " + pinned.size() + " hội thoại • Đang tắt thông báo: " + muted.size() + " hội thoại");
    }

    // ================= TAB 3: CONNECTION & SERVER =================

    private VBox buildConnectionTab() {
        VBox root = new VBox(14);

        // Health cards (FlowPane tránh cắt chữ ở cửa sổ nhỏ 1040px)
        FlowPane cards = new FlowPane(10, 10,
                statusCard("Máy chủ chính", serverCardVal),
                statusCard("Kênh nhắn tin TCP", tcpCardVal),
                statusCard("CSDL SQLite", sqliteCardVal),
                statusCard("Dịch vụ phân loại ML", mlCardVal),
                statusCard("Java RMI-SSL", rmiCardVal)
        );
        root.getChildren().add(cards);

        // Connection form
        VBox form = new VBox(10);
        form.getStyleClass().add("card");
        form.setPadding(new Insets(16));

        Label formTitle = new Label("Địa chỉ máy chủ PulseDesk");
        formTitle.getStyleClass().add("title-md");
        endpointSummaryLabel.getStyleClass().add("caption");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.add(fieldLbl("IP / Tên máy chủ:"), 0, 0);
        grid.add(hostField, 1, 0, 3, 1);
        grid.add(fieldLbl("Cổng HTTP:"), 0, 1);
        grid.add(httpPortField, 1, 1);
        grid.add(fieldLbl("Cổng Chat TCP:"), 2, 1);
        grid.add(tcpPortField, 3, 1);
        grid.add(fieldLbl("Cổng Trực tuyến UDP:"), 0, 2);
        grid.add(udpPortField, 1, 2);
        grid.add(fieldLbl("Cổng Truyền tệp:"), 2, 2);
        grid.add(filePortField, 3, 2);
        grid.add(fieldLbl("Cổng RMI-SSL:"), 0, 3);
        grid.add(rmiPortField, 1, 3);

        Button applyBtn = new Button("Áp dụng & Kết nối lại");
        applyBtn.getStyleClass().add("btn-primary");
        applyBtn.setOnAction(e -> applyAndReconnect());

        Button lanBtn = new Button("Tự tìm trong LAN");
        lanBtn.getStyleClass().add("btn-secondary");
        lanBtn.setOnAction(e -> {
            setFeedback(feedbackLabel, "Đang quét mạng LAN...", false);
            ServerBootstrapManager.getInstance().rediscoverLanAndConnect(res -> Platform.runLater(() -> {
                fillFields();
                updateHealthCards(res);
                setFeedback(feedbackLabel, res.summaryText(), !res.serverUp());
                if (res.serverUp()) tcpClient.connect(session);
            }));
        });

        Button checkBtn = new Button("Kiểm tra trạng thái");
        checkBtn.getStyleClass().add("btn-ghost");
        checkBtn.setOnAction(e -> ServerBootstrapManager.getInstance().checkHealthNow(res ->
                Platform.runLater(() -> {
                    updateHealthCards(res);
                    setFeedback(feedbackLabel, res.summaryText(), !res.serverUp());
                })));

        ServerEndpoint defEp = ServerEndpointConfig.defaultEndpoint();
        Button resetBtn = new Button("Khôi phục mặc định (" + defEp.host() + ")");
        resetBtn.getStyleClass().add("btn-ghost");
        resetBtn.setOnAction(e -> {
            ServerEndpoint targetDef = ServerEndpointConfig.defaultEndpoint();
            hostField.setText(targetDef.host());
            httpPortField.setText(String.valueOf(targetDef.httpPort()));
            tcpPortField.setText(String.valueOf(targetDef.tcpPort()));
            udpPortField.setText(String.valueOf(targetDef.udpPort()));
            filePortField.setText(String.valueOf(targetDef.filePort()));
            rmiPortField.setText(String.valueOf(targetDef.rmiPort()));
            applyAndReconnect();
        });

        FlowPane actions = new FlowPane(8, 8, applyBtn, lanBtn, checkBtn, resetBtn);
        feedbackLabel.setWrapText(true);
        feedbackLabel.getStyleClass().add("caption");
        form.getChildren().addAll(formTitle, endpointSummaryLabel, grid, actions, feedbackLabel);
        root.getChildren().add(form);

        // Java RMI-SSL diagnostic card
        VBox rmiCard = new VBox(10);
        rmiCard.getStyleClass().add("card");
        rmiCard.setPadding(new Insets(16));
        Label rmiTitle = new Label("Kiểm thử dịch vụ từ xa Java RMI over SSL/TLS (1099)");
        rmiTitle.getStyleClass().add("title-md");
        Label rmiSub = new Label("Gọi trực tiếp SecurityAuthRemoteService, KnowledgeBaseRemoteService và SecurityAuditRemoteService qua kênh TLS.");
        rmiSub.getStyleClass().add("caption");
        rmiSub.setWrapText(true);

        TextField rmiQueryField = new TextField("bảo hành");
        rmiQueryField.setPromptText("Từ khóa truy vấn tri thức qua RMI (VD: bảo hành, hóa đơn)...");
        VietnameseTelexIme.install(rmiQueryField);
        HBox.setHgrow(rmiQueryField, Priority.ALWAYS);

        Button rmiTestBtn = new Button("Kiểm thử RMI-SSL ngay");
        rmiTestBtn.getStyleClass().add("btn-secondary");

        Label rmiStatusLbl = new Label("");
        rmiStatusLbl.setWrapText(true);
        rmiStatusLbl.getStyleClass().add("caption");

        TextArea rmiResultArea = new TextArea();
        rmiResultArea.setEditable(false);
        rmiResultArea.setWrapText(true);
        rmiResultArea.setPrefRowCount(5);
        rmiResultArea.setPromptText("Kết quả chẩn đoán RMI-SSL (banner, độ trễ TLS, số tài liệu SQLite phù hợp và audit log) sẽ hiển thị tại đây...");

        rmiTestBtn.setOnAction(e -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            if (host.isEmpty()) {
                host = ServerEndpointConfig.getCurrent().host();
            }
            Integer rp = parseStrictPort(rmiPortField.getText());
            int targetRmiPort = rp != null ? rp : ServerEndpointConfig.getCurrent().rmiPort();
            String query = rmiQueryField.getText();
            String finalHost = host;

            rmiTestBtn.setDisable(true);
            setFeedback(rmiStatusLbl, "Đang bắt tay TLS và gọi Java RMI tại " + finalHost + ":" + targetRmiPort + "...", false);

            Thread diagThread = new Thread(() -> {
                PulseRmiClient.RmiDiagnosticResult res = PulseRmiClient.runDiagnostic(finalHost, targetRmiPort, session, query);
                Platform.runLater(() -> {
                    rmiTestBtn.setDisable(false);
                    if (res.success()) {
                        setFeedback(rmiStatusLbl,
                                "Kết nối Java RMI over SSL/TLS thành công trong " + res.latencyMs() + " ms!", false);
                        StringBuilder sb = new StringBuilder();
                        sb.append("• Banner Server : ").append(res.serverBanner()).append("\n");
                        sb.append("• Kênh & Độ trễ : Java RMI over TLS • ").append(res.latencyMs()).append(" ms\n");
                        sb.append("• Xác thực phiên: ").append(res.sessionValid() ? "HỢP LỆ" : "KHÔNG HỢP LỆ")
                                .append(" • Tổng tài liệu theo quyền: ").append(res.totalVisibleDocs()).append("\n");
                        sb.append("• Security Audit: Đã ghi bản ghi RMI_CLIENT_DIAGNOSTIC");
                        if (res.recentAuditCount() >= 0) {
                            sb.append(" (truy xuất ").append(res.recentAuditCount()).append(" bản ghi gần nhất)");
                        }
                        sb.append("\n• Tri thức khớp từ khóa:");
                        if (res.matchedTitles().isEmpty()) {
                            sb.append(" (không có mục khớp từ khóa)");
                        } else {
                            for (String t : res.matchedTitles()) {
                                sb.append("\n   - ").append(t);
                            }
                        }
                        rmiResultArea.setText(sb.toString());
                    } else {
                        setFeedback(rmiStatusLbl,
                                "Kiểm thử RMI-SSL thất bại (" + res.latencyMs() + " ms): " + res.errorMessage(), true);
                        rmiResultArea.setText("Lỗi gọi RMI-SSL: " + res.errorMessage());
                    }
                });
            }, "pulsedesk-rmi-diag");
            diagThread.setDaemon(true);
            diagThread.start();
        });

        HBox rmiQueryRow = new HBox(8, rmiQueryField, rmiTestBtn);
        rmiQueryRow.setAlignment(Pos.CENTER_LEFT);
        rmiCard.getChildren().addAll(rmiTitle, rmiSub, rmiQueryRow, rmiStatusLbl, rmiResultArea);
        root.getChildren().add(rmiCard);

        // System info card
        VBox sysCard = new VBox(5);
        sysCard.getStyleClass().add("card");
        sysCard.setPadding(new Insets(16));
        Label sysTitle = new Label("Thông tin hệ thống");
        sysTitle.getStyleClass().add("title-md");
        Label v1 = new Label("Ứng dụng: PulseDesk Desktop (Java 17 + JavaFX)");
        Label v2 = new Label("Cơ sở dữ liệu: SQLite WAL Server");
        Label v3 = new Label("AI & Phân loại: Hybrid RAG + Dịch vụ phân loại ML");
        Label v4 = new Label("Giao thức mạng: HTTP REST, TCP Chat, UDP Presence/LAN, File SHA-256, Java RMI-SSL");
        Label v5 = new Label("Tệp cấu hình: " + ServerEndpointConfig.getLocalConfig().getFile().getAbsolutePath());
        v5.setWrapText(true);
        for (Label l : List.of(v1, v2, v3, v4, v5)) l.getStyleClass().add("caption");
        sysCard.getChildren().addAll(sysTitle, v1, v2, v3, v4, v5);
        root.getChildren().add(sysCard);

        return root;
    }

    private void fillFields() {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        hostField.setText(ep.host());
        httpPortField.setText(String.valueOf(ep.httpPort()));
        tcpPortField.setText(String.valueOf(ep.tcpPort()));
        udpPortField.setText(String.valueOf(ep.udpPort()));
        filePortField.setText(String.valueOf(ep.filePort()));
        rmiPortField.setText(String.valueOf(ep.rmiPort()));
        endpointSummaryLabel.setText("Đang dùng: " + ep.httpOrigin() + " • RMI-SSL: " + ep.host() + ":" + ep.rmiPort()
                + " • Nguồn: " + formatSourceLabel(ep.source()));
    }

    private void applyAndReconnect() {
        String host = hostField.getText() == null ? "" : hostField.getText().trim();
        if (host.isEmpty()) {
            setFeedback(feedbackLabel, "Địa chỉ IP / Tên máy chủ không được để trống.", true);
            return;
        }
        Integer hp = parseStrictPort(httpPortField.getText());
        Integer tp = parseStrictPort(tcpPortField.getText());
        Integer up = parseStrictPort(udpPortField.getText());
        Integer fp = parseStrictPort(filePortField.getText());
        Integer rp = parseStrictPort(rmiPortField.getText());
        if (hp == null || tp == null || up == null || fp == null || rp == null) {
            setFeedback(feedbackLabel, "Các cổng kết nối phải là số nguyên từ 1 đến 65535.", true);
            return;
        }

        setFeedback(feedbackLabel, "Đang kết nối lại tới " + host + ":" + hp + "...", false);
        ServerBootstrapManager.getInstance().connectToRemote(
                host, hp, tp, up, fp, rp, true,
                res -> Platform.runLater(() -> {
                    fillFields();
                    updateHealthCards(res);
                    setFeedback(feedbackLabel, res.summaryText(), !res.serverUp());
                    if (res.serverUp()) tcpClient.connect(session);
                })
        );
    }

    private void updateHealthCards(HealthStatusDto s) {
        serverCardVal.setText(s.serverUp() ? "Hoạt động" : "Mất kết nối");
        applyStatusClass(serverCardVal, s.serverUp() ? "lg-text-success" : "lg-text-danger");

        boolean tcpUp = tcpClient.isConnected();
        boolean tcpEnc = tcpClient.isEncrypted();
        tcpCardVal.setText(tcpUp ? (tcpEnc ? "Mã hóa AES-256" : "Đang kết nối") : "Chưa kết nối");
        applyStatusClass(tcpCardVal, tcpUp ? "lg-text-success" : "lg-text-warning");

        sqliteCardVal.setText(s.sqliteConnected() ? "Sẵn sàng" : "Chưa sẵn sàng");
        applyStatusClass(sqliteCardVal, s.sqliteConnected() ? "lg-text-success" : "lg-text-danger");

        mlCardVal.setText(s.mlServiceOnline() ? "Đang chạy" : "Dự phòng Java");
        applyStatusClass(mlCardVal, s.mlServiceOnline() ? "lg-text-success" : "lg-text-secondary");

        if (s.rmiOnline()) {
            rmiCardVal.setText((s.rmiSslEnabled() ? "TLS (" : "Bật (") + s.rmiPort() + ")");
            applyStatusClass(rmiCardVal, "lg-text-success");
        } else {
            rmiCardVal.setText("Chưa bật");
            applyStatusClass(rmiCardVal, "lg-text-secondary");
        }
    }

    private static void applyStatusClass(Label lbl, String cls) {
        lbl.setStyle("-fx-font-weight: bold; -fx-font-size: 1.077em;");
        lbl.getStyleClass().removeAll(List.of("lg-text-success", "lg-text-warning", "lg-text-danger", "lg-text-secondary"));
        lbl.getStyleClass().add(cls);
    }

    private VBox statusCard(String title, Label value) {
        VBox box = new VBox(4);
        box.getStyleClass().add("card");
        box.setPadding(new Insets(12));
        box.setMinWidth(148);
        box.setPrefWidth(156);
        box.setMaxWidth(220);
        Label t = new Label(title);
        t.getStyleClass().add("caption");
        t.setWrapText(true);
        value.setStyle("-fx-font-size: 1.077em; -fx-font-weight: bold;");
        value.setWrapText(true);
        box.getChildren().addAll(t, value);
        return box;
    }

    // ================= HELPERS =================

    private static Label fieldLbl(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("field-label");
        return l;
    }

    private static void setFeedback(Label label, String msg, boolean isError) {
        label.setText(msg == null ? "" : msg);
        label.getStyleClass().removeAll("lg-text-danger", "lg-text-success");
        label.getStyleClass().add(isError ? "lg-text-danger" : "lg-text-success");
        label.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
    }

    private static Integer parseStrictPort(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            int p = Integer.parseInt(raw.trim());
            return (p >= 1 && p <= 65535) ? p : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String shiftLabelFromCode(String code) {
        if (code == null) return "Ca Sáng";
        return switch (code.toUpperCase(Locale.ROOT)) {
            case "CA_CHIEU" -> "Ca Chiều";
            case "CA_TOI" -> "Ca Tối";
            default -> "Ca Sáng";
        };
    }

    private static String shiftCodeFromLabel(String label) {
        if (label == null) return "CA_SANG";
        return switch (label) {
            case "Ca Chiều" -> "CA_CHIEU";
            case "Ca Tối" -> "CA_TOI";
            default -> "CA_SANG";
        };
    }

    private static String shiftStatusLabel(String status) {
        if (status == null) return "Nghỉ ca";
        return switch (status.toUpperCase(Locale.ROOT)) {
            case "ON_DUTY" -> "Đang trực";
            case "BREAK" -> "Giải lao";
            default -> "Nghỉ ca";
        };
    }

    private static String formatSourceLabel(EndpointSource src) {
        if (src == null) return "Mặc định";
        return switch (src) {
            case ENV_OR_FILE -> "Biến môi trường / Tệp cấu hình";
            case SAVED_SETTING -> "Đã lưu cục bộ";
            case BUNDLED_DEFAULT -> "Mặc định theo bộ cài LAN";
            case LAN_DISCOVERY -> "Tự tìm qua LAN";
            case MANUAL_UI -> "Nhập thủ công";
            case LOCAL_EMBEDDED -> "Máy chủ nội bộ";
        };
    }
}
