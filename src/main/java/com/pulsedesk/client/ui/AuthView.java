package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.HealthStatusDto;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.ServerBootstrapManager;
import com.pulsedesk.client.service.ServerEndpointConfig;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;

import java.io.InputStream;
import java.util.function.Consumer;

/**
 * Màn hình Đăng nhập / Đăng ký 3 vai trò + thanh cấu hình Đổi máy chủ / Tự tìm trong LAN.
 */
public class AuthView extends StackPane {

    private final PulseApiClient apiClient;
    private final Consumer<UserSession> onAuthenticated;
    private final Consumer<HealthStatusDto> healthListener;

    private String selectedRole = "CUSTOMER";
    private boolean registerMode = false;

    private final Label serverBadge = new Label("Đang tìm máy chủ...");
    private final Label serverDetail = new Label("");
    private final Label errorLabel = new Label("");
    private final Button submitBtn = new Button("Đăng nhập");
    private final TextField fullNameField = new TextField();
    private final TextField staffIdField = new TextField();
    private final TextField emailField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final VBox registerExtras = new VBox(8);

    private final TextField hostField = new TextField();
    private final TextField httpPortField = new TextField();
    private final TextField tcpPortField = new TextField();
    private final VBox serverPanel = new VBox(8);

    public AuthView(PulseApiClient apiClient, Consumer<UserSession> onAuthenticated) {
        this.apiClient = apiClient;
        this.onAuthenticated = onAuthenticated;

        setPadding(new Insets(28));
        setStyle("-fx-background-color: linear-gradient(to bottom right, #EFF6FF, #F8FAFC, #ECFEFF);");

        HBox layout = new HBox(28);
        layout.setAlignment(Pos.CENTER);
        layout.setMaxWidth(980);

        VBox brandCard = buildBrandPane();
        VBox formCard = buildFormCard();
        HBox.setHgrow(brandCard, Priority.ALWAYS);
        layout.getChildren().addAll(brandCard, formCard);
        getChildren().add(layout);

        this.healthListener = snap -> Platform.runLater(() -> updateHealthBadge(snap));
        ServerBootstrapManager.getInstance().addListener(healthListener);
        sceneProperty().addListener((obs, oldS, newS) -> {
            if (newS == null) {
                ServerBootstrapManager.getInstance().removeListener(healthListener);
            }
        });
    }

