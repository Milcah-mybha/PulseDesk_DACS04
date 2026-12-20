package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.KnowledgeAnalyticsDto;
import com.pulsedesk.client.model.OfficialDocDto;
import com.pulsedesk.client.model.OrgMemoryDto;
import com.pulsedesk.client.model.UserHabitProfileDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.util.List;
import java.util.function.Consumer;

/**
 * Trung tâm Tri thức AI 4 tầng:
 * - Của tôi & Thói quen (PERSONAL + hồ sơ thói quen tự học riêng từng user)
 * - Theo nhóm chat (GROUP cách ly cứng theo thành viên đúng nhóm)
 * - Đang hoạt động / Chờ duyệt / Tài liệu chuẩn / Hiệu quả & Lỗ hổng (tổ chức)
 */
public class KnowledgeHubView extends BorderPane {

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final Consumer<String> onInsertToChat;

    private final VBox personalBox = new VBox(10);
    private final VBox groupBox = new VBox(10);
    private final VBox approvedBox = new VBox(8);
    private final VBox pendingBox = new VBox(8);
    private final VBox docsBox = new VBox(8);
    private final VBox analyticsBox = new VBox(10);

    private final ComboBox<ConversationItem> groupSelector = new ComboBox<>();
    private final VBox groupMemoriesList = new VBox(8);
    private List<ConversationItem> cachedGroups = List.of();

    public KnowledgeHubView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            Consumer<String> onInsertToChat
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.onInsertToChat = onInsertToChat;
        setStyle("-fx-background-color: transparent;");

        HBox header = new HBox(10);
        header.getStyleClass().add("glass-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(14, 18, 12, 18));
        VBox titles = new VBox(2);
        Label title = new Label("Trung tâm Tri thức AI");
        title.getStyleClass().add("title-md");
        Label sub = new Label("4 tầng phạm vi: Cá nhân → Nhóm chat → Nội bộ → Công khai. Tự ẩn danh (<SĐT>, <EMAIL>, <MÃ_ĐƠN>) trước khi lưu.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        Button refreshBtn = new Button("Làm mới");
        refreshBtn.getStyleClass().add("btn-ghost");
        UiKit.installTooltip(refreshBtn, "Tải lại danh sách tri thức, thói quen và thống kê");
        refreshBtn.setOnAction(e -> reloadAll());

        Button teachBtn = new Button("+ Dạy AI mới");
        teachBtn.getStyleClass().add("btn-primary");
        UiKit.installTooltip(teachBtn, "Thêm cặp hỏi đáp mới cho cá nhân, nhóm chat hoặc tổ chức");
        teachBtn.setOnAction(e -> openTeachDialog("PERSONAL", selectedGroupId()));
        header.getChildren().addAll(titles, sp, refreshBtn, teachBtn);
        setTop(header);

        configureGroupTab();

        TabPane tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getTabs().addAll(
                wrapTab("Của tôi & Thói quen", personalBox),
                wrapTab("Theo nhóm chat", groupBox),
                wrapTab("Đang hoạt động", approvedBox),
                wrapTab("Chờ duyệt", pendingBox),
                wrapTab("Tài liệu chuẩn", docsBox),
                wrapTab("Hiệu quả & Lỗ hổng", analyticsBox)
        );
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (n != null && n.getContent() != null) UiKit.animateViewEnter(n.getContent());
        });
        setCenter(tabs);

