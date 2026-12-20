package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.KnowledgeAnalyticsDto;
import com.pulsedesk.client.model.OfficialDocDto;
import com.pulsedesk.client.model.OrgMemoryDto;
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
 * Trung tâm Tri thức AI dành cho Nhân viên & Quản trị viên:
 * 4 tab (Đang hoạt động, Chờ duyệt, Tài liệu chuẩn + Chèn vào Chat, Hiệu quả & Lỗ hổng) + nút "+ Dạy AI mới".
 */
public class KnowledgeHubView extends BorderPane {

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final Consumer<String> onInsertToChat;

    private final VBox approvedBox = new VBox(8);
    private final VBox pendingBox = new VBox(8);
    private final VBox docsBox = new VBox(8);
    private final VBox analyticsBox = new VBox(10);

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
        Label sub = new Label("Tự động ẩn danh thông tin cá nhân (<SĐT>, <EMAIL>, <MÃ_ĐƠN>) trước khi lưu và tái sử dụng.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        Button refreshBtn = new Button("Làm mới");
        refreshBtn.getStyleClass().add("btn-ghost");
        UiKit.installTooltip(refreshBtn, "Tải lại danh sách tri thức và thống kê");
        refreshBtn.setOnAction(e -> reloadAll());

        Button teachBtn = new Button("+ Dạy AI mới");
        teachBtn.getStyleClass().add("btn-primary");
        UiKit.installTooltip(teachBtn, "Thêm cặp hỏi đáp chuẩn vào Trí nhớ AI chung");
        teachBtn.setOnAction(e -> openTeachDialog());
        header.getChildren().addAll(titles, sp, refreshBtn, teachBtn);
        setTop(header);

        TabPane tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getTabs().addAll(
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

    private Tab wrapTab(String title, VBox content) {
        content.setPadding(new Insets(14));
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return new Tab(title, sp);
    }

    public void reloadAll() {
        new Thread(() -> {
            List<OrgMemoryDto> approved = apiClient.fetchOrgMemories("APPROVED", session.role());
            List<OrgMemoryDto> pending = apiClient.fetchOrgMemories("PENDING_REVIEW", session.role());
            List<OfficialDocDto> docs = apiClient.fetchOfficialDocs();
            KnowledgeAnalyticsDto stats = apiClient.fetchAnalytics();
            Platform.runLater(() -> {
                renderMemories(approvedBox, approved, false);
                renderMemories(pendingBox, pending, true);
                renderDocs(docs);
                renderAnalytics(stats);
            });
        }, "pulsedesk-kb-load").start();
    }

    private void renderMemories(VBox container, List<OrgMemoryDto> items, boolean isPending) {
        container.getChildren().clear();
        if (items.isEmpty()) {
            Label empty = new Label(isPending ? "Không có mục tri thức nào đang chờ duyệt." : "Chưa có tri thức nào đang hoạt động.");
            empty.getStyleClass().add("muted");
            container.getChildren().add(empty);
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
            Label cat = new Label(m.category());
            cat.getStyleClass().add("chip-blue");
            Label pii = new Label(m.piiRedacted() ? "Đã ẩn danh" : "Cần kiểm tra");
            pii.getStyleClass().add(m.piiRedacted() ? "chip-green" : "chip-amber");
            top.getChildren().addAll(q, cat, pii);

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
            }
            card.getChildren().addAll(top, ans, meta, actions);
            container.getChildren().add(card);
        }
    }

    private void renderDocs(List<OfficialDocDto> docs) {
        docsBox.getChildren().clear();
        Button importBtn = new Button("+ Nạp tài liệu chuẩn mới");
        importBtn.getStyleClass().add("btn-primary");
        importBtn.setOnAction(e -> openImportDocDialog());
        docsBox.getChildren().add(importBtn);
        if (docs.isEmpty()) {
            Label empty = new Label("Chưa có tài liệu quy chuẩn nào.");
            empty.getStyleClass().add("muted");
            docsBox.getChildren().add(empty);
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
            analyticsBox.getChildren().add(new Label("Chưa tải được dữ liệu thống kê.") {{ getStyleClass().add("muted"); }});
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
            gapsCard.getChildren().add(new Label("Chưa ghi nhận câu hỏi nào bị thiếu tri thức.") {{ getStyleClass().add("muted"); }});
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

    private void openTeachDialog() {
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
        scopeBox.getItems().addAll("PUBLIC_CUSTOMER", "INTERNAL_ONLY");
        scopeBox.setValue("PUBLIC_CUSTOMER");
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
                    scopeBox.setValue(p.suggestedScope());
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
        saveBtn.setOnAction(e -> new Thread(() -> {
            var res = apiClient.captureOrgMemory(qField.getText(), aField.getText(), catField.getText(), scopeBox.getValue(), session);
            Platform.runLater(() -> {
                info.setText(res.message());
                if (res.success()) {
                    reloadAll();
                    d.close();
                }
            });
        }, "pulsedesk-capture").start());

        VBox box = new VBox(9,
                new Label("Câu hỏi thường gặp") {{ getStyleClass().add("field-label"); }}, qField,
                new Label("Câu trả lời chuẩn") {{ getStyleClass().add("field-label"); }}, aField,
                new HBox(8, new Label("Danh mục:"), catField, new Label("Phạm vi:"), scopeBox),
                new HBox(8, polishBtn, simBtn, saveBtn),
                info
        );
        box.getStyleClass().add("dialog-card");
        box.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(box) {{ setPadding(new Insets(12)); }});
        Scene sc = new Scene(root, 580, 440);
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
}
