package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.AiAnswerDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Màn hình Trợ lý AI 24/7: hỏi đáp trực tiếp kèm trích dẫn nguồn, độ tin cậy,
 * nút đánh giá Hữu ích / Chưa hữu ích và nút chuyển tiếp ngữ cảnh sang CSKH.
 */
public class AiAssistantView extends BorderPane {

    private final UserSession session;
    private final PulseApiClient apiClient;
    private final Consumer<String> onHandoffToSupport;
    private Consumer<AiAnswerDto.Citation> onOpenSourceCitation;
    private final List<String[]> history = new ArrayList<>();

    private final VBox feed = new VBox(12);
    private final ScrollPane scroll = new ScrollPane(feed);
    private final TextField input = new TextField();
    private final Button askBtn = new Button("Gửi câu hỏi");

    public AiAssistantView(UserSession session, PulseApiClient apiClient) {
        this(session, apiClient, null);
    }

    public AiAssistantView(UserSession session, PulseApiClient apiClient, Consumer<String> onHandoffToSupport) {
        this.session = session;
        this.apiClient = apiClient;
        this.onHandoffToSupport = onHandoffToSupport;
        setStyle("-fx-background-color: transparent;");

        HBox header = new HBox(12);
        header.getStyleClass().add("glass-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(12, 18, 12, 18));
        VBox titles = new VBox(2);
        Label title = new Label("Trợ lý AI 24/7");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Giải đáp chính sách bảo hành, thanh toán, hóa đơn và quy trình nội bộ kèm trích dẫn rõ ràng.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);
        header.getChildren().addAll(UiKit.createAvatar("AI", 38, true, true), titles);
        setTop(header);

        feed.setPadding(new Insets(18));
        feed.setFillWidth(true);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        setCenter(scroll);

        addBotBubble(new AiAnswerDto(true,
                "Xin chào " + session.bestDisplayName() + "! Tôi có thể hỗ trợ tra cứu chính sách, quy trình bảo hành, giao nhận hoặc hóa đơn điện tử. Bạn cần hỏi gì hôm nay?",
                List.of(), 0.0, "", "", false, false, 0), "");

        FlowPane quickRow = new FlowPane(8, 6,
                quickChip("Chính sách bảo hành 1 đổi 1?"),
                quickChip("Quy trình hoàn tiền khi trừ tiền 2 lần?"),
                quickChip("Cách yêu cầu xuất hóa đơn VAT bản mềm?")
        );
        quickRow.setPadding(new Insets(0, 18, 8, 18));

        input.setPromptText("Nhập câu hỏi cho Trợ lý AI...");
        input.getStyleClass().add("zalo-composer-input");
        VietnameseTelexIme.install(input);
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setOnAction(e -> submitQuestion());
        askBtn.setGraphic(UiKit.iconBox(UiKit.ICON_SEND, 14, "#FFFFFF"));
        askBtn.setContentDisplay(ContentDisplay.RIGHT);
        askBtn.setGraphicTextGap(6);
        askBtn.getStyleClass().add("btn-send-zalo");
        UiKit.installTooltip(askBtn, "Gửi câu hỏi cho Trợ lý AI (Enter)");
        askBtn.setOnAction(e -> submitQuestion());

        HBox composer = new HBox(8, input, askBtn);
        composer.setPadding(new Insets(8, 18, 12, 18));

        VBox bottom = new VBox(6, quickRow, composer);
        bottom.getStyleClass().add("glass-composer");
        bottom.setPadding(new Insets(8, 0, 2, 0));
        setBottom(bottom);
    }

    public void setOnOpenSourceCitation(Consumer<AiAnswerDto.Citation> onOpenSourceCitation) {
        this.onOpenSourceCitation = onOpenSourceCitation;
    }

    private Button quickChip(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-ghost");
        b.setStyle("-fx-font-size: 0.885em; -fx-padding: 5 10;");
        b.setOnAction(e -> {
            input.setText(text);
            submitQuestion();
        });
        return b;
    }

    private void submitQuestion() {
        String q = input.getText().trim();
        if (q.isEmpty()) return;
        input.clear();
        addUserBubble(q);
        history.add(new String[]{"user", q});
        askBtn.setDisable(true);

        Label thinking = new Label("Đang tìm tài liệu phù hợp và tổng hợp câu trả lời...");
        thinking.getStyleClass().add("muted");
        feed.getChildren().add(thinking);
        Platform.runLater(() -> scroll.setVvalue(1.0));

        new Thread(() -> {
            AiAnswerDto ans = apiClient.queryAi(q, session, new ArrayList<>(history));
            Platform.runLater(() -> {
                feed.getChildren().remove(thinking);
                askBtn.setDisable(false);
                addBotBubble(ans, q);
                if (ans.success() && ans.answer() != null && !ans.answer().isBlank()) {
                    history.add(new String[]{"model", ans.answer()});
                }
            });
        }, "pulsedesk-ai-query").start();
    }

    private void addUserBubble(String text) {
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        VBox box = new VBox(lbl);
        box.getStyleClass().add("bubble-self");
        box.setMaxWidth(540);
        HBox row = new HBox(box);
        row.setAlignment(Pos.CENTER_RIGHT);
        feed.getChildren().add(row);
        UiKit.animateViewEnter(row);
    }

