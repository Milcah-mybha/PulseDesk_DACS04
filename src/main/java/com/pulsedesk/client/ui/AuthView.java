package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.HealthStatusDto;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.ServerBootstrapManager;
import com.pulsedesk.client.service.ServerEndpointConfig;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Màn hình Đăng nhập / Đăng ký 3 vai trò + thanh cấu hình Đổi máy chủ / Tự tìm trong LAN.
 */
public class AuthView extends StackPane {

    private final PulseApiClient apiClient;
    private final Consumer<UserSession> onAuthenticated;
    private final Consumer<HealthStatusDto> healthListener;

    private String selectedRole = "USER";
    private boolean registerMode = false;
    private boolean submitting = false;
    private volatile boolean allowAdminBootstrap = false;
    private boolean bootstrapChecked = true;
    private String lastBootstrapEndpoint = "";

    private String loginEmailDraft = "";
    private String registerEmailDraft = "";

    private final Label serverBadge = new Label("Đang tìm máy chủ...");
    private final Label serverDetail = new Label("");
    private final Button toggleServerBtn = new Button("Đổi máy chủ / Tìm LAN");

    private final Label formTitle = new Label("Chào mừng trở lại");
    private final Label formSubtitle = new Label("Đăng nhập bằng email hoặc mã tài khoản — hệ thống tự nhận diện đúng vai trò.");

    private final Button loginTab = new Button("Đăng nhập");
    private final Button regTab = new Button("Đăng ký tài khoản");
    private final Button custBtn = new Button("Khách hàng");
    private final Button adminBtn = new Button("Khởi tạo Admin đầu tiên");

    private final Label roleNoticeLabel = new Label("");
    private final VBox roleNoticeBox = new VBox(roleNoticeLabel);

    private final TextField fullNameField = new TextField();
    private final TextField usernameField = new TextField();
    private final TextField staffIdField = new TextField();
    private final Label emailLabel = new Label("Email, @username hoặc mã tài khoản");
    private final TextField emailField = new TextField();
    private final PasswordInput passwordInput = new PasswordInput("Nhập mật khẩu");
    private final PasswordInput confirmPasswordInput = new PasswordInput("Nhập lại mật khẩu");

    private VBox roleGroup;
    private VBox fullNameGroup;
    private VBox usernameGroup;
    private VBox staffIdGroup;
    private VBox confirmPasswordGroup;

    private final Label errorLabel = new Label("");
    private final VBox errorBox = new VBox(errorLabel);
    private final Button submitBtn = new Button("Đăng nhập");

    private final TextField hostField = new TextField();
    private final TextField httpPortField = new TextField();
    private final TextField tcpPortField = new TextField();
    private final VBox serverPanel = new VBox(8);

    private final Button serverThemeBtn = new Button();
    private final StackPane backdropRoot;
    private final Runnable themeListener;
    private VBox formCardRef;

    public AuthView(PulseApiClient apiClient, Consumer<UserSession> onAuthenticated) {
        this.apiClient = apiClient;
        this.onAuthenticated = onAuthenticated;

        getStyleClass().add("auth-root");
        setMinSize(0, 0);

        VBox brandCard = buildBrandPane();
        VBox formCard = buildFormCard();
        this.formCardRef = formCard;

        StackPane layoutHost = new StackPane();
        layoutHost.setAlignment(Pos.CENTER);

        StackPane viewportCenter = new StackPane(layoutHost);
        viewportCenter.setPadding(new Insets(18, 28, 18, 28));
        viewportCenter.setAlignment(Pos.CENTER);

        ScrollPane scrollPane = new ScrollPane(viewportCenter);
        scrollPane.getStyleClass().add("auth-scroll");
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);

