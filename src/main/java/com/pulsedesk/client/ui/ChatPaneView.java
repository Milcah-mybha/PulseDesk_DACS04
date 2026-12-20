package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.*;
import com.pulsedesk.client.service.ClientSafetyFilter;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * Khung trò chuyện thời gian thực (cột phải): thanh điều phối khóa hội thoại, cảnh báo Spam,
 * AI Copilot gợi ý trả lời, kiểm duyệt ngôn từ + AI viết lại lịch sự, đính kèm/tải/mở tệp SHA-256,
 * và hộp thoại Hóa đơn PDF 2 bước.
 */
public class ChatPaneView extends BorderPane {

    private final Stage ownerStage;
    private final UserSession session;
    private final PulseApiClient apiClient;
    private final PulseTcpClient tcpClient;
    private final Runnable onRefreshSidebar;

    private ConversationItem currentConv;
    private final List<ChatMessageItem> messages = new ArrayList<>();

    private final Label convTitle = new Label("Chọn một hội thoại để bắt đầu");
    private final Label topicChip = new Label("");
    private final Label lockChip = new Label("");
    private final HBox lockBar = new HBox(6);
    private final HBox spamBanner = new HBox(10);
    private final Label spamBannerText = new Label("");
    private final HBox copilotBar = new HBox(8);
    private final Label copilotText = new Label("");
    private final VBox messagesContainer = new VBox(10);
    private final ScrollPane scrollPane = new ScrollPane(messagesContainer);

    private final VBox advisoryBanner = new VBox(5);
    private final Label advisoryHeadline = new Label("");
    private final Label advisorySuggestion = new Label("");
    private final Button rewritePoliteBtn = new Button("AI viết lại lịch sự");
    private final Button applyLocalSuggestionBtn = new Button("Dùng câu gợi ý");

    private final HBox uploadBar = new HBox(8);
    private final ProgressBar uploadProgress = new ProgressBar(0);
    private final Label uploadLabel = new Label("");

    private final TextField inputField = new TextField();
    private final Button sendBtn = new Button("Gửi");
    private final Button attachBtn = new Button("Đính kèm tệp");

    private String latestCopilotDraft = "";
    private boolean currentAdvisoryBlocks = false;

    public ChatPaneView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Runnable onRefreshSidebar
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.tcpClient = tcpClient;
        this.onRefreshSidebar = onRefreshSidebar;

        setStyle("-fx-background-color: #F4F7FB;");

