package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.InvoiceRequestDto;
import com.pulsedesk.client.model.ModerationReviewDto;
import com.pulsedesk.client.model.RegisteredUserDto;
import com.pulsedesk.client.model.SupportLockDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.ClientDigitalSignatureVerifier;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.UdpMulticastClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.io.File;
import java.text.NumberFormat;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Trung tâm Quản trị hệ thống dành riêng cho ADMIN:
 * - KPI tổng quan (nhân viên đang trực, hội thoại chờ/đang xử lý, hóa đơn chờ duyệt, tổng tài khoản).
 * - Tab 1: Giám sát ca trực & Hàng đợi CSKH.
 * - Tab 2: Duyệt Hóa đơn PDF toàn hệ thống (kèm badge số đơn chờ).
 * - Tab 3: Quản lý Tài khoản & Phân quyền + Tạo tài khoản Nhân viên / Admin.
 */
public class AdminDashboardView extends BorderPane {

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final Consumer<String> onOpenConversation;
    private final Consumer<Long> onPendingInvoiceCountChanged;

    private final Label kpiOnDuty = new Label("0");
    private final Label kpiTickets = new Label("0");
    private final Label kpiPendingInv = new Label("0");
    private final Label kpiUsers = new Label("0");
    private final Label feedbackLabel = new Label("");

    private final TabPane tabPane = new TabPane();
    private final Tab monitorTab = new Tab("Giám sát ca trực & Hàng đợi");
    private final Tab invoicesTab = new Tab("Duyệt Hóa đơn PDF");
    private final Tab usersTab = new Tab("Tài khoản & Phân quyền");
    private final Tab multicastTab = new Tab("Thông báo Multicast LAN");
    private final Tab moderationTab = new Tab("Duyệt cảnh báo & ML");

    private final VBox rosterBox = new VBox(8);
    private final VBox queueBox = new VBox(8);

    private String activeInvoiceFilter = "PENDING_ADMIN";
    private final Button invPendingBtn = new Button("Chờ duyệt");
    private final Button invIssuedBtn = new Button("Đã phát hành");
    private final Button invRejectedBtn = new Button("Đã từ chối");
    private final Button invAllBtn = new Button("Tất cả");
    private final VBox invoicesListBox = new VBox(8);
    private final Label invProgressLabel = new Label("");

    private final TextField userSearchField = new TextField();
    private final ComboBox<String> userRoleFilter = new ComboBox<>();
    private final VBox usersListBox = new VBox(8);

    private final ComboBox<String> mcChannelBox = new ComboBox<>();
    private final ComboBox<String> mcPriorityBox = new ComboBox<>();
    private final TextField mcTitleField = new TextField();
    private final TextArea mcMessageArea = new TextArea();
    private final VBox mcHistoryBox = new VBox(8);

    private List<RegisteredUserDto> cachedUsers = List.of();
    private List<InvoiceRequestDto> cachedInvoices = List.of();
    private List<UdpMulticastClient.MulticastAnnouncementItem> cachedMulticasts = List.of();
    private List<ModerationReviewDto> cachedModerationReviews = List.of();
    private String activeModerationFilter = "PENDING";
    private final Button modPendingBtn = new Button("Chờ duyệt");
    private final Button modConfirmedBtn = new Button("Đã xác nhận");
    private final Button modDismissedBtn = new Button("Báo nhầm");
    private final Button modAllBtn = new Button("Tất cả");
    private final VBox moderationListBox = new VBox(8);
    private final Label moderationDisclaimerLbl = new Label(
            "Lưu ý: Kết quả dự đoán từ mô hình ML (TF-IDF + LogisticRegression) chỉ là xác suất để hỗ trợ cảnh báo — cần kiểm duyệt viên xác nhận.");
    private final TextField modTestInput = new TextField();
    private final Label modTestResultLbl = new Label("");

