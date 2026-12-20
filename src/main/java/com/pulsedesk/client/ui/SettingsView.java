package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.HealthStatusDto;
import com.pulsedesk.client.model.ServerEndpoint;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import com.pulsedesk.client.service.ServerBootstrapManager;
import com.pulsedesk.client.service.ServerEndpointConfig;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;

/**
 * Màn hình Cài đặt kết nối máy chủ, trạng thái sức khỏe hệ thống và tạo tài khoản (chỉ Admin).
 */
public class SettingsView extends ScrollPane {

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final PulseTcpClient tcpClient;

    private final TextField hostField = new TextField();
    private final TextField httpPortField = new TextField();
    private final TextField tcpPortField = new TextField();
    private final TextField udpPortField = new TextField();
    private final TextField filePortField = new TextField();
    private final Label feedbackLabel = new Label("");

    private final Label serverCardVal = new Label("—");
    private final Label tcpCardVal = new Label("—");
    private final Label sqliteCardVal = new Label("—");
    private final Label mlCardVal = new Label("—");

    public SettingsView(Stage ownerStage, UserSession session, PulseApiClient apiClient, PulseTcpClient tcpClient) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.tcpClient = tcpClient;

        setFitToWidth(true);
        setStyle("-fx-background-color: #F4F7FB;");

        VBox content = new VBox(14);
        content.setPadding(new Insets(18));

        Label title = new Label("Cài đặt kết nối & Hệ thống");
        title.getStyleClass().add("title-md");

        // Health cards
        GridPane cards = new GridPane();
        cards.setHgap(10);
        cards.setVgap(10);
        cards.add(statusCard("Máy chủ chính", serverCardVal), 0, 0);
        cards.add(statusCard("Kênh nhắn tin", tcpCardVal), 1, 0);
        cards.add(statusCard("CSDL SQLite", sqliteCardVal), 2, 0);
        cards.add(statusCard("Dịch vụ phân loại ML", mlCardVal), 3, 0);

        // Connection form
        VBox form = new VBox(10);
        form.getStyleClass().add("card");
        form.setPadding(new Insets(16));
        fillFields();

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.add(new Label("IP / Tên máy chủ:"), 0, 0);
        grid.add(hostField, 1, 0, 3, 1);
        grid.add(new Label("Cổng HTTP:"), 0, 1);
        grid.add(httpPortField, 1, 1);
        grid.add(new Label("Cổng Chat:"), 2, 1);
        grid.add(tcpPortField, 3, 1);
        grid.add(new Label("Cổng Trực tuyến:"), 0, 2);
        grid.add(udpPortField, 1, 2);
        grid.add(new Label("Cổng Truyền tệp:"), 2, 2);
        grid.add(filePortField, 3, 2);

        Button applyBtn = new Button("Áp dụng & Kết nối lại");
        applyBtn.getStyleClass().add("btn-primary");
        applyBtn.setOnAction(e -> applyAndReconnect());

        Button lanBtn = new Button("Tự tìm trong LAN");
        lanBtn.getStyleClass().add("btn-secondary");
        lanBtn.setOnAction(e -> {
            feedbackLabel.setText("Đang quét mạng LAN...");
            ServerBootstrapManager.getInstance().rediscoverLanAndConnect(res -> Platform.runLater(() -> {
                fillFields();
                updateHealthCards(res);
                feedbackLabel.setText(res.summaryText());
                if (res.serverUp()) tcpClient.connect(session);
            }));
        });

        Button checkBtn = new Button("Kiểm tra trạng thái");
        checkBtn.getStyleClass().add("btn-ghost");
        checkBtn.setOnAction(e -> ServerBootstrapManager.getInstance().checkHealthNow(res ->
                Platform.runLater(() -> updateHealthCards(res))));

        HBox actions = new HBox(8, applyBtn, lanBtn, checkBtn);
        feedbackLabel.getStyleClass().add("caption");
        form.getChildren().addAll(new Label("Địa chỉ máy chủ PulseDesk") {{ getStyleClass().add("title-md"); }},
                grid, actions, feedbackLabel);

        content.getChildren().addAll(title, cards, form);

        if (session.isAdmin()) {
            VBox adminCard = new VBox(8);
            adminCard.getStyleClass().add("card");
            adminCard.setPadding(new Insets(16));
            Label aTitle = new Label("Quản trị tài khoản nội bộ");
            aTitle.getStyleClass().add("title-md");
            Label aSub = new Label("Chỉ Quản trị viên có quyền tạo thêm tài khoản Nhân viên CSKH hoặc Quản trị viên mới.");
            aSub.getStyleClass().add("muted");
            Button createBtn = new Button("+ Tạo tài khoản Nhân viên / Quản trị");
            createBtn.getStyleClass().add("btn-primary");
            createBtn.setOnAction(e -> openCreateAccountDialog());
            adminCard.getChildren().addAll(aTitle, aSub, createBtn);
            content.getChildren().add(adminCard);
        }

