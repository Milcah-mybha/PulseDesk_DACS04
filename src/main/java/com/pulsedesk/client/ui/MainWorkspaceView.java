package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.RegisteredUserDto;
import com.pulsedesk.client.model.SupportLockDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.LinuxDesktopNotifier;
import com.pulsedesk.client.service.LocalClientConfig;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import com.pulsedesk.client.service.ServerEndpointConfig;
import com.pulsedesk.client.service.UdpMulticastClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.animation.PauseTransition;
import javafx.animation.TranslateTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Popup;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.util.*;

/**
 * Không gian làm việc chính 3 cột kiểu Zalo kính mờ ánh sáng (UI/UX Pro Max):
 * 1. Cột icon xanh Zalo bên trái (66px): Avatar, Tin nhắn, Trợ lý AI, Kho tri thức / Chính sách, Cài đặt, Đăng xuất.
 * 2. Cột danh sách hội thoại kính mờ (308px): Tìm kiếm, Tạo/Vào nhóm, Ca trực gọn, Tab Tất cả / Nhóm / Spam.
 * 3. Vùng hiển thị kính mờ bên phải: Trò chuyện, Trợ lý AI 24/7, Trung tâm Tri thức, Chính sách, Cài đặt.
 */
public class MainWorkspaceView extends StackPane {

    private enum SidebarTab { CHATS, GROUPS, SPAM }
    private enum NavSection { CHAT, AI, SETTINGS }

    private final Stage ownerStage;
    private UserSession session;
    private final PulseApiClient apiClient;
    private final PulseTcpClient tcpClient;
    private final Runnable onLogout;

    private SidebarTab activeTab = SidebarTab.CHATS;
    private NavSection activeNav = NavSection.CHAT;

    private final List<ConversationItem> allConversations = new ArrayList<>();
    private final List<ConversationItem> syncedGroups = new ArrayList<>();
    private final List<RegisteredUserDto> directoryUsers = new ArrayList<>();
    private final Map<String, RegisteredUserDto> userByKey = new HashMap<>();
    private final ObservableList<ConversationItem> displayedItems = FXCollections.observableArrayList();
    private final ListView<ConversationItem> listView = new ListView<>(displayedItems);
    private boolean syncingSelection = false;

    private final TextField searchField = new TextField();
    private final PauseTransition userSearchDebounce = new PauseTransition(Duration.millis(250));
    private final Label listPlaceholderTitle = new Label("Chưa có đoạn chat nào");
    private final Label listPlaceholderSub = new Label("Tìm tên hoặc @username ở ô phía trên để bắt đầu nhắn tin.");
    private final Circle connIndicatorDot = new Circle(4.5, Color.web("#F59E0B"));
    private final Label connDotText = new Label("Đang kết nối");
    private final Button tabChatsBtn = new Button("Tất cả");
    private final Button tabGroupsBtn = new Button("Nhóm");
    private final Button tabSpamBtn = new Button("Spam (0)");

    private static final double DOCK_TAB_WIDTH = 78.0;

    private final Button sidebarToggleBtn = new Button();
    private final Button dockChatBtn = new Button();
    private final Button dockAiBtn = new Button();
    private final Button dockSettingsBtn = new Button();
    private final Region dockIndicator = new Region();
    private final Button aiOrbBtn = new Button();

    private double currentDockTabWidth = DOCK_TAB_WIDTH;
    private boolean compactMode = false;
    private boolean compactShowSidebar = false;

    private final Region segThumb = new Region();
    private final StackPane segTrack = new StackPane();

    private final Button imePillBtn = new Button();
    private final Button lightDarkBtn = new Button();
    private final Button themePickerBtn = new Button();
    private final Button avatarMenuBtn = new Button();
    private final StackPane avatarSlot = new StackPane();
    private final Button createGrpBtn = new Button();
    private final Button joinGrpBtn = new Button();
    private final StackPane searchIconSlot = new StackPane();
    private final Button clearSearchBtn = new Button();
    private final StackPane rightStage = new StackPane();
    private final VBox convPanel;
    private final VBox rightColumn;
    private final HBox shell;
    private final StackPane backdropRoot;

    private final Popup themePopup = new Popup();
    private final VBox themePopupBox = new VBox(10);
    private final VBox popupScaleSection = new VBox(5);
    private final Slider popupScaleSlider = new Slider(GlassThemeManager.MIN_UI_SCALE, GlassThemeManager.MAX_UI_SCALE, GlassThemeManager.DEFAULT_UI_SCALE);
    private final Label popupScaleValueLbl = new Label("100%");
    private boolean syncingScaleUi = false;

    private final java.util.function.Consumer<Boolean> imeListener = enabled -> Platform.runLater(this::syncImeButton);
    private final Runnable themeListener = () -> Platform.runLater(this::applyThemeState);
    private final Runnable scaleListener = () -> Platform.runLater(this::syncPopupScaleControls);

    private final ChatPaneView chatPane;
    private final AiAssistantView aiView;
    private final SettingsView settingsView;

    private final PulseTcpClient.TcpListener tcpListener;
    private final UdpMulticastClient multicastClient;
    private final LinuxDesktopNotifier desktopNotifier = new LinuxDesktopNotifier();
    private final java.util.function.Consumer<UdpMulticastClient.MulticastAnnouncementItem> multicastListener =
            item -> Platform.runLater(() -> showMulticastBanner(item));
    private final HBox multicastBanner = new HBox(10);
    private final Label multicastBannerLabel = new Label("");

