package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.RegisteredUserDto;
import com.pulsedesk.client.model.SupportLockDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.util.*;

/**
 * Màn hình chính 2 cột của PulseDesk JavaFX:
 * - Cột trái: tài khoản, trạng thái ca trực, tìm kiếm, tab Hội thoại / Nhóm / Spam (hoặc Hỗ trợ / Chính sách), điều hướng dưới.
 * - Cột phải: chuyển đổi giữa Trò chuyện, Trợ lý AI, Tri thức AI, Chính sách và Cài đặt.
 */
public class MainWorkspaceView extends BorderPane {

    private enum SidebarTab { CHATS, GROUPS, SPAM }
    private enum NavSection { CHAT, AI, KNOWLEDGE, POLICIES, SETTINGS }

    private final Stage ownerStage;
    private UserSession session;
    private final PulseApiClient apiClient;
    private final PulseTcpClient tcpClient;
    private final Runnable onLogout;

    private SidebarTab activeTab = SidebarTab.CHATS;
    private NavSection activeNav = NavSection.CHAT;

    private final List<ConversationItem> allConversations = new ArrayList<>();
    private final List<ConversationItem> syncedGroups = new ArrayList<>();
    private final ObservableList<ConversationItem> displayedItems = FXCollections.observableArrayList();
    private final ListView<ConversationItem> listView = new ListView<>(displayedItems);

    private final TextField searchField = new TextField();
    private final Label connDot = new Label("● Đang kết nối");
    private final Button tabChatsBtn = new Button("Hội thoại");
    private final Button tabGroupsBtn = new Button("Nhóm");
    private final Button tabSpamBtn = new Button("Spam (0)");
    private final HBox groupActionsRow = new HBox(6);

    private final Button navChat = new Button("Trò chuyện");
    private final Button navAi = new Button("Trợ lý AI");
    private final Button navKb = new Button("Tri thức AI");
    private final Button navSettings = new Button("Cài đặt");

    private final ChatPaneView chatPane;
    private final AiAssistantView aiView;
    private final KnowledgeHubView kbView;
    private final CustomerPoliciesView policiesView;
    private final SettingsView settingsView;

    private final PulseTcpClient.TcpListener tcpListener;

    public MainWorkspaceView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Runnable onLogout
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.tcpClient = tcpClient;
        this.onLogout = onLogout;

        this.chatPane = new ChatPaneView(ownerStage, session, apiClient, tcpClient, this::refreshData);
        this.aiView = new AiAssistantView(session, apiClient);
        this.kbView = session.isStaffOrAdmin()
                ? new KnowledgeHubView(ownerStage, session, apiClient, draft -> {
                    switchNav(NavSection.CHAT);
                    chatPane.insertDraftText(draft);
                })
                : null;
        this.policiesView = new CustomerPoliciesView(apiClient);
        this.settingsView = new SettingsView(ownerStage, session, apiClient, tcpClient);

        setLeft(buildSidebar());
        setCenter(chatPane);

        this.tcpListener = createTcpListener();
        tcpClient.addListener(tcpListener);
        updateConnectionBadge(tcpClient.isConnected());