    private VBox buildBrandPane() {
        VBox box = new VBox(16);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setPadding(new Insets(24));
        box.setMaxWidth(420);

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
        appName.setStyle("-fx-font-size: 30px; -fx-font-weight: bold; -fx-text-fill: #0F172A;");
        Label appTag = new Label("Trung tâm CSKH & Tư vấn nội bộ");
        appTag.setStyle("-fx-font-size: 14px; -fx-text-fill: #475569;");
        titles.getChildren().addAll(appName, appTag);
        header.getChildren().add(titles);

        Label desc = new Label("Kết nối khách hàng, nhân viên hỗ trợ và quản trị viên trên cùng một nền tảng trò chuyện thời gian thực, an toàn và thông minh.");
        desc.setWrapText(true);
        desc.setStyle("-fx-font-size: 13.5px; -fx-text-fill: #334155; -fx-line-spacing: 3;");

        VBox highlights = new VBox(9);
        highlights.getChildren().addAll(
                bullet("Điều phối ca trực & khóa hội thoại chống trùng lặp"),
                bullet("Trợ lý AI giải đáp 24/7 & gợi ý trả lời lịch sự"),
                bullet("Chống tin rác tự động & kiểm duyệt ngôn từ tức thời"),
                bullet("Quy trình duyệt xuất hóa đơn PDF gửi thẳng vào chat")
        );

        VBox statusBox = new VBox(4);
        statusBox.getStyleClass().add("card");
        statusBox.setPadding(new Insets(12, 14, 12, 14));
        serverBadge.setStyle("-fx-font-weight: bold; -fx-font-size: 12.5px;");
        serverDetail.getStyleClass().add("caption");
        serverDetail.setWrapText(true);

        Button toggleServerBtn = new Button("Đổi máy chủ / Tìm LAN");
        toggleServerBtn.getStyleClass().add("btn-ghost");
        toggleServerBtn.setOnAction(e -> {
            boolean show = !serverPanel.isVisible();
            serverPanel.setVisible(show);
            serverPanel.setManaged(show);
            if (show) fillCurrentEndpointFields();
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
        dot.setStyle("-fx-text-fill: #2563EB; -fx-font-size: 10px;");
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        lbl.setStyle("-fx-text-fill: #334155; -fx-font-size: 13px;");
        row.getChildren().addAll(dot, lbl);
        return row;
    }

    private void buildServerConfigPanel() {
        serverPanel.setVisible(false);
        serverPanel.setManaged(false);
        serverPanel.setPadding(new Insets(8, 0, 0, 0));

        hostField.setPromptText("VD: 192.168.1.50 hoặc 127.0.0.1");
        httpPortField.setPromptText("8080");
        httpPortField.setPrefWidth(72);
        tcpPortField.setPromptText("8888");
        tcpPortField.setPrefWidth(72);

        HBox portsRow = new HBox(8,
                new Label("HTTP:"), httpPortField,
                new Label("Chat:"), tcpPortField);
        portsRow.setAlignment(Pos.CENTER_LEFT);

        Button connectBtn = new Button("Kết nối");
        connectBtn.getStyleClass().add("btn-primary");
        connectBtn.setOnAction(e -> {
            int hp = parseInt(httpPortField.getText(), 8080);
            int tp = parseInt(tcpPortField.getText(), 8888);
            ServerEndpoint cur = ServerEndpointConfig.getCurrent();
            ServerBootstrapManager.getInstance().connectToRemote(
                    hostField.getText(), hp, tp, cur.udpPort(), cur.filePort(), true, null);
        });

        Button lanBtn = new Button("Tự tìm trong LAN");
        lanBtn.getStyleClass().add("btn-secondary");
        lanBtn.setOnAction(e -> ServerBootstrapManager.getInstance().rediscoverLanAndConnect(
                res -> Platform.runLater(this::fillCurrentEndpointFields)));

        HBox actions = new HBox(8, connectBtn, lanBtn);
        serverPanel.getChildren().addAll(new Label("Địa chỉ máy chủ:"), hostField, portsRow, actions);
    }

    private void fillCurrentEndpointFields() {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        hostField.setText(ep.host());
        httpPortField.setText(String.valueOf(ep.httpPort()));
        tcpPortField.setText(String.valueOf(ep.tcpPort()));
    }

    private VBox buildFormCard() {
        VBox card = new VBox(14);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(28));
        card.setPrefWidth(430);
        card.setMaxWidth(450);

        // Toggle Login / Register
        HBox modeBar = new HBox(8);
        Button loginTab = new Button("Đăng nhập");
        Button regTab = new Button("Đăng ký tài khoản");
        loginTab.setMaxWidth(Double.MAX_VALUE);
        regTab.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(loginTab, Priority.ALWAYS);
        HBox.setHgrow(regTab, Priority.ALWAYS);
        modeBar.getChildren().addAll(loginTab, regTab);

        // Role selector
        HBox roleBar = new HBox(6);
        Button custBtn = new Button("Khách hàng");
        Button staffBtn = new Button("Nhân viên CSKH");
        Button adminBtn = new Button("Quản trị viên");
        for (Button b : new Button[]{custBtn, staffBtn, adminBtn}) {
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
        }
        roleBar.getChildren().addAll(custBtn, staffBtn, adminBtn);

        Runnable syncTabs = () -> {
            loginTab.getStyleClass().setAll(registerMode ? "seg-btn" : "seg-btn-active");
            regTab.getStyleClass().setAll(registerMode ? "seg-btn-active" : "seg-btn");
            custBtn.getStyleClass().setAll("CUSTOMER".equals(selectedRole) ? "seg-btn-active" : "seg-btn");
            staffBtn.getStyleClass().setAll("STAFF".equals(selectedRole) ? "seg-btn-active" : "seg-btn");
            adminBtn.getStyleClass().setAll("ADMIN".equals(selectedRole) ? "seg-btn-active" : "seg-btn");
            registerExtras.setVisible(registerMode);
            registerExtras.setManaged(registerMode);
            submitBtn.setText(registerMode ? "Tạo tài khoản & Vào hệ thống" : "Đăng nhập");
            errorLabel.setText("");
        };

        loginTab.setOnAction(e -> { registerMode = false; syncTabs.run(); });
        regTab.setOnAction(e -> { registerMode = true; syncTabs.run(); });
        custBtn.setOnAction(e -> { selectedRole = "CUSTOMER"; syncTabs.run(); });
        staffBtn.setOnAction(e -> { selectedRole = "STAFF"; syncTabs.run(); });
        adminBtn.setOnAction(e -> { selectedRole = "ADMIN"; syncTabs.run(); });

        fullNameField.setPromptText("Họ và tên đầy đủ");
        staffIdField.setPromptText("Mã nhân viên (tùy chọn cho khách hàng)");
        registerExtras.getChildren().addAll(
                new Label("Họ và tên"), fullNameField,
                new Label("Mã định danh / Mã nhân viên"), staffIdField
        );

        emailField.setPromptText("Email hoặc mã nhân viên");
        passwordField.setPromptText("Nhập mật khẩu");

        String rememberedEmail = ServerEndpointConfig.getLocalConfig().get("last.email", "");
        if (!rememberedEmail.isEmpty()) emailField.setText(rememberedEmail);

        errorLabel.setWrapText(true);
        errorLabel.setStyle("-fx-text-fill: #DC2626; -fx-font-size: 12px;");

        submitBtn.getStyleClass().add("btn-primary");
        submitBtn.setMaxWidth(Double.MAX_VALUE);
        submitBtn.setPrefHeight(40);
        submitBtn.setDefaultButton(true);
        submitBtn.setOnAction(e -> handleSubmit());

        syncTabs.run();

        card.getChildren().addAll(
                new Label("Chào mừng trở lại") {{ getStyleClass().add("title-lg"); }},
                new Label("Chọn vai trò để tiếp tục truy cập PulseDesk") {{ getStyleClass().add("muted"); }},
                modeBar,
                new Label("Vai trò"),
                roleBar,
                registerExtras,
                new Label("Email / Tài khoản"),
                emailField,
                new Label("Mật khẩu"),
                passwordField,
                errorLabel,
                submitBtn
        );
        return card;
    }

    private void handleSubmit() {
        String email = emailField.getText().trim();
        String pwd = passwordField.getText();
        String fullName = fullNameField.getText().trim();
        String staffId = staffIdField.getText().trim();

        if (email.isEmpty() || pwd.isEmpty()) {
            errorLabel.setText("Vui lòng nhập đầy đủ email/tài khoản và mật khẩu.");
            return;
        }
        if (registerMode && fullName.isEmpty()) {
            errorLabel.setText("Vui lòng nhập họ và tên khi đăng ký tài khoản mới.");
            return;
        }

        submitBtn.setDisable(true);
        errorLabel.setText("");

        final String role = selectedRole;
        final boolean isReg = registerMode;
        new Thread(() -> {
            PulseApiClient.AuthResponse res = isReg
                    ? apiClient.register(fullName, email, staffId, pwd, role, true)
                    : apiClient.login(email, pwd, role);
            Platform.runLater(() -> {
                submitBtn.setDisable(false);
                if (res.success() && res.session() != null) {
                    ServerEndpointConfig.getLocalConfig().set("last.email", email);
                    onAuthenticated.accept(res.session());
                } else {
                    errorLabel.setText(res.errorMessage());
                }
            });
        }, "pulsedesk-auth").start();
    }

    private void updateHealthBadge(HealthStatusDto snap) {
        if (snap.serverUp() && snap.sqliteConnected()) {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.setStyle("-fx-text-fill: #059669; -fx-font-weight: bold; -fx-font-size: 12.5px;");
        } else if (snap.serverUp()) {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.setStyle("-fx-text-fill: #D97706; -fx-font-weight: bold; -fx-font-size: 12.5px;");
        } else {
            serverBadge.setText("● " + snap.summaryText());
            serverBadge.setStyle("-fx-text-fill: #DC2626; -fx-font-weight: bold; -fx-font-size: 12.5px;");
        }
        serverDetail.setText(snap.detailMessage() == null ? "" : snap.detailMessage());
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