    private void addBotBubble(AiAnswerDto ans, String originalQuestion) {
        VBox card = new VBox(8);
        card.getStyleClass().add("bubble-ai");
        card.setPadding(new Insets(12, 14, 12, 14));
        card.setMaxWidth(640);

        Label body = new Label(ans.answer() == null || ans.answer().isBlank() ? "Chưa có câu trả lời phù hợp." : ans.answer());
        body.setWrapText(true);
        body.setMinHeight(Region.USE_PREF_SIZE);
        body.getStyleClass().add("lg-text-primary");
        card.getChildren().add(body);

        if (ans.confidence() > 0) {
            int pct = (int) Math.round(ans.confidence() * 100);
            Label conf = new Label("Độ tin cậy: " + pct + "%");
            conf.getStyleClass().add(pct >= 65 ? "chip-green" : "chip-amber");
            card.getChildren().add(conf);
        }

        if (ans.citations() != null && !ans.citations().isEmpty()) {
            VBox citBox = new VBox(3);
            citBox.setPadding(new Insets(6, 10, 6, 10));
            citBox.getStyleClass().add("lg-subcard");
            Label ctTitle = new Label("Nguồn tham khảo:");
            ctTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 0.846em;");
            ctTitle.getStyleClass().add("lg-text-secondary");
            citBox.getChildren().add(ctTitle);
            for (AiAnswerDto.Citation c : ans.citations()) {
                if (c.hasMessageTarget() && onOpenSourceCitation != null) {
                    Button jumpBtn = new Button("↗ Nguồn chat: " + c.title() + " (" + c.section() + ")");
                    jumpBtn.getStyleClass().add("ai-quick-task-btn");
                    jumpBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 3 8; -fx-cursor: hand; -fx-text-fill: #2563EB;");
                    jumpBtn.setOnAction(e -> onOpenSourceCitation.accept(c));
                    citBox.getChildren().add(jumpBtn);
                } else {
                    Label cLbl = new Label("• " + c.title() + " (" + c.section() + ")");
                    cLbl.getStyleClass().add("caption");
                    cLbl.setWrapText(true);
                    citBox.getChildren().add(cLbl);
                }
            }
            card.getChildren().add(citBox);
        }

        boolean canHandoff = onHandoffToSupport != null && originalQuestion != null && !originalQuestion.isBlank();
        boolean lowConfidenceOrHandoff = ans.shouldHandoff() || !ans.success()
                || (ans.confidence() > 0 && ans.confidence() < 0.65);

        if (canHandoff && lowConfidenceOrHandoff) {
            VBox handoffBox = new VBox(7);
            handoffBox.getStyleClass().add("banner-warning");
            Label hint = new Label("Độ tin cậy thấp hoặc cần hỗ trợ chuyên sâu từ nhân viên CSKH.");
            hint.setWrapText(true);
            hint.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
            hint.getStyleClass().add("lg-text-warning");
            Button handoffBtn = new Button("Gặp nhân viên tư vấn ngay");
            handoffBtn.getStyleClass().add("btn-primary");
            handoffBtn.setOnAction(e -> onHandoffToSupport.accept(
                    "[Chuyển tiếp từ Trợ lý AI] Em cần tư vấn viên hỗ trợ thêm câu hỏi: \"" + originalQuestion + "\""
            ));
            handoffBox.getChildren().addAll(hint, handoffBtn);
            card.getChildren().add(handoffBox);
        }

        HBox actionRow = new HBox(8);
        actionRow.setAlignment(Pos.CENTER_LEFT);
        if (ans.queryLogId() != null && !ans.queryLogId().isBlank()) {
            Label fbStatus = new Label("");
            fbStatus.getStyleClass().add("caption");
            Button up = new Button("Hữu ích");
            up.getStyleClass().add("btn-ghost");
            Button down = new Button("Chưa hữu ích");
            down.getStyleClass().add("btn-ghost");
            up.setOnAction(e -> sendFeedback(ans.queryLogId(), true, up, down, fbStatus));
            down.setOnAction(e -> sendFeedback(ans.queryLogId(), false, up, down, fbStatus));
            actionRow.getChildren().addAll(up, down, fbStatus);
        }
        if (canHandoff && !lowConfidenceOrHandoff) {
            Button toAgentBtn = new Button("Chuyển sang CSKH");
            toAgentBtn.getStyleClass().add("btn-ghost");
            toAgentBtn.setOnAction(e -> onHandoffToSupport.accept(
                    "[Chuyển tiếp từ Trợ lý AI] Em cần tư vấn viên hỗ trợ thêm câu hỏi: \"" + originalQuestion + "\""
            ));
            actionRow.getChildren().add(toAgentBtn);
        }
        if (!actionRow.getChildren().isEmpty()) {
            card.getChildren().add(actionRow);
        }

        HBox row = new HBox(card);
        row.setAlignment(Pos.CENTER_LEFT);
        feed.getChildren().add(row);
        UiKit.animateViewEnter(row);
        Platform.runLater(() -> scroll.setVvalue(1.0));
    }

    private void sendFeedback(String queryLogId, boolean helpful, Button up, Button down, Label fbStatus) {
        up.setDisable(true);
        down.setDisable(true);
        new Thread(() -> {
            boolean ok = apiClient.submitAiFeedback(queryLogId, helpful);
            Platform.runLater(() -> fbStatus.setText(ok ? "Cảm ơn bạn đã đánh giá!" : "Không gửi được đánh giá."));
        }, "pulsedesk-ai-fb").start();
    }
}