        refreshData();
    }

    public void dispose() {
        tcpClient.removeListener(tcpListener);
    }

    private VBox buildSidebar() {
        VBox side = new VBox(10);
        side.getStyleClass().add("sidebar");
        side.setPrefWidth(320);
        side.setMinWidth(285);
        side.setPadding(new Insets(12, 10, 8, 10));

        // Account header
        VBox profileCard = new VBox(6);
        profileCard.setPadding(new Insets(10));
        profileCard.setStyle("-fx-background-color: #F8FAFC; -fx-background-radius: 12; -fx-border-color: #E2E8F0; -fx-border-radius: 12;");
        HBox topRow = new HBox(8);
        topRow.setAlignment(Pos.CENTER_LEFT);
        VBox nameCol = new VBox(1);
        Label nameLbl = new Label(session.bestDisplayName());
        nameLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 13.5px;");
        Label roleLbl = new Label(session.roleLabelVi());
        roleLbl.getStyleClass().add("chip-blue");
        nameCol.getChildren().addAll(nameLbl, roleLbl);
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button logoutBtn = new Button("Đăng xuất");
        logoutBtn.getStyleClass().add("btn-ghost");
        logoutBtn.setStyle("-fx-font-size: 11px; -fx-padding: 4 8;");
        logoutBtn.setOnAction(e -> onLogout.run());
        topRow.getChildren().addAll(nameCol, sp, logoutBtn);

        connDot.setStyle("-fx-font-size: 11px; -fx-font-weight: bold;");
        profileCard.getChildren().addAll(topRow, connDot);

        if (session.isStaffOrAdmin()) {
            ComboBox<String> shiftBox = new ComboBox<>();
            shiftBox.getItems().addAll("Đang trực (ON_DUTY)", "Nghỉ giải lao (BREAK)", "Kết thúc ca (OFF_DUTY)");
            shiftBox.setValue("Đang trực (ON_DUTY)");
            shiftBox.setMaxWidth(Double.MAX_VALUE);
            shiftBox.setOnAction(e -> {
                String sel = shiftBox.getValue();
                String code = sel.contains("BREAK") ? "BREAK" : (sel.contains("OFF_DUTY") ? "OFF_DUTY" : "ON_DUTY");
                session = session.withShift(code, session.shiftCode());
                new Thread(() -> {
                    apiClient.updateShift(session, code, session.shiftCode());
                    tcpClient.sendShiftStatus(session, code, session.shiftCode());
                }, "pulsedesk-shift").start();
            });
            profileCard.getChildren().add(shiftBox);
        }

        // Search
        searchField.setPromptText("Tìm hội thoại, khách hàng, chủ đề...");
        searchField.textProperty().addListener((obs, o, n) -> applyFilter());

        // Tabs
        HBox tabsRow = new HBox(6);
        if (session.isStaffOrAdmin()) {
            tabChatsBtn.setMaxWidth(Double.MAX_VALUE);
            tabGroupsBtn.setMaxWidth(Double.MAX_VALUE);
            tabSpamBtn.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(tabChatsBtn, Priority.ALWAYS);
            HBox.setHgrow(tabGroupsBtn, Priority.ALWAYS);
            HBox.setHgrow(tabSpamBtn, Priority.ALWAYS);
            tabChatsBtn.setOnAction(e -> { activeTab = SidebarTab.CHATS; syncTabs(); });
            tabGroupsBtn.setOnAction(e -> { activeTab = SidebarTab.GROUPS; syncTabs(); });
            tabSpamBtn.setOnAction(e -> { activeTab = SidebarTab.SPAM; syncTabs(); });
            tabsRow.getChildren().addAll(tabChatsBtn, tabGroupsBtn, tabSpamBtn);
        } else {
            tabChatsBtn.setText("Hỗ trợ CSKH");
            tabGroupsBtn.setText("Chính sách");
            tabChatsBtn.setMaxWidth(Double.MAX_VALUE);
            tabGroupsBtn.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(tabChatsBtn, Priority.ALWAYS);
            HBox.setHgrow(tabGroupsBtn, Priority.ALWAYS);
            tabChatsBtn.setOnAction(e -> { activeTab = SidebarTab.CHATS; switchNav(NavSection.CHAT); syncTabs(); });
            tabGroupsBtn.setOnAction(e -> { activeTab = SidebarTab.GROUPS; switchNav(NavSection.POLICIES); syncTabs(); });
            tabsRow.getChildren().addAll(tabChatsBtn, tabGroupsBtn);
        }

        // Group buttons for Staff/Admin
        Button newGroupBtn = new Button("+ Tạo nhóm");
        newGroupBtn.getStyleClass().add("btn-secondary");
        newGroupBtn.setMaxWidth(Double.MAX_VALUE);
        newGroupBtn.setOnAction(e -> openCreateGroupDialog());
        Button joinGroupBtn = new Button("Vào mã phòng");
        joinGroupBtn.getStyleClass().add("btn-ghost");
        joinGroupBtn.setMaxWidth(Double.MAX_VALUE);
        joinGroupBtn.setOnAction(e -> openJoinGroupDialog());
        HBox.setHgrow(newGroupBtn, Priority.ALWAYS);
        HBox.setHgrow(joinGroupBtn, Priority.ALWAYS);
        groupActionsRow.getChildren().addAll(newGroupBtn, joinGroupBtn);

        // Conversation list
        listView.setCellFactory(lv -> new ConversationCell());
        listView.getSelectionModel().selectedItemProperty().addListener((obs, oldV, selected) -> {
            if (selected != null) {
                switchNav(NavSection.CHAT);
                chatPane.showConversation(selected);
            }
        });
        VBox.setVgrow(listView, Priority.ALWAYS);

        // Bottom navigation
        HBox bottomNav = new HBox(4);
        bottomNav.getStyleClass().add("bottom-nav");
        bottomNav.setPadding(new Insets(8, 0, 2, 0));
        navChat.setOnAction(e -> switchNav(NavSection.CHAT));
        navAi.setOnAction(e -> switchNav(NavSection.AI));
        navKb.setOnAction(e -> switchNav(NavSection.KNOWLEDGE));
        navSettings.setOnAction(e -> switchNav(NavSection.SETTINGS));

        List<Button> navBtns = new ArrayList<>(List.of(navChat, navAi));
        if (session.isStaffOrAdmin()) navBtns.add(navKb);
        navBtns.add(navSettings);
        for (Button b : navBtns) {
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            bottomNav.getChildren().add(b);
        }

        side.getChildren().addAll(profileCard, searchField, tabsRow, groupActionsRow, listView, bottomNav);
        syncTabs();
        syncNavButtons();
        return side;
    }

    private void syncTabs() {
        tabChatsBtn.getStyleClass().setAll(activeTab == SidebarTab.CHATS ? "seg-btn-active" : "seg-btn");
        tabGroupsBtn.getStyleClass().setAll(activeTab == SidebarTab.GROUPS ? "seg-btn-active" : "seg-btn");
        tabSpamBtn.getStyleClass().setAll(activeTab == SidebarTab.SPAM ? "seg-btn-active" : "seg-btn");
        boolean showGroupActions = session.isStaffOrAdmin() && activeTab == SidebarTab.GROUPS;
        groupActionsRow.setVisible(showGroupActions);
        groupActionsRow.setManaged(showGroupActions);
        applyFilter();
    }

    private void syncNavButtons() {
        navChat.getStyleClass().setAll("nav-btn", activeNav == NavSection.CHAT ? "nav-btn-active" : "");
        navAi.getStyleClass().setAll("nav-btn", activeNav == NavSection.AI ? "nav-btn-active" : "");
        navKb.getStyleClass().setAll("nav-btn", activeNav == NavSection.KNOWLEDGE ? "nav-btn-active" : "");
        navSettings.getStyleClass().setAll("nav-btn", activeNav == NavSection.SETTINGS ? "nav-btn-active" : "");
    }

    private void switchNav(NavSection target) {
        activeNav = target;
        syncNavButtons();
        setCenter(switch (target) {
            case AI -> aiView;
            case KNOWLEDGE -> kbView != null ? kbView : chatPane;
            case POLICIES -> policiesView;
            case SETTINGS -> settingsView;
            default -> chatPane;
        });
        if (target == NavSection.KNOWLEDGE && kbView != null) {
            kbView.reloadAll();
        }
    }

    public void refreshData() {
        new Thread(() -> {
            List<ConversationItem> remote = apiClient.fetchConversations();
            PulseApiClient.SupportSnapshot sup = apiClient.fetchSupportState();
            List<PulseApiClient.SpamEntry> spamList = session.isStaffOrAdmin() ? apiClient.fetchSpamConversations() : List.of();
            List<RegisteredUserDto> users = session.isStaffOrAdmin() ? apiClient.fetchUsers() : List.of();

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
                merged.put(updated.id(), updated);
            }

            // Ensure Customer always sees their own support channel
            if (session.isCustomer()) {
                String myConvId = "support_" + session.canonicalKey();
                merged.putIfAbsent(myConvId, new ConversationItem(
                        myConvId, "Hỗ trợ khách hàng PulseDesk", "Kênh tư vấn trực tuyến 24/7",
                        session.canonicalKey(), session.bestDisplayName(), false, "",
                        List.of(session.canonicalKey()), "Tư vấn chung", false, "", 0, 0,
                        "Nhắn tin để gặp tư vấn viên ngay", "", SupportLockDto.waiting(myConvId)
                ));
            } else {
                // Ensure internal colleagues appear for 1-1 DM
                for (RegisteredUserDto u : users) {
                    String otherKey = u.canonicalKey();
                    if (otherKey.equalsIgnoreCase(session.canonicalKey())) continue;
                    if ("STAFF".equalsIgnoreCase(u.normalizedRole()) || "ADMIN".equalsIgnoreCase(u.normalizedRole())) {
                        String dmId = buildDirectId(session.canonicalKey(), otherKey);
                        merged.putIfAbsent(dmId, new ConversationItem(
                                dmId, u.bestDisplayName() + " (Nội bộ)", u.roleTitle().isBlank() ? "Đồng nghiệp" : u.roleTitle(),
                                otherKey, u.bestDisplayName(), false, "", List.of(session.canonicalKey(), otherKey),
                                "Trao đổi nội bộ", false, "", 0, 0, "Bắt đầu trao đổi nội bộ", "", null
                        ));
                    }
                }
            }

            for (ConversationItem g : syncedGroups) {
                merged.putIfAbsent(g.id(), g);
            }

            List<ConversationItem> finalList = new ArrayList<>(merged.values());
            Platform.runLater(() -> {
                allConversations.clear();
                allConversations.addAll(finalList);
                applyFilter();
                if (chatPane.getCurrentConversation() == null && !displayedItems.isEmpty()) {
                    listView.getSelectionModel().select(0);
                } else if (chatPane.getCurrentConversation() != null) {
                    String curId = chatPane.getCurrentConversation().id();
                    for (ConversationItem c : allConversations) {
                        if (c.id().equals(curId)) {
                            if (c.lockRecord() != null) chatPane.updateConversationLock(c.lockRecord());
                            chatPane.updateSpamStatus(c.id(), c.spam(), c.spamReason(), c.spamScore());
                            break;
                        }
                    }
                }
            });
        }, "pulsedesk-refresh").start();
    }

    private void applyFilter() {
        long spamCount = allConversations.stream().filter(ConversationItem::spam).count();
        tabSpamBtn.setText("Spam (" + spamCount + ")");

        String query = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();
        List<ConversationItem> filtered = new ArrayList<>();
        for (ConversationItem c : allConversations) {
            boolean matchesTab = switch (activeTab) {
                case SPAM -> c.spam();
                case GROUPS -> c.isGroup() && !c.spam();
                case CHATS -> !c.isGroup() && !c.spam();
            };
            if (!matchesTab) continue;
            if (!query.isEmpty()) {
                boolean hit = contains(c.title(), query) || contains(c.issueType(), query)
                        || contains(c.lastMessage(), query) || contains(c.groupCode(), query);
                if (!hit) continue;
            }
            filtered.add(c);
        }
        displayedItems.setAll(filtered);
    }

    private void openCreateGroupDialog() {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Tạo nhóm trao đổi nội bộ");

        TextField nameF = new TextField();
        nameF.setPromptText("VD: Nhóm xử lý đơn hàng tháng 12");
        TextField topicF = new TextField("Thảo luận nội bộ");
        Button create = new Button("Tạo nhóm");
        create.getStyleClass().add("btn-primary");
        create.setOnAction(e -> {
            String name = nameF.getText().trim();
            if (name.isEmpty()) return;
            String code = String.valueOf(100000 + new Random().nextInt(899999));
            String id = "grp_" + code;
            ConversationItem group = new ConversationItem(
                    id, name, topicF.getText().trim(), "", name, true, code,
                    List.of(session.canonicalKey()), topicF.getText().trim(), false, "", 0, 0,
                    "Mã phòng: " + code, "", null
            );
            syncedGroups.add(group);
            new Thread(() -> tcpClient.sendGroupSync(group, session), "pulsedesk-grp-sync").start();
            d.close();
            refreshData();
        });

        VBox box = new VBox(9, new Label("Tên nhóm"), nameF, new Label("Chủ đề"), topicF, create);
        box.setPadding(new Insets(16));
        Scene sc = new Scene(box, 380, 220);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        d.setScene(sc);
        d.show();
    }

    private void openJoinGroupDialog() {
        TextInputDialog dlg = new TextInputDialog();
        dlg.setTitle("Tham gia nhóm nội bộ");
        dlg.setHeaderText("Nhập mã phòng 6 chữ số do đồng nghiệp chia sẻ");
        dlg.setContentText("Mã phòng:");
        dlg.showAndWait().ifPresent(code -> {
            String clean = code.trim();
            if (clean.isEmpty()) return;
            String id = clean.startsWith("grp_") ? clean : "grp_" + clean;
            ConversationItem group = new ConversationItem(
                    id, "Nhóm phòng #" + clean, "Trao đổi nội bộ", "", "Nhóm phòng #" + clean,
                    true, clean, List.of(session.canonicalKey()), "Nhóm nội bộ", false, "", 0, 0,
                    "Đã tham gia phòng #" + clean, "", null
            );
            syncedGroups.add(group);
            new Thread(() -> tcpClient.sendGroupSync(group, session), "pulsedesk-grp-join").start();
            refreshData();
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
                    refreshData();
                });
            }

            @Override
            public void onLockChanged(SupportLockDto lock) {
                Platform.runLater(() -> {
                    chatPane.updateConversationLock(lock);
                    refreshData();
                });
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
                    if (syncedGroups.stream().noneMatch(g -> g.id().equals(group.id()))) {
                        syncedGroups.add(group);
                    }
                    refreshData();
                });
            }

            @Override
            public void onModerationBlocked(String conversationId, String message, String politeSuggestion) {
                Platform.runLater(() -> chatPane.showTransientError(message + (politeSuggestion.isBlank() ? "" : " • Gợi ý: " + politeSuggestion)));
            }

            @Override
            public void onSpamBlocked(String conversationId, String message) {
                Platform.runLater(() -> chatPane.showTransientError(message));
            }

            @Override
            public void onLockViolation(String conversationId, String message, SupportLockDto lock) {
                Platform.runLater(() -> {
                    if (lock != null) chatPane.updateConversationLock(lock);
                    chatPane.showTransientError(message);
                });
            }
        };
    }

    private void updateConnectionBadge(boolean connected) {
        connDot.setText(connected ? "● Đã kết nối thời gian thực" : "● Đang đồng bộ kết nối...");
        connDot.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: " + (connected ? "#059669" : "#D97706") + ";");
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
            VBox card = new VBox(4);
            card.getStyleClass().add("conv-card");
            if (isSelected()) card.getStyleClass().add("conv-card-selected");

            HBox top = new HBox(6);
            top.setAlignment(Pos.CENTER_LEFT);
            Label title = new Label(item.title());
            title.setStyle("-fx-font-weight: bold; -fx-font-size: 12.8px;");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            Label time = new Label(item.lastTimestamp() == null ? "" : item.lastTimestamp());
            time.getStyleClass().add("caption");
            top.getChildren().addAll(title, sp, time);

            Label snippet = new Label(item.lastMessage() == null || item.lastMessage().isBlank()
                    ? item.subtitle() : item.lastMessage());
            snippet.getStyleClass().add("muted");
            snippet.setMaxWidth(260);

            HBox badges = new HBox(5);
            if (item.spam()) {
                Label s = new Label("Spam");
                s.getStyleClass().add("chip-red");
                badges.getChildren().add(s);
            }
            if (item.issueType() != null && !item.issueType().isBlank()) {
                Label t = new Label(item.issueType());
                t.getStyleClass().add("chip-blue");
                badges.getChildren().add(t);
            }
            if (item.lockRecord() != null && ConversationItem.isSupportConversation(item.id())) {
                Label l = new Label(item.lockRecord().stateLabelVi());
                l.getStyleClass().add(switch (item.lockRecord().lockState().toUpperCase()) {
                    case "ASSIGNED" -> "chip-green";
                    case "RESOLVED" -> "chip-slate";
                    default -> "chip-amber";
                });
                badges.getChildren().add(l);
            }
            if (item.unreadCount() > 0) {
                Label u = new Label(String.valueOf(item.unreadCount()));
                u.getStyleClass().add("chip-red");
                badges.getChildren().add(u);
            }

            card.getChildren().addAll(top, snippet, badges);
            setGraphic(card);
        }
    }
}
