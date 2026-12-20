package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.model.InvoiceDraftDto;
import com.pulsedesk.client.model.InvoiceRequestDto;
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

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

/**
 * Hộp thoại 2 bước xuất Hóa đơn bản mềm PDF:
 * - Nhân viên CSKH: AI bóc tách từ lịch sử chat -> gửi yêu cầu chờ duyệt.
 * - Chỉ Quản trị viên (Admin): duyệt & xuất tệp PDF thật gửi thẳng vào chat hoặc từ chối.
 */
public class InvoiceWorkflowDialog {

    private final Stage dialog = new Stage();
    private final PulseApiClient apiClient;
    private final UserSession session;
    private final ConversationItem conversation;
    private final String transcriptText;
    private final Runnable onIssuedCallback;

    private final TextField orderCodeField = new TextField();
    private final TextField buyerNameField = new TextField();
    private final TextField taxCodeField = new TextField();
    private final TextField buyerEmailField = new TextField();
    private final TextField itemSummaryField = new TextField();
    private final TextField subtotalField = new TextField("0");
    private final TextField vatField = new TextField("8");
    private final Label statusMsg = new Label("");
    private final VBox requestsBox = new VBox(8);

    public InvoiceWorkflowDialog(
            Stage owner,
            PulseApiClient apiClient,
            UserSession session,
            ConversationItem conversation,
            String transcriptText,
            Runnable onIssuedCallback
    ) {
        this.apiClient = apiClient;
        this.session = session;
        this.conversation = conversation;
        this.transcriptText = transcriptText == null ? "" : transcriptText;
        this.onIssuedCallback = onIssuedCallback;

        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("Hóa đơn điện tử PDF — " + conversation.title());

        BorderPane root = new BorderPane();
        root.setPadding(new Insets(16));
        root.getStyleClass().add("ambient-backdrop");

        VBox top = new VBox(4);
        Label heading = new Label("Quy trình xuất Hóa đơn bản mềm PDF");
        heading.getStyleClass().add("title-md");
        Label hint = new Label(session.isAdmin()
                ? "Bạn có quyền lập yêu cầu, duyệt và phát hành tệp PDF hóa đơn gửi thẳng vào khung chat."
                : "Nhân viên CSKH lập yêu cầu chờ duyệt; chỉ Quản trị viên mới có quyền duyệt & phát hành tệp PDF.");
        hint.getStyleClass().add("muted");
        hint.setWrapText(true);
        top.getChildren().addAll(heading, hint);
        root.setTop(top);

        HBox body = new HBox(14);
        body.setPadding(new Insets(12, 0, 8, 0));
        VBox formCard = buildFormCard();
        VBox listCard = buildRequestsCard();
        formCard.setPrefWidth(390);
        HBox.setHgrow(listCard, Priority.ALWAYS);
        body.getChildren().addAll(formCard, listCard);
        root.setCenter(body);

        statusMsg.setWrapText(true);
        statusMsg.setStyle("-fx-font-weight: bold;");
        statusMsg.getStyleClass().add("lg-text-accent");
        root.setBottom(statusMsg);

        StackPane wrapped = UiKit.wrapAmbientBackdrop(root);
        Scene scene = new Scene(wrapped, 880, 560);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) scene.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(scene);
        dialog.setScene(scene);

