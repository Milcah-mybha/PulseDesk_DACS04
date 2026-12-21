package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.OrgMemoryDto;
import com.pulsedesk.client.model.UserHabitProfileDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.DoubleBinding;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Màn hình Trợ lý AI cá nhân dùng để trò chuyện trực tiếp, dạy mới,
 * chỉnh lý câu trả lời, xóa trí nhớ và kiểm tra lại AI riêng của người dùng.
 */
public class AiAssistantView extends BorderPane {

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final List<String[]> history = new ArrayList<>();

    private final VBox feed = new VBox(12);
    private final ScrollPane scroll = new ScrollPane(feed);
    private final DoubleBinding userBubbleMaxW = Bindings.createDoubleBinding(
            () -> ResponsiveLayout.bubbleMaxWidthFor(scroll.getWidth(), 0.72, 190.0, 640.0),
            scroll.widthProperty()
    );
    private final DoubleBinding botBubbleMaxW = Bindings.createDoubleBinding(
            () -> ResponsiveLayout.bubbleMaxWidthFor(scroll.getWidth(), 0.82, 210.0, 760.0),
            scroll.widthProperty()
    );
    private final TextField input = new TextField();
    private final Button askBtn = new Button("Gửi");

    private final VBox headerContainer = new VBox(8);
    private final HBox headerTitleGroup = new HBox(10);
    private final FlowPane headerActionsFlow = new FlowPane(6, 6);
    private Boolean headerCompactState = null;

    private final Button memoryToggleBtn = new Button("Trí nhớ đã dạy (0)");
    private final Button quickTeachBtn = new Button("+ Dạy nhanh");
    private final Button reloadBtn = new Button("Làm mới");

    private boolean drawerOpen = false;
    private final VBox drawerPane = new VBox(12);
    private final Label salutationValLbl = new Label("Tự nhiên (mặc định)");
    private final CheckBox autoLearnCb = new CheckBox("Tự động học thói quen khi chat");
    private final FlowPane salutationBtnsRow = new FlowPane(6, 6);
    private final VBox memoryListBox = new VBox(8);

    private boolean updatingAutoLearnUi = false;
    private UserHabitProfileDto cachedProfile;
    private List<OrgMemoryDto> cachedMemories = List.of();

    public AiAssistantView(Stage ownerStage, UserSession session, PulseApiClient apiClient) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        setStyle("-fx-background-color: transparent;");
        setMinSize(0, 0);

        setTop(buildHeader());
        setCenter(buildChatCenter());
        setBottom(buildComposerBar());
        buildDrawerPane();
        widthProperty().addListener((obs, oldV, newV) -> applyResponsiveLayout(newV.doubleValue()));
        Platform.runLater(() -> applyResponsiveLayout(getWidth()));