        reloadAll();
    }

    private void configureGroupTab() {
        groupSelector.setPrefWidth(280);
        configureGroupCombo(groupSelector);
        groupSelector.valueProperty().addListener((obs, o, n) -> {
            if (n != null) reloadSelectedGroupMemories(n.id());
            else groupMemoriesList.getChildren().setAll(mutedLabel("Chọn một nhóm chat để xem tri thức riêng của nhóm."));
        });

        Button addGroupMemBtn = new Button("+ Thêm cho nhóm");
        addGroupMemBtn.getStyleClass().add("btn-primary");
        addGroupMemBtn.setOnAction(e -> {
            String gid = selectedGroupId();
            if (!gid.isBlank()) openTeachDialog("GROUP", gid);
        });

        HBox bar = new HBox(10, new Label("Nhóm chat của bạn:"), groupSelector, addGroupMemBtn);
        bar.setAlignment(Pos.CENTER_LEFT);
        Label note = mutedLabel("Tri thức nhóm chỉ hiển thị và phục vụ AI bên trong đúng nhóm đó — người ngoài nhóm không thấy trộn lẫn.");
        groupBox.getChildren().addAll(bar, note, groupMemoriesList);
    }

    private String selectedGroupId() {
        ConversationItem sel = groupSelector.getValue();
        return sel != null ? sel.id() : "";
    }

    private Tab wrapTab(String title, VBox content) {
        content.setPadding(new Insets(14));
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return new Tab(title, sp);
    }

    public void reloadAll() {
        new Thread(() -> {
            UserHabitProfileDto habits = apiClient.fetchMyHabits();
            List<OrgMemoryDto> personal = apiClient.fetchScopedMemories("ALL", session.role(), "PERSONAL", "");
            List<ConversationItem> groups = apiClient.fetchConversations().stream()
                    .filter(ConversationItem::isGroup)
                    .toList();
            List<OrgMemoryDto> approved = apiClient.fetchOrgMemories("APPROVED", session.role());
            List<OrgMemoryDto> pending = apiClient.fetchOrgMemories("PENDING_REVIEW", session.role());
            List<OfficialDocDto> docs = apiClient.fetchOfficialDocs();
            KnowledgeAnalyticsDto stats = apiClient.fetchAnalytics();
            Platform.runLater(() -> {
                renderPersonalTab(habits, personal);
                updateGroupSelector(groups);
                renderMemories(approvedBox, approved, false, false);
                renderMemories(pendingBox, pending, true, false);
                renderDocs(docs);
                renderAnalytics(stats);
            });
        }, "pulsedesk-kb-load").start();
    }

    private void updateGroupSelector(List<ConversationItem> groups) {
        String prevId = selectedGroupId();
        this.cachedGroups = groups;
        groupSelector.getItems().setAll(groups);
        if (groups.isEmpty()) {
            groupSelector.setValue(null);
            groupMemoriesList.getChildren().setAll(mutedLabel("Bạn chưa tham gia nhóm chat nào."));
            return;
        }
        ConversationItem keep = groups.stream().filter(g -> g.id().equals(prevId)).findFirst().orElse(groups.get(0));
        groupSelector.setValue(keep);
        reloadSelectedGroupMemories(keep.id());
    }

    private void reloadSelectedGroupMemories(String groupId) {
        if (groupId == null || groupId.isBlank()) return;
        new Thread(() -> {
            List<OrgMemoryDto> items = apiClient.fetchScopedMemories("ALL", session.role(), "GROUP", groupId);
            Platform.runLater(() -> renderMemories(groupMemoriesList, items, false, true));
        }, "pulsedesk-kb-group").start();
    }

    private void renderPersonalTab(UserHabitProfileDto habits, List<OrgMemoryDto> personalMemories) {
        personalBox.getChildren().clear();
        personalBox.getChildren().add(buildHabitsCard(habits));

        HBox memHeader = new HBox(8);
        memHeader.setAlignment(Pos.CENTER_LEFT);
        Label hLbl = new Label("Trí nhớ cá nhân của riêng bạn (" + personalMemories.size() + ")");
        hLbl.getStyleClass().add("title-md");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button addPersonalBtn = new Button("+ Thêm riêng");
        addPersonalBtn.getStyleClass().add("btn-secondary");
        addPersonalBtn.setOnAction(e -> openTeachDialog("PERSONAL", ""));
        memHeader.getChildren().addAll(hLbl, sp, addPersonalBtn);

        VBox listBox = new VBox(8);
        renderMemories(listBox, personalMemories, false, true);
        personalBox.getChildren().addAll(memHeader, listBox);
    }

    private VBox buildHabitsCard(UserHabitProfileDto habits) {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(14));

        HBox top = new HBox(10);
        top.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Hồ sơ thói quen tự học (chỉ riêng bạn)");
        title.getStyleClass().add("title-md");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        CheckBox enableChk = new CheckBox("Bật tự động học thói quen");
        enableChk.setSelected(habits == null || habits.learningEnabled());
        enableChk.setOnAction(e -> {
            boolean next = enableChk.isSelected();
            new Thread(() -> {
                apiClient.toggleMyHabits(next);
                Platform.runLater(this::reloadAll);
            }, "pulsedesk-habit-toggle").start();
        });

        Button clearAllBtn = new Button("Xóa toàn bộ");
        clearAllBtn.getStyleClass().add("btn-danger-soft");
        clearAllBtn.setOnAction(e -> new Thread(() -> {
            apiClient.removeMyHabitItem("all", "");
            Platform.runLater(this::reloadAll);
        }, "pulsedesk-habit-clear").start());

        top.getChildren().addAll(title, sp, enableChk, clearAllBtn);
        card.getChildren().add(top);

        if (habits == null) {
            card.getChildren().add(mutedLabel("Chưa tải được hồ sơ thói quen."));
            return card;
        }

        String peak = habits.peakHour() >= 0 ? (habits.peakHour() + ":00") : "Chưa đủ dữ liệu";
        Label meta = new Label("Tin nhắn đã học: " + habits.messageCount()
                + " • Khung giờ hoạt động chính: " + peak
                + " • Trạng thái: " + (habits.learningEnabled() ? "Đang học" : "Đã tạm dừng"));
        meta.getStyleClass().add("caption");
        card.getChildren().add(meta);

        // Xưng hô quen thuộc
        HBox salRow = new HBox(8);
        salRow.setAlignment(Pos.CENTER_LEFT);
        salRow.getChildren().add(new Label("Xưng hô quen thuộc:"));
        if (habits.preferredSalutation().isBlank()) {
            salRow.getChildren().add(mutedLabel("Chưa nhận diện rõ"));
        } else {
            Label chip = new Label(habits.preferredSalutation());
            chip.getStyleClass().add("chip-blue");
            Button rm = smallRemoveButton(() -> removeHabit("salutation", ""));
            salRow.getChildren().addAll(chip, rm);
        }
        card.getChildren().add(salRow);

        // Chủ đề thường quan tâm
        Label topicHdr = new Label("Chủ đề bạn hay hỏi / tư vấn:");
        topicHdr.getStyleClass().add("field-label");
        FlowPane topicPane = new FlowPane(8, 6);
        if (habits.topTopics().isEmpty()) {
            topicPane.getChildren().add(mutedLabel("Chưa ghi nhận chủ đề nổi bật."));
        } else {
            for (UserHabitProfileDto.HabitEntry t : habits.topTopics()) {
                Label chip = new Label(t.label() + " (" + t.count() + ")");
                chip.getStyleClass().add("chip-green");
                Button rm = smallRemoveButton(() -> removeHabit("topic", t.label()));
                HBox pill = new HBox(4, chip, rm);
                pill.setAlignment(Pos.CENTER_LEFT);
                topicPane.getChildren().add(pill);
            }
        }
        card.getChildren().addAll(topicHdr, topicPane);

        // Câu mẫu thường gửi
        Label phraseHdr = new Label("Câu mẫu / cụm từ bạn hay dùng (đã ẩn danh PII):");
        phraseHdr.getStyleClass().add("field-label");
        VBox phraseList = new VBox(5);
        if (habits.topPhrases().isEmpty()) {
            phraseList.getChildren().add(mutedLabel("Nhắn tin bình thường để hệ thống tự ghi nhận các câu mẫu hay dùng."));
        } else {
            for (UserHabitProfileDto.HabitEntry p : habits.topPhrases()) {
                HBox row = new HBox(8);
                row.setAlignment(Pos.CENTER_LEFT);
                Label txt = new Label("• \"" + p.label() + "\" (" + p.count() + " lần)");
                txt.setWrapText(true);
                HBox.setHgrow(txt, Priority.ALWAYS);
                Button insertBtn = new Button("Chèn");
                insertBtn.getStyleClass().add("btn-ghost");
                insertBtn.setOnAction(e -> {
                    if (onInsertToChat != null) onInsertToChat.accept(p.label());
                });
                Button rm = smallRemoveButton(() -> removeHabit("phrase", p.label()));
                row.getChildren().addAll(txt, insertBtn, rm);
                phraseList.getChildren().add(row);
            }
        }
        card.getChildren().addAll(phraseHdr, phraseList);
        return card;
    }

    private Button smallRemoveButton(Runnable onClick) {
        Button b = new Button("×");
        b.getStyleClass().add("btn-danger-soft");
        b.setStyle("-fx-padding: 1 6 1 6; -fx-font-size: 0.85em;");
        b.setOnAction(e -> onClick.run());
        return b;
    }

    private void removeHabit(String type, String value) {
        new Thread(() -> {
            apiClient.removeMyHabitItem(type, value);
            Platform.runLater(this::reloadAll);
        }, "pulsedesk-habit-rm").start();
    }

    private void renderMemories(VBox container, List<OrgMemoryDto> items, boolean isPending, boolean allowDelete) {
        container.getChildren().clear();
        if (items.isEmpty()) {
            container.getChildren().add(mutedLabel(isPending
                    ? "Không có mục tri thức nào đang chờ duyệt."
                    : "Chưa có tri thức nào trong mục này."));
            return;
        }
        for (OrgMemoryDto m : items) {
            VBox card = new VBox(6);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(12));

            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            Label q = new Label(m.canonicalQuestion());
            q.setStyle("-fx-font-weight: bold;");
            q.setWrapText(true);
            HBox.setHgrow(q, Priority.ALWAYS);
            Label scopeBadge = new Label(scopeLabel(m.scope()));
            scopeBadge.getStyleClass().add("PERSONAL".equalsIgnoreCase(m.scope()) || "GROUP".equalsIgnoreCase(m.scope())
                    ? "chip-amber" : "chip-blue");
            Label cat = new Label(m.category());
            cat.getStyleClass().add("chip-blue");
            Label pii = new Label(m.piiRedacted() ? "Đã ẩn danh" : "Cần kiểm tra");
            pii.getStyleClass().add(m.piiRedacted() ? "chip-green" : "chip-amber");
            top.getChildren().addAll(q, scopeBadge, cat, pii);

            Label ans = new Label(m.verifiedAnswer());
            ans.setWrapText(true);

            Label meta = new Label("Đóng góp: " + m.contributorName() + " • Lượt dùng lại: " + m.reuseCount()
                    + " • Hữu ích: " + m.helpfulCount());
            meta.getStyleClass().add("caption");

            HBox actions = new HBox(8);
            Button insertBtn = new Button("Chèn vào Chat");
            insertBtn.getStyleClass().add("btn-secondary");
            insertBtn.setOnAction(e -> {
                if (onInsertToChat != null) onInsertToChat.accept(m.verifiedAnswer());
            });
            actions.getChildren().add(insertBtn);

            if (isPending) {
                Button approveBtn = new Button("Duyệt");
                approveBtn.getStyleClass().add("btn-success");
                approveBtn.setOnAction(e -> reviewItem(m.id(), "APPROVE"));
                Button rejectBtn = new Button("Từ chối");
                rejectBtn.getStyleClass().add("btn-danger-soft");
                rejectBtn.setOnAction(e -> reviewItem(m.id(), "REJECT"));
                actions.getChildren().addAll(approveBtn, rejectBtn);
            } else if (allowDelete) {
                Button delBtn = new Button("Xóa");
                delBtn.getStyleClass().add("btn-danger-soft");
                delBtn.setOnAction(e -> reviewItem(m.id(), "DELETE"));
                actions.getChildren().add(delBtn);
            }
            card.getChildren().addAll(top, ans, meta, actions);
            container.getChildren().add(card);
        }
    }

    private static String scopeLabel(String scope) {
        if ("PERSONAL".equalsIgnoreCase(scope)) return "Cá nhân";
        if ("GROUP".equalsIgnoreCase(scope)) return "Nhóm chat";
        if ("INTERNAL_ONLY".equalsIgnoreCase(scope)) return "Nội bộ";
        return "Công khai";
    }

    private void renderDocs(List<OfficialDocDto> docs) {
        docsBox.getChildren().clear();
        Button importBtn = new Button("+ Nạp tài liệu chuẩn mới");
        importBtn.getStyleClass().add("btn-primary");
        importBtn.setOnAction(e -> openImportDocDialog());
        docsBox.getChildren().add(importBtn);
        if (docs.isEmpty()) {
            docsBox.getChildren().add(mutedLabel("Chưa có tài liệu quy chuẩn nào."));
            return;
        }
        for (OfficialDocDto doc : docs) {
            VBox card = new VBox(6);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(12));

            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            Label title = new Label(doc.title());
            title.setStyle("-fx-font-weight: bold;");
            title.setWrapText(true);
            HBox.setHgrow(title, Priority.ALWAYS);
            Label scope = new Label(doc.internalOnly() ? "Nội bộ" : "Công khai");
            scope.getStyleClass().add(doc.internalOnly() ? "chip-amber" : "chip-green");
            top.getChildren().addAll(title, scope);

            Label content = new Label(doc.content());
            content.setWrapText(true);

            HBox actions = new HBox(8);
            Button insertBtn = new Button("Chèn vào Chat");
            insertBtn.getStyleClass().add("btn-secondary");
            insertBtn.setOnAction(e -> {
                if (onInsertToChat != null) onInsertToChat.accept(doc.title() + ": " + doc.content());
            });
            actions.getChildren().add(insertBtn);

            Button delBtn = new Button("Xóa");
            delBtn.getStyleClass().add("btn-danger-soft");
            delBtn.setOnAction(e -> new Thread(() -> {
                apiClient.deleteOfficialDoc(doc.id());
                Platform.runLater(this::reloadAll);
            }, "pulsedesk-doc-del").start());
            actions.getChildren().add(delBtn);
            card.getChildren().addAll(top, content, actions);
            docsBox.getChildren().add(card);
        }
    }

    private void renderAnalytics(KnowledgeAnalyticsDto s) {
        analyticsBox.getChildren().clear();
        if (s == null) {
            analyticsBox.getChildren().add(mutedLabel("Chưa tải được dữ liệu thống kê."));
            return;
        }
        FlowPane grid = new FlowPane(10, 10,
                kpiCard("Tri thức đang dùng", String.valueOf(s.approvedMemories()), "Chờ duyệt: " + s.pendingReviewCount()),
                kpiCard("Tổng lượt hỏi AI", String.valueOf(s.totalQueries()), "Tự trả lời: " + s.autoAnsweredCount()),
                kpiCard("Tỷ lệ tự phục vụ", String.format("%.1f%%", s.deflectionRatePercent()), "Chuyển nhân viên: " + s.escalatedCount()),
                kpiCard("Độ hài lòng", String.format("%.1f%%", s.satisfactionRatePercent()), "Hữu ích: " + s.helpfulFeedbackCount())
        );
        analyticsBox.getChildren().add(grid);

        VBox gapsCard = new VBox(6);
        gapsCard.getStyleClass().add("card");
        gapsCard.setPadding(new Insets(12));
        Label gTitle = new Label("Lỗ hổng tri thức cần bổ sung");
        gTitle.getStyleClass().add("title-md");
        gapsCard.getChildren().add(gTitle);
        if (s.knowledgeGaps().isEmpty()) {
            gapsCard.getChildren().add(mutedLabel("Chưa ghi nhận câu hỏi nào bị thiếu tri thức."));
        } else {
            for (KnowledgeAnalyticsDto.GapStat g : s.knowledgeGaps()) {
                Label lbl = new Label("• " + g.question() + " (" + g.askCount() + " lượt hỏi)");
                lbl.setWrapText(true);
                gapsCard.getChildren().add(lbl);
            }
        }
        analyticsBox.getChildren().add(gapsCard);
    }

    private VBox kpiCard(String title, String value, String sub) {
        VBox box = new VBox(3);
        box.getStyleClass().add("card");
        box.setPadding(new Insets(12));
        box.setPrefWidth(190);
        Label t = new Label(title);
        t.getStyleClass().add("caption");
        Label v = new Label(value);
        v.setStyle("-fx-font-size: 1.692em; -fx-font-weight: bold;");
        v.getStyleClass().add("lg-text-accent");
        Label s = new Label(sub);
        s.getStyleClass().add("muted");
        box.getChildren().addAll(t, v, s);
        return box;
    }

    private void reviewItem(String id, String action) {
        new Thread(() -> {
            apiClient.reviewOrgMemory(id, action, session);
            Platform.runLater(this::reloadAll);
        }, "pulsedesk-kb-review").start();
    }

    private void openTeachDialog(String defaultScope, String defaultGroupId) {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Dạy AI tri thức mới");

        TextField qField = new TextField();
        qField.setPromptText("Câu hỏi chuẩn (hệ thống sẽ tự ẩn danh SĐT/email/mã đơn)");
        VietnameseTelexIme.install(qField);
        TextArea aField = new TextArea();
        aField.setPrefRowCount(4);
        aField.setPromptText("Nội dung câu trả lời chuẩn...");
        VietnameseTelexIme.install(aField);
        TextField catField = new TextField("Tư vấn CSKH");
        VietnameseTelexIme.install(catField);

        ComboBox<String> scopeBox = new ComboBox<>();
        scopeBox.getItems().addAll("PERSONAL", "GROUP", "PUBLIC_CUSTOMER", "INTERNAL_ONLY");
        scopeBox.setValue(defaultScope != null && !defaultScope.isBlank() ? defaultScope : "PERSONAL");

        ComboBox<ConversationItem> targetGroupBox = new ComboBox<>();
        targetGroupBox.getItems().setAll(cachedGroups);
        configureGroupCombo(targetGroupBox);
        if (!cachedGroups.isEmpty()) {
            ConversationItem initial = cachedGroups.stream()
                    .filter(g -> g.id().equals(defaultGroupId))
                    .findFirst()
                    .orElse(cachedGroups.get(0));
            targetGroupBox.setValue(initial);
        }
        HBox groupRow = new HBox(8, new Label("Nhóm áp dụng:"), targetGroupBox);
        groupRow.setAlignment(Pos.CENTER_LEFT);
        Runnable syncGroupRow = () -> {
            boolean isGrp = "GROUP".equals(scopeBox.getValue());
            groupRow.setVisible(isGrp);
            groupRow.setManaged(isGrp);
        };
        scopeBox.valueProperty().addListener((obs, o, n) -> syncGroupRow.run());
        syncGroupRow.run();

        Label info = new Label("");
        info.setWrapText(true);

        Button polishBtn = new Button("AI Chuẩn hóa");
        polishBtn.getStyleClass().add("btn-secondary");
        polishBtn.setOnAction(e -> new Thread(() -> {
            var p = apiClient.polishMemory(qField.getText(), aField.getText(), catField.getText());
            Platform.runLater(() -> {
                if (p != null) {
                    qField.setText(p.question());
                    aField.setText(p.answer());
                    catField.setText(p.category());
                    if ("PUBLIC_CUSTOMER".equals(scopeBox.getValue()) || "INTERNAL_ONLY".equals(scopeBox.getValue())) {
                        scopeBox.setValue(p.suggestedScope());
                    }
                    info.setText("Đã chuẩn hóa và ẩn danh " + p.piiRedactedCount() + " trường nhạy cảm.");
                }
            });
        }, "pulsedesk-polish").start());

        Button simBtn = new Button("Mô phỏng trả lời");
        simBtn.getStyleClass().add("btn-ghost");
        simBtn.setOnAction(e -> new Thread(() -> {
            var sim = apiClient.simulateKnowledge(qField.getText(), true);
            Platform.runLater(() -> {
                if (sim != null) {
                    info.setText("Mô phỏng (" + Math.round(sim.confidence() * 100) + "%): " + sim.answer());
                }
            });
        }, "pulsedesk-sim").start());

        Button saveBtn = new Button("Lưu tri thức");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setOnAction(e -> {
            String chosenScope = scopeBox.getValue();
            String grpId = "GROUP".equals(chosenScope) && targetGroupBox.getValue() != null
                    ? targetGroupBox.getValue().id() : "";
            if ("GROUP".equals(chosenScope) && grpId.isBlank()) {
                info.setText("Vui lòng chọn nhóm chat áp dụng.");
                return;
            }
            new Thread(() -> {
                var res = apiClient.captureScopedMemory(
                        qField.getText(), aField.getText(), catField.getText(), chosenScope, grpId, session);
                Platform.runLater(() -> {
                    info.setText(res.message());
                    if (res.success()) {
                        reloadAll();
                        d.close();
                    }
                });
            }, "pulsedesk-capture").start();
        });

        VBox box = new VBox(9,
                new Label("Câu hỏi thường gặp") {{ getStyleClass().add("field-label"); }}, qField,
                new Label("Câu trả lời chuẩn") {{ getStyleClass().add("field-label"); }}, aField,
                new HBox(8, new Label("Danh mục:"), catField, new Label("Phạm vi:"), scopeBox),
                groupRow,
                new HBox(8, polishBtn, simBtn, saveBtn),
                info
        );
        box.getStyleClass().add("dialog-card");
        box.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(box) {{ setPadding(new Insets(12)); }});
        Scene sc = new Scene(root, 600, 480);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setScene(sc);
        d.show();
    }

    private void openImportDocDialog() {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("Nạp tài liệu quy chuẩn mới");

        TextField titleF = new TextField();
        VietnameseTelexIme.install(titleF);
        TextField catF = new TextField("Chính sách CSKH");
        VietnameseTelexIme.install(catF);
        TextArea bodyF = new TextArea();
        bodyF.setPrefRowCount(5);
        VietnameseTelexIme.install(bodyF);
        CheckBox internalChk = new CheckBox("Chỉ dành cho nội bộ nhân viên");
        Button save = new Button("Lưu tài liệu");
        save.getStyleClass().add("btn-primary");
        save.setOnAction(e -> new Thread(() -> {
            boolean ok = apiClient.importOfficialDoc(titleF.getText().trim(), catF.getText().trim(),
                    bodyF.getText().trim(), internalChk.isSelected(), session);
            Platform.runLater(() -> {
                if (ok) {
                    reloadAll();
                    d.close();
                }
            });
        }, "pulsedesk-import-doc").start());

        VBox box = new VBox(9,
                new Label("Tiêu đề tài liệu") {{ getStyleClass().add("field-label"); }}, titleF,
                new Label("Danh mục") {{ getStyleClass().add("field-label"); }}, catF,
                new Label("Nội dung") {{ getStyleClass().add("field-label"); }}, bodyF,
                internalChk, save
        );
        box.getStyleClass().add("dialog-card");
        box.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(box) {{ setPadding(new Insets(12)); }});
        Scene sc = new Scene(root, 540, 420);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setScene(sc);
        d.show();
    }

    private static void configureGroupCombo(ComboBox<ConversationItem> combo) {
        combo.setPromptText("Chọn nhóm chat...");
        combo.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ConversationItem item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.title());
            }
        });
        combo.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(ConversationItem item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "Chọn nhóm chat..." : item.title());
            }
        });
    }

    private static Label mutedLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("muted");
        l.setWrapText(true);
        return l;
    }
}
