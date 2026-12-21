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

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Trung tâm Tri thức & Huấn luyện AI Tư vấn 4 tab gọn gàng:
 * 1. Kho Tri thức chuẩn (tìm kiếm, lọc, thêm/sửa/xóa mẫu Hỏi–Đáp & Tài liệu chuẩn)
 * 2. AI tự học & Thói quen (hồ sơ thói quen cá nhân, tri thức tự học & mục chờ duyệt)
 * 3. Tri thức theo nhóm (cách ly cứng theo đúng nhóm chat)
 * 4. Thử nghiệm AI & Thống kê (sandbox hỏi thử như khách hàng + KPI + bổ sung lỗ hổng)
 */
public class KnowledgeHubView extends BorderPane {

    private record ScopeOption(String code, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static final List<ScopeOption> SCOPE_OPTIONS = List.of(
            new ScopeOption("PUBLIC_CUSTOMER", "Kho chung (Tất cả dùng để tư vấn)"),
            new ScopeOption("PERSONAL", "Riêng tôi (Chỉ tài khoản của tôi dùng)"),
            new ScopeOption("GROUP", "Nhóm chat (Chỉ thành viên nhóm dùng)"),
            new ScopeOption("INTERNAL_ONLY", "Nội bộ nhân viên (Ẩn với khách ngoài)")
    );

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final Consumer<String> onInsertToChat;

    private final VBox catalogBox = new VBox(10);
    private final VBox catalogListBox = new VBox(8);
    private final VBox learningAndHabitsBox = new VBox(12);
    private final VBox groupBox = new VBox(10);
    private final VBox testAndStatsBox = new VBox(12);

    private final TextField catalogSearchField = new TextField();
    private final ComboBox<String> catalogFilterCombo = new ComboBox<>();
    private final ComboBox<ConversationItem> groupSelector = new ComboBox<>();
    private final VBox groupMemoriesList = new VBox(8);
    private final TabPane tabs = new TabPane();

    private List<ConversationItem> cachedGroups = List.of();
    private List<OrgMemoryDto> cachedPersonal = List.of();
    private List<OrgMemoryDto> cachedApproved = List.of();
    private List<OrgMemoryDto> cachedPending = List.of();
    private List<OfficialDocDto> cachedDocs = List.of();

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
        Label title = new Label("Trung tâm Tri thức & Huấn luyện AI");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Chuẩn bị sẵn câu trả lời tư vấn, tài liệu quy chuẩn và theo dõi AI tự học theo thói quen cá nhân của bạn.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        Button refreshBtn = new Button("Làm mới");
        refreshBtn.getStyleClass().add("btn-ghost");
        UiKit.installTooltip(refreshBtn, "Tải lại toàn bộ kho tri thức, thói quen và thống kê");
        refreshBtn.setOnAction(e -> reloadAll());

        Button importDocBtn = new Button("+ Nạp tài liệu");
        importDocBtn.getStyleClass().add("btn-secondary");
        UiKit.installTooltip(importDocBtn, "Thêm tài liệu quy chuẩn dài để AI trích xuất trả lời");
        importDocBtn.setOnAction(e -> openImportDocDialog());

        Button teachBtn = new Button("+ Thêm mẫu Hỏi–Đáp");
        teachBtn.getStyleClass().add("btn-primary");
        UiKit.installTooltip(teachBtn, "Cài đặt câu hỏi mẫu & câu trả lời chuẩn để AI đề xuất khi tư vấn");
        teachBtn.setOnAction(e -> openMemoryEditorDialog(null, "PUBLIC_CUSTOMER", selectedGroupId(), ""));
        header.getChildren().addAll(titles, sp, refreshBtn, importDocBtn, teachBtn);
        setTop(header);

        configureCatalogTab();
        configureGroupTab();

        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getTabs().addAll(
                wrapTab("Kho Tri thức chuẩn", catalogBox),
                wrapTab("AI tự học & Thói quen", learningAndHabitsBox),
                wrapTab("Tri thức theo nhóm", groupBox),
                wrapTab("Thử nghiệm AI & Thống kê", testAndStatsBox)
        );
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (n != null && n.getContent() != null) UiKit.animateViewEnter(n.getContent());
        });
        setCenter(tabs);

        reloadAll();
    }

    private void configureCatalogTab() {
        catalogSearchField.setPromptText("Tìm theo câu hỏi, từ khóa sản phẩm, chính sách...");
        HBox.setHgrow(catalogSearchField, Priority.ALWAYS);
        VietnameseTelexIme.install(catalogSearchField);
        catalogSearchField.textProperty().addListener((obs, o, n) -> renderCatalogList());

        catalogFilterCombo.getItems().addAll("Tất cả", "Mẫu Hỏi–Đáp", "Tài liệu chuẩn", "Riêng tôi");
        catalogFilterCombo.setValue("Tất cả");
        catalogFilterCombo.setPrefWidth(160);
        catalogFilterCombo.valueProperty().addListener((obs, o, n) -> renderCatalogList());

        Button addQaBtn = new Button("+ Thêm Hỏi–Đáp");
        addQaBtn.getStyleClass().add("btn-primary");
        addQaBtn.setOnAction(e -> openMemoryEditorDialog(null, "PUBLIC_CUSTOMER", selectedGroupId(), ""));

        Button addDocBtn = new Button("+ Tài liệu mới");
        addDocBtn.getStyleClass().add("btn-secondary");
        addDocBtn.setOnAction(e -> openImportDocDialog());

        HBox filterBar = new HBox(8, catalogSearchField, catalogFilterCombo, addQaBtn, addDocBtn);
        filterBar.setAlignment(Pos.CENTER_LEFT);
        Label hint = mutedLabel("Mọi mẫu Hỏi–Đáp và Tài liệu tại đây sẽ được AI ưu tiên ghép ý khi khách nhắn hỏi và tự tùy biến theo thói quen xưng hô của bạn.");
        catalogBox.getChildren().addAll(filterBar, hint, catalogListBox);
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
            if (!gid.isBlank()) openMemoryEditorDialog(null, "GROUP", gid, "");
        });

        HBox bar = new HBox(10, new Label("Nhóm chat của bạn:"), groupSelector, addGroupMemBtn);
        bar.setAlignment(Pos.CENTER_LEFT);
        Label note = mutedLabel("Tri thức nhóm chỉ hiển thị và phục vụ AI bên trong đúng nhóm đó — người ngoài nhóm và khách hàng bên ngoài không nhìn thấy.");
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
                this.cachedPersonal = personal;
                this.cachedApproved = approved;
                this.cachedPending = pending;
                this.cachedDocs = docs;
                renderCatalogList();
                renderLearningAndHabitsTab(habits, personal, pending);
                updateGroupSelector(groups);
                renderTestAndStatsTab(stats);
            });
        }, "pulsedesk-kb-load").start();
    }

    private void renderCatalogList() {
        catalogListBox.getChildren().clear();
        String kw = normalizeText(catalogSearchField.getText());
        String filter = catalogFilterCombo.getValue() != null ? catalogFilterCombo.getValue() : "Tất cả";

        boolean showQa = "Tất cả".equals(filter) || "Mẫu Hỏi–Đáp".equals(filter);
        boolean showDocs = "Tất cả".equals(filter) || "Tài liệu chuẩn".equals(filter);
        boolean showPersonalOnly = "Riêng tôi".equals(filter);

        int rendered = 0;

        if (showPersonalOnly || "Tất cả".equals(filter)) {
            for (OrgMemoryDto m : cachedPersonal) {
                if (!matchesMemorySearch(m, kw)) continue;
                catalogListBox.getChildren().add(buildMemoryCard(m, false, false, true));
                rendered++;
            }
        }

        if (showQa && !showPersonalOnly) {
            for (OrgMemoryDto m : cachedApproved) {
                if (!matchesMemorySearch(m, kw)) continue;
                catalogListBox.getChildren().add(buildMemoryCard(m, false, false, true));
                rendered++;
            }
        }

        if (showDocs && !showPersonalOnly) {
            for (OfficialDocDto doc : cachedDocs) {
                if (!matchesDocSearch(doc, kw)) continue;
                catalogListBox.getChildren().add(buildOfficialDocCard(doc));
                rendered++;
            }
        }

        if (rendered == 0) {
            catalogListBox.getChildren().add(mutedLabel(kw.isEmpty()
                    ? "Chưa có tri thức nào trong mục đang lọc. Hãy bấm '+ Thêm mẫu Hỏi–Đáp' hoặc '+ Nạp tài liệu'."
                    : "Không tìm thấy tri thức nào khớp với từ khóa \"" + catalogSearchField.getText().trim() + "\"."));
        }
    }

    private void renderLearningAndHabitsTab(
            UserHabitProfileDto habits,
            List<OrgMemoryDto> personalMemories,
            List<OrgMemoryDto> pendingMemories
    ) {
        learningAndHabitsBox.getChildren().clear();
        learningAndHabitsBox.getChildren().add(buildHabitsCard(habits));

        if (!pendingMemories.isEmpty()) {
            HBox pHeader = new HBox(8);
            pHeader.setAlignment(Pos.CENTER_LEFT);
            Label pLbl = new Label("Đề xuất tri thức mới chờ duyệt (" + pendingMemories.size() + ")");
            pLbl.getStyleClass().add("title-md");
            pHeader.getChildren().add(pLbl);
            VBox pList = new VBox(8);
            for (OrgMemoryDto m : pendingMemories) {
                pList.getChildren().add(buildMemoryCard(m, true, false, false));
            }
            learningAndHabitsBox.getChildren().addAll(pHeader, pList);
        }

        HBox memHeader = new HBox(8);
        memHeader.setAlignment(Pos.CENTER_LEFT);
        Label hLbl = new Label("Tri thức AI tự học từ hội thoại & Ghi chú cá nhân (" + personalMemories.size() + ")");
        hLbl.getStyleClass().add("title-md");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button addPersonalBtn = new Button("+ Thêm ghi chú riêng");
        addPersonalBtn.getStyleClass().add("btn-secondary");
        addPersonalBtn.setOnAction(e -> openMemoryEditorDialog(null, "PERSONAL", "", ""));
        memHeader.getChildren().addAll(hLbl, sp, addPersonalBtn);

        VBox listBox = new VBox(8);
        if (personalMemories.isEmpty()) {
            listBox.getChildren().add(mutedLabel("Khi bạn tư vấn khách qua chat 1-1, AI sẽ tự rút câu Hỏi–Đáp chuẩn xác vào đây (lọc bỏ câu xã giao) hoặc bạn có thể tự thêm ghi chú riêng."));
        } else {
            for (OrgMemoryDto m : personalMemories) {
                listBox.getChildren().add(buildMemoryCard(m, false, true, true));
            }
        }
        learningAndHabitsBox.getChildren().addAll(memHeader, listBox);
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
            Platform.runLater(() -> {
                groupMemoriesList.getChildren().clear();
                if (items.isEmpty()) {
                    groupMemoriesList.getChildren().add(mutedLabel("Nhóm này chưa có tri thức riêng nào. Hãy bấm '+ Thêm cho nhóm' hoặc trò chuyện trong nhóm để AI tự học."));
                } else {
                    for (OrgMemoryDto m : items) {
                        groupMemoriesList.getChildren().add(buildMemoryCard(m, false, false, true));
                    }
                }
            });
        }, "pulsedesk-kb-group").start();
    }

    private VBox buildHabitsCard(UserHabitProfileDto habits) {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(14));

        HBox top = new HBox(10);
        top.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Hồ sơ thói quen tư vấn cá nhân (áp dụng vào gợi ý trả lời)");
        title.getStyleClass().add("title-md");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        CheckBox enableChk = new CheckBox("Tự động học thói quen");
        enableChk.setSelected(habits == null || habits.learningEnabled());
        enableChk.setOnAction(e -> {
            boolean next = enableChk.isSelected();
            new Thread(() -> {
                apiClient.toggleMyHabits(next);
                Platform.runLater(this::reloadAll);
            }, "pulsedesk-habit-toggle").start();
        });

        Button clearAllBtn = new Button("Xóa thói quen");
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
                + " • Trạng thái: " + (habits.learningEnabled() ? "Đang học liên tục" : "Đã tạm dừng"));
        meta.getStyleClass().add("caption");
        card.getChildren().add(meta);

        HBox salRow = new HBox(8);
        salRow.setAlignment(Pos.CENTER_LEFT);
        salRow.getChildren().add(new Label("Xưng hô quen thuộc:"));
        if (habits.preferredSalutation().isBlank()) {
            salRow.getChildren().add(mutedLabel("Chưa nhận diện rõ (hãy nhắn 'Dạ ... anh/chị ... ạ' hoặc trao đổi tự nhiên)"));
        } else {
            Label chip = new Label(habits.preferredSalutation());
            chip.getStyleClass().add("chip-blue");
            Button rm = smallRemoveButton(() -> removeHabit("salutation", ""));
            salRow.getChildren().addAll(chip, rm);
        }
        card.getChildren().add(salRow);

        Label topicHdr = new Label("Chủ đề bạn hay tư vấn:");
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

        Label phraseHdr = new Label("Câu mẫu bạn hay dùng (tự ẩn danh PII):");
        phraseHdr.getStyleClass().add("field-label");
        VBox phraseList = new VBox(5);
        if (habits.topPhrases().isEmpty()) {
            phraseList.getChildren().add(mutedLabel("Nhắn tin bình thường để hệ thống ghi nhận phong cách trả lời của riêng bạn."));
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

    private VBox buildMemoryCard(OrgMemoryDto m, boolean isPending, boolean showPromoteBtn, boolean allowDelete) {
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

        boolean autoLearned = m.reviewedBy() != null
                && (m.reviewedBy().contains("Tự động") || m.reviewedBy().contains("Tự cập nhật"));
        Label originBadge = new Label(autoLearned ? ("AI tự học • v" + Math.max(1, m.version())) : ("v" + Math.max(1, m.version())));
        originBadge.getStyleClass().add(autoLearned ? "chip-green" : "chip-blue");

        top.getChildren().addAll(q, scopeBadge, cat, originBadge);

        Label ans = new Label(m.verifiedAnswer());
        ans.setWrapText(true);

        String sourceNote = autoLearned ? "Nguồn: Tự động học từ hội thoại" : "Đóng góp: " + m.contributorName();
        Label meta = new Label(sourceNote + " • Đã dùng: " + m.reuseCount() + " lần • Hữu ích: " + m.helpfulCount());
        meta.getStyleClass().add("caption");

        HBox actions = new HBox(8);
        Button insertBtn = new Button("Chèn vào Chat");
        insertBtn.getStyleClass().add("btn-secondary");
        insertBtn.setOnAction(e -> {
            if (onInsertToChat != null) onInsertToChat.accept(m.verifiedAnswer());
        });
        actions.getChildren().add(insertBtn);

        Button editBtn = new Button("Sửa");
        editBtn.getStyleClass().add("btn-ghost");
        editBtn.setOnAction(e -> openMemoryEditorDialog(m, m.scope(), selectedGroupId(), ""));
        actions.getChildren().add(editBtn);

        if (showPromoteBtn && "PERSONAL".equalsIgnoreCase(m.scope())) {
            Button promoteBtn = new Button("Đẩy lên Kho chung");
            promoteBtn.getStyleClass().add("btn-secondary");
            promoteBtn.setOnAction(e -> new Thread(() -> {
                apiClient.promoteOrgMemoryToShared(m.id(), session);
                Platform.runLater(this::reloadAll);
            }, "pulsedesk-kb-promote").start());
            actions.getChildren().add(promoteBtn);
        }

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
        return card;
    }

    private VBox buildOfficialDocCard(OfficialDocDto doc) {
        VBox card = new VBox(6);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(12));

        HBox top = new HBox(8);
        top.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(doc.title());
        title.setStyle("-fx-font-weight: bold;");
        title.setWrapText(true);
        HBox.setHgrow(title, Priority.ALWAYS);

        Label typeChip = new Label("Tài liệu chuẩn");
        typeChip.getStyleClass().add("chip-blue");

        Label scope = new Label(doc.internalOnly() ? "Nội bộ" : "Công khai");
        scope.getStyleClass().add(doc.internalOnly() ? "chip-amber" : "chip-green");
        top.getChildren().addAll(title, typeChip, scope);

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
        return card;
    }

    private static String scopeLabel(String scope) {
        if ("PERSONAL".equalsIgnoreCase(scope)) return "Riêng tôi";
        if ("GROUP".equalsIgnoreCase(scope)) return "Nhóm chat";
        if ("INTERNAL_ONLY".equalsIgnoreCase(scope)) return "Nội bộ";
        return "Kho chung";
    }

    private void renderTestAndStatsTab(KnowledgeAnalyticsDto s) {
        testAndStatsBox.getChildren().clear();

        // 1. Playground Thử hỏi AI trực tiếp
        VBox playgroundCard = new VBox(10);
        playgroundCard.getStyleClass().add("card");
        playgroundCard.setPadding(new Insets(14));

        Label pgTitle = new Label("Thử hỏi AI như khách hàng (Kiểm tra độ chuẩn trước khi tư vấn)");
        pgTitle.getStyleClass().add("title-md");

        TextField testInput = new TextField();
        testInput.setPromptText("Nhập câu hỏi khách thường hỏi (VD: Sản phẩm này còn không? / Sinh viên IT mua laptop nào?)");
        HBox.setHgrow(testInput, Priority.ALWAYS);
        VietnameseTelexIme.install(testInput);

        CheckBox customerOnlyChk = new CheckBox("Chỉ nguồn Công khai (ẩn Nội bộ)");
        Button askBtn = new Button("Thử hỏi AI");
        askBtn.getStyleClass().add("btn-primary");

        Label statusLbl = mutedLabel("Bấm chọn nhanh câu hỏi mẫu bên dưới hoặc gõ câu hỏi bất kỳ để kiểm tra AI.");
        VBox resultCard = new VBox(6);
        resultCard.setStyle("-fx-padding: 10; -fx-background-radius: 10; -fx-background-color: rgba(56, 189, 248, 0.08);");
        Label answerLbl = new Label("");
        answerLbl.setWrapText(true);
        Label metaLbl = new Label("");
        metaLbl.getStyleClass().add("caption");
        Button insertAnswerBtn = new Button("Chèn câu trả lời vào Chat");
        insertAnswerBtn.getStyleClass().add("btn-secondary");
        insertAnswerBtn.setVisible(false);
        insertAnswerBtn.setManaged(false);
        insertAnswerBtn.setOnAction(e -> {
            if (onInsertToChat != null && !answerLbl.getText().isBlank()) {
                onInsertToChat.accept(answerLbl.getText());
            }
        });
        resultCard.getChildren().addAll(answerLbl, metaLbl, insertAnswerBtn);
        resultCard.setVisible(false);
        resultCard.setManaged(false);

        Runnable runSimulation = () -> {
            String q = testInput.getText() != null ? testInput.getText().trim() : "";
            if (q.isBlank()) {
                statusLbl.setText("Vui lòng nhập câu hỏi cần thử.");
                return;
            }
            boolean asCust = customerOnlyChk.isSelected();
            askBtn.setDisable(true);
            statusLbl.setText("Đang truy xuất tri thức & kiểm chứng câu trả lời...");
            new Thread(() -> {
                var sim = apiClient.simulateKnowledge(q, asCust);
                Platform.runLater(() -> {
                    askBtn.setDisable(false);
                    if (sim == null) {
                        statusLbl.setText("Không thể kết nối máy chủ để mô phỏng.");
                        return;
                    }
                    long confPct = Math.round(sim.confidence() * 100);
                    statusLbl.setText("Độ tin cậy: " + confPct + "% • Tuyến xử lý: " + routingLabel(sim.routingDecision())
                            + " • Nguồn khớp: " + sim.matchedMemoryCount() + " mẫu Hỏi–Đáp, " + sim.matchedDocCount() + " tài liệu chuẩn.");
                    answerLbl.setText(sim.answer());
                    metaLbl.setText("Gợi ý: Nếu độ khớp < 65%, hãy thêm câu Hỏi–Đáp vào Kho Tri thức chuẩn.");
                    insertAnswerBtn.setVisible(true);
                    insertAnswerBtn.setManaged(true);
                    resultCard.setVisible(true);
                    resultCard.setManaged(true);
                });
            }, "pulsedesk-kb-sim").start();
        };
        askBtn.setOnAction(e -> runSimulation.run());
        testInput.setOnAction(e -> runSimulation.run());

        HBox askRow = new HBox(8, testInput, customerOnlyChk, askBtn);
        askRow.setAlignment(Pos.CENTER_LEFT);

        FlowPane quickChips = new FlowPane(8, 6);
        List<String> quickQuestions = List.of(
                "Sản phẩm này còn không?",
                "Sinh viên CNTT 20 triệu mua laptop nào?",
                "Trả góp 0% cần giấy tờ gì?",
                "Laptop bị sọc màn hình đổi 1-1 không?",
                "Nâng cấp RAM có mất bảo hành không?"
        );
        for (String qq : quickQuestions) {
            Button chip = new Button(qq);
            chip.getStyleClass().add("btn-ghost");
            chip.setOnAction(e -> {
                testInput.setText(qq);
                runSimulation.run();
            });
            quickChips.getChildren().add(chip);
        }

        playgroundCard.getChildren().addAll(pgTitle, askRow, quickChips, statusLbl, resultCard);
        testAndStatsBox.getChildren().add(playgroundCard);

        // 2. KPI + Lỗ hổng tri thức
        if (s == null) {
            testAndStatsBox.getChildren().add(mutedLabel("Chưa tải được dữ liệu thống kê."));
            return;
        }
        FlowPane grid = new FlowPane(10, 10,
                kpiCard("Tri thức đang dùng", String.valueOf(s.approvedMemories()), "Chờ duyệt: " + s.pendingReviewCount()),
                kpiCard("Tổng lượt hỏi AI", String.valueOf(s.totalQueries()), "Tự trả lời: " + s.autoAnsweredCount()),
                kpiCard("Tỷ lệ tự phục vụ", String.format("%.1f%%", s.deflectionRatePercent()), "Chuyển nhân viên: " + s.escalatedCount()),
                kpiCard("Độ hài lòng", String.format("%.1f%%", s.satisfactionRatePercent()), "Hữu ích: " + s.helpfulFeedbackCount())
        );
        testAndStatsBox.getChildren().add(grid);

        VBox gapsCard = new VBox(8);
        gapsCard.getStyleClass().add("card");
        gapsCard.setPadding(new Insets(12));
        Label gTitle = new Label("Lỗ hổng tri thức cần bổ sung (AI từng chưa trả lời được)");
        gTitle.getStyleClass().add("title-md");
        gapsCard.getChildren().add(gTitle);
        if (s.knowledgeGaps().isEmpty()) {
            gapsCard.getChildren().add(mutedLabel("Tuyệt vời — chưa ghi nhận câu hỏi nào bị thiếu tri thức."));
        } else {
            for (KnowledgeAnalyticsDto.GapStat g : s.knowledgeGaps()) {
                HBox gapRow = new HBox(8);
                gapRow.setAlignment(Pos.CENTER_LEFT);
                Label lbl = new Label("• " + g.question() + " (" + g.askCount() + " lượt hỏi)");
                lbl.setWrapText(true);
                HBox.setHgrow(lbl, Priority.ALWAYS);
                Button fillBtn = new Button("+ Bổ sung ngay");
                fillBtn.getStyleClass().add("btn-secondary");
                fillBtn.setOnAction(e -> openMemoryEditorDialog(null, "PUBLIC_CUSTOMER", selectedGroupId(), g.question()));
                gapRow.getChildren().addAll(lbl, fillBtn);
                gapsCard.getChildren().add(gapRow);
            }
        }
        testAndStatsBox.getChildren().add(gapsCard);
    }

    private static String routingLabel(String routingDecision) {
        if ("AUTO_ANSWERED".equalsIgnoreCase(routingDecision)) return "Tự trả lời chuẩn";
        if ("COPILOT_ASSIST".equalsIgnoreCase(routingDecision)) return "Gợi ý Copilot";
        return "Cần bổ sung tri thức";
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

    private void openMemoryEditorDialog(
            OrgMemoryDto existing,
            String defaultScope,
            String defaultGroupId,
            String prefillQuestion
    ) {
        boolean isEdit = existing != null;
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle(isEdit ? "Chỉnh sửa tri thức AI" : "Thêm mẫu Hỏi–Đáp chuẩn mới");

        TextField qField = new TextField(isEdit
                ? existing.canonicalQuestion()
                : (prefillQuestion != null ? prefillQuestion : ""));
        qField.setPromptText("VD: Sản phẩm này còn không? (tự ẩn danh SĐT/email/mã đơn)");
        VietnameseTelexIme.install(qField);

        TextArea aField = new TextArea(isEdit ? existing.verifiedAnswer() : "");
        aField.setPrefRowCount(4);
        aField.setWrapText(true);
        aField.setPromptText("Nhập câu trả lời chuẩn mà bạn muốn AI đề xuất cho khách...");
        VietnameseTelexIme.install(aField);

        TextField catField = new TextField(isEdit && !existing.category().isBlank() ? existing.category() : "Tư vấn Sản phẩm");
        VietnameseTelexIme.install(catField);

        ComboBox<ScopeOption> scopeBox = new ComboBox<>();
        scopeBox.getItems().addAll(SCOPE_OPTIONS);
        String targetScopeCode = isEdit ? existing.scope() : (defaultScope != null && !defaultScope.isBlank() ? defaultScope : "PUBLIC_CUSTOMER");
        ScopeOption initialScope = SCOPE_OPTIONS.stream()
                .filter(opt -> opt.code().equalsIgnoreCase(targetScopeCode))
                .findFirst()
                .orElse(SCOPE_OPTIONS.get(0));
        scopeBox.setValue(initialScope);
        if (isEdit && "GROUP".equalsIgnoreCase(existing.scope())) {
            scopeBox.setDisable(true);
        }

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
            boolean isGrp = !isEdit && scopeBox.getValue() != null && "GROUP".equals(scopeBox.getValue().code());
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
                    info.setText("Đã chuẩn hóa câu hỏi/trả lời và ẩn danh " + p.piiRedactedCount() + " trường nhạy cảm.");
                }
            });
        }, "pulsedesk-polish").start());

        Button saveBtn = new Button(isEdit ? "Cập nhật tri thức" : "Lưu vào Kho AI");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setOnAction(e -> {
            String chosenScope = scopeBox.getValue() != null ? scopeBox.getValue().code() : "PUBLIC_CUSTOMER";
            String grpId = "GROUP".equals(chosenScope) && targetGroupBox.getValue() != null
                    ? targetGroupBox.getValue().id() : "";
            if (!isEdit && "GROUP".equals(chosenScope) && grpId.isBlank()) {
                info.setText("Vui lòng chọn nhóm chat áp dụng.");
                return;
            }
            new Thread(() -> {
                PulseApiClient.ActionResponse res = isEdit
                        ? apiClient.updateOrgMemory(existing.id(), qField.getText(), aField.getText(), catField.getText(), chosenScope, session)
                        : apiClient.captureScopedMemory(qField.getText(), aField.getText(), catField.getText(), chosenScope, grpId, session);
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
                new Label("Câu hỏi khách thường hỏi") {{ getStyleClass().add("field-label"); }}, qField,
                new Label("Câu trả lời chuẩn của bạn / CSKH") {{ getStyleClass().add("field-label"); }}, aField,
                new HBox(8, new Label("Danh mục:"), catField, new Label("Phạm vi:"), scopeBox),
                groupRow,
                new HBox(8, polishBtn, saveBtn),
                info
        );
        box.getStyleClass().add("dialog-card");
        box.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(box) {{ setPadding(new Insets(12)); }});
        Scene sc = new Scene(root, 640, 490);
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
        titleF.setPromptText("VD: Bảng giá & Cấu hình Laptop 2026");
        VietnameseTelexIme.install(titleF);
        TextField catF = new TextField("Tư vấn Sản phẩm");
        VietnameseTelexIme.install(catF);
        TextArea bodyF = new TextArea();
        bodyF.setPrefRowCount(5);
        bodyF.setWrapText(true);
        bodyF.setPromptText("Dán nội dung chính sách, thông số kỹ thuật hoặc hướng dẫn chuẩn...");
        VietnameseTelexIme.install(bodyF);
        CheckBox internalChk = new CheckBox("Chỉ dành cho nội bộ nhân viên (ẩn với khách ngoài)");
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
                new Label("Nội dung chi tiết") {{ getStyleClass().add("field-label"); }}, bodyF,
                internalChk, save
        );
        box.getStyleClass().add("dialog-card");
        box.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(box) {{ setPadding(new Insets(12)); }});
        Scene sc = new Scene(root, 560, 440);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setScene(sc);
        d.show();
    }

    private static boolean matchesMemorySearch(OrgMemoryDto m, String normKw) {
        if (normKw.isEmpty()) return true;
        String combined = normalizeText(m.canonicalQuestion() + " " + m.verifiedAnswer() + " " + m.category() + " " + String.join(" ", m.tags()));
        return combined.contains(normKw);
    }

    private static boolean matchesDocSearch(OfficialDocDto d, String normKw) {
        if (normKw.isEmpty()) return true;
        String combined = normalizeText(d.title() + " " + d.content() + " " + d.category() + " " + String.join(" ", d.tags()));
        return combined.contains(normKw);
    }

    private static String normalizeText(String s) {
        if (s == null || s.isBlank()) return "";
        String decomposed = Normalizer.normalize(s, Normalizer.Form.NFD);
        return COMBINING_MARKS.matcher(decomposed).replaceAll("")
                .replace('\u0111', 'd').replace('\u0110', 'd')
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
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