        Boolean[] lastNarrowState = {null};
        java.util.function.Consumer<Double> applyAuthResponsive = width -> {
            if (width == null || width <= 0) return;
            boolean narrow = width < 860.0;
            boolean veryNarrow = width < 520.0;
            viewportCenter.setPadding(veryNarrow ? new Insets(14, 12, 18, 12) : new Insets(18, 24, 18, 24));
            if (narrow) {
                brandCard.setMinWidth(0);
                brandCard.setPrefWidth(Region.USE_COMPUTED_SIZE);
                brandCard.setMaxWidth(480);
                formCard.setMinWidth(0);
                formCard.setPrefWidth(Region.USE_COMPUTED_SIZE);
                formCard.setMaxWidth(480);
                formCard.setPadding(veryNarrow ? new Insets(16, 16, 16, 16) : new Insets(20, 24, 20, 24));
            } else {
                brandCard.setMinWidth(320);
                brandCard.setPrefWidth(430);
                brandCard.setMaxWidth(450);
                formCard.setMinWidth(360);
                formCard.setPrefWidth(470);
                formCard.setMaxWidth(480);
                formCard.setPadding(new Insets(22, 26, 22, 26));
            }
            if (lastNarrowState[0] == null || lastNarrowState[0] != narrow) {
                lastNarrowState[0] = narrow;
                layoutHost.getChildren().clear();
                if (narrow) {
                    VBox stack = new VBox(16, formCard, brandCard);
                    stack.setAlignment(Pos.TOP_CENTER);
                    stack.setFillWidth(true);
                    stack.setMaxWidth(500);
                    layoutHost.getChildren().setAll(stack);
                } else {
                    HBox row = new HBox(28, brandCard, formCard);
                    row.setAlignment(Pos.CENTER);
                    row.setFillHeight(false);
                    row.setMaxWidth(1040);
                    HBox.setHgrow(brandCard, Priority.SOMETIMES);
                    HBox.setHgrow(formCard, Priority.SOMETIMES);
                    layoutHost.getChildren().setAll(row);
                }
            }
        };
        applyAuthResponsive.accept(1120.0);
        widthProperty().addListener((obs, oldV, newV) -> applyAuthResponsive.accept(newV.doubleValue()));
        Platform.runLater(() -> applyAuthResponsive.accept(getWidth()));

        // Floating Light/Dark theme switch pill right on the login screen
        serverThemeBtn.getStyleClass().add("glass-mini-pill");
        serverThemeBtn.setStyle("-fx-padding: 0; -fx-min-width: 36; -fx-min-height: 36; -fx-max-width: 36; -fx-max-height: 36;");
        serverThemeBtn.setOnAction(e -> {
            GlassThemeManager.toggleLightDark();
            UiKit.animatePopupEnter(formCardRef);
        });
        StackPane authOverlay = new StackPane(scrollPane, serverThemeBtn);
        StackPane.setAlignment(serverThemeBtn, Pos.TOP_RIGHT);
        StackPane.setMargin(serverThemeBtn, new Insets(16, 18, 0, 0));

        this.backdropRoot = UiKit.wrapAmbientBackdrop(authOverlay);
        getChildren().add(this.backdropRoot);

        this.themeListener = () -> Platform.runLater(this::refreshThemeVisuals);
        GlassThemeManager.addListener(themeListener);
        refreshThemeVisuals();

        Platform.runLater(() -> {
            UiKit.animateViewEnter(brandCard);
            UiKit.animateViewEnter(formCard);
        });