        setContent(content);
        updateHealthCards(ServerBootstrapManager.getInstance().getCurrentStatus());
        ServerBootstrapManager.getInstance().checkHealthNow(res -> Platform.runLater(() -> updateHealthCards(res)));
    }

    private void fillFields() {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        hostField.setText(ep.host());
        httpPortField.setText(String.valueOf(ep.httpPort()));
        tcpPortField.setText(String.valueOf(ep.tcpPort()));
        udpPortField.setText(String.valueOf(ep.udpPort()));
        filePortField.setText(String.valueOf(ep.filePort()));
    }

    private void applyAndReconnect() {
        feedbackLabel.setText("Đang kết nối lại...");
        ServerBootstrapManager.getInstance().connectToRemote(
                hostField.getText(),
                parseInt(httpPortField.getText(), 8080),
                parseInt(tcpPortField.getText(), 8888),
                parseInt(udpPortField.getText(), 8889),
                parseInt(filePortField.getText(), 8890),
                true,
                res -> Platform.runLater(() -> {
                    updateHealthCards(res);
                    feedbackLabel.setText(res.summaryText());
                    if (res.serverUp()) tcpClient.connect(session);
                })
        );
    }

    private void updateHealthCards(HealthStatusDto s) {
        serverCardVal.setText(s.serverUp() ? "Hoạt động" : "Mất kết nối");
        serverCardVal.setStyle("-fx-font-weight: bold; -fx-text-fill: " + (s.serverUp() ? "#059669" : "#DC2626") + ";");

        boolean tcpUp = tcpClient.isConnected();
        tcpCardVal.setText(tcpUp ? "Đang kết nối" : "Chưa kết nối");
        tcpCardVal.setStyle("-fx-font-weight: bold; -fx-text-fill: " + (tcpUp ? "#059669" : "#D97706") + ";");

        sqliteCardVal.setText(s.sqliteConnected() ? "Sẵn sàng" : "Chưa sẵn sàng");
        sqliteCardVal.setStyle("-fx-font-weight: bold; -fx-text-fill: " + (s.sqliteConnected() ? "#059669" : "#DC2626") + ";");

        mlCardVal.setText(s.mlServiceOnline() ? "Đang chạy" : "Dự phòng Java");
        mlCardVal.setStyle("-fx-font-weight: bold; -fx-text-fill: " + (s.mlServiceOnline() ? "#059669" : "#475569") + ";");
    }

    private VBox statusCard(String title, Label value) {
        VBox box = new VBox(4);
        box.getStyleClass().add("card");
        box.setPadding(new Insets(12));
        box.setPrefWidth(190);
        Label t = new Label(title);
        t.getStyleClass().add("caption");
        value.setStyle("-fx-font-size: 14px; -fx-font-weight: bold;");
        box.getChildren().addAll(t, value);
        return box;
    }

    private void openCreateAccountDialog() {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Tạo tài khoản Nhân viên / Quản trị");

        TextField nameF = new TextField();
        TextField emailF = new TextField();
        TextField staffIdF = new TextField();
        PasswordField pwdF = new PasswordField();
        ComboBox<String> roleBox = new ComboBox<>();
        roleBox.getItems().addAll("STAFF", "ADMIN");
        roleBox.setValue("STAFF");
        Label status = new Label("");
        status.setWrapText(true);

        Button save = new Button("Tạo tài khoản");
        save.getStyleClass().add("btn-primary");
        save.setOnAction(e -> new Thread(() -> {
            var res = apiClient.register(nameF.getText(), emailF.getText(), staffIdF.getText(), pwdF.getText(), roleBox.getValue(), false);
            Platform.runLater(() -> status.setText(res.success()
                    ? "Đã tạo thành công tài khoản " + res.session().email() + "!"
                    : res.errorMessage()));
        }, "pulsedesk-admin-create").start());

        VBox root = new VBox(8,
                new Label("Họ và tên"), nameF,
                new Label("Email"), emailF,
                new Label("Mã nhân viên"), staffIdF,
                new Label("Mật khẩu"), pwdF,
                new Label("Vai trò"), roleBox,
                save, status
        );
        root.setPadding(new Insets(16));
        Scene sc = new Scene(root, 400, 420);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        d.setScene(sc);
        d.show();
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