        loadRequests();
    }

    public void show() {
        dialog.show();
    }

    private VBox buildFormCard() {
        VBox card = new VBox(8);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(14));

        Button extractBtn = new Button("Bóc tách tự động từ hội thoại");
        extractBtn.getStyleClass().add("btn-secondary");
        extractBtn.setMaxWidth(Double.MAX_VALUE);
        extractBtn.setOnAction(e -> {
            extractBtn.setDisable(true);
            statusMsg.setText("Đang bóc tách thông tin hóa đơn...");
            new Thread(() -> {
                InvoiceDraftDto draft = apiClient.extractInvoiceDraft(transcriptText, conversation.customerName(), "");
                Platform.runLater(() -> {
                    extractBtn.setDisable(false);
                    if (draft != null) {
                        orderCodeField.setText(draft.orderCode());
                        buyerNameField.setText(draft.buyerName());
                        taxCodeField.setText(draft.taxCode());
                        buyerEmailField.setText(draft.buyerEmail());
                        itemSummaryField.setText(draft.itemSummary());
                        subtotalField.setText(String.valueOf(draft.subtotalVnd()));
                        vatField.setText(String.valueOf(draft.vatPercent()));
                        statusMsg.setText("Đã điền gợi ý hóa đơn. Vui lòng rà soát trước khi gửi.");
                    } else {
                        statusMsg.setText("Chưa bóc tách được tự động, vui lòng điền thủ công.");
                    }
                });
            }, "pulsedesk-inv-extract").start();
        });

        orderCodeField.setPromptText("VD: DH2026");
        buyerNameField.setText(conversation.customerName());
        VietnameseTelexIme.install(buyerNameField);
        taxCodeField.setPromptText("VD: 0101234567");
        buyerEmailField.setPromptText("ketoan@congty.vn");
        itemSummaryField.setPromptText("VD: Laptop văn phòng + bảo hành");
        VietnameseTelexIme.install(itemSummaryField);

        HBox moneyRow = new HBox(8,
                labeled("Tổng chưa VAT (VNĐ)", subtotalField),
                labeled("VAT (%)", vatField));
        subtotalField.setPrefWidth(190);
        vatField.setPrefWidth(80);

        Button submitBtn = new Button("Gửi yêu cầu chờ duyệt");
        submitBtn.getStyleClass().add("btn-primary");
        submitBtn.setMaxWidth(Double.MAX_VALUE);
        submitBtn.setOnAction(e -> submitRequest(submitBtn));

        card.getChildren().addAll(
                extractBtn,
                labeled("Mã đơn hàng", orderCodeField),
                labeled("Khách hàng / Tên công ty", buyerNameField),
                labeled("Mã số thuế", taxCodeField),
                labeled("Email nhận hóa đơn", buyerEmailField),
                labeled("Nội dung hàng hóa", itemSummaryField),
                moneyRow,
                submitBtn
        );
        return card;
    }

    private VBox buildRequestsCard() {
        VBox card = new VBox(8);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(14));

        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Danh sách yêu cầu hóa đơn");
        title.getStyleClass().add("title-md");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button refreshBtn = new Button("Làm mới");
        refreshBtn.getStyleClass().add("btn-ghost");
        refreshBtn.setOnAction(e -> loadRequests());
        head.getChildren().addAll(title, spacer, refreshBtn);

        ScrollPane scroll = new ScrollPane(requestsBox);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        card.getChildren().addAll(head, scroll);
        return card;
    }

    private void submitRequest(Button submitBtn) {
        long subtotal = parseLong(subtotalField.getText(), 0L);
        int vat = (int) parseLong(vatField.getText(), 8L);
        submitBtn.setDisable(true);
        new Thread(() -> {
            var res = apiClient.createInvoiceRequest(
                    conversation.id(),
                    orderCodeField.getText().trim(),
                    buyerNameField.getText().trim(),
                    taxCodeField.getText().trim(),
                    buyerEmailField.getText().trim(),
                    itemSummaryField.getText().trim(),
                    subtotal,
                    vat
            );
            Platform.runLater(() -> {
                submitBtn.setDisable(false);
                statusMsg.setText(res.message());
                if (res.success()) loadRequests();
            });
        }, "pulsedesk-inv-create").start();
    }

    private void loadRequests() {
        new Thread(() -> {
            List<InvoiceRequestDto> items = apiClient.fetchInvoices(conversation.id(), "ALL");
            Platform.runLater(() -> renderRequests(items));
        }, "pulsedesk-inv-list").start();
    }

    private void renderRequests(List<InvoiceRequestDto> items) {
        requestsBox.getChildren().clear();
        if (items.isEmpty()) {
            Label empty = new Label("Chưa có yêu cầu xuất hóa đơn nào cho hội thoại này.");
            empty.getStyleClass().add("muted");
            requestsBox.getChildren().add(empty);
            return;
        }
        NumberFormat nf = NumberFormat.getInstance(new Locale("vi", "VN"));
        for (InvoiceRequestDto item : items) {
            VBox row = new VBox(5);
            row.setPadding(new Insets(10));
            row.getStyleClass().add("lg-subcard");

            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            Label code = new Label((item.orderCode().isBlank() ? item.id() : item.orderCode()) + " — " + item.buyerName());
            code.setStyle("-fx-font-weight: bold;");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            Label badge = new Label(switch (item.status().toUpperCase()) {
                case "ISSUED" -> "Đã phát hành PDF";
                case "REJECTED" -> "Đã từ chối";
                default -> "Chờ Admin duyệt";
            });
            badge.getStyleClass().add(switch (item.status().toUpperCase()) {
                case "ISSUED" -> "chip-green";
                case "REJECTED" -> "chip-red";
                default -> "chip-amber";
            });
            top.getChildren().addAll(code, sp, badge);

            Label meta = new Label("MST: " + (item.taxCode().isBlank() ? "—" : item.taxCode())
                    + " • Tổng: " + nf.format(item.totalVnd()) + " đ (VAT " + item.vatPercent() + "%)");
            meta.getStyleClass().add("caption");
            Label detail = new Label(item.itemSummary());
            detail.setWrapText(true);
            row.getChildren().addAll(top, meta, detail);

            if (!item.pdfFileName().isBlank()) {
                Label fileLbl = new Label("Tệp đã gửi vào chat: " + item.pdfFileName());
                fileLbl.setStyle("-fx-font-size: 0.885em; -fx-font-weight: bold;");
                fileLbl.getStyleClass().add("lg-text-success");
                row.getChildren().add(fileLbl);
            }

            if (session.isAdmin() && "PENDING_ADMIN".equalsIgnoreCase(item.status())) {
                Button approveBtn = new Button("Duyệt & Xuất PDF gửi vào chat");
                approveBtn.getStyleClass().add("btn-success");
                approveBtn.setOnAction(e -> {
                    approveBtn.setDisable(true);
                    new Thread(() -> {
                        var res = apiClient.approveInvoice(item.id());
                        Platform.runLater(() -> {
                            statusMsg.setText(res.message());
                            loadRequests();
                            if (res.success() && onIssuedCallback != null) onIssuedCallback.run();
                        });
                    }, "pulsedesk-inv-issue").start();
                });

                Button rejectBtn = new Button("Từ chối");
                rejectBtn.getStyleClass().add("btn-danger-soft");
                rejectBtn.setOnAction(e -> new Thread(() -> {
                    var res = apiClient.rejectInvoice(item.id(), "Chưa đủ thông tin đối soát");
                    Platform.runLater(() -> {
                        statusMsg.setText(res.message());
                        loadRequests();
                    });
                }, "pulsedesk-inv-reject").start());

                HBox actions = new HBox(8, approveBtn, rejectBtn);
                row.getChildren().add(actions);
            }
            requestsBox.getChildren().add(row);
        }
    }

    private VBox labeled(String title, Control control) {
        VBox b = new VBox(3);
        Label l = new Label(title);
        l.getStyleClass().add("caption");
        b.getChildren().addAll(l, control);
        return b;
    }

    private static long parseLong(String raw, long fallback) {
        try {
            return Long.parseLong(raw.replaceAll("[^0-9]", ""));
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