        this.healthListener = snap -> Platform.runLater(() -> updateHealthBadge(snap));
        ServerBootstrapManager.getInstance().addListener(healthListener);
        sceneProperty().addListener((obs, oldS, newS) -> {
            if (newS == null) {
                ServerBootstrapManager.getInstance().removeListener(healthListener);
                GlassThemeManager.removeListener(themeListener);
            }
        });
    }

    private void refreshThemeVisuals() {
        UiKit.refreshAmbientBackdrop(backdropRoot);
        GlassThemeManager.ThemeState st = GlassThemeManager.getState();
        String iconHex = st.effectiveDark() ? "#FDE68A" : "#334155";
        serverThemeBtn.setGraphic(UiKit.iconBox(st.effectiveDark() ? UiKit.ICON_SUN : UiKit.ICON_MOON, 17, iconHex));
        UiKit.installTooltip(serverThemeBtn, st.effectiveDark() ? "Chuyển giao diện Sáng" : "Chuyển giao diện Tối");
    }

    private VBox buildBrandPane() {
        VBox box = new VBox(16);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setPadding(new Insets(12, 8, 12, 8));
        box.setMinWidth(360);
        box.setPrefWidth(430);
        box.setMaxWidth(450);
        box.setMaxHeight(Region.USE_PREF_SIZE);

        HBox header = new HBox(12);
        header.setAlignment(Pos.CENTER_LEFT);
        try (InputStream is = getClass().getResourceAsStream("/assets/logo.png")) {
            if (is != null) {
                ImageView iv = new ImageView(new Image(is));
                iv.setFitWidth(52);
                iv.setFitHeight(52);
                iv.setPreserveRatio(true);
                header.getChildren().add(iv);
            }
        } catch (Exception ignored) {
        }
        VBox titles = new VBox(2);
        Label appName = new Label("PulseDesk");
        appName.setStyle("-fx-font-size: 2.308em; -fx-font-weight: bold;");
        appName.getStyleClass().add("lg-text-primary");
        Label appTag = new Label("Trung tâm CSKH & Tư vấn nội bộ");
        appTag.setStyle("-fx-font-size: 1.077em;");
        appTag.getStyleClass().add("lg-text-secondary");
        titles.getChildren().addAll(appName, appTag);
        header.getChildren().add(titles);

        Label desc = new Label("Kết nối khách hàng, nhân viên hỗ trợ và quản trị viên trên cùng một nền tảng trò chuyện thời gian thực, an toàn và thông minh.");
        desc.setWrapText(true);
        desc.setStyle("-fx-font-size: 1.038em; -fx-line-spacing: 3;");
        desc.getStyleClass().add("lg-text-secondary");

        VBox highlights = new VBox(9);
        highlights.getChildren().addAll(
                bullet("Điều phối ca trực & khóa hội thoại chống trùng lặp"),
                bullet("Trợ lý AI giải đáp 24/7 & gợi ý trả lời lịch sự"),
                bullet("Chống tin rác tự động & kiểm duyệt ngôn từ tức thời"),
                bullet("Quy trình duyệt xuất hóa đơn PDF gửi thẳng vào chat")
        );

        VBox statusBox = new VBox(8);
        statusBox.getStyleClass().add("auth-status-card");
        statusBox.setPadding(new Insets(14, 16, 14, 16));

        serverBadge.setWrapText(true);
        serverBadge.setMaxWidth(Double.MAX_VALUE);
        serverBadge.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");

        serverDetail.getStyleClass().add("caption");
        serverDetail.setWrapText(true);
        serverDetail.setMaxWidth(Double.MAX_VALUE);
        serverDetail.setVisible(false);
        serverDetail.setManaged(false);

        toggleServerBtn.getStyleClass().add("btn-ghost");
        toggleServerBtn.setOnAction(e -> {
            boolean show = !serverPanel.isVisible();
            serverPanel.setVisible(show);
            serverPanel.setManaged(show);
            toggleServerBtn.setText(show ? "Ẩn cấu hình máy chủ" : "Đổi máy chủ / Tìm LAN");
            if (show) {
                fillCurrentEndpointFields();
                UiKit.animateViewEnter(serverPanel);
            }
        });

        buildServerConfigPanel();
        statusBox.getChildren().addAll(serverBadge, serverDetail, toggleServerBtn, serverPanel);

        box.getChildren().addAll(header, desc, highlights, statusBox);
        return box;
    }

    private HBox bullet(String text) {
        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);
        Label dot = new Label("●");
        dot.setStyle("-fx-font-size: 0.769em;");
        dot.getStyleClass().add("lg-text-accent");
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        lbl.setStyle("-fx-font-size: 1.000em;");
        lbl.getStyleClass().add("lg-text-secondary");
        row.getChildren().addAll(dot, lbl);
        return row;
    }

    private void buildServerConfigPanel() {
        serverPanel.setVisible(false);
        serverPanel.setManaged(false);
        serverPanel.setPadding(new Insets(8, 0, 0, 0));

        Label hostLabel = new Label("Địa chỉ máy chủ");
        hostLabel.getStyleClass().add("field-label");

        hostField.setPromptText("VD: 192.168.1.50 hoặc 127.0.0.1");
        hostField.setPrefHeight(36);
        httpPortField.setPromptText("8080");
        httpPortField.setPrefWidth(76);
        httpPortField.setPrefHeight(36);
        tcpPortField.setPromptText("8888");
        tcpPortField.setPrefWidth(76);
        tcpPortField.setPrefHeight(36);

        for (TextField tf : new TextField[]{hostField, httpPortField, tcpPortField}) {
            tf.setOnAction(e -> handleConnectServer());
            tf.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
                if (e.getCode() == javafx.scene.input.KeyCode.ENTER) {
                    e.consume();
                    handleConnectServer();
                }
            });
        }

        Label httpLbl = new Label("HTTP:");
        httpLbl.getStyleClass().add("field-label");
        Label chatLbl = new Label("Chat:");
        chatLbl.getStyleClass().add("field-label");

        HBox portsRow = new HBox(8, httpLbl, httpPortField, chatLbl, tcpPortField);
        portsRow.setAlignment(Pos.CENTER_LEFT);

        Button connectBtn = new Button("Kết nối");
        connectBtn.getStyleClass().add("btn-primary");
        connectBtn.setPrefHeight(36);
        connectBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(connectBtn, Priority.ALWAYS);
        connectBtn.setOnAction(e -> handleConnectServer());

        Button lanBtn = new Button("Tự tìm trong LAN");
        lanBtn.getStyleClass().add("btn-secondary");
        lanBtn.setPrefHeight(36);
        lanBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(lanBtn, Priority.ALWAYS);
        lanBtn.setOnAction(e -> ServerBootstrapManager.getInstance().rediscoverLanAndConnect(
                res -> Platform.runLater(this::fillCurrentEndpointFields)));

        HBox actions = new HBox(8, connectBtn, lanBtn);
        serverPanel.getChildren().addAll(hostLabel, hostField, portsRow, actions);
    }

    private void handleConnectServer() {
        int hp = parseInt(httpPortField.getText(), 8080);
        int tp = parseInt(tcpPortField.getText(), 8888);
        ServerEndpoint cur = ServerEndpointConfig.getCurrent();
        ServerBootstrapManager.getInstance().connectToRemote(
                hostField.getText(), hp, tp, cur.udpPort(), cur.filePort(), true, null);
    }

    private void fillCurrentEndpointFields() {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        hostField.setText(ep.host());
        httpPortField.setText(String.valueOf(ep.httpPort()));
        tcpPortField.setText(String.valueOf(ep.tcpPort()));
    }

    private VBox buildFormCard() {
        VBox card = new VBox(10);
        card.getStyleClass().add("auth-card");
        card.setPadding(new Insets(22, 26, 22, 26));
        card.setMinWidth(440);
        card.setPrefWidth(470);
        card.setMaxWidth(480);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        formTitle.getStyleClass().add("title-lg");
        formSubtitle.getStyleClass().add("muted");
        formSubtitle.setWrapText(true);
        VBox headerBlock = new VBox(3, formTitle, formSubtitle);

        // Mode switcher (Đăng nhập / Đăng ký)
        HBox modeBar = new HBox(4);
        modeBar.getStyleClass().add("seg-group");
        configureSegButton(loginTab);
        configureSegButton(regTab);
        modeBar.getChildren().addAll(loginTab, regTab);

        // Role selector (chỉ hiện ở chế độ Đăng ký khi DB chưa có Admin nào)
        HBox roleBar = new HBox(4);
        roleBar.getStyleClass().add("seg-group");
        configureSegButton(custBtn);
        configureSegButton(adminBtn);
        roleBar.getChildren().addAll(custBtn, adminBtn);
        roleGroup = fieldGroup(new Label("Loại tài khoản"), roleBar);

        roleNoticeLabel.getStyleClass().add("auth-info-text");
        roleNoticeLabel.setWrapText(true);
        roleNoticeLabel.setMaxWidth(Double.MAX_VALUE);
        roleNoticeLabel.setMinHeight(Region.USE_PREF_SIZE);
        roleNoticeBox.setFillWidth(true);
        roleNoticeBox.getStyleClass().add("banner-info");
        roleNoticeBox.setVisible(false);
        roleNoticeBox.setManaged(false);

        fullNameField.setPromptText("VD: Nguyễn Văn An");
        fullNameField.setPrefHeight(36);
        VietnameseTelexIme.install(fullNameField);
        fullNameGroup = fieldGroup(new Label("Họ và tên"), fullNameField);

        usernameField.setPromptText("VD: nguyen_an — để trống sẽ tự tạo");
        usernameField.setPrefHeight(36);
        usernameGroup = fieldGroup(new Label("Username (tùy chọn)"), usernameField);

        staffIdField.setPromptText("VD: staff_an hoặc để trống nếu chưa có");
        staffIdField.setPrefHeight(36);
        staffIdGroup = fieldGroup(new Label("Mã nhân viên / ID"), staffIdField);

        emailField.setPrefHeight(36);
        VBox emailGroup = fieldGroup(emailLabel, emailField);

        loginEmailDraft = ServerEndpointConfig.getLocalConfig().get("last.email", "");
        emailField.setText(loginEmailDraft);

        VBox passwordGroup = fieldGroup(new Label("Mật khẩu"), passwordInput.container);
        confirmPasswordGroup = fieldGroup(new Label("Xác nhận mật khẩu"), confirmPasswordInput.container);

        errorLabel.getStyleClass().add("auth-error-text");
        errorLabel.setWrapText(true);
        errorLabel.setMaxWidth(Double.MAX_VALUE);
        errorLabel.setMinHeight(Region.USE_PREF_SIZE);
        errorBox.setFillWidth(true);
        errorBox.getStyleClass().add("banner-danger");
        errorBox.setVisible(false);
        errorBox.setManaged(false);

        submitBtn.getStyleClass().add("btn-primary");
        submitBtn.setMaxWidth(Double.MAX_VALUE);
        submitBtn.setPrefHeight(40);
        submitBtn.setDefaultButton(true);
        submitBtn.setOnAction(e -> handleSubmit());

        loginTab.setOnAction(e -> switchMode(false));
        regTab.setOnAction(e -> switchMode(true));
        custBtn.setOnAction(e -> switchRole("USER"));
        adminBtn.setOnAction(e -> switchRole("USER"));

        fullNameField.textProperty().addListener((o, ov, nv) -> clearValidationState());
        usernameField.textProperty().addListener((o, ov, nv) -> clearValidationState());
        staffIdField.textProperty().addListener((o, ov, nv) -> clearValidationState());
        emailField.textProperty().addListener((o, ov, nv) -> clearValidationState());
        passwordInput.masked.textProperty().addListener((o, ov, nv) -> clearValidationState());
        confirmPasswordInput.masked.textProperty().addListener((o, ov, nv) -> clearValidationState());

        syncUiState();

        card.getChildren().addAll(
                headerBlock,
                modeBar,
                roleGroup,
                roleNoticeBox,
                fullNameGroup,
                usernameGroup,
                staffIdGroup,
                emailGroup,
                passwordGroup,
                confirmPasswordGroup,
                errorBox,
                submitBtn
        );
        return card;
    }

    private void switchMode(boolean toRegister) {
        if (submitting || this.registerMode == toRegister) {
            return;
        }
        if (this.registerMode) {
            registerEmailDraft = emailField.getText();
            this.registerMode = false;
            emailField.setText(loginEmailDraft);
        } else {
            loginEmailDraft = emailField.getText();
            this.registerMode = true;
            emailField.setText(registerEmailDraft);
        }
        clearValidationState();
        syncUiState();
        if (formCardRef != null) {
            UiKit.animateViewEnter(formCardRef);
        }
    }

    private void switchRole(String role) {
        if (submitting || role.equals(this.selectedRole)) {
            return;
        }
        this.selectedRole = role;
        clearValidationState();
        syncUiState();
        UiKit.animateViewEnter(roleNoticeBox);
    }

    private void syncUiState() {
        applySegStyle(loginTab, !registerMode);
        applySegStyle(regTab, registerMode);
        selectedRole = "USER";
        setVisibleManaged(roleGroup, false);
        setVisibleManaged(roleNoticeBox, false);
        setVisibleManaged(staffIdGroup, false);

        if (!registerMode) {
            formTitle.setText("Chào mừng trở lại");
            formSubtitle.setText("Đăng nhập bằng email hoặc @username để nhắn tin và sử dụng Trợ lý AI.");
            setVisibleManaged(fullNameGroup, false);
            setVisibleManaged(usernameGroup, false);
            setVisibleManaged(confirmPasswordGroup, false);
            emailLabel.setText("Email hoặc @username");
            emailField.setPromptText("VD: @nguyen_an hoặc ten@gmail.com");
            passwordInput.setPrompt("Nhập mật khẩu");
        } else {
            formTitle.setText("Tạo tài khoản mới");
            formSubtitle.setText("Đăng ký nhanh để nhắn tin 1-1, tạo nhóm và dùng Trợ lý AI.");
            setVisibleManaged(fullNameGroup, true);
            setVisibleManaged(usernameGroup, true);
            setVisibleManaged(confirmPasswordGroup, true);
            passwordInput.setPrompt("Tạo mật khẩu (tối thiểu 4 ký tự)");
            emailLabel.setText("Email đăng ký");
            emailField.setPromptText("VD: nguyenvanan@gmail.com");
        }

        if (!submitting) {
            submitBtn.setText(registerMode ? "Tạo tài khoản & Vào hệ thống" : "Đăng nhập");
        }
    }

    private void refreshBootstrapStatus() {
        // Hệ thống đã hủy phân quyền cấp hệ thống: không còn luồng khởi tạo Admin.
        this.allowAdminBootstrap = false;
        this.bootstrapChecked = true;
        this.selectedRole = "USER";
        Platform.runLater(this::syncUiState);
    }

    private void handleSubmit() {
        if (submitting) {
            return;
        }
        clearValidationState();

        String email = emailField.getText().trim();
        String pwd = passwordInput.getText();
        String confirmPwd = confirmPasswordInput.getText();
        String fullName = fullNameField.getText().trim();
        String username = usernameField.getText().trim();
        String staffId = "CUSTOMER".equals(selectedRole) ? "" : staffIdField.getText().trim();

        if (registerMode && fullName.isEmpty()) {
            showError("Vui lòng nhập họ và tên khi đăng ký tài khoản mới.", fullNameField);
            return;
        }
        if (email.isEmpty() || pwd.isEmpty()) {
            List<Control> missing = new ArrayList<>();
            if (email.isEmpty()) missing.add(emailField);
            if (pwd.isEmpty()) {
                passwordInput.setErrorHighlight(true);
                missing.add(passwordInput.activeField());
            }
            showError("Vui lòng nhập đầy đủ email/tài khoản và mật khẩu.", missing.toArray(Control[]::new));
            return;
        }
        if (registerMode && pwd.length() < 4) {
            passwordInput.setErrorHighlight(true);
            showError("Mật khẩu cần tối thiểu 4 ký tự.", passwordInput.activeField());
            return;
        }
        if (registerMode && !pwd.equals(confirmPwd)) {
            confirmPasswordInput.setErrorHighlight(true);
            showError("Mật khẩu xác nhận không khớp.", confirmPasswordInput.activeField());
            return;
        }

        setSubmitting(true);

        final String role = "USER";
        final boolean isReg = registerMode;
        new Thread(() -> {
            PulseApiClient.AuthResponse res = isReg
                    ? apiClient.register(fullName, email, "", username, pwd, role, true)
                    : apiClient.login(email, pwd, "");
            Platform.runLater(() -> {
                setSubmitting(false);
                if (res.success() && res.session() != null) {
                    ServerEndpointConfig.getLocalConfig().set("last.email", email);
                    onAuthenticated.accept(res.session());
                } else {
                    String errMsg = (res.errorMessage() == null || res.errorMessage().isBlank())
                            ? "Xác thực thất bại. Vui lòng thử lại."
                            : res.errorMessage();
                    showError(errMsg);
                }
            });
        }, "pulsedesk-auth").start();
    }

    private void setSubmitting(boolean busy) {
        this.submitting = busy;
        loginTab.setDisable(busy);
        regTab.setDisable(busy);
        custBtn.setDisable(busy);
        adminBtn.setDisable(busy);
        fullNameField.setDisable(busy);
        usernameField.setDisable(busy);
        staffIdField.setDisable(busy);
        emailField.setDisable(busy);
        passwordInput.setDisabled(busy);
        confirmPasswordInput.setDisabled(busy);
        submitBtn.setDisable(busy);
        submitBtn.setText(busy
                ? (registerMode ? "Đang tạo tài khoản..." : "Đang đăng nhập...")
                : (registerMode ? "Tạo tài khoản & Vào hệ thống" : "Đăng nhập"));
    }

    private void showError(String message, Control... invalidFields) {
        errorLabel.setText(message);
        setVisibleManaged(errorBox, true);
        Control firstTarget = null;
        for (Control c : invalidFields) {
            if (c != null) {
                if (!c.getStyleClass().contains("input-error")) {
                    c.getStyleClass().add("input-error");
                }
                if (firstTarget == null) {
                    firstTarget = c;
                }
            }
        }
        if (firstTarget != null) {
            firstTarget.requestFocus();
        }
    }

    private void clearValidationState() {
        errorLabel.setText("");
        setVisibleManaged(errorBox, false);
        fullNameField.getStyleClass().remove("input-error");
        usernameField.getStyleClass().remove("input-error");
        staffIdField.getStyleClass().remove("input-error");
        emailField.getStyleClass().remove("input-error");
        passwordInput.setErrorHighlight(false);
        confirmPasswordInput.setErrorHighlight(false);
    }

    private void updateHealthBadge(HealthStatusDto snap) {
        String detail = snap.detailMessage() == null ? "" : snap.detailMessage().trim();
        serverBadge.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");
        serverBadge.getStyleClass().removeAll(List.of("lg-text-success", "lg-text-warning", "lg-text-accent", "lg-text-danger"));
        if (snap.serverUp() && snap.sqliteConnected()) {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.getStyleClass().add("lg-text-success");
        } else if (snap.serverUp()) {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.getStyleClass().add("lg-text-warning");
        } else if (detail.isEmpty()) {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.getStyleClass().add("lg-text-accent");
        } else {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.getStyleClass().add("lg-text-danger");
        }
        serverDetail.setText(detail);
        setVisibleManaged(serverDetail, !detail.isEmpty());
        if (snap.serverUp() && snap.sqliteConnected()) {
            String curEp = ServerEndpointConfig.apiRoot();
            if (!bootstrapChecked || !curEp.equals(lastBootstrapEndpoint)) {
                lastBootstrapEndpoint = curEp;
                refreshBootstrapStatus();
            }
        }
    }

    private static void configureSegButton(Button btn) {
        btn.setMinWidth(Region.USE_PREF_SIZE);
        btn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(btn, Priority.ALWAYS);
    }

    private static void applySegStyle(Button btn, boolean active) {
        if (active) {
            btn.getStyleClass().setAll("button", "seg-btn", "seg-btn-active");
        } else {
            btn.getStyleClass().setAll("button", "seg-btn");
        }
    }

    private static VBox fieldGroup(Label label, Node input) {
        label.getStyleClass().add("field-label");
        VBox group = new VBox(4, label, input);
        group.setFillWidth(true);
        return group;
    }

    private static void setVisibleManaged(Node node, boolean show) {
        node.setVisible(show);
        node.setManaged(show);
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static final class PasswordInput {
        private final StackPane container = new StackPane();
        private final PasswordField masked = new PasswordField();
        private final TextField plain = new TextField();
        private final Button toggleBtn = new Button("Hiện");
        private boolean showing = false;

        PasswordInput(String prompt) {
            masked.getStyleClass().add("password-input");
            plain.getStyleClass().add("password-input");
            masked.setPrefHeight(36);
            plain.setPrefHeight(36);
            setPrompt(prompt);

            masked.textProperty().bindBidirectional(plain.textProperty());
            setVisibleManaged(plain, false);

            toggleBtn.getStyleClass().setAll("button", "password-toggle-btn");
            toggleBtn.setFocusTraversable(false);
            StackPane.setAlignment(toggleBtn, Pos.CENTER_RIGHT);
            StackPane.setMargin(toggleBtn, new Insets(0, 8, 0, 0));

            toggleBtn.setOnAction(e -> {
                showing = !showing;
                setVisibleManaged(masked, !showing);
                setVisibleManaged(plain, showing);
                toggleBtn.setText(showing ? "Ẩn" : "Hiện");
                TextInputControl target = activeField();
                target.requestFocus();
                target.positionCaret(target.getText() == null ? 0 : target.getText().length());
            });

            container.getChildren().addAll(masked, plain, toggleBtn);
        }

        void setPrompt(String prompt) {
            masked.setPromptText(prompt);
            plain.setPromptText(prompt);
        }

        String getText() {
            String t = masked.getText();
            return t == null ? "" : t;
        }

        TextInputControl activeField() {
            return showing ? plain : masked;
        }

        void setErrorHighlight(boolean error) {
            if (error) {
                if (!masked.getStyleClass().contains("input-error")) masked.getStyleClass().add("input-error");
                if (!plain.getStyleClass().contains("input-error")) plain.getStyleClass().add("input-error");
            } else {
                masked.getStyleClass().remove("input-error");
                plain.getStyleClass().remove("input-error");
            }
        }

        void setDisabled(boolean disabled) {
            masked.setDisable(disabled);
            plain.setDisable(disabled);
            toggleBtn.setDisable(disabled);
        }
    }
}
