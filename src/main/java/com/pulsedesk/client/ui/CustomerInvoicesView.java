package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.InvoiceRequestDto;
import com.pulsedesk.client.service.ClientDigitalSignatureVerifier;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.PulseApiClient;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.*;

import java.io.File;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Màn hình "Hóa đơn của tôi" dành cho Khách hàng: xem trạng thái yêu cầu hóa đơn VAT
 * và tải/mở tệp PDF đã phát hành (xác thực SHA-256).
 */
public class CustomerInvoicesView extends BorderPane {

    private final PulseApiClient apiClient;
    private final Consumer<String> onRequestInvoiceInChat;

    private final VBox listBox = new VBox(10);
    private final HBox progressBarRow = new HBox(10);
    private final ProgressBar progressBar = new ProgressBar(0);
    private final Label progressLabel = new Label("");
    private final Label statusBanner = new Label("");

    public CustomerInvoicesView(PulseApiClient apiClient, Consumer<String> onRequestInvoiceInChat) {
        this.apiClient = apiClient;
        this.onRequestInvoiceInChat = onRequestInvoiceInChat;
        setStyle("-fx-background-color: transparent;");

        HBox header = new HBox(10);
        header.getStyleClass().add("glass-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(14, 18, 12, 18));

        VBox titles = new VBox(2);
        Label title = new Label("Hóa đơn của tôi");
        title.getStyleClass().add("title-md");
        Label sub = new Label("Theo dõi trạng thái xuất hóa đơn điện tử VAT và tải lại tệp PDF đã phát hành.");
        sub.getStyleClass().add("muted");
        titles.getChildren().addAll(title, sub);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button requestBtn = new Button("Yêu cầu xuất hóa đơn");
        requestBtn.getStyleClass().add("btn-secondary");
        requestBtn.setOnAction(e -> {
            if (onRequestInvoiceInChat != null) {
                onRequestInvoiceInChat.accept("Em muốn yêu cầu xuất hóa đơn VAT bản mềm cho đơn hàng #...");
            }
        });

        Button refreshBtn = new Button("Làm mới");
        refreshBtn.getStyleClass().add("btn-ghost");
        refreshBtn.setOnAction(e -> reload());

        header.getChildren().addAll(titles, spacer, requestBtn, refreshBtn);

        progressBar.setPrefWidth(180);
        progressLabel.getStyleClass().add("caption");
        progressBarRow.setAlignment(Pos.CENTER_LEFT);
        progressBarRow.setPadding(new Insets(6, 18, 6, 18));
        progressBarRow.getChildren().addAll(progressBar, progressLabel);
        progressBarRow.setVisible(false);
        progressBarRow.setManaged(false);

        statusBanner.setWrapText(true);
        statusBanner.setPadding(new Insets(4, 18, 0, 18));
        statusBanner.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
        statusBanner.getStyleClass().add("lg-text-danger");
        statusBanner.setVisible(false);
        statusBanner.setManaged(false);

        VBox topWrap = new VBox(header, progressBarRow, statusBanner);
        setTop(topWrap);

        listBox.setPadding(new Insets(16));
        ScrollPane scroll = new ScrollPane(listBox);
        scroll.setFitToWidth(true);
        setCenter(scroll);

        reload();
    }

    public void reload() {
        statusBanner.setVisible(false);
        statusBanner.setManaged(false);
        listBox.getChildren().setAll(mutedLabel("Đang tải danh sách hóa đơn..."));
        new Thread(() -> {
            List<InvoiceRequestDto> items = apiClient.fetchMyInvoices();
            Platform.runLater(() -> renderInvoices(items));
        }, "pulsedesk-my-invoices").start();
    }

    private void renderInvoices(List<InvoiceRequestDto> items) {
        listBox.getChildren().clear();
        if (items == null || items.isEmpty()) {
            VBox emptyCard = new VBox(10);
            emptyCard.getStyleClass().add("card");
            emptyCard.setPadding(new Insets(22));
            emptyCard.setAlignment(Pos.CENTER_LEFT);
            Label t = new Label("Chưa có hóa đơn VAT nào");
            t.setStyle("-fx-font-weight: bold; -fx-font-size: 1.077em;");
            Label d = new Label("Khi bạn cần xuất hóa đơn điện tử bản mềm (PDF), hãy nhắn mã đơn hàng và thông tin MST cho nhân viên CSKH.");
            d.getStyleClass().add("muted");
            d.setWrapText(true);
            Button askBtn = new Button("Nhắn CSKH yêu cầu hóa đơn");
            askBtn.getStyleClass().add("btn-primary");
            askBtn.setOnAction(e -> {
                if (onRequestInvoiceInChat != null) {
                    onRequestInvoiceInChat.accept("Em muốn yêu cầu xuất hóa đơn VAT bản mềm cho đơn hàng #...");
                }
            });
            emptyCard.getChildren().addAll(t, d, askBtn);
            listBox.getChildren().add(emptyCard);
            return;
        }

        NumberFormat nf = NumberFormat.getInstance(new Locale("vi", "VN"));
        for (InvoiceRequestDto item : items) {
            VBox card = new VBox(6);
            card.getStyleClass().add("card");
            card.setPadding(new Insets(14));

            HBox top = new HBox(8);
            top.setAlignment(Pos.CENTER_LEFT);
            String titleStr = (item.orderCode().isBlank() ? item.id() : item.orderCode())
                    + (item.invoiceNumber().isBlank() ? "" : " • " + item.invoiceNumber());
            Label codeLbl = new Label(titleStr);
            codeLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 1.038em;");
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);

            String statusUpper = item.status() == null ? "" : item.status().toUpperCase();
            Label badge = new Label(switch (statusUpper) {
                case "ISSUED" -> "Đã phát hành PDF";
                case "REJECTED" -> "Đã từ chối";
                default -> "Chờ Admin duyệt";
            });
            badge.getStyleClass().add(switch (statusUpper) {
                case "ISSUED" -> "chip-green";
                case "REJECTED" -> "chip-red";
                default -> "chip-amber";
            });
            top.getChildren().addAll(codeLbl, sp, badge);

            Label buyerLbl = new Label("Đơn vị mua: " + item.buyerName()
                    + (item.taxCode().isBlank() ? "" : " • MST: " + item.taxCode()));
            buyerLbl.setWrapText(true);
            buyerLbl.setStyle("-fx-font-size: 0.962em;");

            Label summaryLbl = new Label(item.itemSummary());
            summaryLbl.setWrapText(true);
            summaryLbl.getStyleClass().add("muted");

            Label moneyLbl = new Label("Tạm tính: " + nf.format(item.subtotalVnd()) + " đ • VAT (" + item.vatPercent() + "%): "
                    + nf.format(item.vatAmountVnd()) + " đ • Tổng: " + nf.format(item.totalVnd()) + " đ");
            moneyLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");
            moneyLbl.getStyleClass().add("lg-text-primary");

            card.getChildren().addAll(top, buyerLbl, summaryLbl, moneyLbl);

            if ("REJECTED".equals(statusUpper) && !item.rejectReason().isBlank()) {
                Label rej = new Label("Lý do từ chối: " + item.rejectReason());
                rej.setWrapText(true);
                rej.setStyle("-fx-font-size: 0.923em;");
                rej.getStyleClass().add("lg-text-danger");
                card.getChildren().add(rej);
            }

            if ("ISSUED".equals(statusUpper) && item.pdfFileId() != null && !item.pdfFileId().isBlank()) {
                String fileName = item.pdfFileName().isBlank() ? ("HoaDon_" + item.pdfFileId() + ".pdf") : item.pdfFileName();
                File existing = new File(FileTransferClient.defaultDownloadDir(), FileTransferClient.sanitizeFileName(fileName));
                Button pdfBtn = new Button(existing.isFile() ? "Mở PDF" : "Tải & Mở PDF");
                pdfBtn.getStyleClass().add("btn-success");
                pdfBtn.setOnAction(e -> openOrDownloadPdf(item, fileName, pdfBtn));

                Label fileInfo = new Label(fileName + (item.pdfSha256().isBlank() ? ""
                        : " • SHA-256: " + (item.pdfSha256().length() > 14 ? item.pdfSha256().substring(0, 14) + "…" : item.pdfSha256())));
                fileInfo.getStyleClass().add("caption");
                HBox fileRow = new HBox(10, pdfBtn, fileInfo);
                fileRow.setAlignment(Pos.CENTER_LEFT);
                card.getChildren().add(fileRow);

                if (item.digitalSignature() != null && !item.digitalSignature().isBlank()) {
                    String fp = item.signerKeyFingerprint().isBlank() ? "RSA" : item.signerKeyFingerprint();
                    Label sigChip = new Label("Đã ký số RSA-2048 • Key: " + fp);
                    sigChip.getStyleClass().add("chip-blue");

                    Label verifyLbl = new Label("");
                    verifyLbl.setWrapText(true);
                    verifyLbl.setVisible(false);
                    verifyLbl.setManaged(false);

                    Button verifyBtn = new Button("Xác thực chữ ký số");
                    verifyBtn.getStyleClass().add("btn-secondary");
                    verifyBtn.setOnAction(e -> verifyInvoiceSignatureAsync(item, existing, verifyBtn, verifyLbl));

                    HBox sigRow = new HBox(10, sigChip, verifyBtn);
                    sigRow.setAlignment(Pos.CENTER_LEFT);
                    card.getChildren().addAll(sigRow, verifyLbl);
                }
            }

            listBox.getChildren().add(card);
        }
    }

