package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.AiAnswerDto;
import com.pulsedesk.client.model.UserSession;
import com.pulsedesk.client.service.PulseApiClient;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.ArrayList;
import java.util.List;

/**
 * Màn hình Trợ lý AI 24/7: hỏi đáp trực tiếp kèm trích dẫn nguồn, độ tin cậy và nút đánh giá Hữu ích / Chưa hữu ích.
 */
public class AiAssistantView extends BorderPane {

    private final UserSession session;
    private final PulseApiClient apiClient;
    private final List<String[]> history = new ArrayList<>();

    private final VBox feed = new VBox(12);
    private final ScrollPane scroll = new ScrollPane(feed);
    private final TextField input = new TextField();
    private final Button askBtn = new Button("Gửi câu hỏi");

    public AiAssistantView(UserSession session, PulseApiClient apiClient) {
        this.session = session;
        this.apiClient = apiClient;
        setStyle("-fx-background-color: #F4F7FB;");

        VBox header = new VBox(3);
        header.getStyleClass().add("topbar");
        header.setPadding(new Insets(14, 18, 12, 18));
        Label title = new Label("Trợ lý AI 24/7");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Giải đáp chính sách bảo hành, thanh toán, hóa đơn và quy trình nội bộ kèm trích dẫn rõ ràng.");
        sub.getStyleClass().add("muted");
        header.getChildren().addAll(title, sub);
        setTop(header);

        feed.setPadding(new Insets(18));
        feed.setFillWidth(true);
        scroll.setFitToWidth(true);
        setCenter(scroll);

        addBotBubble(new AiAnswerDto(true,
                "Xin chào " + session.bestDisplayName() + "! Tôi có thể hỗ trợ tra cứu chính sách, quy trình bảo hành, giao nhận hoặc hóa đơn điện tử. Bạn cần hỏi gì hôm nay?",
                List.of(), 0.0, "", "", false, false, 0));

        HBox quickRow = new HBox(8,
                quickChip("Chính sách bảo hành 1 đổi 1?"),
                quickChip("Quy trình hoàn tiền khi trừ tiền 2 lần?"),
                quickChip("Cách yêu cầu xuất hóa đơn VAT bản mềm?")
        );
        quickRow.setPadding(new Insets(0, 18, 8, 18));

        input.setPromptText("Nhập câu hỏi cho Trợ lý AI...");
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setOnAction(e -> submitQuestion());
        askBtn.getStyleClass().add("btn-primary");
        askBtn.setOnAction(e -> submitQuestion());

        HBox composer = new HBox(8, input, askBtn);
        composer.setPadding(new Insets(10, 18, 14, 18));
        composer.setStyle("-fx-background-color: #FFFFFF; -fx-border-color: #E2E8F0; -fx-border-width: 1 0 0 0;");

        VBox bottom = new VBox(quickRow, composer);
        bottom.setStyle("-fx-background-color: #FFFFFF;");
        setBottom(bottom);
    }

    private Button quickChip(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-ghost");
        b.setStyle("-fx-font-size: 11.5px; -fx-padding: 5 10;");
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
                addBotBubble(ans);
                if (ans.success() && ans.answer() != null && !ans.answer().isBlank()) {
                    history.add(new String[]{"model", ans.answer()});
                }
            });
        }, "pulsedesk-ai-query").start();
    }

    private void addUserBubble(String text) {
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        lbl.setStyle("-fx-text-fill: #FFFFFF;");
        VBox box = new VBox(lbl);
        box.getStyleClass().add("bubble-self");
        box.setMaxWidth(540);
        HBox row = new HBox(box);
        row.setAlignment(Pos.CENTER_RIGHT);
        feed.getChildren().add(row);
    }

    private void addBotBubble(AiAnswerDto ans) {
        VBox card = new VBox(8);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(12, 14, 12, 14));
        card.setMaxWidth(640);

        Label body = new Label(ans.answer() == null || ans.answer().isBlank() ? "Chưa có câu trả lời phù hợp." : ans.answer());
        body.setWrapText(true);
        body.setStyle("-fx-text-fill: #0F172A;");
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
            citBox.setStyle("-fx-background-color: #F8FAFC; -fx-background-radius: 8;");
            Label ctTitle = new Label("Nguồn tham khảo:");
            ctTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 11px; -fx-text-fill: #475569;");
            citBox.getChildren().add(ctTitle);
            for (AiAnswerDto.Citation c : ans.citations()) {
                Label cLbl = new Label("• " + c.title() + " (" + c.section() + ")");
                cLbl.getStyleClass().add("caption");
                cLbl.setWrapText(true);
                citBox.getChildren().add(cLbl);
            }
            card.getChildren().add(citBox);
        }

        if (ans.queryLogId() != null && !ans.queryLogId().isBlank()) {
            Label fbStatus = new Label("");
            fbStatus.getStyleClass().add("caption");
            Button up = new Button("Hữu ích");
            up.getStyleClass().add("btn-ghost");
            Button down = new Button("Chưa hữu ích");
            down.getStyleClass().add("btn-ghost");
            up.setOnAction(e -> sendFeedback(ans.queryLogId(), true, up, down, fbStatus));
            down.setOnAction(e -> sendFeedback(ans.queryLogId(), false, up, down, fbStatus));
            HBox fbRow = new HBox(8, up, down, fbStatus);
            fbRow.setAlignment(Pos.CENTER_LEFT);
            card.getChildren().add(fbRow);
        }

        HBox row = new HBox(card);
        row.setAlignment(Pos.CENTER_LEFT);
        feed.getChildren().add(row);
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