        addBotBubble(
                "Xin chào " + session.bestDisplayName() + "! Tôi là Trợ lý AI riêng của bạn.\n"
                        + "Bạn có thể nhắn tự nhiên để dạy tôi kiến thức mới, sửa lại cách trả lời, cài xưng hô hoặc hỏi thử để kiểm tra trí nhớ tôi vừa học.",
                "CHAT",
                List.of()
        );
        reloadTrainerState();
    }

    public void onShown() {
        reloadTrainerState();
    }

    private VBox buildHeader() {
        headerContainer.getStyleClass().add("glass-header");
        headerContainer.setPadding(new Insets(12, 16, 12, 16));

        headerTitleGroup.setAlignment(Pos.CENTER_LEFT);
        headerTitleGroup.setMinWidth(0);

        VBox titles = new VBox(2);
        titles.setMinWidth(0);
        HBox.setHgrow(titles, Priority.ALWAYS);
        Label title = new Label("Trợ lý AI của tôi");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Trò chuyện trực tiếp để dạy, chỉnh lý câu trả lời và kiểm tra trí nhớ riêng của AI.");
        sub.getStyleClass().add("muted");
        sub.setWrapText(true);
        titles.getChildren().addAll(title, sub);
        headerTitleGroup.getChildren().setAll(UiKit.createAvatar("AI", 38, true, true), titles);

        memoryToggleBtn.getStyleClass().add("btn-secondary");
        memoryToggleBtn.setOnAction(e -> toggleDrawer());

        quickTeachBtn.getStyleClass().add("btn-primary");
        quickTeachBtn.setOnAction(e -> openMemoryModal(null));

        reloadBtn.getStyleClass().add("btn-ghost");
        reloadBtn.setOnAction(e -> reloadTrainerState());

        headerActionsFlow.setAlignment(Pos.CENTER_LEFT);
        headerActionsFlow.getChildren().setAll(memoryToggleBtn, quickTeachBtn, reloadBtn);

        syncHeaderLayout(false);
        return headerContainer;
    }

    private void syncHeaderLayout(boolean narrow) {
        if (headerCompactState != null && headerCompactState == narrow) {
            return;
        }
        headerCompactState = narrow;
        headerContainer.setPadding(narrow ? new Insets(10, 12, 10, 12) : new Insets(12, 16, 12, 16));
        headerContainer.getChildren().clear();
        if (narrow) {
            headerActionsFlow.setAlignment(Pos.CENTER_LEFT);
            headerContainer.getChildren().addAll(headerTitleGroup, headerActionsFlow);
        } else {
            HBox row = new HBox(12);
            row.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(headerTitleGroup, Priority.ALWAYS);
            headerActionsFlow.setAlignment(Pos.CENTER_RIGHT);
            headerActionsFlow.setMinWidth(Region.USE_PREF_SIZE);
            row.getChildren().addAll(headerTitleGroup, headerActionsFlow);
            headerContainer.getChildren().add(row);
        }
    }

    private ScrollPane buildChatCenter() {
        feed.setPadding(new Insets(18));
        feed.setFillWidth(true);
        feed.setMinWidth(0);
        scroll.setMinSize(0, 0);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        UiKit.attachAutoScrollToBottom(scroll, feed);
        return scroll;
    }

    private VBox buildComposerBar() {
        Button chipIdentity = autoSendChip("Tôi là ai?");
        Button chipList = autoSendChip("Bạn đang nhớ gì?");
        Button chipStyle = autoSendChip("Xưng hô là Dạ / Anh-Chị");

        Button chipRule = new Button("Khi hỏi ... thì trả lời ...");
        chipRule.getStyleClass().add("btn-ghost");
        chipRule.setStyle("-fx-font-size: 0.885em; -fx-padding: 5 10;");
        chipRule.setOnAction(e -> {
            String tpl = "Khi hỏi  thì trả lời ";
            input.setText(tpl);
            input.requestFocus();
            input.positionCaret("Khi hỏi ".length());
        });

        FlowPane quickRow = new FlowPane(8, 6, chipIdentity, chipList, chipStyle, chipRule);
        quickRow.setPadding(new Insets(0, 18, 8, 18));

        input.setPromptText("Dạy AI (VD: Ghi nhớ: ...), sửa mục, đổi xưng hô hoặc hỏi kiểm tra...");
        input.getStyleClass().add("zalo-composer-input");
        input.setMinWidth(60);
        VietnameseTelexIme.install(input);
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setOnAction(e -> submitMessage());

        askBtn.setGraphic(UiKit.iconBox(UiKit.ICON_SEND, 14, "#FFFFFF"));
        askBtn.setContentDisplay(ContentDisplay.RIGHT);
        askBtn.setGraphicTextGap(6);
        askBtn.getStyleClass().add("btn-send-zalo");
        askBtn.setMinWidth(Region.USE_PREF_SIZE);
        UiKit.installTooltip(askBtn, "Gửi tới Trợ lý AI (Enter)");
        askBtn.setOnAction(e -> submitMessage());

        HBox composer = new HBox(8, input, askBtn);
        composer.setPadding(new Insets(8, 18, 12, 18));

        VBox bottom = new VBox(6, quickRow, composer);
        bottom.getStyleClass().add("glass-composer");
        bottom.setPadding(new Insets(8, 0, 2, 0));
        return bottom;
    }

    private void buildDrawerPane() {
        drawerPane.setPrefWidth(332);
        drawerPane.setMinWidth(290);
        drawerPane.setMaxWidth(360);
        drawerPane.setPadding(new Insets(12));
        drawerPane.setStyle("-fx-border-color: rgba(148,163,184,0.22); -fx-border-width: 0 0 0 1;");

        // Card 1: Văn phong & Tự học
        VBox styleCard = new VBox(8);
        styleCard.getStyleClass().add("card");
        styleCard.setPadding(new Insets(12));
        HBox sTitleRow = new HBox(8);
        sTitleRow.setAlignment(Pos.CENTER_LEFT);
        Label sTitle = new Label("Văn phong & Tự học");
        sTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 0.96em;");
        sTitle.getStyleClass().add("lg-text-primary");
        Region sSp = new Region();
        HBox.setHgrow(sSp, Priority.ALWAYS);
        Button closeDrawerBtn = new Button("Đóng");
        closeDrawerBtn.getStyleClass().add("btn-ghost");
        closeDrawerBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 3 8;");
        closeDrawerBtn.setOnAction(e -> toggleDrawer());
        sTitleRow.getChildren().addAll(sTitle, sSp, closeDrawerBtn);

        salutationValLbl.setWrapText(true);
        salutationValLbl.getStyleClass().add("chip-blue");

        Button bPolite = styleQuickBtn("Dạ / Anh-Chị", "Dạ / Anh-Chị");
        Button bFriendly = styleQuickBtn("Mình / Bạn", "Mình / Bạn");
        Button bFormal = styleQuickBtn("Tôi / Bạn", "Tôi / Bạn");
        Button bDefault = styleQuickBtn("Mặc định", "");
        salutationBtnsRow.getChildren().setAll(bPolite, bFriendly, bFormal, bDefault);

        autoLearnCb.setWrapText(true);
        autoLearnCb.setOnAction(e -> {
            if (updatingAutoLearnUi) return;
            boolean nextVal = autoLearnCb.isSelected();
            new Thread(() -> {
                UserHabitProfileDto updated = apiClient.toggleMyHabits(nextVal);
                Platform.runLater(() -> {
                    if (updated != null) {
                        applyProfileToUi(updated);
                    }
                });
            }, "pulsedesk-ai-toggle-learn").start();
        });

        styleCard.getChildren().addAll(sTitleRow, salutationValLbl, salutationBtnsRow, autoLearnCb);

        // Card 2: Trí nhớ đã dạy
        HBox memHdr = new HBox(8);
        memHdr.setAlignment(Pos.CENTER_LEFT);
        Label mTitle = new Label("Trí nhớ riêng đã dạy");
        mTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 0.96em;");
        mTitle.getStyleClass().add("lg-text-primary");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button addMemBtn = new Button("+ Thêm");
        addMemBtn.getStyleClass().add("btn-ghost");
        addMemBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 3 8;");
        addMemBtn.setOnAction(e -> openMemoryModal(null));
        memHdr.getChildren().addAll(mTitle, sp, addMemBtn);

        ScrollPane memScroll = new ScrollPane(memoryListBox);
        memScroll.setFitToWidth(true);
        memScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(memScroll, Priority.ALWAYS);

        drawerPane.getChildren().setAll(styleCard, memHdr, memScroll);
    }

    private Button styleQuickBtn(String label, String salutationVal) {
        Button b = new Button(label);
        b.getStyleClass().add("btn-ghost");
        b.setStyle("-fx-font-size: 0.808em; -fx-padding: 4 8;");
        b.setOnAction(e -> new Thread(() -> {
            UserHabitProfileDto updated = apiClient.updateMySalutation(salutationVal);
            Platform.runLater(() -> {
                if (updated != null) {
                    applyProfileToUi(updated);
                }
            });
        }, "pulsedesk-ai-salutation").start());
        return b;
    }

    private void toggleDrawer() {
        drawerOpen = !drawerOpen;
        applyDrawerLayout(getWidth());
        if (drawerOpen) {
            reloadTrainerState();
        }
    }

    private void applyResponsiveLayout(double width) {
        if (width <= 0) return;
        syncHeaderLayout(width < 760.0);
        feed.setPadding(width < 520.0 ? new Insets(10, 10, 12, 10) : new Insets(18));
        applyDrawerLayout(width);
    }

    private void applyDrawerLayout(double width) {
        if (!drawerOpen) {
            setRight(null);
            if (getCenter() != scroll) {
                setCenter(scroll);
            }
            return;
        }
        if (ResponsiveLayout.shouldOverlayDrawer(width, 720.0)) {
            setRight(null);
            drawerPane.setMinWidth(0);
            drawerPane.setPrefWidth(Region.USE_COMPUTED_SIZE);
            drawerPane.setMaxWidth(Double.MAX_VALUE);
            if (getCenter() != drawerPane) {
                setCenter(drawerPane);
            }
        } else {
            if (getCenter() != scroll) {
                setCenter(scroll);
            }
            double dw = ResponsiveLayout.drawerWidthFor(width);
            drawerPane.setMinWidth(250);
            drawerPane.setPrefWidth(dw);
            drawerPane.setMaxWidth(380);
            if (getRight() != drawerPane) {
                setRight(drawerPane);
            }
        }
    }

    private Button autoSendChip(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-ghost");
        b.setStyle("-fx-font-size: 0.885em; -fx-padding: 5 10;");
        b.setOnAction(e -> {
            input.setText(text);
            submitMessage();
        });
        return b;
    }

    private void submitMessage() {
        String text = input.getText().trim();
        if (text.isEmpty()) return;
        input.clear();
        addUserBubble(text);
        history.add(new String[]{"user", text});
        askBtn.setDisable(true);

        Label thinking = new Label("Trợ lý AI đang xử lý...");
        thinking.getStyleClass().add("muted");
        feed.getChildren().add(thinking);
        UiKit.scrollToBottom(scroll);

        new Thread(() -> {
            PulseApiClient.PersonalAiReplyDto res = apiClient.chatPersonalAssistant(text, new ArrayList<>(history));
            Platform.runLater(() -> {
                feed.getChildren().remove(thinking);
                askBtn.setDisable(false);
                addBotBubble(res.reply(), res.actionType(), res.sources());
                if (res.success() && res.reply() != null && !res.reply().isBlank()) {
                    history.add(new String[]{"model", res.reply()});
                }
                if (res.memoryChanged() || res.habitChanged()) {
                    reloadTrainerState();
                }
            });
        }, "pulsedesk-personal-ai").start();
    }

    private void addUserBubble(String text) {
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        VBox box = new VBox(lbl);
        box.getStyleClass().add("bubble-self");
        box.maxWidthProperty().bind(userBubbleMaxW);
        HBox row = new HBox(box);
        row.setAlignment(Pos.CENTER_RIGHT);
        feed.getChildren().add(row);
        UiKit.animateViewEnter(row);
        UiKit.scrollToBottom(scroll);
    }

    private void addBotBubble(String replyText, String actionType, List<String> sources) {
        VBox card = new VBox(8);
        card.getStyleClass().add("bubble-ai");
        card.setPadding(new Insets(12, 14, 12, 14));
        card.maxWidthProperty().bind(botBubbleMaxW);

        String badgeText = switch (actionType == null ? "" : actionType.toUpperCase(Locale.ROOT)) {
            case "LEARNED" -> "Đã ghi nhớ";
            case "UPDATED" -> "Đã cập nhật";
            case "FORGOTTEN" -> "Đã quên mục này";
            case "STYLE_UPDATED" -> "Đã đổi xưng hô";
            case "LEARNING_TOGGLED" -> "Đã đổi tự học";
            case "TEST_ANSWER" -> "Trả lời từ trí nhớ đã dạy";
            default -> "";
        };

        if (!badgeText.isEmpty()) {
            Label badge = new Label(badgeText);
            String chipClass = switch (actionType.toUpperCase(Locale.ROOT)) {
                case "FORGOTTEN" -> "chip-amber";
                case "STYLE_UPDATED", "LEARNING_TOGGLED" -> "chip-blue";
                default -> "chip-green";
            };
            badge.getStyleClass().add(chipClass);
            card.getChildren().add(badge);
        }

        Label body = new Label(replyText == null || replyText.isBlank() ? "Chưa có phản hồi." : replyText);
        body.setWrapText(true);
        body.setMinHeight(Region.USE_PREF_SIZE);
        body.getStyleClass().add("lg-text-primary");
        card.getChildren().add(body);

        if (sources != null && !sources.isEmpty()) {
            VBox srcBox = new VBox(3);
            srcBox.setPadding(new Insets(6, 10, 6, 10));
            srcBox.getStyleClass().add("lg-subcard");
            Label sHdr = new Label("Từ trí nhớ riêng:");
            sHdr.setStyle("-fx-font-weight: bold; -fx-font-size: 0.846em;");
            sHdr.getStyleClass().add("lg-text-secondary");
            srcBox.getChildren().add(sHdr);
            for (String src : sources) {
                Label sLbl = new Label("• " + src);
                sLbl.setWrapText(true);
                sLbl.getStyleClass().add("caption");
                srcBox.getChildren().add(sLbl);
            }
            card.getChildren().add(srcBox);
        }

        HBox row = new HBox(card);
        row.setAlignment(Pos.CENTER_LEFT);
        feed.getChildren().add(row);
        UiKit.animateViewEnter(row);
        UiKit.scrollToBottom(scroll);
    }

    private void reloadTrainerState() {
        new Thread(() -> {
            List<OrgMemoryDto> mems = apiClient.fetchMyPersonalMemories(session);
            UserHabitProfileDto profile = apiClient.fetchMyHabits();
            Platform.runLater(() -> {
                cachedMemories = mems != null ? mems : List.of();
                memoryToggleBtn.setText("Trí nhớ đã dạy (" + cachedMemories.size() + ")");
                renderMemoriesDrawerList();
                if (profile != null) {
                    applyProfileToUi(profile);
                }
            });
        }, "pulsedesk-trainer-reload").start();
    }

    private void applyProfileToUi(UserHabitProfileDto profile) {
        this.cachedProfile = profile;
        String sal = profile.preferredSalutation() == null || profile.preferredSalutation().isBlank()
                ? "Tự nhiên (mặc định)"
                : profile.preferredSalutation();
        salutationValLbl.setText("Xưng hô: " + sal);
        updatingAutoLearnUi = true;
        try {
            autoLearnCb.setSelected(profile.learningEnabled());
        } finally {
            updatingAutoLearnUi = false;
        }
    }

    private void renderMemoriesDrawerList() {
        memoryListBox.getChildren().clear();
        if (cachedMemories.isEmpty()) {
            Label empty = new Label("Chưa có trí nhớ riêng nào.\nNhắn \"Ghi nhớ: ...\" hoặc bấm \"+ Dạy nhanh\" để dạy AI.");
            empty.setWrapText(true);
            empty.getStyleClass().add("muted");
            memoryListBox.getChildren().add(empty);
            return;
        }
        int idx = 1;
        for (OrgMemoryDto m : cachedMemories) {
            VBox card = new VBox(5);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(10));

            HBox top = new HBox(6);
            top.setAlignment(Pos.CENTER_LEFT);
            Label numBadge = new Label("#" + idx++);
            numBadge.getStyleClass().add("chip-blue");
            Label verBadge = new Label("v" + Math.max(1, m.version()));
            verBadge.getStyleClass().add("chip-gray");
            Label catLbl = new Label(m.category() != null && !m.category().isBlank() ? m.category() : "Trí nhớ riêng");
            catLbl.getStyleClass().add("caption");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            top.getChildren().addAll(numBadge, verBadge, catLbl, sp);

            Label qLbl = new Label(m.canonicalQuestion());
            qLbl.setWrapText(true);
            qLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.90em;");
            qLbl.getStyleClass().add("lg-text-primary");

            Label aLbl = new Label(m.verifiedAnswer());
            aLbl.setWrapText(true);
            aLbl.getStyleClass().add("lg-text-secondary");

            HBox actions = new HBox(6);
            actions.setAlignment(Pos.CENTER_RIGHT);
            Button editBtn = new Button("Sửa");
            editBtn.getStyleClass().add("btn-ghost");
            editBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 3 8;");
            editBtn.setOnAction(e -> openMemoryModal(m));

            Button delBtn = new Button("Xóa");
            delBtn.getStyleClass().add("btn-danger-soft");
            delBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 3 8;");
            delBtn.setOnAction(e -> deleteMemoryItem(m, delBtn));
            actions.getChildren().addAll(editBtn, delBtn);

            card.getChildren().addAll(top, qLbl, aLbl, actions);
            memoryListBox.getChildren().add(card);
        }
    }

    private void deleteMemoryItem(OrgMemoryDto m, Button btn) {
        btn.setDisable(true);
        new Thread(() -> {
            var res = apiClient.deleteOrgMemory(m.id(), session);
            Platform.runLater(() -> {
                btn.setDisable(false);
                if (res.success()) {
                    reloadTrainerState();
                }
            });
        }, "pulsedesk-trainer-del").start();
    }

    private void openMemoryModal(OrgMemoryDto existing) {
        boolean isEdit = existing != null;
        Stage dialog = new Stage();
        dialog.initOwner(ownerStage);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle(isEdit ? "Chỉnh lý trí nhớ AI" : "Dạy nhanh cho Trợ lý AI");

        VBox root = new VBox(10);
        root.setPadding(new Insets(16));
        root.setPrefWidth(460);

        Label qHdr = new Label("Khi hỏi về / Chủ đề:");
        qHdr.setStyle("-fx-font-weight: bold;");
        TextField qField = new TextField(isEdit ? existing.canonicalQuestion() : "");
        qField.setPromptText("VD: Giờ mở cửa cuối tuần? hoặc Vai trò bản thân");
        VietnameseTelexIme.install(qField);

        Label aHdr = new Label("Câu trả lời hoặc thông tin cần nhớ:");
        aHdr.setStyle("-fx-font-weight: bold;");
        TextArea aArea = new TextArea(isEdit ? existing.verifiedAnswer() : "");
        aArea.setPromptText("VD: Mở từ 8h30 đến 22h cả Thứ 7 và Chủ nhật.");
        aArea.setWrapText(true);
        aArea.setPrefRowCount(4);
        VietnameseTelexIme.install(aArea);

        Label cHdr = new Label("Nhóm nội dung:");
        cHdr.setStyle("-fx-font-weight: bold;");
        ComboBox<String> catBox = new ComboBox<>();
        catBox.setEditable(true);
        catBox.getItems().addAll("Hồ sơ cá nhân", "Kiến thức đã dạy", "Quy tắc trả lời");
        catBox.setValue(isEdit && existing.category() != null && !existing.category().isBlank()
                ? existing.category()
                : "Kiến thức đã dạy");
        catBox.setMaxWidth(Double.MAX_VALUE);

        Label statusLbl = new Label("");
        statusLbl.getStyleClass().add("caption");

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> dialog.close());

        Button saveBtn = new Button(isEdit ? "Lưu chỉnh sửa" : "Lưu vào trí nhớ AI");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setOnAction(e -> {
            String q = qField.getText().trim();
            String a = aArea.getText().trim();
            String cat = catBox.getEditor().getText().trim();
            if (cat.isEmpty() && catBox.getValue() != null) cat = catBox.getValue().trim();
            if (q.isEmpty() || a.isEmpty()) {
                statusLbl.setText("Vui lòng nhập đầy đủ cả chủ đề và nội dung.");
                return;
            }
            saveBtn.setDisable(true);
            String finalCat = cat.isEmpty() ? "Kiến thức đã dạy" : cat;
            new Thread(() -> {
                PulseApiClient.ActionResponse res = isEdit
                        ? apiClient.updateOrgMemory(existing.id(), q, a, finalCat, "PERSONAL", session)
                        : apiClient.captureScopedMemory(q, a, finalCat, "PERSONAL", "", session);
                Platform.runLater(() -> {
                    saveBtn.setDisable(false);
                    if (res.success()) {
                        dialog.close();
                        addBotBubble(
                                (isEdit ? "Đã chỉnh lý lại trí nhớ:\n• " : "Đã học thêm mục mới:\n• ")
                                        + q + "\n→ " + a,
                                isEdit ? "UPDATED" : "LEARNED",
                                List.of()
                        );
                        reloadTrainerState();
                    } else {
                        statusLbl.setText(res.message());
                    }
                });
            }, "pulsedesk-trainer-save").start();
        });

        HBox footer = new HBox(8, statusLbl, new Region(), cancelBtn, saveBtn);
        HBox.setHgrow(footer.getChildren().get(1), Priority.ALWAYS);
        footer.setAlignment(Pos.CENTER_LEFT);

        root.getChildren().addAll(qHdr, qField, aHdr, aArea, cHdr, catBox, footer);
        Rectangle2D vb = Screen.getPrimary().getVisualBounds();
        double[] sz = ResponsiveLayout.clampModalSize(480, 360, vb.getWidth(), vb.getHeight());
        Scene scene = new Scene(root, sz[0], sz[1]);
        if (ownerStage != null && ownerStage.getScene() != null) {
            scene.getStylesheets().addAll(ownerStage.getScene().getStylesheets());
        }
        GlassThemeManager.registerScene(scene);
        dialog.setResizable(true);
        dialog.setScene(scene);
        dialog.showAndWait();
    }
}