        setTop(buildHeader());
        setCenter(buildMessageArea());
        setBottom(buildComposerArea());
    }

    private VBox buildHeader() {
        VBox top = new VBox(8);
        top.getStyleClass().add("topbar");
        top.setPadding(new Insets(12, 16, 10, 16));

        HBox titleRow = new HBox(8);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        convTitle.getStyleClass().add("title-md");
        topicChip.getStyleClass().add("chip-blue");
        lockChip.getStyleClass().add("chip-slate");
        titleRow.getChildren().addAll(convTitle, topicChip, lockChip);

        lockBar.setAlignment(Pos.CENTER_LEFT);
        spamBanner.getStyleClass().add("banner-warning");
        spamBanner.setAlignment(Pos.CENTER_LEFT);
        spamBannerText.setWrapText(true);
        HBox.setHgrow(spamBannerText, Priority.ALWAYS);
        Button unspamBtn = new Button("Khôi phục không phải Spam");
        unspamBtn.getStyleClass().add("btn-success");
        unspamBtn.setOnAction(e -> toggleSpam(false));
        spamBanner.getChildren().addAll(spamBannerText, unspamBtn);
        setVisibleManaged(spamBanner, false);

        copilotBar.getStyleClass().add("banner-info");
        copilotBar.setAlignment(Pos.CENTER_LEFT);
        copilotText.setWrapText(true);
        HBox.setHgrow(copilotText, Priority.ALWAYS);
        Button insertCopilot = new Button("Chèn gợi ý");
        insertCopilot.getStyleClass().add("btn-secondary");
        insertCopilot.setOnAction(e -> {
            if (!latestCopilotDraft.isBlank()) {
                inputField.setText(latestCopilotDraft);
                inputField.requestFocus();
                inputField.positionCaret(inputField.getText().length());
            }
        });
        copilotBar.getChildren().addAll(copilotText, insertCopilot);
        setVisibleManaged(copilotBar, false);

        top.getChildren().addAll(titleRow, lockBar, spamBanner, copilotBar);
        return top;
    }

    private ScrollPane buildMessageArea() {
        messagesContainer.setPadding(new Insets(16));
        messagesContainer.setFillWidth(true);
        scrollPane.setFitToWidth(true);
        scrollPane.setContent(messagesContainer);
        return scrollPane;
    }

    private VBox buildComposerArea() {
        VBox bottom = new VBox(8);
        bottom.setPadding(new Insets(10, 16, 12, 16));
        bottom.setStyle("-fx-background-color: #FFFFFF; -fx-border-color: #E2E8F0; -fx-border-width: 1 0 0 0;");

        // Advisory banner (profanity block / sensitive OTP warning)
        advisoryHeadline.setStyle("-fx-font-weight: bold;");
        advisorySuggestion.setWrapText(true);
        advisorySuggestion.getStyleClass().add("caption");
        rewritePoliteBtn.getStyleClass().add("btn-secondary");
        rewritePoliteBtn.setOnAction(e -> requestAiRewrite());
        applyLocalSuggestionBtn.getStyleClass().add("btn-ghost");
        applyLocalSuggestionBtn.setOnAction(e -> {
            String s = advisorySuggestion.getText().replace("Gợi ý lịch sự: ", "").trim();
            if (!s.isBlank()) {
                inputField.setText(s);
                inputField.positionCaret(s.length());
            }
        });
        HBox advActions = new HBox(8, rewritePoliteBtn, applyLocalSuggestionBtn);
        advisoryBanner.getChildren().addAll(advisoryHeadline, advisorySuggestion, advActions);
        setVisibleManaged(advisoryBanner, false);

        // File upload progress bar
        uploadProgress.setPrefWidth(180);
        uploadLabel.getStyleClass().add("caption");
        uploadBar.setAlignment(Pos.CENTER_LEFT);
        uploadBar.getChildren().addAll(uploadProgress, uploadLabel);
        setVisibleManaged(uploadBar, false);

        inputField.setPromptText("Nhập tin nhắn phản hồi...");
        HBox.setHgrow(inputField, Priority.ALWAYS);
        inputField.textProperty().addListener((obs, oldV, newV) -> evaluateDraftLive(newV));
        inputField.setOnAction(e -> sendCurrentMessage());

        attachBtn.getStyleClass().add("btn-ghost");
        attachBtn.setOnAction(e -> chooseAndUploadFile());

        sendBtn.getStyleClass().add("btn-primary");
        sendBtn.setOnAction(e -> sendCurrentMessage());

        HBox row = new HBox(8, attachBtn, inputField, sendBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        bottom.getChildren().addAll(advisoryBanner, uploadBar, row);
        return bottom;
    }

    public ConversationItem getCurrentConversation() {
        return currentConv;
    }

    public void showConversation(ConversationItem conv) {
        this.currentConv = conv;
        if (conv == null) {
            convTitle.setText("Chọn một hội thoại để bắt đầu");
            setVisibleManaged(topicChip, false);
            setVisibleManaged(lockChip, false);
            lockBar.getChildren().clear();
            setVisibleManaged(spamBanner, false);
            setVisibleManaged(copilotBar, false);
            messages.clear();
            messagesContainer.getChildren().clear();
            return;
        }
        renderHeader(conv);
        messages.clear();
        messagesContainer.getChildren().setAll(new Label("Đang tải lịch sử tin nhắn...") {{ getStyleClass().add("muted"); }});
        new Thread(() -> {
            List<ChatMessageItem> loaded = apiClient.fetchMessages(conv.id());
            Platform.runLater(() -> {
                if (currentConv == null || !currentConv.id().equals(conv.id())) return;
                messages.clear();
                messages.addAll(loaded);
                renderMessages();
            });
        }, "pulsedesk-load-msgs").start();
    }

    public void appendIncomingMessage(ChatMessageItem msg) {
        if (currentConv == null || !currentConv.id().equals(msg.conversationId())) return;
        for (ChatMessageItem existing : messages) {
            if (existing.id() != null && !existing.id().isBlank() && existing.id().equals(msg.id())) {
                return;
            }
        }
        messages.add(msg);
        renderMessages();
        if (session.isStaffOrAdmin() && msg.isCustomer() && ConversationItem.isSupportConversation(currentConv.id())) {
            fetchCopilotForMessage(msg.content());
        }
    }

    public void updateConversationLock(SupportLockDto lock) {
        if (currentConv == null || !currentConv.id().equals(lock.conversationId())) return;
        currentConv = currentConv.withLock(lock);
        renderHeader(currentConv);
    }

    public void updateSpamStatus(String convId, boolean isSpam, String reason, int score) {
        if (currentConv == null || !currentConv.id().equals(convId)) return;
        currentConv = currentConv.withSpam(isSpam, reason, score);
        renderHeader(currentConv);
    }

    public void insertDraftText(String text) {
        if (text == null || text.isBlank()) return;
        inputField.setText(text);
        inputField.requestFocus();
        inputField.positionCaret(text.length());
    }

    public void showTransientError(String message) {
        advisoryBanner.getStyleClass().setAll("banner-danger");
        advisoryHeadline.setText(message);
        advisoryHeadline.setStyle("-fx-font-weight: bold; -fx-text-fill: #B91C1C;");
        advisorySuggestion.setText("");
        setVisibleManaged(rewritePoliteBtn, false);
        setVisibleManaged(applyLocalSuggestionBtn, false);
        setVisibleManaged(advisoryBanner, true);
    }

    private void renderHeader(ConversationItem conv) {
        convTitle.setText(conv.title());
        String topic = conv.issueType() == null || conv.issueType().isBlank() ? "Tư vấn chung" : conv.issueType();
        topicChip.setText(topic);
        setVisibleManaged(topicChip, true);

        SupportLockDto lock = conv.lockRecord();
        if (lock != null && ConversationItem.isSupportConversation(conv.id())) {
            String owner = lock.assignedStaffName().isBlank() ? "" : " • " + lock.assignedStaffName();
            lockChip.setText(lock.stateLabelVi() + owner);
            lockChip.getStyleClass().setAll(switch (lock.lockState().toUpperCase()) {
                case "ASSIGNED" -> "chip-blue";
                case "RESOLVED" -> "chip-green";
                default -> "chip-amber";
            });
            setVisibleManaged(lockChip, true);
        } else {
            setVisibleManaged(lockChip, false);
        }

        lockBar.getChildren().clear();
        boolean isSupport = ConversationItem.isSupportConversation(conv.id());
        if (session.isStaffOrAdmin() && isSupport) {
            Button claimBtn = smallBtn("Tiếp nhận", "btn-primary", () -> runSupportAction("claim"));
            Button releaseBtn = smallBtn("Nhả khóa", "btn-ghost", () -> runSupportAction("release"));
            Button transferBtn = smallBtn("Chuyển giao", "btn-ghost", this::openTransferDialog);
            Button resolveBtn = smallBtn("Hoàn tất", "btn-success", () -> runSupportAction("resolve"));
            Button copilotBtn = smallBtn("Gợi ý trả lời AI", "btn-secondary", this::triggerManualCopilot);
            Button invoiceBtn = smallBtn("Hóa đơn PDF", "btn-secondary", this::openInvoiceDialog);
            Button spamBtn = smallBtn(conv.spam() ? "Bỏ Spam" : "Đánh dấu Spam",
                    conv.spam() ? "btn-success" : "btn-danger-soft", () -> toggleSpam(!conv.spam()));
            lockBar.getChildren().addAll(claimBtn, releaseBtn, transferBtn, resolveBtn, copilotBtn, invoiceBtn, spamBtn);
            setVisibleManaged(lockBar, true);
        } else {
            setVisibleManaged(lockBar, false);
        }

        if (conv.spam() && session.isStaffOrAdmin()) {
            spamBannerText.setText("Hội thoại đang nằm trong Mục Spam" +
                    (conv.spamReason().isBlank() ? "" : " — Lý do: " + conv.spamReason()));
            setVisibleManaged(spamBanner, true);
        } else {
            setVisibleManaged(spamBanner, false);
        }
    }

    private void renderMessages() {
        messagesContainer.getChildren().clear();
        if (messages.isEmpty()) {
            Label empty = new Label("Chưa có tin nhắn nào. Hãy gửi lời chào đầu tiên!");
            empty.getStyleClass().add("muted");
            messagesContainer.getChildren().add(empty);
            return;
        }
        String myKey = session.canonicalKey();
        for (ChatMessageItem msg : messages) {
            if (msg.isSystem()) {
                HBox wrap = new HBox();
                wrap.setAlignment(Pos.CENTER);
                Label lbl = new Label(msg.content());
                lbl.getStyleClass().add("caption");
                lbl.setWrapText(true);
                HBox pill = new HBox(lbl);
                pill.getStyleClass().add("bubble-system");
                wrap.getChildren().add(pill);
                messagesContainer.getChildren().add(wrap);
                continue;
            }

            boolean isMine = isMessageFromMe(msg, myKey);
            VBox bubble = new VBox(4);
            bubble.setMaxWidth(540);
            bubble.getStyleClass().add(isMine ? "bubble-self" : "bubble-other");

            String displaySender = (session.isCustomer() && !msg.isCustomer())
                    ? (msg.customerFacingName().isBlank() ? "Nhân viên tư vấn khách hàng" : msg.customerFacingName())
                    : (msg.senderName().isBlank() ? (msg.isCustomer() ? "Khách hàng" : "Nhân viên") : msg.senderName());
            Label meta = new Label(displaySender + (msg.timestamp().isBlank() ? "" : " • " + msg.timestamp()));
            meta.setStyle(isMine
                    ? "-fx-font-size: 10.5px; -fx-text-fill: rgba(255,255,255,0.82);"
                    : "-fx-font-size: 10.5px; -fx-text-fill: #64748B;");
            bubble.getChildren().add(meta);

            if (msg.content() != null && !msg.content().isBlank()) {
                Label text = new Label(msg.content());
                text.setWrapText(true);
                text.setStyle(isMine ? "-fx-text-fill: #FFFFFF;" : "-fx-text-fill: #0F172A;");
                bubble.getChildren().add(text);
            }

            if (msg.attachment() != null && !msg.attachment().fileName().isBlank()) {
                bubble.getChildren().add(buildAttachmentCard(msg.attachment(), isMine));
            }

            HBox row = new HBox(bubble);
            row.setAlignment(isMine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
            messagesContainer.getChildren().add(row);
        }
        Platform.runLater(() -> scrollPane.setVvalue(1.0));
    }

    private VBox buildAttachmentCard(ChatMessageItem.AttachmentItem att, boolean isMine) {
        VBox card = new VBox(5);
        card.setPadding(new Insets(8, 10, 8, 10));
        card.setStyle(isMine
                ? "-fx-background-color: rgba(255,255,255,0.18); -fx-background-radius: 9;"
                : "-fx-background-color: #F8FAFC; -fx-background-radius: 9; -fx-border-color: #CBD5E1; -fx-border-radius: 9;");

        Label name = new Label("📎 " + att.fileName());
        name.setStyle(isMine ? "-fx-font-weight: bold; -fx-text-fill: #FFFFFF;" : "-fx-font-weight: bold; -fx-text-fill: #0F172A;");
        name.setWrapText(true);

        String hashTag = (att.sha256() == null || att.sha256().isBlank()) ? "Đã xác minh toàn vẹn"
                : "SHA-256: " + (att.sha256().length() > 16 ? att.sha256().substring(0, 16) + "…" : att.sha256());
        Label info = new Label(att.fileSize() + " • " + hashTag);
        info.setStyle(isMine ? "-fx-font-size: 10.5px; -fx-text-fill: #E0F2FE;" : "-fx-font-size: 10.5px; -fx-text-fill: #059669;");

        HBox actions = new HBox(6);
        File local = FileTransferClient.resolveLocalFile(att);
        Button openBtn = new Button(local != null ? "Mở tệp" : "Tải tệp");
        openBtn.getStyleClass().add(isMine ? "btn-ghost" : "btn-secondary");
        openBtn.setOnAction(e -> {
            File existing = FileTransferClient.resolveLocalFile(att);
            if (existing != null) {
                FileTransferClient.openWithSystem(existing);
                return;
            }
            if (att.fileId() == null || att.fileId().isBlank()) {
                showTransientError("Tệp này chưa có mã tải trên máy chủ.");
                return;
            }
            openBtn.setDisable(true);
            setVisibleManaged(uploadBar, true);
            uploadLabel.setText("Đang tải " + att.fileName() + "...");
            new Thread(() -> {
                try {
                    File downloaded = FileTransferClient.downloadFile(att.fileId(), FileTransferClient.defaultDownloadDir(), p ->
                            Platform.runLater(() -> {
                                uploadProgress.setProgress(p.percent() / 100.0);
                                uploadLabel.setText("Đang tải " + p.fileName() + " (" + p.percent() + "%)");
                            }));
                    Platform.runLater(() -> {
                        openBtn.setDisable(false);
                        openBtn.setText("Mở tệp");
                        setVisibleManaged(uploadBar, false);
                        FileTransferClient.openWithSystem(downloaded);
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        openBtn.setDisable(false);
                        setVisibleManaged(uploadBar, false);
                        showTransientError("Không tải được tệp: " + ex.getMessage());
                    });
                }
            }, "pulsedesk-dl").start();
        });
        actions.getChildren().add(openBtn);
        card.getChildren().addAll(name, info, actions);
        return card;
    }

    private void evaluateDraftLive(String text) {
        if (currentConv == null) return;
        boolean isSupport = ConversationItem.isSupportConversation(currentConv.id());
        ClientSafetyFilter.Advisory adv = ClientSafetyFilter.evaluate(text, session.isCustomer(), isSupport);
        currentAdvisoryBlocks = adv.shouldBlockSend();
        sendBtn.setDisable(adv.shouldBlockSend());

        if (adv.severity() == ClientSafetyFilter.Severity.NONE) {
            setVisibleManaged(advisoryBanner, false);
            return;
        }
        if (adv.severity() == ClientSafetyFilter.Severity.WARNING) {
            advisoryBanner.getStyleClass().setAll("banner-danger");
            advisoryHeadline.setText(adv.headline());
            advisoryHeadline.setStyle("-fx-font-weight: bold; -fx-text-fill: #B91C1C;");
            advisorySuggestion.setText("Gợi ý lịch sự: " + adv.suggestion());
            setVisibleManaged(rewritePoliteBtn, session.isStaffOrAdmin());
            setVisibleManaged(applyLocalSuggestionBtn, true);
        } else {
            advisoryBanner.getStyleClass().setAll("banner-warning");
            advisoryHeadline.setText(adv.headline());
            advisoryHeadline.setStyle("-fx-font-weight: bold; -fx-text-fill: #B45309;");
            advisorySuggestion.setText(adv.suggestion());
            setVisibleManaged(rewritePoliteBtn, false);
            setVisibleManaged(applyLocalSuggestionBtn, false);
        }
        setVisibleManaged(advisoryBanner, true);
    }

    private void requestAiRewrite() {
        String draft = inputField.getText().trim();
        if (draft.isEmpty()) return;
        rewritePoliteBtn.setDisable(true);
        rewritePoliteBtn.setText("Đang viết lại...");
        new Thread(() -> {
            String rewritten = apiClient.rewritePolite(draft);
            Platform.runLater(() -> {
                rewritePoliteBtn.setDisable(false);
                rewritePoliteBtn.setText("AI viết lại lịch sự");
                inputField.setText(rewritten);
                inputField.positionCaret(rewritten.length());
            });
        }, "pulsedesk-rewrite").start();
    }

    private void sendCurrentMessage() {
        if (currentConv == null) return;
        String text = inputField.getText().trim();
        if (text.isEmpty() || currentAdvisoryBlocks) return;

        String msgId = "msg_" + UUID.randomUUID().toString().substring(0, 10);
        inputField.clear();
        ChatMessageItem optimistic = new ChatMessageItem(
                msgId,
                currentConv.id(),
                session.canonicalKey(),
                session.bestDisplayName(),
                session.isCustomer() ? session.bestDisplayName() : "Nhân viên tư vấn khách hàng",
                session.isCustomer() ? "CUSTOMER" : "STAFF",
                text,
                new SimpleDateFormat("HH:mm").format(new Date()),
                null
        );
        messages.add(optimistic);
        renderMessages();

        final ConversationItem convSnapshot = currentConv;
        new Thread(() -> {
            boolean sentTcp = tcpClient.sendChatMessage(msgId, convSnapshot.id(), session, text, null);
            if (!sentTcp) {
                var res = apiClient.sendMessageHttp(convSnapshot.id(), msgId, session, text, null);
                if (!res.success()) {
                    Platform.runLater(() -> {
                        messages.removeIf(m -> msgId.equals(m.id()));
                        renderMessages();
                        showTransientError(res.message());
                    });
                }
            }
            Platform.runLater(onRefreshSidebar);
        }, "pulsedesk-send").start();
    }

    private void chooseAndUploadFile() {
        if (currentConv == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Chọn tệp đính kèm (tối đa 25 MB)");
        File file = chooser.showOpenDialog(ownerStage);
        if (file == null) return;

        final ConversationItem convSnapshot = currentConv;
        attachBtn.setDisable(true);
        setVisibleManaged(uploadBar, true);
        uploadProgress.setProgress(0);
        uploadLabel.setText("Đang kiểm tra tệp " + file.getName() + "...");

        new Thread(() -> {
            try {
                ChatMessageItem.AttachmentItem att = FileTransferClient.uploadFile(
                        file, convSnapshot.id(), session.canonicalKey(), session.bestDisplayName(),
                        convSnapshot.customerId(), convSnapshot.isGroup(),
                        p -> Platform.runLater(() -> {
                            uploadProgress.setProgress(p.percent() / 100.0);
                            uploadLabel.setText("Đang gửi " + p.fileName() + " (" + p.percent() + "%)");
                        })
                );
                String msgId = "file_" + UUID.randomUUID().toString().substring(0, 8);
                String caption = "Đã gửi tệp đính kèm: " + file.getName();
                boolean sentTcp = tcpClient.sendChatMessage(msgId, convSnapshot.id(), session, caption, att);
                if (!sentTcp) {
                    apiClient.sendMessageHttp(convSnapshot.id(), msgId, session, caption, att);
                }
                ChatMessageItem localMsg = new ChatMessageItem(
                        msgId, convSnapshot.id(), session.canonicalKey(), session.bestDisplayName(),
                        session.isCustomer() ? session.bestDisplayName() : "Nhân viên tư vấn khách hàng",
                        session.isCustomer() ? "CUSTOMER" : "STAFF", caption,
                        new SimpleDateFormat("HH:mm").format(new Date()), att
                );
                Platform.runLater(() -> {
                    attachBtn.setDisable(false);
                    setVisibleManaged(uploadBar, false);
                    appendIncomingMessage(localMsg);
                    onRefreshSidebar.run();
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    attachBtn.setDisable(false);
                    setVisibleManaged(uploadBar, false);
                    showTransientError(ex.getMessage());
                });
            }
        }, "pulsedesk-upload").start();
    }

    private void runSupportAction(String action) {
        if (currentConv == null) return;
        final String convId = currentConv.id();
        new Thread(() -> {
            PulseApiClient.ActionResponse res = switch (action) {
                case "claim" -> apiClient.claimConversation(convId, session);
                case "release" -> apiClient.releaseConversation(convId, session);
                case "resolve" -> apiClient.resolveConversation(convId, session);
                default -> new PulseApiClient.ActionResponse(false, "", "", null);
            };
            Platform.runLater(() -> {
                if (res.lock() != null) updateConversationLock(res.lock());
                if (!res.success() && !res.message().isBlank()) showTransientError(res.message());
                onRefreshSidebar.run();
            });
        }, "pulsedesk-lock-action").start();
    }

    private void openTransferDialog() {
        if (currentConv == null) return;
        new Thread(() -> {
            List<RegisteredUserDto> users = apiClient.fetchUsers().stream()
                    .filter(u -> ("STAFF".equalsIgnoreCase(u.normalizedRole()) || "ADMIN".equalsIgnoreCase(u.normalizedRole()))
                            && !u.canonicalKey().equalsIgnoreCase(session.canonicalKey()))
                    .toList();
            Platform.runLater(() -> {
                if (users.isEmpty()) {
                    showTransientError("Chưa có đồng nghiệp trực tuyến khác để chuyển giao.");
                    return;
                }
                List<String> choices = users.stream().map(u -> u.bestDisplayName() + " (" + u.canonicalKey() + ")").toList();
                ChoiceDialog<String> dlg = new ChoiceDialog<>(choices.get(0), choices);
                dlg.setTitle("Chuyển giao hội thoại");
                dlg.setHeaderText("Chọn nhân viên tiếp nhận hội thoại này");
                dlg.setContentText("Đồng nghiệp:");
                dlg.showAndWait().ifPresent(sel -> {
                    int idx = choices.indexOf(sel);
                    if (idx >= 0) {
                        String targetId = users.get(idx).canonicalKey();
                        new Thread(() -> {
                            var res = apiClient.transferConversation(currentConv.id(), session, targetId);
                            Platform.runLater(() -> {
                                if (res.lock() != null) updateConversationLock(res.lock());
                                if (!res.success()) showTransientError(res.message());
                                onRefreshSidebar.run();
                            });
                        }, "pulsedesk-transfer").start();
                    }
                });
            });
        }, "pulsedesk-transfer-users").start();
    }

    private void toggleSpam(boolean markSpam) {
        if (currentConv == null) return;
        final String convId = currentConv.id();
        new Thread(() -> {
            boolean ok = markSpam ? apiClient.markSpam(convId, "Nhân viên đánh dấu thủ công") : apiClient.unmarkSpam(convId);
            if (ok) {
                Platform.runLater(() -> {
                    updateSpamStatus(convId, markSpam, markSpam ? "Nhân viên đánh dấu thủ công" : "", markSpam ? 100 : 0);
                    onRefreshSidebar.run();
                });
            }
        }, "pulsedesk-spam").start();
    }

    private void triggerManualCopilot() {
        String lastCustomerMsg = messages.stream()
                .filter(ChatMessageItem::isCustomer)
                .map(ChatMessageItem::content)
                .filter(s -> s != null && !s.isBlank())
                .reduce((a, b) -> b)
                .orElse("Khách hàng cần hỗ trợ tư vấn.");
        fetchCopilotForMessage(lastCustomerMsg);
    }

    private void fetchCopilotForMessage(String customerMsg) {
        if (currentConv == null || customerMsg == null || customerMsg.isBlank()) return;
        final ConversationItem snap = currentConv;
        copilotText.setText("Đang tạo gợi ý trả lời...");
        setVisibleManaged(copilotBar, true);
        new Thread(() -> {
            CopilotSuggestionDto sug = apiClient.copilotSuggest(snap.id(), customerMsg, snap.issueType(), session);
            Platform.runLater(() -> {
                if (sug != null && sug.suggestion() != null && !sug.suggestion().isBlank()) {
                    latestCopilotDraft = sug.suggestion();
                    copilotText.setText("Gợi ý AI: " + sug.suggestion()
                            + (sug.sourceLabel().isBlank() ? "" : "  [" + sug.sourceLabel() + "]"));
                    setVisibleManaged(copilotBar, true);
                } else {
                    setVisibleManaged(copilotBar, false);
                }
            });
        }, "pulsedesk-copilot").start();
    }

    private void openInvoiceDialog() {
        if (currentConv == null) return;
        StringBuilder sb = new StringBuilder();
        for (ChatMessageItem m : messages) {
            sb.append(m.senderName()).append(": ").append(m.content()).append('\n');
        }
        new InvoiceWorkflowDialog(ownerStage, apiClient, session, currentConv, sb.toString(), () -> {
            showConversation(currentConv);
            onRefreshSidebar.run();
        }).show();
    }

    private boolean isMessageFromMe(ChatMessageItem msg, String myKey) {
        if (msg.senderId() != null && !msg.senderId().isBlank() && msg.senderId().equalsIgnoreCase(myKey)) {
            return true;
        }
        if (msg.senderName() != null && msg.senderName().equalsIgnoreCase(session.bestDisplayName())) {
            return true;
        }
        return session.isCustomer() && msg.isCustomer();
    }

    private static Button smallBtn(String text, String styleClass, Runnable onClick) {
        Button b = new Button(text);
        b.getStyleClass().add(styleClass);
        b.setStyle("-fx-font-size: 11.5px; -fx-padding: 4 10;");
        b.setOnAction(e -> onClick.run());
        return b;
    }

    private static void setVisibleManaged(javafx.scene.Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }
}
