package com.pulsedesk.client;

import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import com.pulsedesk.client.service.ServerBootstrapManager;
import com.pulsedesk.client.service.UdpHeartbeatClient;
import com.pulsedesk.client.service.UdpMulticastClient;
import com.pulsedesk.client.ui.AuthView;
import com.pulsedesk.client.ui.MainWorkspaceView;
import com.pulsedesk.client.ui.UiKit;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.stage.Stage;

import java.io.InputStream;

/**
 * Ứng dụng Desktop Java 17 + JavaFX chính của PulseDesk (kiến trúc MVC).
 */
public class PulseDeskApp extends Application {

    private final PulseApiClient apiClient = new PulseApiClient();
    private final PulseTcpClient tcpClient = new PulseTcpClient();
    private final UdpHeartbeatClient udpClient = new UdpHeartbeatClient();
    private final UdpMulticastClient multicastClient = new UdpMulticastClient();
    private Stage primaryStage;
    private MainWorkspaceView currentWorkspace;

    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        stage.setTitle("PulseDesk — Hệ thống CSKH & Tư vấn nội bộ");
        stage.setMinWidth(1040);
        stage.setMinHeight(680);

        try (InputStream logoStream = getClass().getResourceAsStream("/assets/logo.png")) {
            if (logoStream != null) {
                stage.getIcons().add(new Image(logoStream));
            }
        } catch (Exception ignored) {
        }

        ServerBootstrapManager.getInstance().startIfNeeded();
        showAuthScreen();
        stage.show();
    }

    private void showAuthScreen() {
        if (currentWorkspace != null) {
            currentWorkspace.dispose();
            currentWorkspace = null;
        }
        tcpClient.disconnect();
        udpClient.stop();
        multicastClient.stop();

        AuthView authView = new AuthView(apiClient, this::onAuthenticated);
        Scene scene = createStyledScene(authView, 1120, 740);
        primaryStage.setScene(scene);
        primaryStage.setTitle("PulseDesk — Đăng nhập");
    }

    private void onAuthenticated(UserSession session) {
        Platform.runLater(() -> {
            tcpClient.connect(session);
            udpClient.start(session.canonicalKey());
            multicastClient.start(session.role());

            currentWorkspace = new MainWorkspaceView(
                    primaryStage,
                    session,
                    apiClient,
                    tcpClient,
                    multicastClient,
                    () -> {
                        new Thread(apiClient::logout, "pulsedesk-logout").start();
                        showAuthScreen();
                    }
            );
            Scene scene = createStyledScene(currentWorkspace, 1280, 800);
            primaryStage.setScene(scene);
            String handle = session.displayHandle().isEmpty() ? "" : " (" + session.displayHandle() + ")";
            primaryStage.setTitle("PulseDesk — " + session.bestDisplayName() + handle);
        });
    }

    private Scene createStyledScene(javafx.scene.Parent root, double width, double height) {
        Scene scene = new Scene(root, width, height);
        var cssUrl = getClass().getResource("/styles/pulsedesk.css");
        if (cssUrl != null) {
            scene.getStylesheets().add(cssUrl.toExternalForm());
        }
        UiKit.enhanceScene(scene);
        return scene;
    }

    @Override
    public void stop() {
        if (currentWorkspace != null) {
            currentWorkspace.dispose();
        }
        tcpClient.disconnect();
        udpClient.stop();
        multicastClient.stop();
        ServerBootstrapManager.getInstance().shutdownIfOwned();
    }
}