    private final ScheduledExecutorService debounceExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "pulsedesk-admin-debounce");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> pendingReloadTask;

    public AdminDashboardView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            Consumer<String> onOpenConversation,
            Consumer<Long> onPendingInvoiceCountChanged
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.onOpenConversation = onOpenConversation;
        this.onPendingInvoiceCountChanged = onPendingInvoiceCountChanged;

        setStyle("-fx-background-color: transparent;");

        setTop(buildHeaderAndKpis());
        buildTabs();
        setCenter(tabPane);
    }

    public void dispose() {
        debounceExec.shutdownNow();
    }

    public void onRealtimeShiftOrLockChanged() {
        if (!isVisible() || getParent() == null) return;
        synchronized (this) {
            if (pendingReloadTask != null) pendingReloadTask.cancel(false);
            pendingReloadTask = debounceExec.schedule(this::reloadMonitorOnly, 600, TimeUnit.MILLISECONDS);
        }
    }

    private VBox buildHeaderAndKpis() {
        HBox header = new HBox(10);
        header.getStyleClass().add("topbar");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(14, 18, 12, 18));

        VBox titles = new VBox(2);
        Label title = new Label("Trung tâm Quản trị hệ thống");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Giám sát ca trực, duyệt hóa đơn VAT toàn hệ thống và quản lý phân quyền tài khoản.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button refreshBtn = new Button("Làm mới tất cả");
        refreshBtn.getStyleClass().add("btn-secondary");
        refreshBtn.setOnAction(e -> reloadAll());
        header.getChildren().addAll(titles, spacer, refreshBtn);

        HBox kpis = new HBox(10,
                kpiCard("Nhân viên đang trực", kpiOnDuty, "lg-text-success"),
                kpiCard("Hội thoại chờ / đang xử lý", kpiTickets, "lg-text-accent"),
                kpiCard("Hóa đơn chờ duyệt", kpiPendingInv, "lg-text-warning"),
                kpiCard("Tổng tài khoản", kpiUsers, "lg-text-primary")
        );
        kpis.setPadding(new Insets(12, 18, 6, 18));

        feedbackLabel.setWrapText(true);
        feedbackLabel.setPadding(new Insets(0, 18, 4, 18));
        feedbackLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
        feedbackLabel.getStyleClass().add("lg-text-accent");
        feedbackLabel.setVisible(false);
        feedbackLabel.setManaged(false);

        return new VBox(header, kpis, feedbackLabel);
    }

    private VBox kpiCard(String label, Label value, String colorClass) {
        VBox card = new VBox(3);
        card.getStyleClass().add("kpi-card");
        HBox.setHgrow(card, Priority.ALWAYS);
        Label lbl = new Label(label);
        lbl.getStyleClass().add("kpi-label");
        value.getStyleClass().addAll("kpi-value", colorClass);
        card.getChildren().addAll(lbl, value);
        return card;
    }

    private void buildTabs() {
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabPane.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (n != null && n.getContent() != null) UiKit.animateViewEnter(n.getContent());
        });

        // Tab 1: Giám sát ca trực & Hàng đợi
        VBox monitorContent = new VBox(14);
        monitorContent.setPadding(new Insets(14, 18, 18, 18));
        Label rosterTitle = new Label("Danh sách nhân sự & Trạng thái ca trực");
        rosterTitle.getStyleClass().add("title-md");
        Label queueTitle = new Label("Hàng đợi hội thoại CSKH");
        queueTitle.getStyleClass().add("title-md");
        monitorContent.getChildren().addAll(rosterTitle, rosterBox, queueTitle, queueBox);
        ScrollPane monitorScroll = new ScrollPane(monitorContent);
        monitorScroll.setFitToWidth(true);
        monitorTab.setContent(monitorScroll);

        // Tab 2: Duyệt Hóa đơn PDF toàn hệ thống
        VBox invRoot = new VBox(10);
        invRoot.setPadding(new Insets(14, 18, 18, 18));
        HBox filterBar = new HBox(6, invPendingBtn, invIssuedBtn, invRejectedBtn, invAllBtn);
        filterBar.getStyleClass().add("seg-group");
        invPendingBtn.setOnAction(e -> setInvoiceFilter("PENDING_ADMIN"));
        invIssuedBtn.setOnAction(e -> setInvoiceFilter("ISSUED"));
        invRejectedBtn.setOnAction(e -> setInvoiceFilter("REJECTED"));
        invAllBtn.setOnAction(e -> setInvoiceFilter("ALL"));
        for (Button b : List.of(invPendingBtn, invIssuedBtn, invRejectedBtn, invAllBtn)) {
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
        }
        syncInvoiceFilterButtons();
        invProgressLabel.getStyleClass().add("caption");
        ScrollPane invScroll = new ScrollPane(invoicesListBox);
        invScroll.setFitToWidth(true);
        VBox.setVgrow(invScroll, Priority.ALWAYS);
        invRoot.getChildren().addAll(filterBar, invProgressLabel, invScroll);
        invoicesTab.setContent(invRoot);

        // Tab 3: Tài khoản & Phân quyền
        VBox usersRoot = new VBox(10);
        usersRoot.setPadding(new Insets(14, 18, 18, 18));
        userSearchField.setPromptText("Tìm theo tên, email, mã nhân viên...");
        VietnameseTelexIme.install(userSearchField);
        HBox.setHgrow(userSearchField, Priority.ALWAYS);
        userSearchField.textProperty().addListener((o, ov, nv) -> renderUsers());
        userRoleFilter.getItems().addAll("Tất cả vai trò", "CUSTOMER", "STAFF", "ADMIN");
        userRoleFilter.setValue("Tất cả vai trò");
        userRoleFilter.setOnAction(e -> renderUsers());
        Button createAccBtn = new Button("+ Tạo tài khoản Nhân viên / Admin");
        createAccBtn.getStyleClass().add("btn-primary");
        createAccBtn.setOnAction(e -> openCreateAccountDialog());
        HBox userControls = new HBox(8, userSearchField, userRoleFilter, createAccBtn);
        userControls.setAlignment(Pos.CENTER_LEFT);
        ScrollPane userScroll = new ScrollPane(usersListBox);
        userScroll.setFitToWidth(true);
        VBox.setVgrow(userScroll, Priority.ALWAYS);
        usersRoot.getChildren().addAll(userControls, userScroll);
        usersTab.setContent(usersRoot);

        // Tab 4: Thông báo UDP Multicast LAN (cổng 8892)
        multicastTab.setContent(buildMulticastTabContent());

        // Tab 5: Duyệt cảnh báo & ML (moderation_reviews)
        moderationTab.setContent(buildModerationTabContent());

        tabPane.getTabs().addAll(monitorTab, invoicesTab, usersTab, multicastTab, moderationTab);
    }

    private VBox buildModerationTabContent() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(14, 18, 18, 18));

        VBox disclaimerBox = new VBox(4);
        disclaimerBox.getStyleClass().add("banner-warning");
        disclaimerBox.setPadding(new Insets(10, 12, 10, 12));
        moderationDisclaimerLbl.setWrapText(true);
        moderationDisclaimerLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
        disclaimerBox.getChildren().add(moderationDisclaimerLbl);

        VBox testCard = new VBox(8);
        testCard.getStyleClass().add("card");
        testCard.setPadding(new Insets(12));
        Label testTitle = new Label("Kiểm thử phân loại xúc phạm (Luật Java + ML TF-IDF)");
        testTitle.getStyleClass().add("title-md");
        modTestInput.setPromptText("Nhập câu cần kiểm tra xác suất xúc phạm...");
        VietnameseTelexIme.install(modTestInput);
        HBox.setHgrow(modTestInput, Priority.ALWAYS);
        Button analyzeBtn = new Button("Phân tích thử");
        analyzeBtn.getStyleClass().add("btn-secondary");
        modTestResultLbl.setWrapText(true);
        modTestResultLbl.getStyleClass().add("caption");
        analyzeBtn.setOnAction(e -> {
            String sample = modTestInput.getText() == null ? "" : modTestInput.getText().trim();
            if (sample.isEmpty()) {
                modTestResultLbl.setText("Vui lòng nhập nội dung cần phân tích.");
                return;
            }
            analyzeBtn.setDisable(true);
            modTestResultLbl.setText("Đang gọi luật kiểm duyệt & mô hình Python ML...");
            new Thread(() -> {
                PulseApiClient.ModerationAnalyzeResult res = apiClient.analyzeModerationText(sample);
                Platform.runLater(() -> {
                    analyzeBtn.setDisable(false);
                    if (!res.success()) {
                        modTestResultLbl.setText("Lỗi: " + res.error());
                        return;
                    }
                    int pct = (int) Math.round(res.mlToxicProbability() * 100.0);
                    String ruleStr = res.ruleBlocked() ? "CHẶN (" + res.matchedTerms() + ")" : "Qua luật cứng";
                    String mlStr = res.mlAvailable()
                            ? (res.mlToxic() ? "CẢNH BÁO XÚC PHẠM" : "Bình thường") + " (" + pct + "% • " + res.mlLabel() + ")"
                            : "ML đang tắt (fallback Java)";
                    modTestResultLbl.setText("Luật Java: " + ruleStr + "  •  Dự đoán ML: " + mlStr + "\n" + res.disclaimer());
                });
            }, "pulsedesk-mod-analyze").start();
        });
        HBox testRow = new HBox(8, modTestInput, analyzeBtn);
        testRow.setAlignment(Pos.CENTER_LEFT);
        testCard.getChildren().addAll(testTitle, testRow, modTestResultLbl);

        HBox filterBar = new HBox(6, modPendingBtn, modConfirmedBtn, modDismissedBtn, modAllBtn);
        filterBar.getStyleClass().add("seg-group");
        modPendingBtn.setOnAction(e -> setModerationFilter("PENDING"));
        modConfirmedBtn.setOnAction(e -> setModerationFilter("CONFIRMED_VIOLATION"));
        modDismissedBtn.setOnAction(e -> setModerationFilter("DISMISSED_FALSE_POSITIVE"));
        modAllBtn.setOnAction(e -> setModerationFilter("ALL"));
        for (Button b : List.of(modPendingBtn, modConfirmedBtn, modDismissedBtn, modAllBtn)) {
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
        }
        syncModerationFilterButtons();

        ScrollPane listScroll = new ScrollPane(moderationListBox);
        listScroll.setFitToWidth(true);
        VBox.setVgrow(listScroll, Priority.ALWAYS);

        root.getChildren().addAll(disclaimerBox, testCard, filterBar, listScroll);
        return root;
    }

    private void setModerationFilter(String status) {
        this.activeModerationFilter = status;
        syncModerationFilterButtons();
        reloadModerationOnly();
    }

    private void syncModerationFilterButtons() {
        applyModSeg(modPendingBtn, "PENDING".equals(activeModerationFilter));
        applyModSeg(modConfirmedBtn, "CONFIRMED_VIOLATION".equals(activeModerationFilter));
        applyModSeg(modDismissedBtn, "DISMISSED_FALSE_POSITIVE".equals(activeModerationFilter));
        applyModSeg(modAllBtn, "ALL".equals(activeModerationFilter));
    }

    private static void applyModSeg(Button btn, boolean active) {
        if (active) {
            btn.getStyleClass().setAll("button", "seg-btn", "seg-btn-active");
        } else {
            btn.getStyleClass().setAll("button", "seg-btn");
        }
    }

    private void reloadModerationOnly() {
        new Thread(() -> {
            var res = apiClient.fetchModerationReviews(activeModerationFilter);
            Platform.runLater(() -> {
                this.cachedModerationReviews = res.items();
                updateModerationBadge(res.pendingCount());
                if (res.disclaimer() != null && !res.disclaimer().isBlank()) {
                    moderationDisclaimerLbl.setText("Lưu ý: " + res.disclaimer());
                }
                renderModerationReviews();
            });
        }, "pulsedesk-admin-mod-load").start();
    }

    private void updateModerationBadge(long pendingCount) {
        moderationTab.setText(pendingCount > 0 ? "Duyệt cảnh báo & ML (" + pendingCount + ")" : "Duyệt cảnh báo & ML");
    }

    private void renderModerationReviews() {
        moderationListBox.getChildren().clear();
        if (cachedModerationReviews == null || cachedModerationReviews.isEmpty()) {
            moderationListBox.getChildren().add(muted("Không có bản ghi cảnh báo kiểm duyệt nào trong mục này."));
            return;
        }
        for (ModerationReviewDto item : cachedModerationReviews) {
            VBox card = new VBox(6);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(12));

            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            Label lblBadge = new Label(item.predictedLabel() + " • " + item.confidencePercent() + "%");
            lblBadge.getStyleClass().add(item.isPending() ? "chip-amber" : ("CONFIRMED_VIOLATION".equalsIgnoreCase(item.reviewStatus()) ? "chip-red" : "chip-green"));
            Label srcChip = new Label(item.modelSource().isBlank() ? "MODEL" : item.modelSource());
            srcChip.getStyleClass().add("chip-blue");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            Label statusChip = new Label(switch (item.reviewStatus().toUpperCase(Locale.ROOT)) {
                case "CONFIRMED_VIOLATION" -> "Đã xác nhận vi phạm";
                case "DISMISSED_FALSE_POSITIVE" -> "Báo nhầm (Đã bỏ qua)";
                default -> "Chờ kiểm duyệt";
            });
            statusChip.getStyleClass().add("chip-slate");
            top.getChildren().addAll(lblBadge, srcChip, sp, statusChip);

            Label contentLbl = new Label(item.content());
            contentLbl.setWrapText(true);
            contentLbl.setStyle("-fx-font-weight: bold;");

            String metaText = "Người gửi: " + item.senderId() + " • Hội thoại: " + item.conversationId();
            if (item.reviewedBy() != null && !item.reviewedBy().isBlank()) {
                metaText += " • Người duyệt: " + item.reviewedBy();
            }
            Label meta = new Label(metaText);
            meta.getStyleClass().add("caption");

            card.getChildren().addAll(top, contentLbl, meta);
            if (item.isPending()) {
                Button confirmBtn = new Button("Xác nhận vi phạm");
                confirmBtn.getStyleClass().add("btn-danger-soft");
                confirmBtn.setOnAction(e -> submitModerationDecision(item.id(), "CONFIRM", confirmBtn));

                Button dismissBtn = new Button("Bỏ qua (Báo nhầm)");
                dismissBtn.getStyleClass().add("btn-secondary");
                dismissBtn.setOnAction(e -> submitModerationDecision(item.id(), "DISMISS", dismissBtn));

                HBox actions = new HBox(8, confirmBtn, dismissBtn);
                card.getChildren().add(actions);
            }
            moderationListBox.getChildren().add(card);
        }
    }

    private void submitModerationDecision(String id, String decision, Button clicked) {
        clicked.setDisable(true);
        new Thread(() -> {
            var res = apiClient.decideModerationReview(id, decision);
            Platform.runLater(() -> {
                showFeedback(res.message(), !res.success());
                reloadModerationOnly();
            });
        }, "pulsedesk-admin-mod-decide").start();
    }

    private VBox buildMulticastTabContent() {
        VBox root = new VBox(12);
        root.setPadding(new Insets(14, 18, 18, 18));

        VBox form = new VBox(8);
        form.getStyleClass().add("card");
        form.setPadding(new Insets(14));

        Label formTitle = new Label("Phát thông báo LAN qua UDP Multicast (IP lớp D, cổng 8892)");
        formTitle.getStyleClass().add("title-md");
        Label formSub = new Label("Chỉ gửi 1 gói UDP Multicast có ký HMAC-SHA256 — các máy khách trong nhóm nhận đồng loạt.");
        formSub.getStyleClass().add("caption");
        formSub.setWrapText(true);

        mcChannelBox.getItems().setAll(
                "ALL (239.255.10.1)",
                "STAFF (239.255.10.2)",
                "ADMIN (239.255.10.3)"
        );
        mcChannelBox.setValue("ALL (239.255.10.1)");

        mcPriorityBox.getItems().setAll("INFO", "WARNING", "URGENT");
        mcPriorityBox.setValue("INFO");

        HBox selectRow = new HBox(10,
                new Label("Nhóm nhận:"), mcChannelBox,
                new Label("Mức độ:"), mcPriorityBox
        );
        selectRow.setAlignment(Pos.CENTER_LEFT);

        mcTitleField.setPromptText("Tiêu đề thông báo (VD: Bảo trì hệ thống thanh toán lúc 22:00)");
        VietnameseTelexIme.install(mcTitleField);
        mcMessageArea.setPromptText("Nội dung chi tiết thông báo gửi tới mạng LAN...");
        mcMessageArea.setPrefRowCount(3);
        mcMessageArea.setWrapText(true);
        VietnameseTelexIme.install(mcMessageArea);

        Button sendMcBtn = new Button("Phát thông báo Multicast (UDP 8892)");
        sendMcBtn.getStyleClass().add("btn-primary");
        sendMcBtn.setOnAction(e -> {
            String rawCh = mcChannelBox.getValue() == null ? "ALL" : mcChannelBox.getValue();
            String channel = rawCh.split(" ", 2)[0].trim();
            String priority = mcPriorityBox.getValue() == null ? "INFO" : mcPriorityBox.getValue();
            String title = mcTitleField.getText() == null ? "" : mcTitleField.getText().trim();
            String msg = mcMessageArea.getText() == null ? "" : mcMessageArea.getText().trim();
            if (title.isEmpty() || msg.isEmpty()) {
                showFeedback("Vui lòng nhập đầy đủ tiêu đề và nội dung thông báo Multicast.", true);
                return;
            }
            sendMcBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.sendMulticastAnnouncement(channel, priority, title, msg);
                Platform.runLater(() -> {
                    sendMcBtn.setDisable(false);
                    showFeedback(res.message(), !res.success());
                    if (res.success()) {
                        mcTitleField.clear();
                        mcMessageArea.clear();
                        reloadMulticastOnly();
                    }
                });
            }, "pulsedesk-admin-mc-send").start();
        });

        form.getChildren().addAll(formTitle, formSub, selectRow, mcTitleField, mcMessageArea, sendMcBtn);

        Label histTitle = new Label("Lịch sử thông báo Multicast đã phát gần đây");
        histTitle.getStyleClass().add("title-md");
        ScrollPane histScroll = new ScrollPane(mcHistoryBox);
        histScroll.setFitToWidth(true);
        VBox.setVgrow(histScroll, Priority.ALWAYS);

        root.getChildren().addAll(form, histTitle, histScroll);
        return root;
    }

    public void reloadAll() {
        new Thread(() -> {
            List<RegisteredUserDto> users = apiClient.fetchUsers();
            PulseApiClient.SupportSnapshot sup = apiClient.fetchSupportState();
            List<ConversationItem> convs = apiClient.fetchConversations();
            List<InvoiceRequestDto> allInvoices = apiClient.fetchInvoices(null, "ALL");
            List<UdpMulticastClient.MulticastAnnouncementItem> multicasts = apiClient.fetchMulticastAnnouncements();
            PulseApiClient.ModerationListResult modRes = apiClient.fetchModerationReviews(activeModerationFilter);
            long pendingCount = allInvoices.stream()
                    .filter(i -> "PENDING_ADMIN".equalsIgnoreCase(i.status()))
                    .count();
            Platform.runLater(() -> {
                this.cachedUsers = users;
                this.cachedInvoices = allInvoices;
                this.cachedMulticasts = multicasts;
                this.cachedModerationReviews = modRes.items();
                updateInvoicePendingBadge(pendingCount);
                updateModerationBadge(modRes.pendingCount());
                renderMonitor(users, sup, convs);
                renderInvoices();
                renderUsers();
                renderMulticasts();
                renderModerationReviews();
                kpiUsers.setText(String.valueOf(users.size()));
            });
        }, "pulsedesk-admin-load-all").start();
    }

    private void reloadMulticastOnly() {
        new Thread(() -> {
            List<UdpMulticastClient.MulticastAnnouncementItem> multicasts = apiClient.fetchMulticastAnnouncements();
            Platform.runLater(() -> {
                this.cachedMulticasts = multicasts;
                renderMulticasts();
            });
        }, "pulsedesk-admin-mc-load").start();
    }

    private void renderMulticasts() {
        mcHistoryBox.getChildren().clear();
        if (cachedMulticasts == null || cachedMulticasts.isEmpty()) {
            mcHistoryBox.getChildren().add(muted("Chưa có thông báo UDP Multicast nào được phát trong phiên này."));
            return;
        }
        for (var m : cachedMulticasts) {
            VBox card = new VBox(4);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(10, 12, 10, 12));
            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            Label t = new Label("[" + m.channel() + " • " + m.groupAddress() + ":" + m.port() + "] " + m.title());
            t.setStyle("-fx-font-weight: bold;");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            Label pri = new Label(m.priority());
            pri.getStyleClass().add(switch (m.priority()) {
                case "URGENT" -> "chip-red";
                case "WARNING" -> "chip-amber";
                default -> "chip-blue";
            });
            top.getChildren().addAll(t, sp, pri);
            Label msgLbl = new Label(m.message());
            msgLbl.setWrapText(true);
            Label meta = new Label("Người phát: " + m.senderName() + " (" + m.senderRole() + ")");
            meta.getStyleClass().add("caption");
            card.getChildren().addAll(top, msgLbl, meta);
            mcHistoryBox.getChildren().add(card);
        }
    }

    private void reloadMonitorOnly() {
        new Thread(() -> {
            List<RegisteredUserDto> users = apiClient.fetchUsers();
            PulseApiClient.SupportSnapshot sup = apiClient.fetchSupportState();
            List<ConversationItem> convs = apiClient.fetchConversations();
            Platform.runLater(() -> {
                this.cachedUsers = users;
                renderMonitor(users, sup, convs);
                kpiUsers.setText(String.valueOf(users.size()));
            });
        }, "pulsedesk-admin-monitor").start();
    }

    private void reloadInvoicesOnly() {
        new Thread(() -> {
            List<InvoiceRequestDto> allInvoices = apiClient.fetchInvoices(null, "ALL");
            long pendingCount = allInvoices.stream()
                    .filter(i -> "PENDING_ADMIN".equalsIgnoreCase(i.status()))
                    .count();
            Platform.runLater(() -> {
                this.cachedInvoices = allInvoices;
                updateInvoicePendingBadge(pendingCount);
                renderInvoices();
            });
        }, "pulsedesk-admin-invoices").start();
    }

    private void reloadUsersOnly() {
        new Thread(() -> {
            List<RegisteredUserDto> users = apiClient.fetchUsers();
            Platform.runLater(() -> {
                this.cachedUsers = users;
                kpiUsers.setText(String.valueOf(users.size()));
                renderUsers();
            });
        }, "pulsedesk-admin-users").start();
    }

    private void updateInvoicePendingBadge(long pendingCount) {
        kpiPendingInv.setText(String.valueOf(pendingCount));
        invoicesTab.setText(pendingCount > 0 ? "Duyệt Hóa đơn PDF (" + pendingCount + ")" : "Duyệt Hóa đơn PDF");
        if (onPendingInvoiceCountChanged != null) {
            onPendingInvoiceCountChanged.accept(pendingCount);
        }
    }

    private void renderMonitor(List<RegisteredUserDto> users, PulseApiClient.SupportSnapshot sup, List<ConversationItem> convs) {
        Map<String, PulseApiClient.AgentRow> agentByKey = new HashMap<>();
        for (PulseApiClient.AgentRow a : sup.agents()) {
            agentByKey.put(UserSession.normalizeAccountKey(a.userId()), a);
        }
        Map<String, SupportLockDto> lockMap = new HashMap<>();
        for (SupportLockDto l : sup.locks()) {
            lockMap.put(l.conversationId(), l);
        }

        Map<String, Integer> activeTicketsByAgent = new HashMap<>();
        List<ConversationItem> supportConvs = new ArrayList<>();
        int activeTicketTotal = 0;
        for (ConversationItem c : convs) {
            if (!ConversationItem.isSupportConversation(c.id())) continue;
            SupportLockDto l = lockMap.getOrDefault(c.id(), c.lockRecord());
            ConversationItem merged = l != null ? c.withLock(l) : c;
            supportConvs.add(merged);
            String st = l == null ? "WAITING" : l.lockState().toUpperCase();
            if (!"RESOLVED".equals(st)) {
                activeTicketTotal++;
            }
            if ("ASSIGNED".equals(st) && l != null && !l.assignedStaffId().isBlank()) {
                String k = UserSession.normalizeAccountKey(l.assignedStaffId());
                activeTicketsByAgent.merge(k, 1, Integer::sum);
            }
        }
        kpiTickets.setText(String.valueOf(activeTicketTotal));

        // Roster
        rosterBox.getChildren().clear();
        List<RegisteredUserDto> staffUsers = users.stream()
                .filter(u -> "STAFF".equalsIgnoreCase(u.normalizedRole()) || "ADMIN".equalsIgnoreCase(u.normalizedRole()))
                .toList();
        long onDutyCount = 0;
        if (staffUsers.isEmpty()) {
            rosterBox.getChildren().add(muted("Chưa có tài khoản nhân viên hoặc quản trị viên."));
        } else {
            for (RegisteredUserDto u : staffUsers) {
                PulseApiClient.AgentRow a = agentByKey.get(u.canonicalKey());
                String shiftStatus = (a != null && a.online()) ? a.shiftStatus().toUpperCase() : "OFF_DUTY";
                String shiftCode = a != null ? a.shiftCode() : "—";
                if ("ON_DUTY".equals(shiftStatus)) onDutyCount++;
                int heldCount = activeTicketsByAgent.getOrDefault(u.canonicalKey(), 0);

                HBox row = new HBox(10);
                row.getStyleClass().add("card");
                row.setPadding(new Insets(10, 12, 10, 12));
                row.setAlignment(Pos.CENTER_LEFT);

                VBox info = new VBox(2);
                Label name = new Label(u.bestDisplayName() + " (" + u.serverUserId() + ")");
                name.setStyle("-fx-font-weight: bold;");
                Label meta = new Label("Ca: " + shiftLabel(shiftCode) + " • Đang giữ: " + heldCount + " hội thoại");
                meta.getStyleClass().add("caption");
                info.getChildren().addAll(name, meta);

                Region sp = new Region();
                HBox.setHgrow(sp, Priority.ALWAYS);

                Label roleChip = new Label("ADMIN".equalsIgnoreCase(u.normalizedRole()) ? "Quản trị" : "Nhân viên");
                roleChip.getStyleClass().add("ADMIN".equalsIgnoreCase(u.normalizedRole()) ? "chip-blue" : "chip-slate");

                Label pill = new Label(switch (shiftStatus) {
                    case "ON_DUTY" -> "● Đang trực";
                    case "BREAK" -> "● Giải lao";
                    default -> "● Ngoại tuyến / Nghỉ ca";
                });
                pill.getStyleClass().add(switch (shiftStatus) {
                    case "ON_DUTY" -> "shift-pill-on";
                    case "BREAK" -> "shift-pill-break";
                    default -> "shift-pill-off";
                });

                row.getChildren().addAll(info, sp, roleChip, pill);
                rosterBox.getChildren().add(row);
            }
        }
        kpiOnDuty.setText(String.valueOf(onDutyCount));

        // Queue
        queueBox.getChildren().clear();
        if (supportConvs.isEmpty()) {
            queueBox.getChildren().add(muted("Chưa có hội thoại khách hàng nào trong hàng đợi."));
            return;
        }
        for (ConversationItem c : supportConvs) {
            SupportLockDto l = c.lockRecord();
            String state = l == null ? "WAITING" : l.lockState().toUpperCase();
            String owner = (l != null && !l.assignedStaffName().isBlank()) ? l.assignedStaffName() : "Chưa ai nhận";

            HBox row = new HBox(10);
            row.getStyleClass().add("card");
            row.setPadding(new Insets(10, 12, 10, 12));
            row.setAlignment(Pos.CENTER_LEFT);

            VBox info = new VBox(2);
            HBox titleLine = new HBox(6);
            titleLine.setAlignment(Pos.CENTER_LEFT);
            Label t = new Label(c.title());
            t.setStyle("-fx-font-weight: bold;");
            titleLine.getChildren().add(t);
            if (c.spam()) {
                Label s = new Label("Spam");
                s.getStyleClass().add("chip-red");
                titleLine.getChildren().add(s);
            }
            Label topic = new Label(c.issueType() == null || c.issueType().isBlank() ? "Tư vấn chung" : c.issueType());
            topic.getStyleClass().add("chip-blue");
            titleLine.getChildren().add(topic);

            Label meta = new Label("Phụ trách: " + owner + (c.lastMessage() == null || c.lastMessage().isBlank() ? "" : " • " + c.lastMessage()));
            meta.getStyleClass().add("caption");
            meta.setWrapText(true);
            info.getChildren().addAll(titleLine, meta);
            HBox.setHgrow(info, Priority.ALWAYS);

            Label stateChip = new Label(l == null ? "Chờ tiếp nhận" : l.stateLabelVi());
            stateChip.getStyleClass().add(switch (state) {
                case "ASSIGNED" -> "chip-green";
                case "RESOLVED" -> "chip-slate";
                default -> "chip-amber";
            });

            Button openBtn = new Button("Mở chat");
            openBtn.getStyleClass().add("btn-secondary");
            openBtn.setOnAction(e -> {
                if (onOpenConversation != null) onOpenConversation.accept(c.id());
            });

            row.getChildren().addAll(info, stateChip, openBtn);
            if ("ASSIGNED".equals(state)) {
                Button resolveBtn = new Button("Hoàn tất");
                resolveBtn.getStyleClass().add("btn-success");
                resolveBtn.setOnAction(e -> new Thread(() -> {
                    var res = apiClient.resolveConversation(c.id(), session);
                    Platform.runLater(() -> {
                        showFeedback(res.message(), !res.success());
                        reloadMonitorOnly();
                    });
                }, "pulsedesk-admin-resolve").start());
                row.getChildren().add(resolveBtn);
            }
            queueBox.getChildren().add(row);
        }
    }

    private void setInvoiceFilter(String status) {
        this.activeInvoiceFilter = status;
        syncInvoiceFilterButtons();
        renderInvoices();
    }

    private void syncInvoiceFilterButtons() {
        invPendingBtn.getStyleClass().setAll("button", "seg-btn", "PENDING_ADMIN".equals(activeInvoiceFilter) ? "seg-btn-active" : "");
        invIssuedBtn.getStyleClass().setAll("button", "seg-btn", "ISSUED".equals(activeInvoiceFilter) ? "seg-btn-active" : "");
        invRejectedBtn.getStyleClass().setAll("button", "seg-btn", "REJECTED".equals(activeInvoiceFilter) ? "seg-btn-active" : "");
        invAllBtn.getStyleClass().setAll("button", "seg-btn", "ALL".equals(activeInvoiceFilter) ? "seg-btn-active" : "");
    }

    private void renderInvoices() {
        invoicesListBox.getChildren().clear();
        List<InvoiceRequestDto> filtered = cachedInvoices.stream()
                .filter(i -> "ALL".equalsIgnoreCase(activeInvoiceFilter)
                        || activeInvoiceFilter.equalsIgnoreCase(i.status()))
                .toList();
        if (filtered.isEmpty()) {
            invoicesListBox.getChildren().add(muted("Không có yêu cầu hóa đơn nào ở trạng thái này."));
            return;
        }
        NumberFormat nf = NumberFormat.getInstance(new Locale("vi", "VN"));
        for (InvoiceRequestDto item : filtered) {
            VBox card = new VBox(6);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(12, 14, 12, 14));

            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            Label code = new Label((item.orderCode().isBlank() ? item.id() : item.orderCode()) + " — " + item.buyerName());
            code.setStyle("-fx-font-weight: bold; -fx-font-size: 1.038em;");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            String st = item.status() == null ? "" : item.status().toUpperCase();
            Label badge = new Label(switch (st) {
                case "ISSUED" -> "Đã phát hành PDF";
                case "REJECTED" -> "Đã từ chối";
                default -> "Chờ Admin duyệt";
            });
            badge.getStyleClass().add(switch (st) {
                case "ISSUED" -> "chip-green";
                case "REJECTED" -> "chip-red";
                default -> "chip-amber";
            });
            top.getChildren().addAll(code, sp, badge);

            Label meta = new Label("MST: " + (item.taxCode().isBlank() ? "—" : item.taxCode())
                    + " • Email: " + (item.buyerEmail().isBlank() ? "—" : item.buyerEmail())
                    + " • Tổng: " + nf.format(item.totalVnd()) + " đ (VAT " + item.vatPercent() + "%)");
            meta.getStyleClass().add("caption");
            meta.setWrapText(true);
            Label detail = new Label(item.itemSummary());
            detail.setWrapText(true);
            Label requester = new Label("Người đề xuất: " + item.requestedByName()
                    + (item.reviewedByName().isBlank() ? "" : " • Người duyệt: " + item.reviewedByName()));
            requester.getStyleClass().add("caption");

            card.getChildren().addAll(top, meta, detail, requester);

            HBox actions = new HBox(8);
            actions.setAlignment(Pos.CENTER_LEFT);
            if (!item.conversationId().isBlank()) {
                Button openChatBtn = new Button("Mở chat");
                openChatBtn.getStyleClass().add("btn-ghost");
                openChatBtn.setOnAction(e -> {
                    if (onOpenConversation != null) onOpenConversation.accept(item.conversationId());
                });
                actions.getChildren().add(openChatBtn);
            }

            if ("PENDING_ADMIN".equals(st)) {
                Button approveBtn = new Button("Duyệt & Xuất PDF");
                approveBtn.getStyleClass().add("btn-success");
                approveBtn.setOnAction(e -> {
                    approveBtn.setDisable(true);
                    new Thread(() -> {
                        var res = apiClient.approveInvoice(item.id());
                        Platform.runLater(() -> {
                            showFeedback(res.message(), !res.success());
                            reloadInvoicesOnly();
                        });
                    }, "pulsedesk-admin-inv-issue").start();
                });

                Button rejectBtn = new Button("Từ chối...");
                rejectBtn.getStyleClass().add("btn-danger-soft");
                rejectBtn.setOnAction(e -> {
                    TextInputDialog dlg = new TextInputDialog("Chưa đủ thông tin đối soát");
                    dlg.setTitle("Từ chối yêu cầu hóa đơn");
                    dlg.setHeaderText("Nhập lý do từ chối cho đơn " + item.orderCode());
                    dlg.setContentText("Lý do:");
                    dlg.showAndWait().ifPresent(reason -> new Thread(() -> {
                        var res = apiClient.rejectInvoice(item.id(), reason.trim());
                        Platform.runLater(() -> {
                            showFeedback(res.message(), !res.success());
                            reloadInvoicesOnly();
                        });
                    }, "pulsedesk-admin-inv-reject").start());
                });
                actions.getChildren().addAll(approveBtn, rejectBtn);
            } else if ("ISSUED".equals(st) && !item.pdfFileId().isBlank()) {
                String fn = item.pdfFileName().isBlank() ? ("HoaDon_" + item.pdfFileId() + ".pdf") : item.pdfFileName();
                Button dlBtn = new Button("Tải & Mở PDF (" + fn + ")");
                dlBtn.getStyleClass().add("btn-secondary");
                dlBtn.setOnAction(e -> downloadAndOpenPdf(item.pdfFileId(), fn, dlBtn));
                actions.getChildren().add(dlBtn);

                if (item.digitalSignature() != null && !item.digitalSignature().isBlank()) {
                    String fp = item.signerKeyFingerprint().isBlank() ? "RSA" : item.signerKeyFingerprint();
                    Label sigChip = new Label("RSA-2048 • " + fp);
                    sigChip.getStyleClass().add("chip-blue");

                    Button verifyBtn = new Button("Kiểm tra chữ ký số");
                    verifyBtn.getStyleClass().add("btn-ghost");
                    verifyBtn.setOnAction(e -> {
                        verifyBtn.setDisable(true);
                        File localPdf = new File(FileTransferClient.defaultDownloadDir(), FileTransferClient.sanitizeFileName(fn));
                        new Thread(() -> {
                            var keyInfo = apiClient.fetchServerPublicKey();
                            var vr = keyInfo.success()
                                    ? ClientDigitalSignatureVerifier.verifyInvoice(item, keyInfo.publicKeyBase64(), localPdf)
                                    : new ClientDigitalSignatureVerifier.VerificationResult(false, false, false, "", keyInfo.errorMessage());
                            Platform.runLater(() -> {
                                verifyBtn.setDisable(false);
                                showFeedback("Hóa đơn " + item.invoiceNumber() + ": " + vr.summary(), !vr.valid());
                            });
                        }, "pulsedesk-admin-inv-verify").start();
                    });
                    actions.getChildren().addAll(sigChip, verifyBtn);
                }
            }
            if ("REJECTED".equals(st) && !item.rejectReason().isBlank()) {
                Label r = new Label("Lý do từ chối: " + item.rejectReason());
                r.setStyle("-fx-font-size: 0.885em;");
                r.getStyleClass().add("lg-text-danger");
                card.getChildren().add(r);
            }
            card.getChildren().add(actions);
            invoicesListBox.getChildren().add(card);
        }
    }

    private void downloadAndOpenPdf(String fileId, String fileName, Button btn) {
        File existing = new File(FileTransferClient.defaultDownloadDir(), FileTransferClient.sanitizeFileName(fileName));
        if (existing.isFile()) {
            FileTransferClient.openWithSystem(existing);
            return;
        }
        btn.setDisable(true);
        invProgressLabel.setText("Đang tải " + fileName + "...");
        new Thread(() -> {
            try {
                File f = FileTransferClient.downloadFile(fileId, FileTransferClient.defaultDownloadDir(), p ->
                        Platform.runLater(() -> invProgressLabel.setText("Đang tải " + p.fileName() + " (" + p.percent() + "%)")));
                Platform.runLater(() -> {
                    btn.setDisable(false);
                    invProgressLabel.setText("Đã tải xong: " + f.getName());
                    FileTransferClient.openWithSystem(f);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    btn.setDisable(false);
                    invProgressLabel.setText("");
                    showFeedback("Không tải được PDF: " + ex.getMessage(), true);
                });
            }
        }, "pulsedesk-admin-inv-dl").start();
    }

    private void renderUsers() {
        usersListBox.getChildren().clear();
        String q = userSearchField.getText() == null ? "" : userSearchField.getText().trim().toLowerCase();
        String roleFilter = userRoleFilter.getValue();
        List<RegisteredUserDto> filtered = cachedUsers.stream()
                .filter(u -> roleFilter == null || roleFilter.startsWith("Tất cả") || roleFilter.equalsIgnoreCase(u.normalizedRole()))
                .filter(u -> q.isEmpty()
                        || u.bestDisplayName().toLowerCase().contains(q)
                        || (u.email() != null && u.email().toLowerCase().contains(q))
                        || (u.staffId() != null && u.staffId().toLowerCase().contains(q)))
                .toList();
        if (filtered.isEmpty()) {
            usersListBox.getChildren().add(muted("Không tìm thấy tài khoản phù hợp."));
            return;
        }
        for (RegisteredUserDto u : filtered) {
            HBox row = new HBox(10);
            row.getStyleClass().add("card");
            row.setPadding(new Insets(10, 12, 10, 12));
            row.setAlignment(Pos.CENTER_LEFT);

            VBox info = new VBox(2);
            Label name = new Label(u.bestDisplayName());
            name.setStyle("-fx-font-weight: bold;");
            String subText = "Email: " + (u.email().isBlank() ? "—" : u.email())
                    + (u.staffId().isBlank() ? "" : " • Mã: " + u.staffId());
            Label meta = new Label(subText);
            meta.getStyleClass().add("caption");
            info.getChildren().addAll(name, meta);
            HBox.setHgrow(info, Priority.ALWAYS);

            Label roleChip = new Label(u.normalizedRole());
            roleChip.getStyleClass().add(switch (u.normalizedRole()) {
                case "ADMIN" -> "chip-blue";
                case "STAFF" -> "chip-green";
                default -> "chip-slate";
            });

            row.getChildren().addAll(info, roleChip);

            if (session.matchesUserId(u.serverUserId())) {
                Label selfTag = new Label("Tài khoản đang đăng nhập");
                selfTag.getStyleClass().add("chip-amber");
                row.getChildren().add(selfTag);
            } else {
                ComboBox<String> roleBox = new ComboBox<>();
                roleBox.getItems().addAll("CUSTOMER", "STAFF", "ADMIN");
                roleBox.setValue(u.normalizedRole().isBlank() ? "CUSTOMER" : u.normalizedRole());
                Button updateBtn = new Button("Cập nhật vai trò");
                updateBtn.getStyleClass().add("btn-secondary");
                updateBtn.setOnAction(e -> {
                    String newRole = roleBox.getValue();
                    if (newRole == null || newRole.equalsIgnoreCase(u.normalizedRole())) return;
                    updateBtn.setDisable(true);
                    new Thread(() -> {
                        var res = apiClient.updateUserRole(u.serverUserId(), newRole);
                        Platform.runLater(() -> {
                            updateBtn.setDisable(false);
                            showFeedback(res.message(), !res.success());
                            if (res.success()) reloadUsersOnly();
                        });
                    }, "pulsedesk-admin-role").start();
                });
                row.getChildren().addAll(roleBox, updateBtn);
            }
            usersListBox.getChildren().add(row);
        }
    }

    private void openCreateAccountDialog() {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Tạo tài khoản Nhân viên / Quản trị");

        TextField nameF = new TextField();
        nameF.setPromptText("VD: Nguyễn Văn Bình");
        VietnameseTelexIme.install(nameF);
        TextField usernameF = new TextField();
        usernameF.setPromptText("VD: staff_binh (để trống tự tạo)");
        TextField emailF = new TextField();
        emailF.setPromptText("VD: binhnv@pulsedesk.vn");
        TextField staffIdF = new TextField();
        staffIdF.setPromptText("Tùy chọn (VD: staff_binh)");
        PasswordField pwdF = new PasswordField();
        pwdF.setPromptText("Tối thiểu 4 ký tự");
        ComboBox<String> roleBox = new ComboBox<>();
        roleBox.getItems().addAll("STAFF", "ADMIN");
        roleBox.setValue("STAFF");
        Label status = new Label("");
        status.setWrapText(true);

        Button save = new Button("Tạo tài khoản");
        save.getStyleClass().add("btn-primary");
        save.setMaxWidth(Double.MAX_VALUE);
        save.setOnAction(e -> {
            save.setDisable(true);
            new Thread(() -> {
                var res = apiClient.register(nameF.getText(), emailF.getText(), staffIdF.getText(),
                        usernameF.getText(), pwdF.getText(), roleBox.getValue(), false);
                Platform.runLater(() -> {
                    save.setDisable(false);
                    if (res.success() && res.session() != null) {
                        status.getStyleClass().removeAll(List.of("lg-text-danger", "lg-text-success"));
                        status.getStyleClass().add("lg-text-success");
                        status.setStyle("-fx-font-weight: bold;");
                        String handle = res.session().displayHandle().isEmpty() ? "" : " (" + res.session().displayHandle() + ")";
                        status.setText("Đã tạo thành công tài khoản " + res.session().email() + handle + " [" + res.session().role() + "]!");
                        reloadUsersOnly();
                    } else {
                        status.getStyleClass().removeAll(List.of("lg-text-danger", "lg-text-success"));
                        status.getStyleClass().add("lg-text-danger");
                        status.setStyle("-fx-font-weight: bold;");
                        status.setText(res.errorMessage());
                    }
                });
            }, "pulsedesk-admin-create").start();
        });

        VBox card = new VBox(8,
                new Label("Họ và tên"), nameF,
                new Label("Username (tùy chọn)"), usernameF,
                new Label("Email"), emailF,
                new Label("Mã nhân viên / ID"), staffIdF,
                new Label("Mật khẩu"), pwdF,
                new Label("Vai trò"), roleBox,
                save, status
        );
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(16));
        StackPane wrapped = UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }});
        Scene sc = new Scene(wrapped, 420, 520);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setScene(sc);
        d.show();
    }

    private void showFeedback(String message, boolean isError) {
        if (message == null || message.isBlank()) return;
        feedbackLabel.setText(message);
        feedbackLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
        feedbackLabel.getStyleClass().removeAll(List.of("lg-text-danger", "lg-text-success", "lg-text-accent"));
        feedbackLabel.getStyleClass().add(isError ? "lg-text-danger" : "lg-text-success");
        feedbackLabel.setVisible(true);
        feedbackLabel.setManaged(true);
    }

    private static String shiftLabel(String code) {
        if (code == null) return "—";
        return switch (code.toUpperCase()) {
            case "CA_SANG" -> "Ca Sáng";
            case "CA_CHIEU" -> "Ca Chiều";
            case "CA_TOI" -> "Ca Tối";
            default -> code;
        };
    }

    private static Label muted(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("muted");
        return l;
    }
}