    public MainWorkspaceView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Runnable onLogout
    ) {
        this(ownerStage, session, apiClient, tcpClient, null, onLogout);
    }

    public MainWorkspaceView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            UdpMulticastClient multicastClient,
            Runnable onLogout
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.tcpClient = tcpClient;
        this.multicastClient = multicastClient;
        this.onLogout = onLogout;
        setMinSize(0, 0);

        this.chatPane = new ChatPaneView(
                ownerStage,
                session,
                apiClient,
                tcpClient,
                this::refreshData,
                () -> new ArrayList<>(directoryUsers),
                this::applyFilter,
                this::handleConversationRemoved,
                () -> new ArrayList<>(allConversations)
        );
        this.aiView = new AiAssistantView(ownerStage, session, apiClient);
        this.chatPane.setOnOpenSourceCitation(this::openCitationSource);
        this.settingsView = new SettingsView(
                ownerStage,
                session,
                apiClient,
                tcpClient,
                this::handleSessionUpdated,
                () -> {
                    chatPane.applyPreferences();
                    applyFilter();
                },
                this::openConversationFromSettings,
                onLogout
        );

        this.convPanel = buildConversationPanel();

        rightStage.getChildren().setAll(chatPane);
        rightStage.setStyle("-fx-background-color: transparent;");
        rightStage.setMinWidth(0);
        VBox.setVgrow(rightStage, Priority.ALWAYS);

        HBox floatingDock = buildBottomFloatingDock();
        this.rightColumn = new VBox(10, rightStage, floatingDock);
        rightColumn.setAlignment(Pos.CENTER);
        rightColumn.setStyle("-fx-background-color: transparent;");
        rightColumn.setMinWidth(0);
        HBox.setHgrow(rightColumn, Priority.ALWAYS);

        this.shell = new HBox(12, convPanel, rightColumn);
        shell.setPadding(new Insets(12));
        shell.setStyle("-fx-background-color: transparent;");
        shell.setMinWidth(0);
        VBox.setVgrow(shell, Priority.ALWAYS);

        widthProperty().addListener((obs, oldV, newV) -> applyResponsiveLayout(newV.doubleValue()));
        Platform.runLater(() -> applyResponsiveLayout(getWidth()));

        configureMulticastBanner();
        VBox rootWrap = new VBox(6, multicastBanner, shell);
        rootWrap.setStyle("-fx-background-color: transparent;");
        rootWrap.setMinSize(0, 0);

        this.backdropRoot = UiKit.wrapAmbientBackdrop(rootWrap);
        getChildren().add(this.backdropRoot);

        themePopup.setAutoHide(true);
        themePopup.setHideOnEscape(true);
        themePopupBox.getStyleClass().add("theme-popup-card");
        themePopupBox.setPrefWidth(320);
        initPopupScaleSection();
        themePopup.getContent().setAll(themePopupBox);

        this.settingsView.setDesktopNotifier(desktopNotifier);
        this.tcpListener = createTcpListener();
        tcpClient.addListener(tcpListener);
        if (this.multicastClient != null) {
            this.multicastClient.addListener(multicastListener);
        }
        VietnameseTelexIme.addEnabledListener(imeListener);
        GlassThemeManager.addListener(themeListener);
        GlassThemeManager.addScaleListener(scaleListener);
        addEventFilter(KeyEvent.KEY_PRESSED, ev -> {
            if (ev.isAltDown() && !ev.isControlDown() && !ev.isMetaDown()) {
                if (ev.getCode() == KeyCode.V) {
                    ev.consume();
                    VietnameseTelexIme.toggleEnabled();
                } else if (ev.getCode() == KeyCode.A) {
                    ev.consume();
                    handleAiOrbClick();
                }
            }
        });
        updateConnectionBadge(tcpClient.isConnected());
        applyThemeState();
        switchNav(NavSection.CHAT);

        refreshData();
    }

    public void dispose() {
        tcpClient.removeListener(tcpListener);
        if (multicastClient != null) {
            multicastClient.removeListener(multicastListener);
        }
        VietnameseTelexIme.removeEnabledListener(imeListener);
        GlassThemeManager.removeListener(themeListener);
        GlassThemeManager.removeScaleListener(scaleListener);
        themePopup.hide();
        desktopNotifier.shutdown();
        settingsView.dispose();
    }

    private void configureMulticastBanner() {
        multicastBanner.setAlignment(Pos.CENTER_LEFT);
        multicastBanner.setPadding(new Insets(8, 14, 8, 14));
        multicastBanner.setVisible(false);
        multicastBanner.setManaged(false);
        VBox.setMargin(multicastBanner, new Insets(8, 10, 0, 10));

        multicastBannerLabel.setWrapText(true);
        multicastBannerLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(multicastBannerLabel, Priority.ALWAYS);

        Button closeBtn = new Button("Đóng");
        closeBtn.getStyleClass().add("btn-ghost");
        closeBtn.setOnAction(e -> {
            multicastBanner.setVisible(false);
            multicastBanner.setManaged(false);
        });
        multicastBanner.getChildren().setAll(multicastBannerLabel, closeBtn);
    }

    private void showMulticastBanner(UdpMulticastClient.MulticastAnnouncementItem item) {
        if (item == null) return;
        String pri = item.priority() == null ? "INFO" : item.priority().toUpperCase(Locale.ROOT);
        String bg;
        String border;
        String fg;
        if ("URGENT".equals(pri)) {
            bg = "#FEF2F2";
            border = "#EF4444";
            fg = "#991B1B";
        } else if ("WARNING".equals(pri)) {
            bg = "#FFFBEB";
            border = "#F59E0B";
            fg = "#92400E";
        } else {
            bg = "#EFF6FF";
            border = "#3B82F6";
            fg = "#1E3A8A";
        }
        multicastBanner.setStyle("-fx-background-color: " + bg + "; -fx-border-color: " + border
                + "; -fx-border-width: 1; -fx-background-radius: 10; -fx-border-radius: 10;");
        multicastBannerLabel.setStyle("-fx-font-size: 12.5px; -fx-font-weight: bold; -fx-text-fill: " + fg + ";");
        String sender = item.senderName() == null || item.senderName().isBlank() ? "Hệ thống" : item.senderName();
        multicastBannerLabel.setText("[UDP Multicast " + item.groupAddress() + "] " + item.title() + ": " + item.message() + " — " + sender);
        multicastBanner.setVisible(true);
        multicastBanner.setManaged(true);
    }

    private void handleSessionUpdated(UserSession updated) {
        if (updated == null) return;
        this.session = updated;
        refreshRailAvatar();
        ownerStage.setTitle("PulseDesk — " + session.bestDisplayName() + " (" + session.roleLabelVi() + ")");
        chatPane.updateSession(updated);
        refreshData();
    }

    private void handleConversationRemoved(String convId) {
        if (convId == null || convId.isBlank()) return;
        syncedGroups.removeIf(g -> convId.equals(g.id()));
        allConversations.removeIf(c -> convId.equals(c.id()));
        listView.getSelectionModel().clearSelection();
        chatPane.showConversation(null);
        applyFilter();
        refreshData();
    }

    private void maybePushLinuxNotification(ChatMessageItem msg, LocalClientConfig cfg) {
        if (!cfg.getBoolean(LinuxDesktopNotifier.KEY_DESKTOP_NOTIF, true)) return;
        ConversationItem conv = allConversations.stream()
                .filter(c -> c.id().equals(msg.conversationId()))
                .findFirst()
                .orElse(null);
        if (conv != null && conv.spam()) return;

        boolean onlyUnfocused = cfg.getBoolean(LinuxDesktopNotifier.KEY_DESKTOP_NOTIF_ONLY_UNFOCUSED, true);
        boolean viewingThisConv = ownerStage.isFocused()
                && activeNav == NavSection.CHAT
                && chatPane.getCurrentConversation() != null
                && msg.conversationId().equals(chatPane.getCurrentConversation().id());
        if (onlyUnfocused && viewingThisConv) return;

        String sender = msg.senderName() != null && !msg.senderName().isBlank() ? msg.senderName() : "Tin nhắn mới";
        String title = (conv != null && conv.isGroup())
                ? conv.title() + " • " + sender
                : sender;
        String body = (msg.content() != null && !msg.content().isBlank())
                ? msg.content()
                : (msg.attachment() != null && msg.attachment().fileName() != null && !msg.attachment().fileName().isBlank()
                ? "Đã gửi tệp: " + msg.attachment().fileName()
                : "Bạn có tin nhắn mới trên PulseDesk.");
        String convId = msg.conversationId();
        desktopNotifier.notifyIncoming(convId, title, body, () -> Platform.runLater(() -> {
            ownerStage.setIconified(false);
            ownerStage.show();
            ownerStage.toFront();
            ownerStage.requestFocus();
            openConversationFromSettings(convId);
        }));
    }

    private void openConversationFromSettings(String convId) {
        switchNav(NavSection.CHAT);
        selectConversationById(convId);
    }

    private void openCitationSource(com.pulsedesk.client.model.AiAnswerDto.Citation cit) {
        if (cit == null) return;
        switchNav(NavSection.CHAT);
        String targetConv = cit.sourceConversationId() != null ? cit.sourceConversationId().trim() : "";
        var cur = chatPane.getCurrentConversation();
        if (targetConv.isBlank() || (cur != null && targetConv.equals(cur.id()))) {
            chatPane.jumpToMessageOrSnippet(cit.sourceMessageId(), cit.messageSnippet());
            return;
        }
        chatPane.scheduleJumpAfterLoad(targetConv, cit.sourceMessageId(), cit.messageSnippet());
        selectConversationById(targetConv);
    }

    private void refreshRailAvatar() {
        StackPane avatar = UiKit.createAvatar(session.bestDisplayName(), 34, true);
        String handleSuffix = session.displayHandle().isEmpty() ? "" : " (" + session.displayHandle() + ")";
        UiKit.installTooltip(avatarMenuBtn, session.bestDisplayName() + handleSuffix + "\n" + session.roleLabelVi() + " • Nhấn để mở menu");
        avatarSlot.getChildren().setAll(avatar);
    }

    private HBox buildBottomFloatingDock() {
        HBox outer = new HBox(10);
        outer.setAlignment(Pos.CENTER);
        outer.setPadding(new Insets(0, 0, 2, 0));
        outer.setMinWidth(0);

        // Sliding liquid glass capsule dock (3 main destinations)
        StackPane dockShell = new StackPane();
        dockShell.getStyleClass().add("liquid-dock-shell");
        dockShell.setMaxWidth(Region.USE_PREF_SIZE);

        dockIndicator.getStyleClass().add("liquid-dock-indicator");
        dockIndicator.setPrefSize(DOCK_TAB_WIDTH, 46);
        dockIndicator.setMinSize(DOCK_TAB_WIDTH, 46);
        dockIndicator.setMaxSize(DOCK_TAB_WIDTH, 46);
        dockIndicator.setMouseTransparent(true);
        StackPane.setAlignment(dockIndicator, Pos.CENTER_LEFT);

        configureDockTab(dockChatBtn, UiKit.ICON_CHAT, "Chat", "Tin nhắn & Nhóm", () -> switchNav(NavSection.CHAT));
        configureDockTab(dockAiBtn, UiKit.ICON_AI_SPARKLE, "AI", "Trợ lý AI của tôi", () -> switchNav(NavSection.AI));
        configureDockTab(dockSettingsBtn, UiKit.ICON_SETTINGS, "Cài đặt", "Cài đặt & Chủ đề Liquid Glass", () -> switchNav(NavSection.SETTINGS));

        HBox tabs = new HBox(0, dockChatBtn, dockAiBtn, dockSettingsBtn);
        tabs.setAlignment(Pos.CENTER_LEFT);
        dockShell.getChildren().addAll(dockIndicator, tabs);
        UiKit.installMouseSpecular(dockShell);

        // Subtle mercury-style Liquid Merge bridge + glowing AI Orb
        Region bridge = new Region();
        bridge.getStyleClass().add("liquid-merge-bridge");
        bridge.setMinSize(16, 12);
        bridge.setPrefSize(16, 12);
        bridge.setMaxSize(16, 12);
        bridge.setMouseTransparent(true);

        aiOrbBtn.setGraphic(UiKit.iconBox(UiKit.ICON_AI_SPARKLE, 22, "#FFFFFF"));
        aiOrbBtn.getStyleClass().add("liquid-ai-orb");
        UiKit.installTooltip(aiOrbBtn, "Trợ lý AI nhanh (Alt+A)");
        UiKit.installLiquidPress(aiOrbBtn);
        aiOrbBtn.setOnAction(e -> handleAiOrbClick());

        HBox orbCluster = new HBox(-6, bridge, aiOrbBtn);
        orbCluster.setAlignment(Pos.CENTER);

        sidebarToggleBtn.getStyleClass().add("glass-mini-pill");
        sidebarToggleBtn.setText("Hội thoại");
        sidebarToggleBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CHAT, 14, "#334155"));
        sidebarToggleBtn.setGraphicTextGap(5);
        sidebarToggleBtn.setStyle("-fx-padding: 7 11; -fx-font-size: 0.846em; -fx-font-weight: bold;");
        UiKit.installTooltip(sidebarToggleBtn, "Hiện / ẩn danh sách hội thoại");
        UiKit.installLiquidPress(sidebarToggleBtn);
        sidebarToggleBtn.setOnAction(e -> toggleCompactSidebar());
        sidebarToggleBtn.setVisible(false);
        sidebarToggleBtn.setManaged(false);

        outer.getChildren().addAll(sidebarToggleBtn, dockShell, orbCluster);
        return outer;
    }

    private void toggleCompactSidebar() {
        if (!compactMode) return;
        compactShowSidebar = !compactShowSidebar;
        if (compactShowSidebar && activeNav != NavSection.CHAT) {
            activeNav = NavSection.CHAT;
            syncRailButtons();
        }
        applyResponsiveLayout(getWidth());
    }

    private void applyResponsiveLayout(double width) {
        if (width <= 0) return;

        // Co giãn chiều rộng tab trên dock khi màn hình hẹp
        double tabW = ResponsiveLayout.dockTabWidthFor(width);
        if (Math.abs(tabW - currentDockTabWidth) > 0.5) {
            currentDockTabWidth = tabW;
            dockIndicator.setPrefSize(tabW, 46);
            dockIndicator.setMinSize(tabW, 46);
            dockIndicator.setMaxSize(tabW, 46);
            for (Button b : new Button[]{dockChatBtn, dockAiBtn, dockSettingsBtn}) {
                b.setPrefSize(tabW, 46);
                b.setMinSize(tabW, 46);
                b.setMaxSize(tabW, 46);
            }
            syncRailButtons();
        }

        ResponsiveLayout.Breakpoint bp = ResponsiveLayout.breakpointForWidth(width);
        boolean nextCompact = (bp == ResponsiveLayout.Breakpoint.COMPACT);
        if (nextCompact) {
            if (!compactMode && activeNav == NavSection.CHAT && chatPane.getCurrentConversation() == null) {
                compactShowSidebar = true;
            }
            compactMode = true;
            sidebarToggleBtn.setVisible(true);
            sidebarToggleBtn.setManaged(true);
            sidebarToggleBtn.setText(width < 520 ? "" : "Hội thoại");
            shell.setPadding(new Insets(6));
            shell.setSpacing(6);
            shell.getChildren().remove(convPanel);

            if (compactShowSidebar) {
                convPanel.setMinWidth(0);
                convPanel.setPrefWidth(Region.USE_COMPUTED_SIZE);
                convPanel.setMaxWidth(Double.MAX_VALUE);
                if (!rightStage.getStyleClass().contains("glass-panel")) {
                    rightStage.getStyleClass().add("glass-panel");
                }
                if (!rightStage.getChildren().contains(convPanel)) {
                    rightStage.getChildren().setAll(convPanel);
                }
            } else {
                renderActiveNavIntoRightStage();
            }
        } else {
            compactMode = false;
            compactShowSidebar = false;
            sidebarToggleBtn.setVisible(false);
            sidebarToggleBtn.setManaged(false);
            boolean medium = (bp == ResponsiveLayout.Breakpoint.MEDIUM);
            shell.setPadding(new Insets(medium ? 8 : 12));
            shell.setSpacing(medium ? 8 : 12);

            double sbW = ResponsiveLayout.sidebarWidthFor(width);
            convPanel.setMinWidth(medium ? 205 : 245);
            convPanel.setPrefWidth(sbW);
            convPanel.setMaxWidth(340);
            HBox.setHgrow(convPanel, Priority.NEVER);
            if (!shell.getChildren().contains(convPanel)) {
                shell.getChildren().add(0, convPanel);
            }
            renderActiveNavIntoRightStage();
        }
    }

    private void renderActiveNavIntoRightStage() {
        javafx.scene.Node view = switch (activeNav) {
            case AI -> aiView;
            case SETTINGS -> settingsView;
            default -> chatPane;
        };
        if (activeNav == NavSection.CHAT) {
            rightStage.getStyleClass().remove("glass-panel");
        } else if (!rightStage.getStyleClass().contains("glass-panel")) {
            rightStage.getStyleClass().add("glass-panel");
        }
        if (!rightStage.getChildren().contains(view)) {
            rightStage.getChildren().setAll(view);
        }
    }

    private void handleAiOrbClick() {
        if (activeNav == NavSection.CHAT && chatPane.getCurrentConversation() != null) {
            chatPane.toggleAiBox();
        } else {
            switchNav(NavSection.AI);
        }
    }

    private void configureDockTab(Button btn, String iconPath, String label, String tooltip, Runnable onClick) {
        btn.setText(label);
        btn.setContentDisplay(ContentDisplay.TOP);
        btn.setGraphicTextGap(2);
        btn.setPrefSize(DOCK_TAB_WIDTH, 46);
        btn.setMinSize(DOCK_TAB_WIDTH, 46);
        btn.setMaxSize(DOCK_TAB_WIDTH, 46);
        btn.getStyleClass().add("dock-tab-btn");
        btn.getProperties().put("iconPath", iconPath);
        btn.setGraphic(UiKit.iconBox(iconPath, 18, "#334155"));
        UiKit.installTooltip(btn, tooltip);
        UiKit.installLiquidPress(btn);
        btn.setOnAction(e -> onClick.run());
    }

    private void syncImeButton() {
        boolean on = VietnameseTelexIme.isEnabled();
        imePillBtn.setText(on ? "VI" : "EN");
        imePillBtn.getStyleClass().setAll(on ? new String[]{"glass-mini-pill", "glass-mini-pill-on"} : new String[]{"glass-mini-pill"});
        UiKit.installTooltip(imePillBtn, on
                ? "Bộ gõ Tiếng Việt (Telex): ĐANG BẬT\nNhấn hoặc Alt+V để tắt"
                : "Bộ gõ Tiếng Việt (Telex): ĐANG TẮT\nNhấn hoặc Alt+V để bật");
    }

    private void syncRailButtons() {
        GlassThemeManager.ThemeState st = GlassThemeManager.getState();
        String activeHex = st.effectiveDark() ? st.theme().aiAccentHex() : st.theme().accentHex();
        String idleHex = st.effectiveDark() ? "#CBD5E1" : "#475569";

        setDockTabActive(dockChatBtn, activeNav == NavSection.CHAT, activeHex, idleHex);
        setDockTabActive(dockAiBtn, activeNav == NavSection.AI, activeHex, idleHex);
        setDockTabActive(dockSettingsBtn, activeNav == NavSection.SETTINGS, activeHex, idleHex);

        int idx = switch (activeNav) {
            case CHAT -> 0;
            case AI -> 1;
            case SETTINGS -> 2;
        };
        double targetX = idx * currentDockTabWidth;
        UiKit.playSlideX(dockIndicator, targetX, 170);
    }

    private void setDockTabActive(Button btn, boolean active, String activeHex, String idleHex) {
        btn.getStyleClass().setAll(active ? new String[]{"dock-tab-btn", "dock-tab-btn-active"} : new String[]{"dock-tab-btn"});
        Object rawIcon = btn.getProperties().get("iconPath");
        if (rawIcon instanceof String path) {
            btn.setGraphic(UiKit.iconBox(path, 18, active ? activeHex : idleHex));
        }
    }

    private void applyThemeState() {
        UiKit.refreshAmbientBackdrop(backdropRoot);
        GlassThemeManager.ThemeState st = GlassThemeManager.getState();
        String iconColor = st.effectiveDark() ? "#E2E8F0" : "#334155";
        String mutedColor = st.effectiveDark() ? "#94A3B8" : "#64748B";

        lightDarkBtn.setGraphic(UiKit.iconBox(st.effectiveDark() ? UiKit.ICON_SUN : UiKit.ICON_MOON, 15, iconColor));
        UiKit.installTooltip(lightDarkBtn, st.effectiveDark() ? "Chuyển sang giao diện Sáng" : "Chuyển sang giao diện Tối");
        themePickerBtn.setGraphic(UiKit.iconBox(UiKit.ICON_PALETTE, 15, st.effectiveDark() ? st.theme().aiAccentHex() : st.theme().accentHex()));
        createGrpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_GROUP_ADD, 16, iconColor));
        joinGrpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_GROUP_JOIN, 16, iconColor));
        sidebarToggleBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CHAT, 14, iconColor));
        searchIconSlot.getChildren().setAll(UiKit.iconBox(UiKit.ICON_SEARCH, 15, mutedColor));
        clearSearchBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 11, mutedColor));

        syncRailButtons();
        syncImeButton();
        if (themePopup.isShowing()) {
            renderThemePopupContent();
        }
        applyFilter();
        chatPane.applyThemeColors();
    }

    private void initPopupScaleSection() {
        popupScaleSection.getStyleClass().add("lg-subcard");
        popupScaleSection.setPadding(new Insets(8, 10, 8, 10));

        Label lbl = new Label("Cỡ chữ giao diện");
        lbl.setStyle("-fx-font-size: 0.885em; -fx-font-weight: bold;");
        lbl.getStyleClass().add("lg-text-primary");
        popupScaleValueLbl.getStyleClass().add("chip-blue");
        popupScaleValueLbl.setStyle("-fx-font-size: 0.808em; -fx-padding: 1 6;");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button resetBtn = new Button("100%");
        resetBtn.getStyleClass().add("btn-ghost");
        resetBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 2 7;");
        resetBtn.setOnAction(e -> GlassThemeManager.setUiScale(GlassThemeManager.DEFAULT_UI_SCALE));

        HBox row = new HBox(6, lbl, popupScaleValueLbl, sp, resetBtn);
        row.setAlignment(Pos.CENTER_LEFT);

        popupScaleSlider.getStyleClass().add("lg-scale-slider");
        popupScaleSlider.setMaxWidth(Double.MAX_VALUE);
        popupScaleSlider.setBlockIncrement(GlassThemeManager.UI_SCALE_STEP);
        popupScaleSlider.valueProperty().addListener((obs, oldV, newV) -> {
            if (syncingScaleUi || newV == null) return;
            double snapped = GlassThemeManager.clampAndSnapScale(newV.doubleValue());
            popupScaleValueLbl.setText(Math.round(snapped * 100.0) + "%");
            GlassThemeManager.setUiScale(snapped);
        });

        popupScaleSection.getChildren().setAll(row, popupScaleSlider);
        syncPopupScaleControls();
    }

    private void syncPopupScaleControls() {
        double s = GlassThemeManager.getUiScale();
        syncingScaleUi = true;
        try {
            popupScaleSlider.setValue(s);
            popupScaleValueLbl.setText(Math.round(s * 100.0) + "%");
        } finally {
            syncingScaleUi = false;
        }
    }

    private void toggleThemePopup() {
        if (themePopup.isShowing()) {
            themePopup.hide();
            return;
        }
        renderThemePopupContent();
        syncPopupScaleControls();
        var bounds = themePickerBtn.localToScreen(themePickerBtn.getBoundsInLocal());
        if (bounds != null) {
            themePopupBox.applyCss();
            themePopupBox.layout();
            double popupH = Math.max(390.0, themePopupBox.prefHeight(320.0));
            themePopup.show(themePickerBtn, bounds.getMinX(), Math.max(8.0, bounds.getMinY() - popupH - 10.0));
            UiKit.animatePopupEnter(themePopupBox);
        }
    }

    private void renderThemePopupContent() {
        themePopupBox.getChildren().clear();
        GlassThemeManager.ThemeState st = GlassThemeManager.getState();

        Label head = new Label("Chủ đề Liquid Glass");
        head.setStyle("-fx-font-size: 1.038em; -fx-font-weight: bold;");
        head.getStyleClass().add("lg-text-primary");
        Label sub = new Label("6 nền aurora + tự thích nghi độ sáng ảnh nền");
        sub.getStyleClass().add("caption");

        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        GlassTheme[] all = GlassTheme.values();
        for (int i = 0; i < all.length; i++) {
            GlassTheme t = all[i];
            VBox card = buildSwatchCard(t, st.customWallpaperPath().isEmpty() && t == st.theme());
            grid.add(card, i % 2, i / 2);
            GridPane.setHgrow(card, Priority.ALWAYS);
        }

        Button wpBtn = new Button("Chọn ảnh nền...");
        wpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_IMAGE, 14, st.effectiveDark() ? "#E2E8F0" : "#334155"));
        wpBtn.getStyleClass().add("btn-ghost");
        wpBtn.setStyle("-fx-font-size: 0.885em; -fx-padding: 5 10;");
        wpBtn.setOnAction(e -> {
            themePopup.hide();
            pickCustomWallpaper();
        });

        Button clearWpBtn = new Button("Bỏ ảnh");
        clearWpBtn.getStyleClass().add("btn-ghost");
        clearWpBtn.setStyle("-fx-font-size: 0.885em; -fx-padding: 5 10;");
        clearWpBtn.setVisible(!st.customWallpaperPath().isEmpty());
        clearWpBtn.setManaged(!st.customWallpaperPath().isEmpty());
        clearWpBtn.setOnAction(e -> GlassThemeManager.setCustomWallpaperPath(null));

        HBox wpRow = new HBox(6, wpBtn, clearWpBtn);
        wpRow.setAlignment(Pos.CENTER_LEFT);

        CheckBox reduceCb = new CheckBox("Giảm trong suốt (dễ đọc hơn)");
        reduceCb.setSelected(st.reduceTransparency());
        reduceCb.setStyle("-fx-font-size: 0.885em;");
        reduceCb.setOnAction(e -> GlassThemeManager.setReduceTransparency(reduceCb.isSelected()));

        themePopupBox.getChildren().addAll(head, sub, grid, wpRow, popupScaleSection, reduceCb);
    }

    private VBox buildSwatchCard(GlassTheme t, boolean active) {
        VBox card = new VBox(5);
        card.getStyleClass().add("theme-swatch-card");
        if (active) card.getStyleClass().add("theme-swatch-card-active");
        card.setPrefWidth(140);

        StackPane preview = new StackPane();
        preview.setPrefHeight(36);
        preview.setMinHeight(36);
        preview.setStyle("-fx-background-color: " + t.swatchGradientCss()
                + "; -fx-background-radius: 9; -fx-border-color: rgba(255,255,255,0.45); -fx-border-radius: 9; -fx-border-width: 1;");
        HBox miniGlass = new HBox(4);
        miniGlass.setAlignment(Pos.CENTER);
        miniGlass.setMaxSize(84, 18);
        miniGlass.setStyle("-fx-background-color: " + (t.isDark() ? "rgba(18,23,38,0.62)" : "rgba(255,255,255,0.72)")
                + "; -fx-background-radius: 999; -fx-border-color: rgba(255,255,255,0.70); -fx-border-radius: 999; -fx-border-width: 0.8;");
        Circle dot = new Circle(4, Color.web(t.accentHex()));
        Region bar = new Region();
        bar.setPrefSize(38, 4);
        bar.setMaxSize(38, 4);
        bar.setStyle("-fx-background-color: " + (t.isDark() ? "rgba(255,255,255,0.55)" : "rgba(15,23,42,0.35)") + "; -fx-background-radius: 999;");
        miniGlass.getChildren().addAll(dot, bar);
        preview.getChildren().add(miniGlass);
        if (active) {
            StackPane check = UiKit.iconBox(UiKit.ICON_CHECK, 12, "#FFFFFF");
            check.setStyle("-fx-background-color: " + t.accentHex() + "; -fx-background-radius: 999; -fx-padding: 2;");
            StackPane.setAlignment(check, Pos.TOP_RIGHT);
            StackPane.setMargin(check, new Insets(3, 4, 0, 0));
            preview.getChildren().add(check);
        }

        Label name = new Label(t.displayName());
        name.setStyle("-fx-font-size: 0.846em; -fx-font-weight: bold;");
        name.getStyleClass().add("lg-text-primary");
        card.getChildren().addAll(preview, name);
        UiKit.installLiquidPress(card);
        card.setOnMouseClicked(e -> {
            GlassThemeManager.setCustomWallpaperPath(null);
            GlassThemeManager.setTheme(t);
        });
        return card;
    }

    private void pickCustomWallpaper() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Chọn ảnh nền Liquid Glass");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh nền", "*.png", "*.jpg", "*.jpeg", "*.webp"));
        File chosen = fc.showOpenDialog(ownerStage);
        if (chosen != null) {
            GlassThemeManager.setCustomWallpaperPath(chosen.getAbsolutePath());
        }
    }

    private void showAvatarMenu() {
        ContextMenu menu = new ContextMenu();
        String handle = session.displayHandle().isEmpty() ? "" : " (" + session.displayHandle() + ")";
        MenuItem who = new MenuItem(session.bestDisplayName() + handle + " • " + session.roleLabelVi());
        who.setDisable(true);
        MenuItem settingsItem = new MenuItem("Cài đặt hệ thống");
        settingsItem.setOnAction(e -> switchNav(NavSection.SETTINGS));
        MenuItem themeItem = new MenuItem("Đổi nhanh Sáng / Tối");
        themeItem.setOnAction(e -> GlassThemeManager.toggleLightDark());
        MenuItem logoutItem = new MenuItem("Đăng xuất");
        logoutItem.setOnAction(e -> onLogout.run());
        menu.getItems().addAll(who, new SeparatorMenuItem(), settingsItem, themeItem, new SeparatorMenuItem(), logoutItem);
        menu.show(avatarMenuBtn, Side.TOP, 0, -6);
    }

    private VBox buildConversationPanel() {
        VBox panel = new VBox(9);
        panel.getStyleClass().add("glass-panel");
        panel.setPrefWidth(306);
        panel.setMinWidth(272);
        panel.setMinHeight(0);
        panel.setMaxWidth(340);
        panel.setPadding(new Insets(14, 11, 10, 11));

        // Brand Header (replaces old blue Zalo rail branding)
        HBox titleRow = new HBox(9);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        titleRow.setPadding(new Insets(0, 3, 2, 3));

        StackPane brandMark = new StackPane();
        brandMark.getStyleClass().add("brand-mark-pill");
        Label pd = new Label("PD");
        pd.setStyle("-fx-text-fill: #FFFFFF; -fx-font-weight: bold; -fx-font-size: 12.5px;");
        brandMark.getChildren().add(pd);

        Label titleLbl = new Label("PulseDesk");
        titleLbl.setStyle("-fx-font-size: 1.308em; -fx-font-weight: bold;");
        titleLbl.getStyleClass().add("lg-text-primary");

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox statusPill = new HBox(5, connIndicatorDot, connDotText);
        statusPill.setAlignment(Pos.CENTER_LEFT);
        connDotText.setStyle("-fx-font-size: 0.808em; -fx-font-weight: bold;");
        connDotText.getStyleClass().add("lg-text-secondary");
        UiKit.installTooltip(statusPill, "Trạng thái kết nối thời gian thực");
        titleRow.getChildren().addAll(brandMark, titleLbl, sp, statusPill);

        // Search row + compact glass group icons
        HBox searchRow = new HBox(6);
        searchRow.setAlignment(Pos.CENTER_LEFT);
        StackPane searchWrap = new StackPane();
        searchWrap.setMinWidth(0);
        searchField.setPromptText("Tìm tên hoặc @username...");
        searchField.setMinWidth(0);
        searchField.getStyleClass().add("zalo-search");
        VietnameseTelexIme.install(searchField);
        searchField.setStyle("-fx-padding: 7 30 7 32;");
        clearSearchBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 11, "#64748B"));
        clearSearchBtn.getStyleClass().add("mini-clear-btn");
        UiKit.installTooltip(clearSearchBtn, "Xóa từ khóa tìm kiếm");
        clearSearchBtn.setVisible(false);
        clearSearchBtn.setManaged(false);
        clearSearchBtn.setOnAction(e -> searchField.clear());
        StackPane.setAlignment(clearSearchBtn, Pos.CENTER_RIGHT);
        StackPane.setMargin(clearSearchBtn, new Insets(0, 6, 0, 0));

        userSearchDebounce.setOnFinished(e -> triggerLiveUserSearch(searchField.getText()));
        searchField.textProperty().addListener((obs, o, n) -> {
            boolean hasText = n != null && !n.isEmpty();
            clearSearchBtn.setVisible(hasText);
            clearSearchBtn.setManaged(hasText);
            applyFilter();
            String trimmed = n == null ? "" : n.trim();
            if (trimmed.length() >= 2) {
                userSearchDebounce.playFromStart();
            } else {
                userSearchDebounce.stop();
            }
        });
        searchField.setOnAction(e -> triggerLiveUserSearch(searchField.getText()));
        searchIconSlot.setMouseTransparent(true);
        searchIconSlot.setMaxWidth(Region.USE_PREF_SIZE);
        searchIconSlot.setMaxHeight(Region.USE_PREF_SIZE);
        searchIconSlot.getChildren().setAll(UiKit.iconBox(UiKit.ICON_SEARCH, 15, "#64748B"));
        StackPane.setAlignment(searchIconSlot, Pos.CENTER_LEFT);
        StackPane.setMargin(searchIconSlot, new Insets(0, 0, 0, 10));
        searchWrap.getChildren().addAll(searchField, searchIconSlot, clearSearchBtn);
        HBox.setHgrow(searchWrap, Priority.ALWAYS);
        searchRow.getChildren().add(searchWrap);

        createGrpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_GROUP_ADD, 16, "#334155"));
        createGrpBtn.getStyleClass().add("icon-btn");
        UiKit.installTooltip(createGrpBtn, "Tạo nhóm mới");
        UiKit.installLiquidPress(createGrpBtn);
        createGrpBtn.setOnAction(e -> openCreateGroupDialog());

        joinGrpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_GROUP_JOIN, 16, "#334155"));
        joinGrpBtn.getStyleClass().add("icon-btn");
        UiKit.installTooltip(joinGrpBtn, "Tham gia nhóm bằng mã phòng");
        UiKit.installLiquidPress(joinGrpBtn);
        joinGrpBtn.setOnAction(e -> openJoinGroupDialog());

        searchRow.getChildren().addAll(createGrpBtn, joinGrpBtn);
        panel.getChildren().addAll(titleRow, searchRow);

        // Unified Liquid Glass Segmented Tab Bar with sliding indicator
        segTrack.getStyleClass().add("liquid-seg-track");
        segThumb.getStyleClass().add("liquid-seg-thumb");
        segThumb.setMouseTransparent(true);
        StackPane.setAlignment(segThumb, Pos.CENTER_LEFT);

        tabChatsBtn.setMaxWidth(Double.MAX_VALUE);
        tabGroupsBtn.setMaxWidth(Double.MAX_VALUE);
        tabSpamBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(tabChatsBtn, Priority.ALWAYS);
        HBox.setHgrow(tabGroupsBtn, Priority.ALWAYS);
        HBox.setHgrow(tabSpamBtn, Priority.ALWAYS);
        UiKit.installTooltip(tabChatsBtn, "Hiển thị tất cả trò chuyện riêng và nhóm");
        UiKit.installTooltip(tabGroupsBtn, "Chỉ hiển thị các nhóm bạn đã tham gia");
        UiKit.installTooltip(tabSpamBtn, "Hội thoại bị đánh dấu hoặc chặn Spam");
        tabChatsBtn.setOnAction(e -> { activeTab = SidebarTab.CHATS; syncTabs(); });
        tabGroupsBtn.setOnAction(e -> { activeTab = SidebarTab.GROUPS; syncTabs(); });
        tabSpamBtn.setOnAction(e -> { activeTab = SidebarTab.SPAM; syncTabs(); });

        HBox tabsRow = new HBox(0, tabChatsBtn, tabGroupsBtn, tabSpamBtn);
        tabsRow.setAlignment(Pos.CENTER);
        segThumb.prefWidthProperty().bind(tabsRow.widthProperty().divide(3.0));
        segThumb.minWidthProperty().bind(tabsRow.widthProperty().divide(3.0));
        segThumb.maxWidthProperty().bind(tabsRow.widthProperty().divide(3.0));
        segThumb.prefHeightProperty().bind(tabsRow.heightProperty());
        segThumb.minHeightProperty().bind(tabsRow.heightProperty());
        segTrack.getChildren().addAll(segThumb, tabsRow);
        segTrack.widthProperty().addListener((obs, o, n) -> moveSegThumb(false));
        panel.getChildren().add(segTrack);

        // Conversation list
        listPlaceholderTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 1.000em;");
        listPlaceholderTitle.getStyleClass().add("lg-text-primary");
        listPlaceholderTitle.setWrapText(true);
        listPlaceholderTitle.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        listPlaceholderSub.getStyleClass().add("muted");
        listPlaceholderSub.setWrapText(true);
        listPlaceholderSub.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        VBox placeholderBox = new VBox(6, listPlaceholderTitle, listPlaceholderSub);
        placeholderBox.setAlignment(Pos.CENTER);
        placeholderBox.setPadding(new Insets(28, 16, 16, 16));
        listView.setPlaceholder(placeholderBox);

        listView.setStyle("-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        listView.setCellFactory(lv -> new ConversationCell());
        listView.getSelectionModel().selectedItemProperty().addListener((obs, oldV, selected) -> {
            if (syncingSelection || selected == null) return;
            compactShowSidebar = false;
            switchNav(NavSection.CHAT);
            chatPane.showConversation(selected);
            if (selected.unreadCount() > 0) {
                final String convId = selected.id();
                allConversations.replaceAll(c -> convId.equals(c.id()) ? c.withUnreadCount(0) : c);
                syncingSelection = true;
                try {
                    int idx = displayedItems.indexOf(selected);
                    if (idx >= 0) {
                        displayedItems.set(idx, selected.withUnreadCount(0));
                        listView.getSelectionModel().select(idx);
                    }
                } finally {
                    syncingSelection = false;
                }
                new Thread(() -> apiClient.markConversationRead(convId), "pulsedesk-auto-read").start();
            }
        });
        listView.setOnMouseClicked(e -> {
            if (compactMode && compactShowSidebar && listView.getSelectionModel().getSelectedItem() != null) {
                compactShowSidebar = false;
                applyResponsiveLayout(getWidth());
            }
        });
        listView.setMinSize(0, 0);
        VBox.setVgrow(listView, Priority.ALWAYS);
        panel.getChildren().add(listView);

        // Compact bottom sidebar controls: VI/EN • Light/Dark • 6-Theme Picker • Avatar Menu
        HBox bottomBar = new HBox(7);
        bottomBar.setAlignment(Pos.CENTER_LEFT);
        bottomBar.setPadding(new Insets(4, 2, 0, 2));

        imePillBtn.setOnAction(e -> VietnameseTelexIme.toggleEnabled());
        UiKit.installLiquidPress(imePillBtn);

        lightDarkBtn.getStyleClass().add("glass-mini-pill");
        lightDarkBtn.setStyle("-fx-padding: 0; -fx-min-width: 32; -fx-max-width: 32;");
        UiKit.installLiquidPress(lightDarkBtn);
        lightDarkBtn.setOnAction(e -> GlassThemeManager.toggleLightDark());

        themePickerBtn.getStyleClass().add("glass-mini-pill");
        themePickerBtn.setStyle("-fx-padding: 0; -fx-min-width: 32; -fx-max-width: 32;");
        UiKit.installTooltip(themePickerBtn, "Chọn 1 trong 6 Theme nền Liquid Glass / ảnh nền tùy ý");
        UiKit.installLiquidPress(themePickerBtn);
        themePickerBtn.setOnAction(e -> toggleThemePopup());

        Region bSpacer = new Region();
        HBox.setHgrow(bSpacer, Priority.ALWAYS);

        avatarSlot.setAlignment(Pos.CENTER);
        avatarMenuBtn.setGraphic(avatarSlot);
        avatarMenuBtn.setStyle("-fx-background-color: transparent; -fx-padding: 0; -fx-cursor: hand;");
        UiKit.installLiquidPress(avatarMenuBtn);
        avatarMenuBtn.setOnAction(e -> showAvatarMenu());
        refreshRailAvatar();

        bottomBar.getChildren().addAll(imePillBtn, lightDarkBtn, themePickerBtn, bSpacer, avatarMenuBtn);
        panel.getChildren().add(bottomBar);

        syncTabs();
        return panel;
    }

    private void moveSegThumb(boolean animate) {
        int idx = switch (activeTab) {
            case CHATS -> 0;
            case GROUPS -> 1;
            case SPAM -> 2;
        };
        double w = segThumb.getWidth();
        if (w <= 0) w = segTrack.getWidth() / 3.0;
        double targetX = idx * Math.max(0, w);
        if (!animate) {
            segThumb.setTranslateX(targetX);
        } else {
            UiKit.playSlideX(segThumb, targetX, 150);
        }
    }

    private void syncTabs() {
        tabChatsBtn.getStyleClass().setAll(activeTab == SidebarTab.CHATS ? "pill-tab-active" : "pill-tab");
        tabGroupsBtn.getStyleClass().setAll(activeTab == SidebarTab.GROUPS ? "pill-tab-active" : "pill-tab");
        tabSpamBtn.getStyleClass().setAll(activeTab == SidebarTab.SPAM ? "pill-tab-active" : "pill-tab");
        moveSegThumb(true);
        applyFilter();
    }

    private void switchNav(NavSection target) {
        NavSection effectiveTarget = target == null ? NavSection.CHAT : target;
        compactShowSidebar = false;
        javafx.scene.Node view = switch (effectiveTarget) {
            case AI -> aiView;
            case SETTINGS -> settingsView;
            default -> chatPane;
        };
        boolean changed = (this.activeNav != effectiveTarget) || !rightStage.getChildren().contains(view);
        activeNav = effectiveTarget;
        syncRailButtons();
        renderActiveNavIntoRightStage();
        if (changed) {
            UiKit.animateViewEnter(view);
        }
        if (effectiveTarget == NavSection.AI) {
            aiView.onShown();
        } else if (effectiveTarget == NavSection.SETTINGS) {
            settingsView.onShown();
        }
    }

    public static boolean shouldShowInConversationList(ConversationItem c) {
        if (c == null || c.id() == null || c.id().isBlank()) return false;
        if (c.isGroup() || c.spam() || c.unreadCount() > 0) return true;
        return c.lastMessage() != null && !c.lastMessage().isBlank();
    }

    public void refreshData() {
        new Thread(() -> {
            List<ConversationItem> remote = apiClient.fetchConversations();
            PulseApiClient.SupportSnapshot sup = apiClient.fetchSupportState();
            List<PulseApiClient.SpamEntry> spamList = apiClient.fetchSpamConversations();
            List<RegisteredUserDto> users = apiClient.fetchUsers();

            Map<String, RegisteredUserDto> freshUserMap = new HashMap<>();
            for (RegisteredUserDto u : users) {
                freshUserMap.put(u.canonicalKey().toLowerCase(Locale.ROOT), u);
                if (u.staffId() != null && !u.staffId().isBlank()) {
                    freshUserMap.put(UserSession.normalizeAccountKey(u.staffId()).toLowerCase(Locale.ROOT), u);
                }
                if (u.id() != null && !u.id().isBlank()) {
                    freshUserMap.put(UserSession.normalizeAccountKey(u.id()).toLowerCase(Locale.ROOT), u);
                }
            }

            Map<String, SupportLockDto> lockMap = new HashMap<>();
            for (SupportLockDto l : sup.locks()) lockMap.put(l.conversationId(), l);

            Map<String, PulseApiClient.SpamEntry> spamMap = new HashMap<>();
            for (PulseApiClient.SpamEntry s : spamList) spamMap.put(s.conversationId(), s);

            Map<String, ConversationItem> merged = new LinkedHashMap<>();
            for (ConversationItem c : remote) {
                ConversationItem updated = c;
                if (lockMap.containsKey(c.id())) updated = updated.withLock(lockMap.get(c.id()));
                if (spamMap.containsKey(c.id())) {
                    var s = spamMap.get(c.id());
                    updated = updated.withSpam(s.spam(), s.reason(), s.spamScore());
                }
                updated = enrichConversationDisplay(updated, freshUserMap);
                if (shouldShowInConversationList(updated)) {
                    merged.put(updated.id(), updated);
                }
            }

            for (ConversationItem g : syncedGroups) {
                merged.putIfAbsent(g.id(), g);
            }

            List<ConversationItem> finalList = new ArrayList<>(merged.values());
            Platform.runLater(() -> {
                directoryUsers.clear();
                directoryUsers.addAll(users);
                userByKey.clear();
                userByKey.putAll(freshUserMap);
                allConversations.clear();
                allConversations.addAll(finalList);
                applyFilter();
                if (chatPane.getCurrentConversation() == null && !displayedItems.isEmpty()) {
                    listView.getSelectionModel().select(0);
                } else if (chatPane.getCurrentConversation() != null) {
                    String curId = chatPane.getCurrentConversation().id();
                    for (ConversationItem c : allConversations) {
                        if (c.id().equals(curId)) {
                            chatPane.updateConversationMetadata(c);
                            if (c.lockRecord() != null) chatPane.updateConversationLock(c.lockRecord());
                            chatPane.updateSpamStatus(c.id(), c.spam(), c.spamReason(), c.spamScore());
                            break;
                        }
                    }
                }
            });
        }, "pulsedesk-refresh").start();
    }

    private void triggerLiveUserSearch(String rawQuery) {
        String clean = rawQuery == null ? "" : rawQuery.trim();
        if (clean.isEmpty()) return;
        new Thread(() -> {
            List<RegisteredUserDto> found = apiClient.searchUsers(clean);
            if (found.isEmpty()) return;
            Platform.runLater(() -> {
                for (RegisteredUserDto u : found) {
                    String key = u.canonicalKey().toLowerCase(Locale.ROOT);
                    boolean exists = directoryUsers.stream()
                            .anyMatch(d -> d.canonicalKey().equalsIgnoreCase(key));
                    if (!exists) {
                        directoryUsers.add(u);
                    } else {
                        directoryUsers.replaceAll(d -> d.canonicalKey().equalsIgnoreCase(key) ? u : d);
                    }
                    userByKey.put(key, u);
                    if (u.staffId() != null && !u.staffId().isBlank()) {
                        userByKey.put(UserSession.normalizeAccountKey(u.staffId()).toLowerCase(Locale.ROOT), u);
                    }
                    if (u.id() != null && !u.id().isBlank()) {
                        userByKey.put(UserSession.normalizeAccountKey(u.id()).toLowerCase(Locale.ROOT), u);
                    }
                }
                applyFilter();
            });
        }, "pulsedesk-user-search").start();
    }

    private ConversationItem enrichConversationDisplay(ConversationItem c, Map<String, RegisteredUserDto> userMap) {
        String id = c.id();
        if (id == null) return c;
        if (id.startsWith("dm_")) {
            String peerKey = extractDirectPeerKey(id);
            if (!peerKey.isEmpty()) {
                RegisteredUserDto peer = userMap.get(peerKey.toLowerCase(Locale.ROOT));
                if (peer != null) {
                    return c.withDisplay(peer.bestDisplayName(), buildUserSubtitle(peer));
                }
            }
        } else if (id.startsWith("support_")) {
            String custKey = id.substring("support_".length());
            RegisteredUserDto cust = userMap.get(custKey.toLowerCase(Locale.ROOT));
            if (cust != null) {
                return c.withDisplay(cust.bestDisplayName(), buildUserSubtitle(cust));
            }
        }
        return c;
    }

    private String extractDirectPeerKey(String dmId) {
        if (dmId == null || !dmId.startsWith("dm_")) return "";
        String rest = dmId.substring(3);
        int sep = rest.indexOf("__");
        if (sep <= 0) return "";
        String a = rest.substring(0, sep);
        String b = rest.substring(sep + 2);
        String myKey = session.canonicalKey();
        if (a.equalsIgnoreCase(myKey) || session.matchesUserId(a)) return b;
        if (b.equalsIgnoreCase(myKey) || session.matchesUserId(b)) return a;
        return a;
    }

    private static String buildUserSubtitle(RegisteredUserDto u) {
        String handle = u.displayHandle();
        if (!handle.isEmpty()) return handle;
        return u.email() == null ? "" : u.email();
    }

    private RegisteredUserDto resolveConversationUser(ConversationItem c) {
        if (c == null || c.id() == null) return null;
        if (c.id().startsWith("dm_")) {
            String peer = extractDirectPeerKey(c.id());
            return peer.isEmpty() ? null : userByKey.get(peer.toLowerCase(Locale.ROOT));
        }
        if (c.id().startsWith("support_")) {
            String custKey = c.id().substring("support_".length());
            return userByKey.get(custKey.toLowerCase(Locale.ROOT));
        }
        return null;
    }

    private void applyFilter() {
        long spamCount = allConversations.stream().filter(ConversationItem::spam).count();
        long groupCount = allConversations.stream().filter(c -> c.isGroup() && !c.spam()).count();
        tabGroupsBtn.setText(groupCount > 0 ? "Nhóm (" + groupCount + ")" : "Nhóm");
        tabSpamBtn.setText("Spam (" + spamCount + ")");

        String rawQuery = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);
        String cleanQuery = rawQuery.replaceFirst("^@+", "");
        List<ConversationItem> filtered = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (ConversationItem c : allConversations) {
            boolean matchesTab = switch (activeTab) {
                case SPAM -> c.spam();
                case GROUPS -> c.isGroup() && !c.spam();
                case CHATS -> !c.spam(); // "Tất cả" bao gồm cả chat riêng và chat nhóm
            };
            if (!matchesTab) continue;
            if (!cleanQuery.isEmpty()) {
                RegisteredUserDto u = resolveConversationUser(c);
                boolean userHit = u != null && u.matchesQuery(rawQuery);
                boolean hit = userHit || contains(c.title(), cleanQuery) || contains(c.subtitle(), cleanQuery)
                        || contains(c.customerName(), cleanQuery) || contains(c.issueType(), cleanQuery)
                        || contains(c.lastMessage(), cleanQuery) || contains(c.groupCode(), cleanQuery);
                if (!hit) continue;
            }
            filtered.add(c);
            seenIds.add(c.id());
        }

        // Tìm trực tiếp mọi tài khoản theo @username (ngay cả khi chưa có hội thoại hoặc đang ở tab khác)
        if (!cleanQuery.isEmpty()) {
            for (RegisteredUserDto u : directoryUsers) {
                String otherKey = u.canonicalKey();
                if (otherKey.equalsIgnoreCase(session.canonicalKey())) continue;
                if (!u.matchesQuery(rawQuery)) continue;
                String convId = buildDirectId(session.canonicalKey(), otherKey);
                if (seenIds.contains(convId)) continue;
                ConversationItem existing = allConversations.stream()
                        .filter(c -> c.id().equals(convId))
                        .findFirst()
                        .orElse(null);
                if (existing != null) {
                    filtered.add(existing);
                } else {
                    filtered.add(new ConversationItem(
                            convId, u.bestDisplayName(), buildUserSubtitle(u),
                            otherKey, u.bestDisplayName(), false, "",
                            List.of(session.canonicalKey(), otherKey),
                            "Trò chuyện riêng", false, "", 0, 0, "Nhấn để bắt đầu nhắn tin", "", null
                    ));
                }
                seenIds.add(convId);
            }
        }

        if (!cleanQuery.isEmpty()) {
            listPlaceholderTitle.setText("Không tìm thấy kết quả");
            listPlaceholderSub.setText("Thử tìm theo tên, email hoặc @username.");
        } else {
            switch (activeTab) {
                case GROUPS -> {
                    listPlaceholderTitle.setText("Chưa tham gia nhóm nào");
                    listPlaceholderSub.setText("Bấm nút tạo nhóm hoặc tham gia bằng mã phòng.");
                }
                case SPAM -> {
                    listPlaceholderTitle.setText("Không có hội thoại Spam");
                    listPlaceholderSub.setText("Các đoạn chat bị chặn hoặc đánh dấu Spam sẽ hiện ở đây.");
                }
                case CHATS -> {
                    listPlaceholderTitle.setText("Chưa có đoạn chat nào");
                    listPlaceholderSub.setText("Tìm tên hoặc @username ở ô phía trên để bắt đầu nhắn tin.");
                }
            }
        }

        // Sắp xếp: đã ghim -> chưa đọc -> nhóm / hội thoại đã có tin nhắn -> liên hệ chưa trò chuyện
        Set<String> pinnedIds = ServerEndpointConfig.getLocalConfig().getStringSet(ChatPaneView.KEY_PINNED);
        filtered.sort(Comparator
                .comparing((ConversationItem c) -> !pinnedIds.contains(c.id()))
                .thenComparingInt(MainWorkspaceView::conversationSortRank));

        String currentId = chatPane.getCurrentConversation() == null ? null : chatPane.getCurrentConversation().id();
        syncingSelection = true;
        try {
            displayedItems.setAll(filtered);
            if (currentId != null) {
                for (int i = 0; i < displayedItems.size(); i++) {
                    if (currentId.equals(displayedItems.get(i).id())) {
                        listView.getSelectionModel().select(i);
                        break;
                    }
                }
            }
        } finally {
            syncingSelection = false;
        }
    }

    private static int conversationSortRank(ConversationItem c) {
        if (c.unreadCount() > 0) return 0;
        boolean hasActivity = c.isGroup() || (c.lastTimestamp() != null && !c.lastTimestamp().isBlank());
        return hasActivity ? 1 : 2;
    }

    private void openCreateGroupDialog() {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Tạo nhóm trò chuyện mới");

        Label heading = new Label("Tạo nhóm mới");
        heading.getStyleClass().add("title-md");
        Label sub = new Label("Đặt tên nhóm và chọn thành viên bằng tên hoặc @username.");
        sub.getStyleClass().add("muted");

        TextField nameF = new TextField();
        nameF.setPromptText("VD: Nhóm dự án cuối năm");
        VietnameseTelexIme.install(nameF);
        TextField topicF = new TextField();
        topicF.setPromptText("Chủ đề nhóm (tùy chọn)");
        VietnameseTelexIme.install(topicF);
        TextField memberFilterF = new TextField();
        memberFilterF.setPromptText("Tìm thành viên theo tên hoặc @username...");
        VietnameseTelexIme.install(memberFilterF);

        Set<String> selectedIds = new LinkedHashSet<>();
        List<RegisteredUserDto> availableUsers = new ArrayList<>();
        VBox memberListBox = new VBox(6);
        Label loadingLbl = new Label("Đang tải danh sách tài khoản...");
        loadingLbl.getStyleClass().add("muted");
        memberListBox.getChildren().add(loadingLbl);

        ScrollPane memberScroll = new ScrollPane(memberListBox);
        memberScroll.setFitToWidth(true);
        memberScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        memberScroll.setPrefViewportHeight(210);
        memberScroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");

        Label errorLbl = new Label("");
        errorLbl.setWrapText(true);
        errorLbl.setStyle("-fx-font-size: 0.923em;");
        errorLbl.getStyleClass().add("lg-text-danger");

        Button createBtn = new Button("Tạo nhóm");
        createBtn.getStyleClass().add("btn-primary");
        createBtn.setMaxWidth(Double.MAX_VALUE);

        Runnable updateCreateBtnLabel = () -> createBtn.setText(
                selectedIds.isEmpty() ? "Tạo nhóm" : "Tạo nhóm (" + selectedIds.size() + " thành viên)"
        );

        Runnable renderMemberRows = () -> {
            memberListBox.getChildren().clear();
            String q = memberFilterF.getText() == null ? "" : memberFilterF.getText();
            int shown = 0;
            for (RegisteredUserDto u : availableUsers) {
                if (!u.matchesQuery(q)) continue;
                shown++;
                String serverId = u.serverUserId();
                boolean isSelected = selectedIds.contains(serverId);
                CheckBox cb = new CheckBox();
                cb.setSelected(isSelected);
                cb.setMouseTransparent(true);

                StackPane av = UiKit.createAvatar(u.bestDisplayName(), 34, false);
                VBox meta = new VBox(1);
                Label nLbl = new Label(u.bestDisplayName());
                nLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");
                nLbl.getStyleClass().add("lg-text-primary");
                String handle = u.displayHandle().isEmpty() ? u.email() : u.displayHandle();
                Label hLbl = new Label(handle);
                hLbl.setStyle("-fx-font-size: 0.846em;");
                hLbl.getStyleClass().add("lg-text-accent");
                meta.getChildren().addAll(nLbl, hLbl);
                HBox.setHgrow(meta, Priority.ALWAYS);

                HBox row = new HBox(10, cb, av, meta);
                row.setAlignment(Pos.CENTER_LEFT);
                row.getStyleClass().add(isSelected ? "member-row-selected" : "member-row");
                row.setOnMouseClicked(ev -> {
                    boolean next = !selectedIds.contains(serverId);
                    if (next) {
                        selectedIds.add(serverId);
                        row.getStyleClass().setAll("member-row-selected");
                    } else {
                        selectedIds.remove(serverId);
                        row.getStyleClass().setAll("member-row");
                    }
                    cb.setSelected(next);
                    updateCreateBtnLabel.run();
                });
                memberListBox.getChildren().add(row);
            }
            if (shown == 0) {
                Label empty = new Label(availableUsers.isEmpty()
                        ? "Chưa có thành viên khác để mời."
                        : "Không tìm thấy tài khoản phù hợp.");
                empty.getStyleClass().add("muted");
                memberListBox.getChildren().add(empty);
            }
        };

        memberFilterF.textProperty().addListener((obs, o, n) -> renderMemberRows.run());

        new Thread(() -> {
            List<RegisteredUserDto> fresh = apiClient.fetchUsers().stream()
                    .filter(u -> !u.canonicalKey().equalsIgnoreCase(session.canonicalKey()))
                    .toList();
            Platform.runLater(() -> {
                availableUsers.clear();
                availableUsers.addAll(fresh.isEmpty()
                        ? directoryUsers.stream().filter(u -> !u.canonicalKey().equalsIgnoreCase(session.canonicalKey())).toList()
                        : fresh);
                renderMemberRows.run();
            });
        }, "pulsedesk-load-members").start();

        createBtn.setOnAction(e -> {
            String name = nameF.getText().trim();
            if (name.isEmpty()) {
                errorLbl.setText("Vui lòng nhập tên nhóm.");
                nameF.requestFocus();
                return;
            }
            createBtn.setDisable(true);
            errorLbl.setText("");
            new Thread(() -> {
                PulseApiClient.GroupResponse res = apiClient.createGroup(name, topicF.getText().trim(), new ArrayList<>(selectedIds));
                Platform.runLater(() -> {
                    createBtn.setDisable(false);
                    if (!res.success() || res.group() == null) {
                        errorLbl.setText(res.errorMessage().isBlank() ? "Không thể tạo nhóm." : res.errorMessage());
                        return;
                    }
                    ConversationItem group = res.group();
                    syncedGroups.removeIf(g -> g.id().equals(group.id()));
                    syncedGroups.add(group);
                    allConversations.removeIf(c -> c.id().equals(group.id()));
                    allConversations.add(0, group);
                    d.close();
                    activeTab = SidebarTab.CHATS;
                    syncTabs();
                    switchNav(NavSection.CHAT);
                    chatPane.showConversation(group);
                    selectConversationById(group.id());
                    refreshData();
                });
            }, "pulsedesk-grp-create").start();
        });

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> d.close());
        HBox footer = new HBox(8, cancelBtn, createBtn);
        HBox.setHgrow(createBtn, Priority.ALWAYS);

        VBox card = new VBox(9,
                heading, sub,
                new Label("Tên nhóm") {{ getStyleClass().add("field-label"); }}, nameF,
                new Label("Chủ đề") {{ getStyleClass().add("field-label"); }}, topicF,
                new Label("Mời thành viên (tùy chọn)") {{ getStyleClass().add("field-label"); }},
                memberFilterF, memberScroll, errorLbl, footer);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));

        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }});
        var vb = javafx.stage.Screen.getPrimary().getVisualBounds();
        double[] sz = ResponsiveLayout.clampModalSize(460, 560, vb.getWidth(), vb.getHeight());
        Scene sc = new Scene(root, sz[0], sz[1]);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setResizable(true);
        d.setScene(sc);
        d.show();
        nameF.requestFocus();
    }

    private void openJoinGroupDialog() {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Tham gia nhóm bằng mã phòng");

        Label heading = new Label("Tham gia nhóm");
        heading.getStyleClass().add("title-md");
        Label sub = new Label("Nhập mã phòng 6 chữ số do thành viên trong nhóm chia sẻ.");
        sub.getStyleClass().add("muted");
        sub.setWrapText(true);

        TextField codeF = new TextField();
        codeF.setPromptText("VD: 770324");
        codeF.setStyle("-fx-font-size: 1.154em; -fx-font-weight: bold;");

        Label errorLbl = new Label("");
        errorLbl.setWrapText(true);
        errorLbl.setStyle("-fx-font-size: 0.923em;");
        errorLbl.getStyleClass().add("lg-text-danger");

        Button joinBtn = new Button("Tham gia");
        joinBtn.getStyleClass().add("btn-primary");
        joinBtn.setDefaultButton(true);
        joinBtn.setMaxWidth(Double.MAX_VALUE);

        Runnable doJoin = () -> {
            String clean = codeF.getText().trim();
            if (clean.isEmpty()) {
                errorLbl.setText("Vui lòng nhập mã phòng.");
                return;
            }
            joinBtn.setDisable(true);
            errorLbl.setText("");
            new Thread(() -> {
                PulseApiClient.GroupResponse res = apiClient.joinGroup(clean);
                Platform.runLater(() -> {
                    joinBtn.setDisable(false);
                    if (!res.success() || res.group() == null) {
                        errorLbl.setText(res.errorMessage().isBlank() ? "Không tìm thấy nhóm với mã phòng #" + clean : res.errorMessage());
                        return;
                    }
                    ConversationItem group = res.group();
                    syncedGroups.removeIf(g -> g.id().equals(group.id()));
                    syncedGroups.add(group);
                    allConversations.removeIf(c -> c.id().equals(group.id()));
                    allConversations.add(0, group);
                    d.close();
                    activeTab = SidebarTab.CHATS;
                    syncTabs();
                    switchNav(NavSection.CHAT);
                    chatPane.showConversation(group);
                    selectConversationById(group.id());
                    refreshData();
                });
            }, "pulsedesk-grp-join").start();
        };
        joinBtn.setOnAction(e -> doJoin.run());
        codeF.setOnAction(e -> doJoin.run());

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> d.close());
        HBox footer = new HBox(8, cancelBtn, joinBtn);
        HBox.setHgrow(joinBtn, Priority.ALWAYS);

        VBox card = new VBox(10, heading, sub, new Label("Mã phòng") {{ getStyleClass().add("field-label"); }}, codeF, errorLbl, footer);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));

        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }});
        var vb = javafx.stage.Screen.getPrimary().getVisualBounds();
        double[] sz = ResponsiveLayout.clampModalSize(400, 260, vb.getWidth(), vb.getHeight());
        Scene sc = new Scene(root, sz[0], sz[1]);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setResizable(true);
        d.setScene(sc);
        d.show();
        codeF.requestFocus();
    }

    private void selectConversationById(String convId) {
        if (convId == null || convId.isBlank()) return;
        for (int i = 0; i < displayedItems.size(); i++) {
            if (convId.equals(displayedItems.get(i).id())) {
                listView.getSelectionModel().select(i);
                return;
            }
        }
        allConversations.stream()
                .filter(c -> convId.equals(c.id()))
                .findFirst()
                .ifPresent(c -> {
                    switchNav(NavSection.CHAT);
                    chatPane.showConversation(c);
                });
    }

    private PulseTcpClient.TcpListener createTcpListener() {
        return new PulseTcpClient.TcpListener() {
            @Override
            public void onConnectionChanged(boolean connected) {
                Platform.runLater(() -> updateConnectionBadge(connected));
            }

            @Override
            public void onChatMessage(ChatMessageItem msg) {
                Platform.runLater(() -> {
                    chatPane.appendIncomingMessage(msg);
                    if (!session.matchesUserId(msg.senderId())) {
                        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
                        boolean soundOn = cfg.getBoolean(ChatPaneView.KEY_SOUND_NOTIF, true);
                        boolean muted = cfg.getStringSet(ChatPaneView.KEY_MUTED).contains(msg.conversationId());
                        if (soundOn && !muted) {
                            try {
                                java.awt.Toolkit.getDefaultToolkit().beep();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (!muted && !msg.isSystem()) {
                            maybePushLinuxNotification(msg, cfg);
                        }
                    }
                    refreshData();
                });
            }

            @Override
            public void onMessageUpdated(ChatMessageItem msg) {
                Platform.runLater(() -> {
                    chatPane.applyMessageUpdated(msg);
                    refreshData();
                });
            }

            @Override
            public void onMessageDeleted(String conversationId, String messageId) {
                Platform.runLater(() -> {
                    chatPane.applyMessageDeleted(conversationId, messageId);
                    refreshData();
                });
            }

            @Override
            public void onGroupRemoved(String conversationId, String reason) {
                Platform.runLater(() -> {
                    boolean wasOpen = chatPane.getCurrentConversation() != null
                            && conversationId.equals(chatPane.getCurrentConversation().id());
                    handleConversationRemoved(conversationId);
                    if (wasOpen && reason != null && !reason.isBlank()) {
                        chatPane.showTransientError(reason);
                    }
                });
            }

            @Override
            public void onLockChanged(SupportLockDto lock) {
                Platform.runLater(() -> {
                    chatPane.updateConversationLock(lock);
                    settingsView.onRealtimeShiftOrLockChanged();
                    refreshData();
                });
            }

            @Override
            public void onShiftChanged(String userId, String internalName, String role, String shiftStatus, String shiftCode, boolean online) {
                Platform.runLater(settingsView::onRealtimeShiftOrLockChanged);
            }

            @Override
            public void onSpamStatusUpdated(String conversationId, boolean spam, String reason, int score) {
                Platform.runLater(() -> {
                    chatPane.updateSpamStatus(conversationId, spam, reason, score);
                    boolean updatedList = false;
                    for (int i = 0; i < allConversations.size(); i++) {
                        ConversationItem c = allConversations.get(i);
                        if (c.id().equals(conversationId)) {
                            allConversations.set(i, c.withSpam(spam, reason, score));
                            updatedList = true;
                        }
                    }
                    if (updatedList) {
                        applyFilter();
                    }
                    refreshData();
                });
            }

            @Override
            public void onGroupSynced(ConversationItem group) {
                Platform.runLater(() -> {
                    syncedGroups.removeIf(g -> g.id().equals(group.id()));
                    syncedGroups.add(group);
                    if (chatPane.getCurrentConversation() != null
                            && chatPane.getCurrentConversation().id().equals(group.id())) {
                        chatPane.updateConversationMetadata(group);
                    }
                    refreshData();
                });
            }

            @Override
            public void onModerationBlocked(String conversationId, String messageId, String message, String politeSuggestion) {
                Platform.runLater(() -> {
                    chatPane.rejectOptimisticMessage(conversationId, messageId);
                    chatPane.showTransientError(message + (politeSuggestion == null || politeSuggestion.isBlank() ? "" : " • Gợi ý: " + politeSuggestion));
                });
            }

            @Override
            public void onSpamBlocked(String conversationId, String messageId, String message) {
                Platform.runLater(() -> {
                    chatPane.rejectOptimisticMessage(conversationId, messageId);
                    chatPane.showTransientError(message);
                    refreshData();
                });
            }

            @Override
            public void onLockViolation(String conversationId, String messageId, String message, SupportLockDto lock) {
                Platform.runLater(() -> {
                    chatPane.rejectOptimisticMessage(conversationId, messageId);
                    if (lock != null) chatPane.updateConversationLock(lock);
                    chatPane.showTransientError(message);
                });
            }

            @Override
            public void onSecurityError(String conversationId, String messageId, String message) {
                Platform.runLater(() -> {
                    chatPane.rejectOptimisticMessage(conversationId, messageId);
                    chatPane.showTransientError(message);
                });
            }
        };
    }

    private void updateConnectionBadge(boolean connected) {
        connIndicatorDot.setFill(Color.web(connected ? "#10B981" : "#F59E0B"));
        connDotText.setText(connected ? "Trực tuyến" : "Đang nối...");
    }

    private static String buildDirectId(String a, String b) {
        String[] pair = new String[]{a.toLowerCase(), b.toLowerCase()};
        Arrays.sort(pair);
        return "dm_" + pair[0] + "__" + pair[1];
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.toLowerCase().contains(needle);
    }

    private class ConversationCell extends ListCell<ConversationItem> {
        @Override
        protected void updateItem(ConversationItem item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                setContextMenu(null);
                return;
            }
            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("conv-card");
            if (isSelected()) row.getStyleClass().add("conv-card-selected");
            row.prefWidthProperty().bind(listView.widthProperty().subtract(18));
            row.setMaxWidth(Double.MAX_VALUE);

            StackPane avatar = item.isGroup()
                    ? UiKit.createGroupAvatar(item.title(), 40)
                    : UiKit.createAvatar(item.title(), 40, !item.spam());

            VBox info = new VBox(2);
            HBox.setHgrow(info, Priority.ALWAYS);
            info.setMinWidth(0);

            HBox top = new HBox(6);
            top.setAlignment(Pos.CENTER_LEFT);
            Label title = new Label(item.title());
            title.setStyle("-fx-font-weight: bold; -fx-font-size: 1.000em;");
            title.getStyleClass().add("lg-text-primary");
            title.setMaxWidth(Double.MAX_VALUE);
            title.setTextOverrun(OverrunStyle.ELLIPSIS);
            HBox.setHgrow(title, Priority.ALWAYS);
            Label time = new Label(item.lastTimestamp() == null ? "" : item.lastTimestamp());
            time.setStyle("-fx-font-size: 0.808em;");
            time.getStyleClass().add("lg-text-muted");
            time.setMinWidth(Region.USE_PREF_SIZE);
            top.getChildren().addAll(title, time);

            Label handleLbl = null;
            if (!item.isGroup() && item.subtitle() != null && item.subtitle().contains("@")
                    && item.lastMessage() != null && !item.lastMessage().isBlank()) {
                String handleText = item.subtitle().split("•")[0].trim();
                handleLbl = new Label(handleText);
                handleLbl.setStyle("-fx-font-size: 0.808em; -fx-font-weight: bold;");
                handleLbl.getStyleClass().add("lg-text-accent");
            }

            HBox mid = new HBox(6);
            mid.setAlignment(Pos.CENTER_LEFT);
            Label snippet = new Label(item.lastMessage() == null || item.lastMessage().isBlank()
                    ? item.subtitle() : item.lastMessage());
            snippet.getStyleClass().add("muted");
            snippet.setMaxWidth(Double.MAX_VALUE);
            snippet.setTextOverrun(OverrunStyle.ELLIPSIS);
            HBox.setHgrow(snippet, Priority.ALWAYS);
            mid.getChildren().add(snippet);
            if (item.unreadCount() > 0) {
                Label badge = new Label(String.valueOf(item.unreadCount()));
                badge.getStyleClass().add("unread-badge");
                badge.setMinWidth(Region.USE_PREF_SIZE);
                mid.getChildren().add(badge);
            }

            LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
            boolean isPinned = cfg.getStringSet(ChatPaneView.KEY_PINNED).contains(item.id());
            boolean isMuted = cfg.getStringSet(ChatPaneView.KEY_MUTED).contains(item.id());

            HBox chips = new HBox(4);
            if (isPinned) {
                Label p = new Label("Ghim");
                p.getStyleClass().add("chip-amber");
                chips.getChildren().add(p);
            }
            if (isMuted) {
                Label m = new Label("Im lặng");
                m.getStyleClass().add("chip-slate");
                chips.getChildren().add(m);
            }
            if (item.spam()) {
                Label s = new Label("Spam");
                s.getStyleClass().add("chip-red");
                chips.getChildren().add(s);
            } else if (item.isGroup()) {
                Label g = new Label("Nhóm • " + Math.max(1, item.memberIds().size()) + " TV");
                g.getStyleClass().add("chip-group");
                chips.getChildren().add(g);
            } else if (item.lastTimestamp() == null || item.lastTimestamp().isBlank()) {
                Label nc = new Label("Liên hệ mới");
                nc.getStyleClass().add("chip-slate");
                chips.getChildren().add(nc);
            }

            if (handleLbl != null) {
                info.getChildren().addAll(top, handleLbl, mid);
            } else {
                info.getChildren().addAll(top, mid);
            }
            if (!chips.getChildren().isEmpty()) {
                info.getChildren().add(chips);
            }
            row.getChildren().addAll(avatar, info);
            setGraphic(row);
            setContextMenu(buildConversationContextMenu(item, isPinned, isMuted));
        }
    }

    private ContextMenu buildConversationContextMenu(ConversationItem item, boolean isPinned, boolean isMuted) {
        ContextMenu cm = new ContextMenu();

        MenuItem openItem = new MenuItem("Mở cuộc trò chuyện");
        openItem.setOnAction(e -> {
            switchNav(NavSection.CHAT);
            listView.getSelectionModel().select(item);
            chatPane.showConversation(item);
        });

        MenuItem pinItem = new MenuItem(isPinned ? "Bỏ ghim hội thoại" : "Ghim hội thoại");
        pinItem.setOnAction(e -> {
            ServerEndpointConfig.getLocalConfig().toggleInSet(ChatPaneView.KEY_PINNED, item.id());
            applyFilter();
            listView.refresh();
        });

        MenuItem muteItem = new MenuItem(isMuted ? "Bật thông báo" : "Tắt thông báo");
        muteItem.setOnAction(e -> {
            ServerEndpointConfig.getLocalConfig().toggleInSet(ChatPaneView.KEY_MUTED, item.id());
            listView.refresh();
        });

        MenuItem spamItem = new MenuItem(item.spam() ? "Gỡ khỏi Mục Spam" : "Đánh dấu Spam");
        spamItem.setOnAction(e -> {
            boolean mark = !item.spam();
            String reason = "Đánh dấu thủ công";
            new Thread(() -> {
                boolean ok = mark ? apiClient.markSpam(item.id(), reason) : apiClient.unmarkSpam(item.id());
                Platform.runLater(() -> {
                    if (ok) {
                        for (int i = 0; i < allConversations.size(); i++) {
                            if (allConversations.get(i).id().equals(item.id())) {
                                allConversations.set(i, allConversations.get(i).withSpam(mark, mark ? reason : "", mark ? 100 : 0));
                                break;
                            }
                        }
                        chatPane.updateSpamStatus(item.id(), mark, mark ? reason : "", mark ? 100 : 0);
                        applyFilter();
                        refreshData();
                    }
                });
            }, "pulsedesk-conv-spam").start();
        });

        MenuItem clearItem = new MenuItem("Xóa lịch sử tin nhắn");
        clearItem.setOnAction(e -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            confirm.initOwner(ownerStage);
            confirm.setTitle("Xóa lịch sử tin nhắn");
            confirm.setHeaderText("Xóa toàn bộ tin nhắn trong \"" + item.title() + "\"?");
            confirm.setContentText("Hành động này sẽ xóa vĩnh viễn lịch sử tin nhắn trên máy chủ và không thể hoàn tác.");
            confirm.showAndWait().filter(btn -> btn == ButtonType.OK).ifPresent(btn -> new Thread(() -> {
                var res = apiClient.clearConversationMessages(item.id());
                Platform.runLater(() -> {
                    if (res.success()) {
                        chatPane.clearMessagesIfCurrent(item.id());
                        refreshData();
                    } else {
                        chatPane.showTransientError(res.message());
                    }
                });
            }, "pulsedesk-conv-clear").start());
        });

        cm.getItems().addAll(openItem, pinItem, muteItem, spamItem, new SeparatorMenuItem(), clearItem);

        if (item.isGroup()) {
            MenuItem leaveItem = new MenuItem("Rời khỏi nhóm");
            leaveItem.setOnAction(e -> {
                Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
                confirm.initOwner(ownerStage);
                confirm.setTitle("Rời khỏi nhóm");
                confirm.setHeaderText("Bạn chắc chắn muốn rời nhóm \"" + item.title() + "\"?");
                confirm.setContentText("Nếu bạn là thành viên cuối cùng, nhóm sẽ tự động được dọn dẹp.");
                confirm.showAndWait().filter(btn -> btn == ButtonType.OK).ifPresent(btn -> new Thread(() -> {
                    var res = apiClient.leaveGroup(item.id());
                    Platform.runLater(() -> {
                        if (res.success()) {
                            handleConversationRemoved(item.id());
                        } else {
                            chatPane.showTransientError(res.message());
                        }
                    });
                }, "pulsedesk-conv-leave").start());
            });
            cm.getItems().add(leaveItem);
        }
        return cm;
    }
}
