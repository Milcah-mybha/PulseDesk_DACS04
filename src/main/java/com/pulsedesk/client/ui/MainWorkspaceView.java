package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.RegisteredUserDto;
import com.pulsedesk.client.model.SupportLockDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.LocalClientConfig;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import com.pulsedesk.client.service.ServerEndpointConfig;
import com.pulsedesk.client.service.UdpMulticastClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.util.*;

/**
 * Không gian làm việc chính 3 cột kiểu Zalo kính mờ ánh sáng (UI/UX Pro Max):
 * 1. Cột icon xanh Zalo bên trái (66px): Avatar, Tin nhắn, Trợ lý AI, Kho tri thức / Chính sách, Cài đặt, Đăng xuất.
 * 2. Cột danh sách hội thoại kính mờ (308px): Tìm kiếm, Tạo/Vào nhóm, Ca trực gọn, Tab Tất cả / Nhóm / Spam.
 * 3. Vùng hiển thị kính mờ bên phải: Trò chuyện, Trợ lý AI 24/7, Trung tâm Tri thức, Chính sách, Cài đặt.
 */
public class MainWorkspaceView extends StackPane {

    private enum SidebarTab { CHATS, GROUPS, SPAM }
    private enum NavSection { CHAT, AI, KNOWLEDGE, POLICIES, INVOICES, SETTINGS }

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
    private final Circle connIndicatorDot = new Circle(4.5, Color.web("#F59E0B"));
    private final Label connDotText = new Label("Đang kết nối");
    private final Button tabChatsBtn = new Button("Tất cả");
    private final Button tabGroupsBtn = new Button("Nhóm");
    private final Button tabSpamBtn = new Button("Spam (0)");

    private final Button railChat = new Button();
    private final Button railAi = new Button();
    private final Button railKb = new Button();
    private final Button railPolicy = new Button();
    private final Button railInvoices = new Button();
    private final Button railSettings = new Button();
    private final Button railImeBtn = new Button();
    private final StackPane railAvatarSlot = new StackPane();
    private final java.util.function.Consumer<Boolean> imeListener = enabled -> Platform.runLater(this::syncImeButton);

    private final StackPane rightStage = new StackPane();

    private final ChatPaneView chatPane;
    private final AiAssistantView aiView;
    private final KnowledgeHubView kbView;
    private final CustomerPoliciesView policiesView;
    private final CustomerInvoicesView invoicesView;
    private final SettingsView settingsView;