    private void openOrDownloadPdf(InvoiceRequestDto item, String fileName, Button btn) {
        File existing = new File(FileTransferClient.defaultDownloadDir(), FileTransferClient.sanitizeFileName(fileName));
        if (existing.isFile()) {
            FileTransferClient.openWithSystem(existing);
            return;
        }
        btn.setDisable(true);
        progressBar.setProgress(0);
        progressLabel.setText("Đang tải " + fileName + "...");
        progressBarRow.setVisible(true);
        progressBarRow.setManaged(true);
        statusBanner.setVisible(false);
        statusBanner.setManaged(false);

        new Thread(() -> {
            try {
                File downloaded = FileTransferClient.downloadFile(item.pdfFileId(), FileTransferClient.defaultDownloadDir(), p ->
                        Platform.runLater(() -> {
                            progressBar.setProgress(p.percent() / 100.0);
                            progressLabel.setText("Đang tải " + p.fileName() + " (" + p.percent() + "%)");
                        }));
                Platform.runLater(() -> {
                    btn.setDisable(false);
                    btn.setText("Mở PDF");
                    progressBarRow.setVisible(false);
                    progressBarRow.setManaged(false);
                    FileTransferClient.openWithSystem(downloaded);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    btn.setDisable(false);
                    progressBarRow.setVisible(false);
                    progressBarRow.setManaged(false);
                    statusBanner.setText("Không tải được hóa đơn PDF: " + ex.getMessage());
                    statusBanner.setVisible(true);
                    statusBanner.setManaged(true);
                });
            }
        }, "pulsedesk-my-inv-dl").start();
    }

    private void verifyInvoiceSignatureAsync(InvoiceRequestDto item, File localFile, Button btn, Label resultLbl) {
        btn.setDisable(true);
        resultLbl.setText("Đang tải khóa công khai RSA-2048 và xác thực chữ ký...");
        resultLbl.setStyle("-fx-text-fill: #1D4ED8; -fx-font-size: 12px;");
        resultLbl.setVisible(true);
        resultLbl.setManaged(true);

        new Thread(() -> {
            var keyInfo = apiClient.fetchServerPublicKey();
            ClientDigitalSignatureVerifier.VerificationResult vr = keyInfo.success()
                    ? ClientDigitalSignatureVerifier.verifyInvoice(item, keyInfo.publicKeyBase64(), localFile)
                    : new ClientDigitalSignatureVerifier.VerificationResult(false, false, false, "", keyInfo.errorMessage());
            Platform.runLater(() -> {
                btn.setDisable(false);
                resultLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: "
                        + (vr.valid() ? "#059669" : "#B91C1C") + ";");
                resultLbl.setText((vr.valid() ? "✔ " : "✖ ") + vr.summary());
            });
        }, "pulsedesk-inv-verify").start();
    }

    private static Label mutedLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("muted");
        return l;
    }
}
