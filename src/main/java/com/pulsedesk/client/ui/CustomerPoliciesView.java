package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.OfficialDocDto;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * Trang Chính sách & Hỏi đáp công khai dành cho Khách hàng.
 */
public class CustomerPoliciesView extends BorderPane {

    private final PulseApiClient apiClient;
    private final TextField searchField = new TextField();
    private final VBox listBox = new VBox(10);

    public CustomerPoliciesView(PulseApiClient apiClient) {
        this.apiClient = apiClient;
        setStyle("-fx-background-color: transparent;");

        VBox header = new VBox(8);
        header.getStyleClass().add("glass-header");
        header.setPadding(new Insets(14, 18, 12, 18));
        Label title = new Label("Chính sách & Hướng dẫn");
        title.getStyleClass().add("title-md");
        searchField.setPromptText("Tìm kiếm chính sách bảo hành, hoàn tiền, hóa đơn...");
        VietnameseTelexIme.install(searchField);
        HBox.setHgrow(searchField, Priority.ALWAYS);
        Button findBtn = new Button("Tìm");
        findBtn.getStyleClass().add("btn-primary");
        findBtn.setOnAction(e -> loadPolicies(searchField.getText().trim()));
        searchField.setOnAction(e -> loadPolicies(searchField.getText().trim()));
        header.getChildren().addAll(title, new HBox(8, searchField, findBtn));
        setTop(header);

        listBox.setPadding(new Insets(16));
        ScrollPane sp = new ScrollPane(listBox);
        sp.setFitToWidth(true);
        setCenter(sp);

        loadPolicies("");
    }

    private void loadPolicies(String q) {
        new Thread(() -> {
            List<OfficialDocDto> docs = apiClient.searchKnowledgeBase(q, 15);
            Platform.runLater(() -> {
                listBox.getChildren().clear();
                if (docs.isEmpty()) {
                    listBox.getChildren().add(new Label("Chưa tìm thấy chính sách phù hợp.") {{ getStyleClass().add("muted"); }});
                    return;
                }
                for (OfficialDocDto doc : docs) {
                    VBox card = new VBox(5);
                    card.getStyleClass().add("card");
                    card.setPadding(new Insets(12));
                    Label t = new Label(doc.title());
                    t.setStyle("-fx-font-weight: bold;");
                    t.setWrapText(true);
                    Label c = new Label(doc.category());
                    c.getStyleClass().add("chip-blue");
                    Label body = new Label(doc.content());
                    body.setWrapText(true);
                    card.getChildren().addAll(t, c, body);
                    listBox.getChildren().add(card);
                }
            });
        }, "pulsedesk-policies").start();
    }
}