    private final PulseTcpClient.TcpListener tcpListener;
    private final UdpMulticastClient multicastClient;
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
        this.aiView = new AiAssistantView(session, apiClient, this::openSupportChatWithDraft);
        this.kbView = session.isStaffOrAdmin()
                ? new KnowledgeHubView(ownerStage, session, apiClient, draft -> {
                    switchNav(NavSection.CHAT);
                    chatPane.insertDraftText(draft);
                })
                : null;
        this.policiesView = new CustomerPoliciesView(apiClient);
        this.invoicesView = new CustomerInvoicesView(apiClient, this::openSupportChatWithDraft);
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
                () -> switchNav(NavSection.POLICIES),
                onLogout
        );

        HBox shell = new HBox(10);
        shell.setPadding(new Insets(10));

        VBox zaloRail = buildZaloRail();
        VBox convPanel = buildConversationPanel();

        rightStage.getStyleClass().add("glass-panel");
        rightStage.getChildren().setAll(chatPane);
        HBox.setHgrow(rightStage, Priority.ALWAYS);

        shell.getChildren().addAll(zaloRail, convPanel, rightStage);
        VBox.setVgrow(shell, Priority.ALWAYS);

        configureMulticastBanner();
        VBox rootWrap = new VBox(6, multicastBanner, shell);
        getChildren().add(UiKit.wrapAmbientBackdrop(rootWrap));

        this.tcpListener = createTcpListener();
        tcpClient.addListener(tcpListener);
        if (this.multicastClient != null) {
            this.multicastClient.addListener(multicastListener);
        }
        VietnameseTelexIme.addEnabledListener(imeListener);
        addEventFilter(KeyEvent.KEY_PRESSED, ev -> {
            if (ev.isAltDown() && !ev.isControlDown() && !ev.isMetaDown() && ev.getCode() == KeyCode.V) {
                ev.consume();
                VietnameseTelexIme.toggleEnabled();
            }
        });
        updateConnectionBadge(tcpClient.isConnected());

        refreshData();
    }

    public void dispose() {
        tcpClient.removeListener(tcpListener);
        if (multicastClient != null) {
            multicastClient.removeListener(multicastListener);
        }
        VietnameseTelexIme.removeEnabledListener(imeListener);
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

    private void openConversationFromSettings(String convId) {
        switchNav(NavSection.CHAT);
        selectConversationById(convId);
    }

    private void refreshRailAvatar() {
        StackPane avatar = UiKit.createAvatar(session.bestDisplayName(), 42, true);
        String handleSuffix = session.displayHandle().isEmpty() ? "" : " (" + session.displayHandle() + ")";
        UiKit.installTooltip(avatar, session.bestDisplayName() + handleSuffix + "\n" + session.roleLabelVi());
        railAvatarSlot.getChildren().setAll(avatar);
    }

    private VBox buildZaloRail() {
        VBox rail = new VBox(10);
        rail.getStyleClass().add("zalo-rail");
        rail.setAlignment(Pos.TOP_CENTER);
        rail.setPrefWidth(66);
        rail.setMinWidth(66);
        rail.setMaxWidth(66);
        rail.setPadding(new Insets(14, 0, 14, 0));

        railAvatarSlot.setAlignment(Pos.CENTER);
        refreshRailAvatar();

        configureRailButton(railChat, UiKit.ICON_CHAT, "Tin nhắn", () -> switchNav(NavSection.CHAT));
        configureRailButton(railAi, UiKit.ICON_AI_SPARKLE, "Trợ lý AI 24/7", () -> switchNav(NavSection.AI));
        configureRailButton(railKb, UiKit.ICON_KNOWLEDGE, "Trung tâm Tri thức AI", () -> switchNav(NavSection.KNOWLEDGE));
        configureRailButton(railPolicy, UiKit.ICON_POLICY, "Chính sách & Hướng dẫn", () -> switchNav(NavSection.POLICIES));
        configureRailButton(railInvoices, UiKit.ICON_INVOICE, "Hóa đơn của tôi", () -> switchNav(NavSection.INVOICES));
        configureRailButton(railSettings, UiKit.ICON_SETTINGS, "Cài đặt hệ thống", () -> switchNav(NavSection.SETTINGS));

        Button railLogout = new Button();
        railLogout.setGraphic(UiKit.iconBox(UiKit.ICON_LOGOUT, 20, "#FFFFFF"));
        railLogout.getStyleClass().addAll("rail-btn", "rail-btn-logout");
        UiKit.installTooltip(railLogout, "Đăng xuất");
        railLogout.setOnAction(e -> onLogout.run());

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        railImeBtn.setOnAction(e -> VietnameseTelexIme.toggleEnabled());
        syncImeButton();

        if (session.isCustomer()) {
            rail.getChildren().addAll(railAvatarSlot, new Region() {{ setMinHeight(6); }},
                    railChat, railAi, railPolicy, railInvoices, spacer, railImeBtn, railSettings, railLogout);
        } else {
            rail.getChildren().addAll(railAvatarSlot, new Region() {{ setMinHeight(6); }},
                    railChat, railAi, railKb, spacer, railImeBtn, railSettings, railLogout);
        }

        syncRailButtons();
        return rail;
    }

    private void syncImeButton() {
        boolean on = VietnameseTelexIme.isEnabled();
        railImeBtn.setText(on ? "VI" : "EN");
        railImeBtn.getStyleClass().setAll(on ? new String[]{"rail-ime-btn", "rail-ime-btn-on"} : new String[]{"rail-ime-btn"});
        UiKit.installTooltip(railImeBtn, on
                ? "Bộ gõ Tiếng Việt (Telex): ĐANG BẬT\nBấm hoặc nhấn Alt+V để tắt"
                : "Bộ gõ Tiếng Việt (Telex): ĐANG TẮT\nBấm hoặc nhấn Alt+V để bật");
    }

    private void configureRailButton(Button btn, String iconPath, String tooltip, Runnable onClick) {
        btn.setGraphic(UiKit.iconBox(iconPath, 21, "#FFFFFF"));
        btn.getStyleClass().add("rail-btn");
        UiKit.installTooltip(btn, tooltip);
        btn.setOnAction(e -> onClick.run());
    }

    private void syncRailButtons() {
        setRailActive(railChat, activeNav == NavSection.CHAT);
        setRailActive(railAi, activeNav == NavSection.AI);
        setRailActive(railKb, activeNav == NavSection.KNOWLEDGE);
        setRailActive(railPolicy, activeNav == NavSection.POLICIES);
        setRailActive(railInvoices, activeNav == NavSection.INVOICES);
        setRailActive(railSettings, activeNav == NavSection.SETTINGS);
    }

    private void setRailActive(Button btn, boolean active) {
        btn.getStyleClass().setAll(active ? new String[]{"rail-btn", "rail-btn-active"} : new String[]{"rail-btn"});
    }

    private VBox buildConversationPanel() {
        VBox panel = new VBox(9);
        panel.getStyleClass().add("glass-panel");
        panel.setPrefWidth(308);
        panel.setMinWidth(275);
        panel.setMaxWidth(340);
        panel.setPadding(new Insets(14, 11, 10, 11));

        // Header title + connection status
        HBox titleRow = new HBox(8);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        titleRow.setPadding(new Insets(0, 3, 0, 3));
        Label titleLbl = new Label("Tin nhắn");
        titleLbl.setStyle("-fx-font-size: 17px; -fx-font-weight: bold; -fx-text-fill: #0F172A;");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox statusPill = new HBox(5, connIndicatorDot, connDotText);
        statusPill.setAlignment(Pos.CENTER_LEFT);
        connDotText.setStyle("-fx-font-size: 10.5px; -fx-font-weight: bold; -fx-text-fill: #475569;");
        UiKit.installTooltip(statusPill, "Trạng thái kết nối thời gian thực");
        titleRow.getChildren().addAll(titleLbl, sp, statusPill);

        // Search row + compact Zalo group icons
        HBox searchRow = new HBox(6);
        searchRow.setAlignment(Pos.CENTER_LEFT);
        StackPane searchWrap = new StackPane();
        searchField.setPromptText("Tìm tên hoặc @username...");
        searchField.getStyleClass().add("zalo-search");
        VietnameseTelexIme.install(searchField);
        searchField.setStyle("-fx-padding: 7 30 7 32;");
        Button clearSearchBtn = new Button();
        clearSearchBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 11, "#64748B"));
        clearSearchBtn.getStyleClass().add("mini-clear-btn");
        UiKit.installTooltip(clearSearchBtn, "Xóa từ khóa tìm kiếm");
        clearSearchBtn.setVisible(false);
        clearSearchBtn.setManaged(false);
        clearSearchBtn.setOnAction(e -> searchField.clear());
        StackPane.setAlignment(clearSearchBtn, Pos.CENTER_RIGHT);
        StackPane.setMargin(clearSearchBtn, new Insets(0, 6, 0, 0));

        searchField.textProperty().addListener((obs, o, n) -> {
            boolean hasText = n != null && !n.isEmpty();
            clearSearchBtn.setVisible(hasText);
            clearSearchBtn.setManaged(hasText);
            applyFilter();
        });
        searchField.setOnAction(e -> triggerLiveUserSearch(searchField.getText()));
        StackPane searchIcon = UiKit.iconBox(UiKit.ICON_SEARCH, 15, "#64748B");
        searchIcon.setMouseTransparent(true);
        StackPane.setAlignment(searchIcon, Pos.CENTER_LEFT);
        StackPane.setMargin(searchIcon, new Insets(0, 0, 0, 10));
        searchWrap.getChildren().addAll(searchField, searchIcon, clearSearchBtn);
        HBox.setHgrow(searchWrap, Priority.ALWAYS);
        searchRow.getChildren().add(searchWrap);

        Button createGrpBtn = new Button();
        createGrpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_GROUP_ADD, 16, "#334155"));
        createGrpBtn.getStyleClass().add("icon-btn");
        UiKit.installTooltip(createGrpBtn, "Tạo nhóm mới");
        createGrpBtn.setOnAction(e -> openCreateGroupDialog());

        Button joinGrpBtn = new Button();
        joinGrpBtn.setGraphic(UiKit.iconBox(UiKit.ICON_GROUP_JOIN, 16, "#334155"));
        joinGrpBtn.getStyleClass().add("icon-btn");
        UiKit.installTooltip(joinGrpBtn, "Tham gia nhóm bằng mã phòng");
        joinGrpBtn.setOnAction(e -> openJoinGroupDialog());

        searchRow.getChildren().addAll(createGrpBtn, joinGrpBtn);

        panel.getChildren().addAll(titleRow, searchRow);

        // Pill filter tabs (Tất cả / Nhóm / Spam) dùng chung cho mọi người dùng
        HBox tabsRow = new HBox(6, tabChatsBtn, tabGroupsBtn, tabSpamBtn);
        tabsRow.setAlignment(Pos.CENTER_LEFT);
        tabsRow.setPadding(new Insets(0, 2, 0, 2));
        UiKit.installTooltip(tabChatsBtn, "Hiển thị tất cả trò chuyện riêng và nhóm");
        UiKit.installTooltip(tabGroupsBtn, "Chỉ hiển thị các nhóm bạn đã tham gia");
        UiKit.installTooltip(tabSpamBtn, "Hội thoại bị đánh dấu hoặc chặn Spam");
        tabChatsBtn.setOnAction(e -> { activeTab = SidebarTab.CHATS; syncTabs(); });
        tabGroupsBtn.setOnAction(e -> { activeTab = SidebarTab.GROUPS; syncTabs(); });
        tabSpamBtn.setOnAction(e -> { activeTab = SidebarTab.SPAM; syncTabs(); });
        panel.getChildren().add(tabsRow);

        // Pinned Zalo OA-style shortcut for AI Assistant
        HBox aiShortcut = new HBox(10);
        aiShortcut.getStyleClass().add("glass-shortcut-card");
        aiShortcut.setAlignment(Pos.CENTER_LEFT);
        StackPane aiAvatar = UiKit.createAvatar("AI", 38, true, true);
        VBox aiText = new VBox(2);
        Label aiName = new Label("Trợ lý AI 24/7");
        aiName.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #0F172A;");
        Label aiSub = new Label("Giải đáp tức thì • Trích dẫn chuẩn");
        aiSub.setStyle("-fx-font-size: 11px; -fx-text-fill: #0055D4;");
        aiText.getChildren().addAll(aiName, aiSub);
        aiShortcut.getChildren().addAll(aiAvatar, aiText);
        UiKit.installTooltip(aiShortcut, "Mở Trợ lý AI hỏi đáp 24/7");
        aiShortcut.setOnMouseClicked(e -> switchNav(NavSection.AI));
        panel.getChildren().add(aiShortcut);

        // Conversation list
        listView.setStyle("-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        listView.setCellFactory(lv -> new ConversationCell());
        listView.getSelectionModel().selectedItemProperty().addListener((obs, oldV, selected) -> {
            if (syncingSelection || selected == null) return;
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
        VBox.setVgrow(listView, Priority.ALWAYS);
        panel.getChildren().add(listView);

        syncTabs();
        return panel;
    }

    private void syncTabs() {
        tabChatsBtn.getStyleClass().setAll(activeTab == SidebarTab.CHATS ? "pill-tab-active" : "pill-tab");
        tabGroupsBtn.getStyleClass().setAll(activeTab == SidebarTab.GROUPS ? "pill-tab-active" : "pill-tab");
        tabSpamBtn.getStyleClass().setAll(activeTab == SidebarTab.SPAM ? "pill-tab-active" : "pill-tab");
        applyFilter();
    }

    private void switchNav(NavSection target) {
        NavSection effectiveTarget = (target == NavSection.KNOWLEDGE && session.isCustomer())
                ? NavSection.POLICIES
                : target;
        activeNav = effectiveTarget;
        syncRailButtons();
        javafx.scene.Node view = switch (effectiveTarget) {
            case AI -> aiView;
            case KNOWLEDGE -> kbView != null ? kbView : chatPane;
            case POLICIES -> policiesView;
            case INVOICES -> invoicesView;
            case SETTINGS -> settingsView;
            default -> chatPane;
        };
        rightStage.getChildren().setAll(view);
        if (effectiveTarget == NavSection.KNOWLEDGE && kbView != null) {
            kbView.reloadAll();
        } else if (effectiveTarget == NavSection.INVOICES) {
            invoicesView.reload();
        } else if (effectiveTarget == NavSection.SETTINGS) {
            settingsView.onShown();
        }
    }

    private void openSupportChatWithDraft(String draft) {
        switchNav(NavSection.CHAT);
        if (session.isCustomer()) {
            String supportId = "support_" + session.canonicalKey();
            ConversationItem existing = allConversations.stream()
                    .filter(c -> supportId.equals(c.id()))
                    .findFirst()
                    .orElse(null);
            if (existing == null) {
                existing = new ConversationItem(
                        supportId,
                        "Hỗ trợ CSKH",
                        "Kênh hỗ trợ trực tuyến 24/7",
                        session.canonicalKey(),
                        session.bestDisplayName(),
                        false,
                        "",
                        List.of(session.canonicalKey()),
                        "Hỗ trợ khách hàng",
                        false,
                        "",
                        0,
                        0,
                        "Bắt đầu trò chuyện với tư vấn viên",
                        "",
                        null
                );
                allConversations.add(0, existing);
                applyFilter();
            }
            chatPane.showConversation(existing);
            selectConversationById(supportId);
        } else if (chatPane.getCurrentConversation() == null && !allConversations.isEmpty()) {
            ConversationItem first = allConversations.get(0);
            chatPane.showConversation(first);
            selectConversationById(first.id());
        }
        if (draft != null && !draft.isBlank()) {
            chatPane.insertDraftText(draft);
        }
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
                merged.put(updated.id(), updated);
            }

            for (RegisteredUserDto u : users) {
                String otherKey = u.canonicalKey();
                if (otherKey.equalsIgnoreCase(session.canonicalKey())) continue;
                String dmId = buildDirectId(session.canonicalKey(), otherKey);
                merged.putIfAbsent(dmId, new ConversationItem(
                        dmId, u.bestDisplayName(), buildUserSubtitle(u),
                        otherKey, u.bestDisplayName(), false, "", List.of(session.canonicalKey(), otherKey),
                        "Trò chuyện riêng", false, "", 0, 0, "Bắt đầu trao đổi riêng", "", null
                ));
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
                            "Trò chuyện riêng", false, "", 0, 0, "Bắt đầu trao đổi riêng", "", null
                    ));
                }
                seenIds.add(convId);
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
        errorLbl.setStyle("-fx-text-fill: #DC2626; -fx-font-size: 12px;");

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
                nLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 12.5px; -fx-text-fill: #0F172A;");
                String handle = u.displayHandle().isEmpty() ? u.email() : u.displayHandle();
                Label hLbl = new Label(handle);
                hLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #0055D4;");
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
        Scene sc = new Scene(root, 460, 560);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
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
        codeF.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");

        Label errorLbl = new Label("");
        errorLbl.setWrapText(true);
        errorLbl.setStyle("-fx-text-fill: #DC2626; -fx-font-size: 12px;");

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
        Scene sc = new Scene(root, 400, 250);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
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
                Platform.runLater(() -> chatPane.showTransientError(message + (politeSuggestion == null || politeSuggestion.isBlank() ? "" : " • Gợi ý: " + politeSuggestion)));
            }

            @Override
            public void onSpamBlocked(String conversationId, String messageId, String message) {
                Platform.runLater(() -> chatPane.showTransientError(message));
            }

            @Override
            public void onLockViolation(String conversationId, String messageId, String message, SupportLockDto lock) {
                Platform.runLater(() -> {
                    if (lock != null) chatPane.updateConversationLock(lock);
                    chatPane.showTransientError(message);
                });
            }

            @Override
            public void onSecurityError(String conversationId, String messageId, String message) {
                Platform.runLater(() -> chatPane.showTransientError(message));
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
            title.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #0F172A;");
            title.setMaxWidth(Double.MAX_VALUE);
            title.setTextOverrun(OverrunStyle.ELLIPSIS);
            HBox.setHgrow(title, Priority.ALWAYS);
            Label time = new Label(item.lastTimestamp() == null ? "" : item.lastTimestamp());
            time.setStyle("-fx-font-size: 10.5px; -fx-text-fill: #64748B;");
            time.setMinWidth(Region.USE_PREF_SIZE);
            top.getChildren().addAll(title, time);

            Label handleLbl = null;
            if (!item.isGroup() && item.subtitle() != null && item.subtitle().contains("@")
                    && item.lastMessage() != null && !item.lastMessage().isBlank()) {
                String handleText = item.subtitle().split("•")[0].trim();
                handleLbl = new Label(handleText);
                handleLbl.setStyle("-fx-font-size: 10.5px; -fx-text-fill: #0055D4; -fx-font-weight: bold;");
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
        }
    }
}
