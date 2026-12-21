package com.pulsedesk.client.ui;

import com.pulsedesk.client.model.*;
import com.pulsedesk.client.service.ClientSafetyFilter;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.LocalClientConfig;
import com.pulsedesk.client.service.PulseApiClient;
import com.pulsedesk.client.service.PulseTcpClient;
import com.pulsedesk.client.service.ServerEndpointConfig;
import com.pulsedesk.client.service.VietnameseTelexIme;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.DoubleBinding;
import javafx.event.EventHandler;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Popup;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Khung chat thời gian thực kiểu Zalo kính mờ:
 * - Header 64px tối giản (Avatar + Tên + Trạng thái; bên phải: Trợ lý AI và nút ⋯ mở thông tin hội thoại).
 * - Thanh tìm kiếm tin nhắn nội tuyến, banner Spam, thanh đề xuất tin nhắn theo Trí nhớ AI trên khung soạn tin.
 * - Chatbox Trợ lý AI tích hợp ngay bên phải từng đoạn chat (hỗ trợ lệnh @ai) & tự động học Trí nhớ AI.
 * - Thanh soạn tin nổi (floating glass composer) kèm kiểm duyệt ngôn từ & AI viết lại lịch sự.
 */
public class ChatPaneView extends BorderPane {

    public static final String KEY_PINNED = "pinned.conversations";
    public static final String KEY_MUTED = "muted.conversations";
    public static final String KEY_ENTER_TO_SEND = "pref.enterToSend";
    public static final String KEY_AUTO_COPILOT = "pref.autoCopilot";
    public static final String KEY_SOUND_NOTIF = "pref.soundNotification";
    public static final String KEY_CHAT_FONT_SIZE = "pref.chatFontSize";

    private final Stage ownerStage;
    private UserSession session;
    private final PulseApiClient apiClient;
    private final PulseTcpClient tcpClient;
    private final Runnable onRefreshSidebar;
    private final Supplier<List<RegisteredUserDto>> directoryUsersSupplier;
    private final Runnable onSidebarFilterChanged;
    private final Consumer<String> onConversationRemoved;
    private final Supplier<List<ConversationItem>> conversationsSupplier;

    private ConversationItem currentConv;
    private final List<ChatMessageItem> messages = new ArrayList<>();
    private final Set<String> rejectedMessageIds = new LinkedHashSet<>();
    private final List<VBox> renderedBubbles = new ArrayList<>();
    private final List<Integer> searchMatchIndices = new ArrayList<>();
    private int currentMatchCursor = -1;

    private final BorderPane chatMain = new BorderPane();
    private final VBox chatHeaderBox = new VBox(8);
    private boolean narrowChatMode = false;

    private final StackPane headerAvatarSlot = new StackPane();
    private final Label convTitle = new Label("Chọn một hội thoại để bắt đầu");
    private final Label topicChip = new Label("");
    private final Label lockChip = new Label("");
    private final Label pinnedChip = new Label("Đã ghim");
    private final Label mutedChip = new Label("Im lặng");
    private final HBox headerActions = new HBox(7);

    private final HBox searchInChatBar = new HBox(8);
    private final TextField searchInChatField = new TextField();
    private final Label searchMatchLabel = new Label("0/0");
    private java.util.function.Consumer<com.pulsedesk.client.model.AiAnswerDto.Citation> onOpenSourceCitation;
    private String pendingJumpConvId = "";
    private String pendingJumpMsgId = "";
    private String pendingJumpSnippet = "";

    private enum RightPanelMode { NONE, INFO, AI_BOX }

    private record AiBoxEntry(
            boolean fromUser,
            String text,
            List<AiAnswerDto.Citation> citations,
            double confidence,
            boolean error
    ) {}

    private record MentionCandidate(
            String insertToken,
            String displayName,
            String subtitle,
            String badge,
            boolean isAi,
            boolean isAll
    ) {}

    private static final Pattern AI_MENTION_PATTERN = Pattern.compile("(?i)(?:^|\\s)@ai(?=$|\\s|[,.:;!?])");
    private static final Pattern MENTION_TOKEN_PATTERN = Pattern.compile("@[\\p{L}\\p{N}_.-]+");

    private final Popup mentionPopup = new Popup();
    private final VBox mentionPopupBox = new VBox(2);
    private final List<MentionCandidate> activeMentionCandidates = new ArrayList<>();
    private int mentionSelectedIndex = 0;
    private int mentionTokenStart = -1;

    private final HBox spamBanner = new HBox(10);
    private final Label spamBannerText = new Label("");
    private final VBox smartSuggestBar = new VBox(6);
    private final Label smartSuggestStatusLbl = new Label("");
    private final VBox smartSuggestList = new VBox(5);

    private final VBox messagesContainer = new VBox(10);
    private final ScrollPane scrollPane = new ScrollPane(messagesContainer);
    private final DoubleBinding bubbleMaxWidth = Bindings.createDoubleBinding(
            () -> {
                double w = scrollPane.getWidth();
                return w <= 0 ? 460.0 : ResponsiveLayout.clamp(Math.min(w * 0.70, w - 155.0), 160.0, 720.0);
            },
            scrollPane.widthProperty()
    );

    private final VBox advisoryBanner = new VBox(5);
    private final Label advisoryHeadline = new Label("");
    private final Label advisorySuggestion = new Label("");
    private final Button advisoryCloseBtn = new Button();
    private final Button rewritePoliteBtn = new Button("AI viết lại lịch sự");
    private final Button applyLocalSuggestionBtn = new Button("Dùng câu gợi ý");

    private final HBox pendingFileBar = new HBox(10);
    private final Label pendingFileNameLbl = new Label("");
    private final Label pendingFileSizeLbl = new Label("");
    private File pendingAttachmentFile = null;

    private final HBox pinnedMsgBanner = new HBox(8);
    private final Label pinnedMsgBannerText = new Label("");
    private ChatMessageItem activePinnedMsg = null;

    private final HBox replyPreviewBar = new HBox(8);
    private final Label replyPreviewTitle = new Label("");
    private final Label replyPreviewSnippet = new Label("");
    private ChatMessageItem replyingToMsg = null;

    private final HBox composerLockBanner = new HBox(8);
    private final Label composerLockLabel = new Label("");
    private boolean composerLockedByGroup = false;

    private final HBox uploadBar = new HBox(8);
    private final ProgressBar uploadProgress = new ProgressBar(0);
    private final Label uploadLabel = new Label("");

    private final TextField inputField = new TextField();
    private final Button sendBtn = new Button("Gửi");
    private final Button attachBtn = new Button();

    private final VBox infoDrawer = new VBox();
    private final Label infoDrawerTitle = new Label("Thông tin hội thoại");
    private final VBox infoDrawerContent = new VBox(10);
    private final VBox aiBoxPanel = new VBox();
    private final VBox aiBoxMessages = new VBox(8);
    private final ScrollPane aiBoxScroll = new ScrollPane(aiBoxMessages);
    private final TextField aiBoxInput = new TextField();
    private final Button aiBoxSendBtn = new Button("Gửi");
    private final Label aiBoxStatusLbl = new Label("");
    private final Map<String, List<AiBoxEntry>> aiHistoryByConv = new HashMap<>();
    private RightPanelMode rightPanelMode = RightPanelMode.NONE;
    private boolean showAllDrawerMembers = false;
    private boolean aiBoxBusy = false;

    private boolean currentAdvisoryBlocks = false;
    private boolean enterToSend = true;
    private boolean uploadingFile = false;
    private Runnable activeMessageMenuDismiss = null;

    public ChatPaneView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Runnable onRefreshSidebar
    ) {
        this(ownerStage, session, apiClient, tcpClient, onRefreshSidebar, List::of, () -> {}, id -> {});
    }

    public ChatPaneView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Runnable onRefreshSidebar,
            Supplier<List<RegisteredUserDto>> directoryUsersSupplier,
            Runnable onSidebarFilterChanged,
            Consumer<String> onConversationRemoved
    ) {
        this(ownerStage, session, apiClient, tcpClient, onRefreshSidebar, directoryUsersSupplier,
                onSidebarFilterChanged, onConversationRemoved, List::of);
    }

    public ChatPaneView(
            Stage ownerStage,
            UserSession session,
            PulseApiClient apiClient,
            PulseTcpClient tcpClient,
            Runnable onRefreshSidebar,
            Supplier<List<RegisteredUserDto>> directoryUsersSupplier,
            Runnable onSidebarFilterChanged,
            Consumer<String> onConversationRemoved,
            Supplier<List<ConversationItem>> conversationsSupplier
    ) {
        this.ownerStage = ownerStage;
        this.session = session;
        this.apiClient = apiClient;
        this.tcpClient = tcpClient;
        this.onRefreshSidebar = onRefreshSidebar != null ? onRefreshSidebar : () -> {};
        this.directoryUsersSupplier = directoryUsersSupplier != null ? directoryUsersSupplier : List::of;
        this.onSidebarFilterChanged = onSidebarFilterChanged != null ? onSidebarFilterChanged : () -> {};
        this.onConversationRemoved = onConversationRemoved != null ? onConversationRemoved : id -> {};
        this.conversationsSupplier = conversationsSupplier != null ? conversationsSupplier : List::of;

        this.enterToSend = ServerEndpointConfig.getLocalConfig().getBoolean(KEY_ENTER_TO_SEND, true);

        setStyle("-fx-background-color: transparent;");
        setMinSize(0, 0);
        chatMain.setStyle("-fx-background-color: transparent;");
        chatMain.setMinSize(0, 0);
        VBox floatingHeader = buildHeader();
        BorderPane.setMargin(floatingHeader, new Insets(0, 0, 6, 0));
        VBox floatingComposer = buildComposerArea();
        BorderPane.setMargin(floatingComposer, new Insets(6, 0, 0, 0));
        chatMain.setTop(floatingHeader);
        chatMain.setCenter(buildMessageAreaWithEdgeFade());
        chatMain.setBottom(floatingComposer);
        setCenter(chatMain);
        buildInfoDrawer();
        buildAiBoxPanel();
        setRight(null);
        widthProperty().addListener((obs, oldV, newV) -> applyResponsivePaneLayout(newV.doubleValue()));
        Platform.runLater(() -> applyResponsivePaneLayout(getWidth()));
    }

    public void toggleAiBox() {
        setRightPanelMode(rightPanelMode == RightPanelMode.AI_BOX ? RightPanelMode.NONE : RightPanelMode.AI_BOX);
    }

    public void applyThemeColors() {
        boolean dark = GlassThemeManager.getState().effectiveDark();
        String iconHex = dark ? "#E2E8F0" : "#334155";
        attachBtn.setGraphic(UiKit.iconBox(UiKit.ICON_ATTACH, 18, iconHex));
        if (currentConv != null) {
            renderHeader(currentConv);
        }
        renderMessages();
        if (rightPanelMode == RightPanelMode.INFO) {
            renderInfoDrawer();
        } else if (rightPanelMode == RightPanelMode.AI_BOX) {
            renderAiBox();
        }
    }

    public void updateSession(UserSession updated) {
        if (updated == null) return;
        this.session = updated;
        if (currentConv != null) {
            renderHeader(currentConv);
            renderMessages();
        }
    }

    public void applyPreferences() {
        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        this.enterToSend = cfg.getBoolean(KEY_ENTER_TO_SEND, true);
        inputField.setPromptText(enterToSend
                ? "Nhập tin nhắn... (gõ @ để nhắc tên hoặc @AI hỏi nhóm)"
                : "Nhập tin nhắn... (gõ @ nhắc tên / @AI, bấm Gửi)");
        if (currentConv != null) {
            renderMessages();
        }
    }

    private VBox buildHeader() {
        chatHeaderBox.getStyleClass().add("glass-header");
        chatHeaderBox.setPadding(new Insets(12, 18, 12, 18));

        HBox mainRow = new HBox(12);
        mainRow.setAlignment(Pos.CENTER_LEFT);
        headerAvatarSlot.getChildren().setAll(UiKit.createAvatar("P", 40, true));

        VBox titleCol = new VBox(3);
        titleCol.setMinWidth(0);
        HBox.setHgrow(titleCol, Priority.ALWAYS);
        convTitle.setStyle("-fx-font-size: 1.154em; -fx-font-weight: bold;");
        convTitle.getStyleClass().add("lg-text-primary");
        convTitle.setMaxWidth(Double.MAX_VALUE);
        convTitle.setTextOverrun(OverrunStyle.ELLIPSIS);
        topicChip.getStyleClass().add("chip-blue");
        lockChip.getStyleClass().add("chip-slate");
        pinnedChip.getStyleClass().add("chip-amber");
        mutedChip.getStyleClass().add("chip-slate");
        HBox metaRow = new HBox(6, topicChip, lockChip, pinnedChip, mutedChip);
        metaRow.setAlignment(Pos.CENTER_LEFT);
        setVisibleManaged(topicChip, false);
        setVisibleManaged(lockChip, false);
        setVisibleManaged(pinnedChip, false);
        setVisibleManaged(mutedChip, false);
        titleCol.getChildren().addAll(convTitle, metaRow);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.SOMETIMES);
        headerActions.setAlignment(Pos.CENTER_RIGHT);
        headerActions.setMinWidth(Region.USE_PREF_SIZE);

        mainRow.getChildren().addAll(headerAvatarSlot, titleCol, spacer, headerActions);

        // Inline In-Chat Search Bar
        searchInChatBar.getStyleClass().add("banner-info");
        searchInChatBar.setAlignment(Pos.CENTER_LEFT);
        searchInChatBar.setPadding(new Insets(6, 10, 6, 10));
        StackPane sIcon = UiKit.iconBox(UiKit.ICON_SEARCH, 14, "#0055D4");
        searchInChatField.setPromptText("Tìm tin nhắn trong hội thoại...");
        VietnameseTelexIme.install(searchInChatField);
        searchInChatField.setStyle("-fx-padding: 5 10; -fx-background-radius: 8; -fx-border-radius: 8;");
        HBox.setHgrow(searchInChatField, Priority.ALWAYS);
        searchInChatField.textProperty().addListener((obs, o, n) -> performInChatSearch(n));
        searchInChatField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                closeInChatSearch();
            } else if (e.getCode() == KeyCode.ENTER) {
                navigateSearchMatch(e.isShiftDown() ? -1 : 1);
            }
        });
        searchMatchLabel.getStyleClass().add("caption");
        searchMatchLabel.setMinWidth(42);
        searchMatchLabel.setAlignment(Pos.CENTER);

        Button prevBtn = new Button("▲");
        prevBtn.getStyleClass().add("btn-ghost");
        prevBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 4 8;");
        UiKit.installTooltip(prevBtn, "Kết quả trước (Shift+Enter)");
        prevBtn.setOnAction(e -> navigateSearchMatch(-1));

        Button nextBtn = new Button("▼");
        nextBtn.getStyleClass().add("btn-ghost");
        nextBtn.setStyle("-fx-font-size: 0.808em; -fx-padding: 4 8;");
        UiKit.installTooltip(nextBtn, "Kết quả tiếp theo (Enter)");
        nextBtn.setOnAction(e -> navigateSearchMatch(1));

        Button closeSearchBtn = new Button();
        closeSearchBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 13, "#64748B"));
        closeSearchBtn.getStyleClass().add("icon-btn");
        closeSearchBtn.setStyle("-fx-min-width: 26; -fx-min-height: 26; -fx-max-width: 26; -fx-max-height: 26;");
        UiKit.installTooltip(closeSearchBtn, "Đóng tìm kiếm (Esc)");
        closeSearchBtn.setOnAction(e -> closeInChatSearch());

        searchInChatBar.getChildren().addAll(sIcon, searchInChatField, searchMatchLabel, prevBtn, nextBtn, closeSearchBtn);
        setVisibleManaged(searchInChatBar, false);

        // Pinned message banner
        pinnedMsgBanner.getStyleClass().add("pinned-msg-banner");
        pinnedMsgBanner.setAlignment(Pos.CENTER_LEFT);
        StackPane pinIcon = UiKit.iconBox(UiKit.ICON_PIN, 14, "#B45309");
        pinnedMsgBannerText.setStyle("-fx-font-size: 0.923em; -fx-font-weight: bold;");
        pinnedMsgBannerText.getStyleClass().add("lg-text-warning");
        pinnedMsgBannerText.setMaxWidth(Double.MAX_VALUE);
        pinnedMsgBannerText.setTextOverrun(OverrunStyle.ELLIPSIS);
        HBox.setHgrow(pinnedMsgBannerText, Priority.ALWAYS);
        pinnedMsgBanner.setOnMouseClicked(e -> {
            if (activePinnedMsg != null && activePinnedMsg.id() != null) {
                jumpToMessage(activePinnedMsg.id());
            }
        });
        Button unpinBtn = new Button();
        unpinBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 12, "#92400E"));
        unpinBtn.getStyleClass().add("mini-clear-btn");
        UiKit.installTooltip(unpinBtn, "Bỏ ghim tin nhắn");
        unpinBtn.setOnAction(e -> {
            e.consume();
            if (currentConv != null && activePinnedMsg != null) {
                togglePinMessage(activePinnedMsg, false);
            }
        });
        pinnedMsgBanner.getChildren().addAll(pinIcon, pinnedMsgBannerText, unpinBtn);
        setVisibleManaged(pinnedMsgBanner, false);

        // Spam banner
        spamBanner.getStyleClass().add("banner-warning");
        spamBanner.setAlignment(Pos.CENTER_LEFT);
        spamBannerText.setWrapText(true);
        HBox.setHgrow(spamBannerText, Priority.ALWAYS);
        Button unspamBtn = new Button("Khôi phục không phải Spam");
        unspamBtn.getStyleClass().add("btn-success");
        unspamBtn.setOnAction(e -> toggleSpam(false, ""));
        spamBanner.getChildren().addAll(spamBannerText, unspamBtn);
        setVisibleManaged(spamBanner, false);

        chatHeaderBox.getChildren().addAll(mainRow, searchInChatBar, pinnedMsgBanner, spamBanner);
        return chatHeaderBox;
    }

    private StackPane buildMessageAreaWithEdgeFade() {
        messagesContainer.setPadding(new Insets(16, 18, 16, 18));
        messagesContainer.setFillWidth(true);
        messagesContainer.setMinWidth(0);
        scrollPane.setMinSize(0, 0);
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        scrollPane.setContent(messagesContainer);
        scrollPane.vvalueProperty().addListener((obs, oldV, newV) -> closeActiveMessageMenu());
        UiKit.attachAutoScrollToBottom(scrollPane, messagesContainer);

        Region topFade = UiKit.createScrollEdgeFade(true, 18);
        Region bottomFade = UiKit.createScrollEdgeFade(false, 18);
        StackPane.setAlignment(topFade, Pos.TOP_CENTER);
        StackPane.setAlignment(bottomFade, Pos.BOTTOM_CENTER);

        StackPane wrap = new StackPane(scrollPane, topFade, bottomFade);
        wrap.setMinSize(0, 0);
        wrap.setStyle("-fx-background-color: transparent;");
        return wrap;
    }

    private VBox buildComposerArea() {
        VBox bottom = new VBox(8);
        bottom.getStyleClass().add("glass-composer");
        bottom.setPadding(new Insets(10, 16, 12, 16));
        bottom.setMinWidth(0);

        // Thanh đề xuất tin nhắn thông minh theo Trí nhớ AI (nằm ngay trên khung soạn tin)
        smartSuggestBar.getStyleClass().add("ai-suggest-bar");
        smartSuggestBar.setPadding(new Insets(8, 10, 8, 10));
        smartSuggestBar.setMinWidth(0);
        HBox sugHeader = new HBox(6);
        sugHeader.setAlignment(Pos.CENTER_LEFT);
        sugHeader.setMinWidth(0);
        StackPane sugSpark = UiKit.iconBox(UiKit.ICON_AI_SPARKLE, 14, "#0068FF");
        Label sugTitle = new Label("Đề xuất theo Trí nhớ AI");
        sugTitle.setStyle("-fx-font-size: 0.885em; -fx-font-weight: bold;");
        sugTitle.getStyleClass().add("lg-text-accent");
        sugTitle.setMinWidth(0);
        sugTitle.setTextOverrun(OverrunStyle.ELLIPSIS);
        smartSuggestStatusLbl.getStyleClass().add("caption");
        smartSuggestStatusLbl.setMinWidth(0);
        smartSuggestStatusLbl.setTextOverrun(OverrunStyle.ELLIPSIS);
        Region sugSp = new Region();
        HBox.setHgrow(sugSp, Priority.ALWAYS);

        Button refreshSugBtn = new Button();
        refreshSugBtn.setGraphic(UiKit.iconBox(UiKit.ICON_REFRESH, 13, "#475569"));
        refreshSugBtn.getStyleClass().add("icon-btn");
        refreshSugBtn.setStyle("-fx-min-width: 24; -fx-min-height: 24; -fx-max-width: 24; -fx-max-height: 24;");
        UiKit.installTooltip(refreshSugBtn, "Làm mới đề xuất từ Trí nhớ AI");
        refreshSugBtn.setOnAction(e -> triggerManualCopilot());

        Button askAiBtn = new Button("Yêu cầu AI");
        askAiBtn.getStyleClass().add("ai-quick-task-btn");
        askAiBtn.setGraphic(UiKit.iconBox(UiKit.ICON_AI_SPARKLE, 12, "#0055D4"));
        askAiBtn.setMinWidth(Region.USE_PREF_SIZE);
        askAiBtn.setOnAction(e -> setRightPanelMode(RightPanelMode.AI_BOX));

        Button closeSugBtn = new Button();
        closeSugBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 12, "#64748B"));
        closeSugBtn.getStyleClass().add("icon-btn");
        closeSugBtn.setStyle("-fx-min-width: 24; -fx-min-height: 24; -fx-max-width: 24; -fx-max-height: 24;");
        UiKit.installTooltip(closeSugBtn, "Ẩn thanh đề xuất AI");
        closeSugBtn.setOnAction(e -> setVisibleManaged(smartSuggestBar, false));

        sugHeader.getChildren().addAll(sugSpark, sugTitle, smartSuggestStatusLbl, sugSp, refreshSugBtn, askAiBtn, closeSugBtn);
        smartSuggestList.setFillWidth(true);
        smartSuggestList.setMinWidth(0);
        smartSuggestBar.getChildren().addAll(sugHeader, smartSuggestList);
        setVisibleManaged(smartSuggestBar, false);

        advisoryHeadline.setStyle("-fx-font-weight: bold;");
        advisoryHeadline.setWrapText(true);
        HBox.setHgrow(advisoryHeadline, Priority.ALWAYS);
        advisoryCloseBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 12, "#64748B"));
        advisoryCloseBtn.getStyleClass().add("icon-btn");
        advisoryCloseBtn.setStyle("-fx-min-width: 24; -fx-min-height: 24; -fx-max-width: 24; -fx-max-height: 24;");
        UiKit.installTooltip(advisoryCloseBtn, "Đóng thông báo");
        advisoryCloseBtn.setOnAction(e -> setVisibleManaged(advisoryBanner, false));
        HBox advHeadRow = new HBox(8, advisoryHeadline, advisoryCloseBtn);
        advHeadRow.setAlignment(Pos.CENTER_LEFT);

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
        advisoryBanner.getChildren().addAll(advHeadRow, advisorySuggestion, advActions);
        setVisibleManaged(advisoryBanner, false);

        // Thanh trả lời (Reply quote preview)
        replyPreviewBar.getStyleClass().add("reply-preview-bar");
        replyPreviewBar.setAlignment(Pos.CENTER_LEFT);
        StackPane replyIcon = UiKit.iconBox(UiKit.ICON_REPLY, 15, "#0055D4");
        replyPreviewTitle.setStyle("-fx-font-size: 0.885em; -fx-font-weight: bold;");
        replyPreviewTitle.getStyleClass().add("lg-text-accent");
        replyPreviewSnippet.getStyleClass().add("caption");
        replyPreviewSnippet.setTextOverrun(OverrunStyle.ELLIPSIS);
        VBox replyMeta = new VBox(1, replyPreviewTitle, replyPreviewSnippet);
        HBox.setHgrow(replyMeta, Priority.ALWAYS);
        Button cancelReplyBtn = new Button();
        cancelReplyBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 12, "#475569"));
        cancelReplyBtn.getStyleClass().add("mini-clear-btn");
        UiKit.installTooltip(cancelReplyBtn, "Hủy trả lời (Esc)");
        cancelReplyBtn.setOnAction(e -> clearReplyTarget());
        replyPreviewBar.getChildren().addAll(replyIcon, replyMeta, cancelReplyBtn);
        setVisibleManaged(replyPreviewBar, false);

        // Thanh thông báo khóa khung soạn tin khi bị cấm chat / chỉ Admin được gửi
        composerLockBanner.getStyleClass().add("banner-warning");
        composerLockBanner.setAlignment(Pos.CENTER_LEFT);
        composerLockLabel.setStyle("-fx-font-size: 0.923em; -fx-font-weight: bold;");
        composerLockLabel.getStyleClass().add("lg-text-warning");
        composerLockLabel.setWrapText(true);
        HBox.setHgrow(composerLockLabel, Priority.ALWAYS);
        composerLockBanner.getChildren().addAll(UiKit.iconBox(UiKit.ICON_LOCK, 15, "#B45309"), composerLockLabel);
        setVisibleManaged(composerLockBanner, false);

        // Thanh xem trước tệp đã chọn (chỉ tải lên & gửi khi bấm Gửi / Enter)
        pendingFileBar.getStyleClass().add("attachment-preview-bar");
        pendingFileBar.setAlignment(Pos.CENTER_LEFT);
        StackPane fileIcon = UiKit.iconBox(UiKit.ICON_FILE, 18, "#0055D4");
        pendingFileNameLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");
        pendingFileNameLbl.getStyleClass().add("lg-text-primary");
        pendingFileNameLbl.setTextOverrun(OverrunStyle.ELLIPSIS);
        pendingFileSizeLbl.getStyleClass().add("caption");
        VBox fileMeta = new VBox(1, pendingFileNameLbl, pendingFileSizeLbl);
        HBox.setHgrow(fileMeta, Priority.ALWAYS);
        Button clearFileBtn = new Button();
        clearFileBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 12, "#475569"));
        clearFileBtn.getStyleClass().add("mini-clear-btn");
        UiKit.installTooltip(clearFileBtn, "Hủy tệp đính kèm");
        clearFileBtn.setOnAction(e -> clearPendingAttachment());
        pendingFileBar.getChildren().addAll(fileIcon, fileMeta, clearFileBtn);
        setVisibleManaged(pendingFileBar, false);

        uploadProgress.setPrefWidth(190);
        uploadLabel.getStyleClass().add("caption");
        uploadBar.setAlignment(Pos.CENTER_LEFT);
        uploadBar.getChildren().addAll(uploadProgress, uploadLabel);
        setVisibleManaged(uploadBar, false);

        attachBtn.setGraphic(UiKit.iconBox(UiKit.ICON_ATTACH, 18, "#475569"));
        attachBtn.getStyleClass().add("icon-btn");
        UiKit.installTooltip(attachBtn, "Chọn tệp đính kèm (nhấn Gửi để gửi đi)");
        UiKit.installLiquidPress(attachBtn);
        attachBtn.setOnAction(e -> chooseAttachmentFile());

        inputField.setPromptText(enterToSend
                ? "Nhập tin nhắn... (gõ @ để nhắc tên hoặc @AI hỏi nhóm)"
                : "Nhập tin nhắn... (gõ @ nhắc tên / @AI, bấm Gửi)");
        inputField.getStyleClass().add("zalo-composer-input");
        inputField.setMinWidth(60);
        VietnameseTelexIme.install(inputField);
        HBox.setHgrow(inputField, Priority.ALWAYS);
        inputField.textProperty().addListener((obs, oldV, newV) -> {
            evaluateDraftLive(newV);
            updateMentionPopup();
        });
        inputField.caretPositionProperty().addListener((obs, oldV, newV) -> updateMentionPopup());
        inputField.focusedProperty().addListener((obs, oldV, focused) -> {
            if (!focused) hideMentionPopup();
        });
        inputField.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (mentionPopup.isShowing() && !activeMentionCandidates.isEmpty()) {
                if (e.getCode() == KeyCode.DOWN) {
                    mentionSelectedIndex = (mentionSelectedIndex + 1) % activeMentionCandidates.size();
                    renderMentionPopupItems();
                    e.consume();
                } else if (e.getCode() == KeyCode.UP) {
                    int n = activeMentionCandidates.size();
                    mentionSelectedIndex = (mentionSelectedIndex - 1 + n) % n;
                    renderMentionPopupItems();
                    e.consume();
                } else if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.TAB) {
                    applyMentionCandidate(activeMentionCandidates.get(mentionSelectedIndex));
                    e.consume();
                } else if (e.getCode() == KeyCode.ESCAPE) {
                    hideMentionPopup();
                    e.consume();
                }
            }
        });
        inputField.setOnAction(e -> {
            if (mentionPopup.isShowing()) return;
            if (enterToSend) {
                sendCurrentMessage();
            }
        });
        inputField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE && replyingToMsg != null) {
                clearReplyTarget();
                e.consume();
            }
        });
        mentionPopup.setAutoHide(true);
        mentionPopup.setHideOnEscape(true);
        mentionPopupBox.getStyleClass().add("mention-popup");
        mentionPopupBox.setMinWidth(270);
        mentionPopupBox.setMaxWidth(360);
        mentionPopup.getContent().setAll(mentionPopupBox);

        sendBtn.setGraphic(UiKit.iconBox(UiKit.ICON_SEND, 15, "#FFFFFF"));
        sendBtn.setContentDisplay(ContentDisplay.RIGHT);
        sendBtn.setGraphicTextGap(6);
        sendBtn.getStyleClass().add("btn-send-zalo");
        sendBtn.setMinWidth(Region.USE_PREF_SIZE);
        UiKit.installTooltip(sendBtn, "Gửi tin nhắn");
        UiKit.installLiquidPress(sendBtn);
        sendBtn.setOnAction(e -> sendCurrentMessage());

        HBox row = new HBox(9, attachBtn, inputField, sendBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setMinWidth(0);
        bottom.getChildren().addAll(smartSuggestBar, advisoryBanner, composerLockBanner, replyPreviewBar, pendingFileBar, uploadBar, row);
        UiKit.installMouseSpecular(bottom);
        return bottom;
    }

    public ConversationItem getCurrentConversation() {
        return currentConv;
    }

    public void showConversation(ConversationItem conv) {
        closeActiveMessageMenu();
        this.currentConv = conv;
        this.showAllDrawerMembers = false;
        closeInChatSearch();
        clearPendingAttachment();
        clearReplyTarget();
        hideMentionPopup();
        if (conv == null) {
            setRightPanelMode(RightPanelMode.NONE);
            convTitle.setText("Chọn một hội thoại để bắt đầu");
            headerAvatarSlot.getChildren().setAll(UiKit.createAvatar("P", 40, false));
            setVisibleManaged(topicChip, false);
            setVisibleManaged(lockChip, false);
            setVisibleManaged(pinnedChip, false);
            setVisibleManaged(mutedChip, false);
            setVisibleManaged(pinnedMsgBanner, false);
            setVisibleManaged(composerLockBanner, false);
            composerLockedByGroup = false;
            headerActions.getChildren().clear();
            setVisibleManaged(spamBanner, false);
            setVisibleManaged(smartSuggestBar, false);
            messages.clear();
            renderedBubbles.clear();
            messagesContainer.getChildren().clear();
            return;
        }
        setVisibleManaged(smartSuggestBar, false);
        renderHeader(conv);
        syncComposerPermissions();
        if (rightPanelMode == RightPanelMode.AI_BOX) {
            renderAiBox();
        }
        messages.clear();
        renderedBubbles.clear();
        messagesContainer.getChildren().setAll(new Label("Đang tải lịch sử tin nhắn...") {{ getStyleClass().add("muted"); }});
        new Thread(() -> {
            List<ChatMessageItem> loaded = apiClient.fetchMessages(conv.id());
            Platform.runLater(() -> {
                if (currentConv == null || !currentConv.id().equals(conv.id())) return;
                messages.clear();
                messages.addAll(loaded);
                renderMessages();
                syncPinnedMessageBanner();
                syncComposerPermissions();
                if (!pendingJumpConvId.isBlank() && pendingJumpConvId.equals(conv.id())) {
                    String targetMsgId = pendingJumpMsgId;
                    String targetSnippet = pendingJumpSnippet;
                    pendingJumpConvId = "";
                    pendingJumpMsgId = "";
                    pendingJumpSnippet = "";
                    Platform.runLater(() -> jumpToMessageOrSnippet(targetMsgId, targetSnippet));
                }
                if (rightPanelMode == RightPanelMode.INFO) {
                    renderInfoDrawer();
                }
                boolean autoCopilot = ServerEndpointConfig.getLocalConfig().getBoolean(KEY_AUTO_COPILOT, true);
                if (autoCopilot && !messages.isEmpty()) {
                    triggerManualCopilot();
                }
            });
        }, "pulsedesk-load-msgs").start();
    }

    public void appendIncomingMessage(ChatMessageItem msg) {
        if (msg == null || (msg.id() != null && rejectedMessageIds.contains(msg.id()))) return;
        if (currentConv == null || !currentConv.id().equals(msg.conversationId())) return;
        for (ChatMessageItem existing : messages) {
            if (existing.id() != null && !existing.id().isBlank() && existing.id().equals(msg.id())) {
                return;
            }
        }
        messages.add(msg);
        renderMessages(true);
        if (rightPanelMode == RightPanelMode.INFO) {
            renderInfoDrawer();
        }
        boolean autoCopilot = ServerEndpointConfig.getLocalConfig().getBoolean(KEY_AUTO_COPILOT, true);
        if (autoCopilot && !msg.isSystem() && !msg.isAiAssistant() && !isMessageFromMe(msg, session.canonicalKey())) {
            fetchCopilotForMessage(msg.content());
        }
    }

    public void rejectOptimisticMessage(String convId, String msgId) {
        if (msgId == null || msgId.isBlank()) return;
        rejectedMessageIds.add(msgId);
        while (rejectedMessageIds.size() > 200) {
            Iterator<String> it = rejectedMessageIds.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
        if (currentConv == null) return;
        if (convId != null && !convId.isBlank() && !currentConv.id().equals(convId)) return;
        boolean removed = messages.removeIf(m -> msgId.equals(m.id()));
        if (removed) {
            if (replyingToMsg != null && msgId.equals(replyingToMsg.id())) {
                clearReplyTarget();
            }
            renderMessages();
            syncPinnedMessageBanner();
            if (rightPanelMode == RightPanelMode.INFO) {
                renderInfoDrawer();
            }
        }
    }

    public void updateConversationLock(SupportLockDto lock) {
        if (currentConv == null || !currentConv.id().equals(lock.conversationId())) return;
        currentConv = currentConv.withLock(lock);
        renderHeader(currentConv);
    }

    public void clearMessagesIfCurrent(String convId) {
        if (currentConv == null || convId == null || !currentConv.id().equals(convId)) return;
        messages.clear();
        renderedBubbles.clear();
        renderMessages();
        if (rightPanelMode == RightPanelMode.INFO) {
            renderInfoDrawer();
        }
        showTransientInfo("Đã xóa toàn bộ lịch sử tin nhắn.");
    }

    public void updateSpamStatus(String convId, boolean isSpam, String reason, int score) {
        if (currentConv == null || !currentConv.id().equals(convId)) return;
        currentConv = currentConv.withSpam(isSpam, reason, score);
        renderHeader(currentConv);
        if (rightPanelMode == RightPanelMode.INFO) {
            renderInfoDrawer();
        } else if (rightPanelMode == RightPanelMode.AI_BOX) {
            renderAiBox();
        }
    }

    public void updateConversationMetadata(ConversationItem updated) {
        if (updated == null || currentConv == null || !currentConv.id().equals(updated.id())) return;
        Map<String, String> oldNicknames = currentConv.memberNicknames();
        Map<String, String> oldRoles = currentConv.memberRoles();
        List<String> oldMuted = currentConv.mutedMemberIds();
        String oldOwner = currentConv.ownerId();
        String oldPinned = currentConv.pinnedMessageId();
        boolean oldPerms = currentConv.onlyAdminsCanSend() || currentConv.onlyAdminsCanEditInfo() || currentConv.onlyAdminsCanAddMembers();

        this.currentConv = currentConv.withAdminMetadataFrom(updated);
        renderHeader(currentConv);
        syncComposerPermissions();
        syncPinnedMessageBanner();
        boolean newPerms = currentConv.onlyAdminsCanSend() || currentConv.onlyAdminsCanEditInfo() || currentConv.onlyAdminsCanAddMembers();
        if (!Objects.equals(oldNicknames, currentConv.memberNicknames())) {
            renderMessages();
        }
        if (rightPanelMode == RightPanelMode.INFO
                && (!Objects.equals(oldRoles, currentConv.memberRoles())
                || !Objects.equals(oldMuted, currentConv.mutedMemberIds())
                || !Objects.equals(oldOwner, currentConv.ownerId())
                || !Objects.equals(oldPinned, currentConv.pinnedMessageId())
                || oldPerms != newPerms)) {
            renderInfoDrawer();
        }
    }

    public void applyMessageUpdated(ChatMessageItem updated) {
        if (updated == null || currentConv == null || !currentConv.id().equals(updated.conversationId())) return;
        boolean found = false;
        for (int i = 0; i < messages.size(); i++) {
            if (Objects.equals(messages.get(i).id(), updated.id())) {
                messages.set(i, updated);
                found = true;
                break;
            }
        }
        if (found) {
            renderMessages();
            syncPinnedMessageBanner();
            if (rightPanelMode == RightPanelMode.INFO) {
                renderInfoDrawer();
            }
        }
    }

    public void applyMessageDeleted(String convId, String msgId) {
        if (currentConv == null || !currentConv.id().equals(convId) || msgId == null || msgId.isBlank()) return;
        boolean removed = messages.removeIf(m -> msgId.equals(m.id()));
        if (removed) {
            if (replyingToMsg != null && msgId.equals(replyingToMsg.id())) {
                clearReplyTarget();
            }
            renderMessages();
            syncPinnedMessageBanner();
            if (rightPanelMode == RightPanelMode.INFO) {
                renderInfoDrawer();
            }
        }
    }

    public void insertDraftText(String text) {
        if (text == null || text.isBlank()) return;
        inputField.setText(text);
        inputField.requestFocus();
        inputField.positionCaret(text.length());
    }

    static String extractSendableDraft(String aiText) {
        if (aiText == null || aiText.isBlank()) return "";
        String cleaned = aiText.replaceAll("(?s)\\n\\((?:Gợi ý|Bấm thẻ nguồn|Nguồn):.*$", "").trim();
        return cleaned.isBlank() ? aiText.trim() : cleaned;
    }

    private void setAdvisoryHeadlineTone(String toneClass) {
        advisoryHeadline.getStyleClass().removeAll("lg-text-danger", "lg-text-warning", "lg-text-accent");
        if (toneClass != null && !toneClass.isBlank()) {
            advisoryHeadline.getStyleClass().add(toneClass);
        }
        advisoryHeadline.setStyle("-fx-font-weight: bold;");
    }

    public void showTransientError(String message) {
        boolean wasVisible = advisoryBanner.isVisible();
        advisoryBanner.getStyleClass().setAll("banner-danger");
        advisoryHeadline.setText(message);
        setAdvisoryHeadlineTone("lg-text-danger");
        advisorySuggestion.setText("");
        setVisibleManaged(advisoryCloseBtn, !currentAdvisoryBlocks);
        setVisibleManaged(rewritePoliteBtn, false);
        setVisibleManaged(applyLocalSuggestionBtn, false);
        setVisibleManaged(advisoryBanner, true);
        if (!wasVisible) UiKit.animatePopupEnter(advisoryBanner);
    }

    public void showTransientInfo(String message) {
        boolean wasVisible = advisoryBanner.isVisible();
        advisoryBanner.getStyleClass().setAll("banner-info");
        advisoryHeadline.setText(message);
        setAdvisoryHeadlineTone("lg-text-accent");
        advisorySuggestion.setText("");
        setVisibleManaged(advisoryCloseBtn, true);
        setVisibleManaged(rewritePoliteBtn, false);
        setVisibleManaged(applyLocalSuggestionBtn, false);
        setVisibleManaged(advisoryBanner, true);
        if (!wasVisible) UiKit.animatePopupEnter(advisoryBanner);
    }

    private void renderHeader(ConversationItem conv) {
        headerAvatarSlot.getChildren().setAll(conv.isGroup()
                ? UiKit.createGroupAvatar(conv.title(), 40)
                : UiKit.createAvatar(conv.title(), 40, !conv.spam()));
        convTitle.setText(conv.title());
        String topic = conv.issueType() == null || conv.issueType().isBlank() ? "Tư vấn chung" : conv.issueType();
        topicChip.setText(topic);
        setVisibleManaged(topicChip, true);

        SupportLockDto lock = conv.lockRecord();
        if (conv.isGroup() && conv.groupCode() != null && !conv.groupCode().isBlank()) {
            lockChip.setText("Mã phòng: " + conv.groupCode());
            lockChip.getStyleClass().setAll("chip-slate");
            setVisibleManaged(lockChip, true);
        } else if (lock != null && ConversationItem.isSupportConversation(conv.id())) {
            String owner = lock.assignedStaffName().isBlank() ? "" : " • " + lock.assignedStaffName();
            lockChip.setText(lock.stateLabelVi() + owner);
            lockChip.getStyleClass().setAll(switch (lock.lockState().toUpperCase()) {
                case "ASSIGNED" -> "chip-green";
                case "RESOLVED" -> "chip-slate";
                default -> "chip-amber";
            });
            setVisibleManaged(lockChip, true);
        } else {
            setVisibleManaged(lockChip, false);
        }

        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        boolean isPinned = cfg.getStringSet(KEY_PINNED).contains(conv.id());
        boolean isMuted = cfg.getStringSet(KEY_MUTED).contains(conv.id());
        setVisibleManaged(pinnedChip, isPinned);
        setVisibleManaged(mutedChip, isMuted);

        // Header actions: Trợ lý AI (mở chatbox bên phải) + nút ⋯ mở/đóng panel Thông tin hội thoại kiểu Zalo
        boolean aiOpen = rightPanelMode == RightPanelMode.AI_BOX;
        boolean infoOpen = rightPanelMode == RightPanelMode.INFO;

        GlassThemeManager.ThemeState themeSt = GlassThemeManager.getState();
        String accentIconHex = themeSt.effectiveDark() ? themeSt.theme().aiAccentHex() : themeSt.theme().accentHex();
        String idleIconHex = themeSt.effectiveDark() ? "#E2E8F0" : "#334155";

        headerActions.getChildren().clear();
        Button aiBoxBtn = new Button(narrowChatMode ? "AI" : "Trợ lý AI");
        aiBoxBtn.setGraphic(UiKit.iconBox(UiKit.ICON_AI_SPARKLE, 14, aiOpen ? "#FFFFFF" : accentIconHex));
        aiBoxBtn.getStyleClass().add(aiOpen ? "btn-primary" : "btn-secondary");
        aiBoxBtn.setStyle(narrowChatMode
                ? "-fx-font-size: 0.846em; -fx-padding: 5 9;"
                : "-fx-font-size: 0.885em; -fx-padding: 6 11;");
        UiKit.installTooltip(aiBoxBtn, aiOpen ? "Đóng Chatbox Trợ lý AI" : "Mở Chatbox Trợ lý AI ngay trong đoạn chat");
        UiKit.installLiquidPress(aiBoxBtn);
        aiBoxBtn.setOnAction(e -> setRightPanelMode(aiOpen ? RightPanelMode.NONE : RightPanelMode.AI_BOX));
        headerActions.getChildren().add(aiBoxBtn);

        Button moreBtn = new Button();
        moreBtn.setGraphic(UiKit.iconBox(UiKit.ICON_MORE_DOTS, 18, infoOpen ? accentIconHex : idleIconHex));
        if (infoOpen) {
            moreBtn.getStyleClass().addAll("icon-btn", "icon-btn-active");
        } else {
            moreBtn.getStyleClass().add("icon-btn");
        }
        UiKit.installTooltip(moreBtn, infoOpen ? "Đóng thông tin hội thoại" : "Thông tin hội thoại");
        UiKit.installLiquidPress(moreBtn);
        moreBtn.setOnAction(e -> setRightPanelMode(infoOpen ? RightPanelMode.NONE : RightPanelMode.INFO));
        headerActions.getChildren().add(moreBtn);

        if (conv.spam()) {
            spamBannerText.setText("Hội thoại đang nằm trong Mục Spam của bạn"
                    + (conv.spamReason().isBlank() ? "" : " — Lý do: " + conv.spamReason()));
            setVisibleManaged(spamBanner, true);
        } else {
            setVisibleManaged(spamBanner, false);
        }

        if (infoOpen) {
            renderInfoDrawer();
        }
    }

    private void renderMessages() {
        renderMessages(false);
    }

    private void renderMessages(boolean animateLastRow) {
        closeActiveMessageMenu();
        messagesContainer.getChildren().clear();
        renderedBubbles.clear();
        if (messages.isEmpty()) {
            VBox emptyBox = new VBox(8);
            emptyBox.setAlignment(Pos.CENTER);
            emptyBox.setPadding(new Insets(48, 0, 0, 0));
            Label emptyTitle = new Label("Bắt đầu cuộc trò chuyện");
            emptyTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 1.077em;");
            emptyTitle.getStyleClass().add("lg-text-secondary");
            Label emptySub = new Label("Gửi lời chào hoặc đính kèm tệp để trao đổi trực tiếp.");
            emptySub.getStyleClass().add("muted");
            emptyBox.getChildren().addAll(UiKit.iconBox(UiKit.ICON_CHAT, 36, "#94A3B8"), emptyTitle, emptySub);
            messagesContainer.getChildren().add(emptyBox);
            return;
        }
        String fontPx = resolveChatFontSizePx();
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
                renderedBubbles.add(null);
                continue;
            }

            boolean isAiMsg = msg.isAiAssistant();
            boolean isMine = !isAiMsg && isMessageFromMe(msg, myKey);
            String displaySender = isAiMsg
                    ? "Trợ lý AI • Chung"
                    : resolveSenderDisplayName(currentConv, msg.senderId(), msg.senderName());

            VBox bubble = new VBox(4);
            bubble.setMinWidth(0);
            bubble.maxWidthProperty().bind(bubbleMaxWidth);
            if (msg.recalled()) {
                bubble.getStyleClass().add("bubble-recalled");
            } else if (isAiMsg) {
                bubble.getStyleClass().add("bubble-ai");
            } else {
                bubble.getStyleClass().add(isMine ? "bubble-self" : "bubble-other");
                if (!isMine && isMessageMentioningMe(msg.content())) {
                    bubble.getStyleClass().add("bubble-mentioned");
                }
            }

            GlassThemeManager.ThemeState themeSt = GlassThemeManager.getState();
            boolean darkTheme = themeSt.effectiveDark();
            String mutedMetaHex = darkTheme ? "#94A3B8" : "#64748B";
            String accentMetaHex = darkTheme ? themeSt.theme().aiAccentHex() : themeSt.theme().accentHex();

            if (msg.forwarded() && !msg.recalled()) {
                String from = (msg.forwardedFromName() == null || msg.forwardedFromName().isBlank())
                        ? "hội thoại khác" : msg.forwardedFromName();
                HBox fwdRow = new HBox(4, UiKit.iconBox(UiKit.ICON_FORWARD, 11, mutedMetaHex));
                fwdRow.setAlignment(Pos.CENTER_LEFT);
                Label fwdLbl = new Label("Đã chuyển tiếp từ " + from);
                fwdLbl.getStyleClass().add("forwarded-tag");
                fwdLbl.setStyle("-fx-text-fill: " + mutedMetaHex + ";");
                fwdRow.getChildren().add(fwdLbl);
                bubble.getChildren().add(fwdRow);
            }

            StringBuilder metaText = new StringBuilder(displaySender);
            if (!msg.timestamp().isBlank()) metaText.append(" • ").append(msg.timestamp());
            if (msg.edited() && !msg.recalled()) metaText.append(" • đã chỉnh sửa");
            Label meta = new Label(metaText.toString());
            meta.setStyle(msg.recalled()
                    ? "-fx-font-size: 0.808em; -fx-text-fill: " + mutedMetaHex + ";"
                    : (isAiMsg
                        ? "-fx-font-size: 0.808em; -fx-font-weight: bold; -fx-text-fill: " + accentMetaHex + ";"
                        : "-fx-font-size: 0.808em; -fx-text-fill: " + (darkTheme ? "#CBD5E1" : "#475569") + ";"));
            if (msg.pinned() && !msg.recalled()) {
                HBox metaRow = new HBox(5, UiKit.iconBox(UiKit.ICON_PIN, 11, "#F59E0B"), meta);
                metaRow.setAlignment(Pos.CENTER_LEFT);
                bubble.getChildren().add(metaRow);
            } else {
                bubble.getChildren().add(meta);
            }

            if (msg.hasReply() && !msg.recalled()) {
                VBox quoteBox = new VBox(1);
                quoteBox.getStyleClass().add(isMine ? "reply-quote-self" : "reply-quote-other");
                Label qSender = new Label(msg.replyToSenderName() == null || msg.replyToSenderName().isBlank()
                        ? "Tin nhắn gốc" : msg.replyToSenderName());
                qSender.setStyle("-fx-font-size: 0.808em; -fx-font-weight: bold; -fx-text-fill: " + accentMetaHex + ";");
                Label qText = new Label(msg.replyToSnippet() == null || msg.replyToSnippet().isBlank()
                        ? "[Nội dung đính kèm]" : msg.replyToSnippet());
                qText.setStyle("-fx-font-size: 0.846em; -fx-text-fill: " + (darkTheme ? "#CBD5E1" : "#334155") + ";");
                qText.maxWidthProperty().bind(bubbleMaxWidth.subtract(28));
                qText.setTextOverrun(OverrunStyle.ELLIPSIS);
                quoteBox.getChildren().addAll(qSender, qText);
                UiKit.installTooltip(quoteBox, "Nhấn để xem tin nhắn gốc");
                quoteBox.setOnMouseClicked(ev -> {
                    ev.consume();
                    jumpToMessage(msg.replyToMessageId());
                });
                bubble.getChildren().add(quoteBox);
            }

            if (msg.recalled()) {
                String recallText = (msg.recalledBy() != null && !msg.recalledBy().isBlank()
                        && !msg.recalledBy().equalsIgnoreCase(msg.senderName()))
                        ? "Tin nhắn đã được thu hồi bởi " + msg.recalledBy()
                        : "Tin nhắn đã được thu hồi";
                Label recLbl = new Label(recallText);
                recLbl.setStyle("-fx-font-size: " + fontPx + "; -fx-font-style: italic;");
                recLbl.getStyleClass().add("lg-text-muted");
                bubble.getChildren().add(recLbl);
            } else {
                if (msg.content() != null && !msg.content().isBlank()) {
                    TextFlow flow = buildFormattedMessageText(msg.content(), isMine, isAiMsg, fontPx);
                    flow.maxWidthProperty().bind(bubbleMaxWidth.subtract(26));
                    bubble.getChildren().add(flow);
                }

                if (isAiMsg && msg.content() != null && !msg.content().isBlank()) {
                    Button copyAi = new Button("Sao chép");
                    copyAi.getStyleClass().add("ai-quick-task-btn");
                    copyAi.setOnAction(e -> {
                        ClipboardContent cc = new ClipboardContent();
                        cc.putString(msg.content());
                        Clipboard.getSystemClipboard().setContent(cc);
                        showTransientInfo("Đã sao chép câu trả lời AI.");
                    });
                    Button insertAi = new Button("Chèn vào ô chat");
                    insertAi.getStyleClass().add("ai-quick-task-btn");
                    insertAi.setOnAction(e -> insertDraftText(msg.content()));
                    HBox aiActs = new HBox(6, insertAi, copyAi);
                    aiActs.setPadding(new Insets(3, 0, 0, 0));
                    bubble.getChildren().add(aiActs);
                }

                if (msg.attachment() != null && !msg.attachment().fileName().isBlank()) {
                    bubble.getChildren().add(buildAttachmentCard(msg.attachment(), isMine));
                }
            }

            HBox actionBar = buildMessageActionBar(msg, bubble, displaySender);
            HBox row = new HBox(8);
            row.setPickOnBounds(true);
            row.setAlignment(isMine ? Pos.BOTTOM_RIGHT : Pos.BOTTOM_LEFT);
            if (!isMine) {
                StackPane av = isAiMsg
                        ? UiKit.createAvatar("AI", 28, false, true)
                        : UiKit.createAvatar(displaySender, 28, false);
                row.getChildren().addAll(av, bubble, actionBar);
            } else {
                row.getChildren().addAll(actionBar, bubble);
            }
            HBox.setMargin(actionBar, new Insets(0, 0, 2, 0));
            bubble.setOnContextMenuRequested(ev -> {
                ev.consume();
                showMessageActionMenu(bubble, ev.getScreenX(), ev.getScreenY(), actionBar, row, msg, displaySender, true);
            });
            row.hoverProperty().addListener((obs, oldV, hovering) -> {
                boolean menuOpen = Boolean.TRUE.equals(actionBar.getProperties().get("menuOpen"));
                boolean show = hovering || menuOpen;
                actionBar.setVisible(show);
                actionBar.setOpacity(show ? 1.0 : 0.0);
            });
            messagesContainer.getChildren().add(row);
            renderedBubbles.add(bubble);
        }

        if (animateLastRow && !messagesContainer.getChildren().isEmpty()) {
            Node lastNode = messagesContainer.getChildren().get(messagesContainer.getChildren().size() - 1);
            UiKit.animateViewEnter(lastNode);
        }

        if (searchInChatBar.isVisible() && !searchInChatField.getText().isBlank()) {
            performInChatSearch(searchInChatField.getText());
        } else {
            UiKit.scrollToBottom(scrollPane);
        }
    }

    private String resolveChatFontSizePx() {
        String pref = ServerEndpointConfig.getLocalConfig().get(KEY_CHAT_FONT_SIZE, "NORMAL").toUpperCase(Locale.ROOT);
        return switch (pref) {
            case "SMALL" -> "0.923em";
            case "LARGE" -> "1.192em";
            default -> "1.038em";
        };
    }

    // ================= IN-CHAT SEARCH =================

    private void openInChatSearch() {
        boolean wasVisible = searchInChatBar.isVisible();
        setVisibleManaged(searchInChatBar, true);
        if (!wasVisible) UiKit.animateViewEnter(searchInChatBar);
        searchInChatField.requestFocus();
        searchInChatField.selectAll();
        performInChatSearch(searchInChatField.getText());
    }

    private void closeInChatSearch() {
        clearSearchHighlights();
        searchMatchIndices.clear();
        currentMatchCursor = -1;
        searchMatchLabel.setText("0/0");
        setVisibleManaged(searchInChatBar, false);
    }

    private void clearSearchHighlights() {
        for (VBox bubble : renderedBubbles) {
            if (bubble != null) {
                bubble.getStyleClass().removeAll("bubble-match", "bubble-match-active");
            }
        }
    }

    private void performInChatSearch(String rawQuery) {
        clearSearchHighlights();
        searchMatchIndices.clear();
        currentMatchCursor = -1;
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            searchMatchLabel.setText("0/0");
            return;
        }
        for (int i = 0; i < messages.size() && i < renderedBubbles.size(); i++) {
            VBox bubble = renderedBubbles.get(i);
            if (bubble == null) continue;
            ChatMessageItem msg = messages.get(i);
            String content = msg.content() == null ? "" : msg.content().toLowerCase(Locale.ROOT);
            String fileName = (msg.attachment() != null && msg.attachment().fileName() != null)
                    ? msg.attachment().fileName().toLowerCase(Locale.ROOT) : "";
            String sender = resolveSenderDisplayName(currentConv, msg.senderId(), msg.senderName()).toLowerCase(Locale.ROOT);
            String rawSender = msg.senderName() == null ? "" : msg.senderName().toLowerCase(Locale.ROOT);
            if (content.contains(q) || fileName.contains(q) || sender.contains(q) || rawSender.contains(q)) {
                searchMatchIndices.add(i);
                bubble.getStyleClass().add("bubble-match");
            }
        }
        if (searchMatchIndices.isEmpty()) {
            searchMatchLabel.setText("0/0");
            return;
        }
        currentMatchCursor = searchMatchIndices.size() - 1;
        applyActiveSearchMatch();
    }

    private void navigateSearchMatch(int delta) {
        if (searchMatchIndices.isEmpty()) return;
        int n = searchMatchIndices.size();
        currentMatchCursor = ((currentMatchCursor + delta) % n + n) % n;
        applyActiveSearchMatch();
    }

    private void applyActiveSearchMatch() {
        for (VBox bubble : renderedBubbles) {
            if (bubble != null) {
                bubble.getStyleClass().remove("bubble-match-active");
            }
        }
        int msgIdx = searchMatchIndices.get(currentMatchCursor);
        VBox target = renderedBubbles.get(msgIdx);
        searchMatchLabel.setText((currentMatchCursor + 1) + "/" + searchMatchIndices.size());
        if (target != null) {
            target.getStyleClass().add("bubble-match-active");
            Node row = target.getParent();
            Platform.runLater(() -> scrollToNode(row != null ? row : target));
        }
    }

    private void scrollToNode(Node node) {
        if (node == null) return;
        messagesContainer.applyCss();
        messagesContainer.layout();
        Bounds contentBounds = messagesContainer.getBoundsInLocal();
        double contentH = contentBounds.getHeight();
        double viewportH = scrollPane.getViewportBounds().getHeight();
        if (contentH <= viewportH || contentH <= 0) {
            scrollPane.setVvalue(0);
            return;
        }
        Bounds nodeBounds = node.getBoundsInParent();
        double targetY = nodeBounds.getMinY() - (viewportH - nodeBounds.getHeight()) / 2.0;
        double v = Math.max(0.0, Math.min(1.0, targetY / (contentH - viewportH)));
        scrollPane.setVvalue(v);
    }

    // ================= ATTACHMENTS =================

    private VBox buildAttachmentCard(ChatMessageItem.AttachmentItem att, boolean isMine) {
        GlassThemeManager.ThemeState themeSt = GlassThemeManager.getState();
        boolean dark = themeSt.effectiveDark();
        VBox card = new VBox(5);
        card.setPadding(new Insets(8, 10, 8, 10));
        card.setStyle(dark
                ? "-fx-background-color: rgba(255,255,255,0.08); -fx-background-radius: 12; -fx-border-color: rgba(255,255,255,0.14); -fx-border-radius: 12;"
                : "-fx-background-color: rgba(255,255,255,0.62); -fx-background-radius: 12; -fx-border-color: rgba(15,23,42,0.10); -fx-border-radius: 12;");

        HBox nameRow = new HBox(6,
                UiKit.iconBox(UiKit.ICON_INVOICE, 15, dark ? themeSt.theme().aiAccentHex() : themeSt.theme().accentHex()),
                new Label(att.fileName()) {{
                    setStyle("-fx-font-weight: bold; -fx-text-fill: " + (dark ? "#F1F5F9" : "#0F172A") + ";");
                    setWrapText(true);
                }});
        nameRow.setAlignment(Pos.CENTER_LEFT);

        String hashTag = (att.sha256() == null || att.sha256().isBlank()) ? "Đã xác minh toàn vẹn"
                : "SHA-256: " + (att.sha256().length() > 16 ? att.sha256().substring(0, 16) + "…" : att.sha256());
        Label info = new Label(att.fileSize() + " • " + hashTag);
        info.setStyle("-fx-font-size: 0.808em; -fx-text-fill: " + (dark ? "#6EE7B7" : "#059669") + ";");

        File local = FileTransferClient.resolveLocalFile(att);
        Button openBtn = new Button(local != null ? "Mở tệp" : "Tải tệp");
        openBtn.getStyleClass().add("btn-secondary");
        openBtn.setStyle("-fx-font-size: 0.885em; -fx-padding: 4 10;");
        openBtn.setOnAction(e -> handleOpenOrDownloadAttachment(att, openBtn));
        card.getChildren().addAll(nameRow, info, openBtn);
        return card;
    }

    private void handleOpenOrDownloadAttachment(ChatMessageItem.AttachmentItem att, Button openBtn) {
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
        uploadProgress.setProgress(0);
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
    }

    // ================= COMPOSER =================

    private void evaluateDraftLive(String text) {
        if (currentConv == null) return;
        ClientSafetyFilter.Advisory adv = ClientSafetyFilter.evaluate(text, false, false);
        currentAdvisoryBlocks = adv.shouldBlockSend();
        sendBtn.setDisable(adv.shouldBlockSend());

        if (adv.severity() == ClientSafetyFilter.Severity.NONE) {
            setVisibleManaged(advisoryBanner, false);
            updateSendButtonState();
            return;
        }
        boolean wasVisible = advisoryBanner.isVisible();
        if (adv.severity() == ClientSafetyFilter.Severity.WARNING) {
            advisoryBanner.getStyleClass().setAll("banner-danger");
            advisoryHeadline.setText(adv.headline());
            setAdvisoryHeadlineTone("lg-text-danger");
            advisorySuggestion.setText("Gợi ý lịch sự: " + adv.suggestion());
            setVisibleManaged(advisoryCloseBtn, false);
            setVisibleManaged(rewritePoliteBtn, true);
            setVisibleManaged(applyLocalSuggestionBtn, true);
        } else {
            advisoryBanner.getStyleClass().setAll("banner-warning");
            advisoryHeadline.setText(adv.headline());
            setAdvisoryHeadlineTone("lg-text-warning");
            advisorySuggestion.setText(adv.suggestion());
            setVisibleManaged(advisoryCloseBtn, true);
            setVisibleManaged(rewritePoliteBtn, false);
            setVisibleManaged(applyLocalSuggestionBtn, false);
        }
        setVisibleManaged(advisoryBanner, true);
        if (!wasVisible) UiKit.animatePopupEnter(advisoryBanner);
        updateSendButtonState();
    }

    private void updateSendButtonState() {
        boolean hasText = inputField.getText() != null && !inputField.getText().trim().isEmpty();
        boolean hasFile = pendingAttachmentFile != null;
        sendBtn.setDisable(composerLockedByGroup || uploadingFile || currentAdvisoryBlocks || (!hasText && !hasFile));
    }

    private void clearPendingAttachment() {
        pendingAttachmentFile = null;
        pendingFileNameLbl.setText("");
        pendingFileSizeLbl.setText("");
        setVisibleManaged(pendingFileBar, false);
        inputField.setPromptText(enterToSend
                ? "Nhập tin nhắn... (gõ @ để nhắc tên hoặc @AI hỏi nhóm)"
                : "Nhập tin nhắn... (gõ @ nhắc tên / @AI, bấm Gửi)");
        updateSendButtonState();
    }

    private void stageAttachmentFile(File file) {
        pendingAttachmentFile = file;
        pendingFileNameLbl.setText(file.getName());
        pendingFileSizeLbl.setText(formatFileSize(file.length()) + " • Sẵn sàng gửi — bấm nút Gửi để gửi đi");
        setVisibleManaged(pendingFileBar, true);
        inputField.setPromptText("Thêm lời nhắn kèm tệp (tùy chọn) rồi nhấn Gửi...");
        updateSendButtonState();
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.ROOT, "%.1f KB", kb);
        return String.format(Locale.ROOT, "%.2f MB", kb / 1024.0);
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
        if (currentConv == null || uploadingFile) return;
        String text = inputField.getText() == null ? "" : inputField.getText().trim();
        File fileToSend = pendingAttachmentFile;
        if (text.isEmpty() && fileToSend == null) return;

        // Nếu gõ đúng "@ai" không kèm nội dung thì mở Chatbox Trợ lý AI riêng;
        // còn nếu gõ "@AI <câu hỏi>" thì gửi công khai vào đoạn chat để mọi người cùng thấy AI trả lời.
        hideMentionPopup();
        if (fileToSend == null && text.equalsIgnoreCase("@ai")) {
            inputField.clear();
            setRightPanelMode(RightPanelMode.AI_BOX);
            Platform.runLater(aiBoxInput::requestFocus);
            return;
        }

        if (currentAdvisoryBlocks || composerLockedByGroup) return;

        final ConversationItem convSnapshot = currentConv;
        final ChatMessageItem replySnap = replyingToMsg;
        final String replyId = replySnap != null ? replySnap.id() : "";
        final String replySender = replySnap != null ? resolveSenderDisplayName(convSnapshot, replySnap.senderId(), replySnap.senderName()) : "";
        final String replySnip = replySnap != null ? buildReplySnippet(replySnap) : "";

        if (fileToSend != null) {
            String caption = text.isEmpty() ? "Đã gửi tệp đính kèm: " + fileToSend.getName() : text;
            inputField.clear();
            clearPendingAttachment();
            clearReplyTarget();
            uploadingFile = true;
            attachBtn.setDisable(true);
            updateSendButtonState();
            setVisibleManaged(uploadBar, true);
            uploadProgress.setProgress(0);
            uploadLabel.setText("Đang kiểm tra tệp " + fileToSend.getName() + "...");

            new Thread(() -> {
                try {
                    ChatMessageItem.AttachmentItem att = FileTransferClient.uploadFile(
                            fileToSend, convSnapshot.id(), session.canonicalKey(), session.bestDisplayName(),
                            convSnapshot.customerId(), convSnapshot.isGroup(),
                            p -> Platform.runLater(() -> {
                                uploadProgress.setProgress(p.percent() / 100.0);
                                uploadLabel.setText("Đang gửi " + p.fileName() + " (" + p.percent() + "%)");
                            })
                    );
                    String msgId = "file_" + UUID.randomUUID().toString().substring(0, 8);
                    boolean sentTcp = tcpClient.sendChatMessage(msgId, convSnapshot.id(), session, caption, att,
                            replyId, replySender, replySnip);
                    PulseApiClient.ActionResponse httpRes = null;
                    if (!sentTcp) {
                        httpRes = apiClient.sendMessageHttp(convSnapshot.id(), msgId, session, caption, att,
                                replyId, replySender, replySnip);
                    }
                    final PulseApiClient.ActionResponse finalHttpRes = httpRes;
                    ChatMessageItem localMsg = new ChatMessageItem(
                            msgId, convSnapshot.id(), session.canonicalKey(), session.bestDisplayName(),
                            session.bestDisplayName(),
                            "USER", caption,
                            new SimpleDateFormat("HH:mm").format(new Date()), att,
                            replyId, replySender, replySnip, false, "", false, false, "", false
                    );
                    Platform.runLater(() -> {
                        uploadingFile = false;
                        attachBtn.setDisable(composerLockedByGroup);
                        setVisibleManaged(uploadBar, false);
                        updateSendButtonState();
                        if (finalHttpRes != null && !finalHttpRes.success()) {
                            rejectOptimisticMessage(convSnapshot.id(), msgId);
                            showTransientError(finalHttpRes.message());
                        } else {
                            appendIncomingMessage(localMsg);
                        }
                        onRefreshSidebar.run();
                        if (sentTcp && messages.size() <= 2) {
                            PauseTransition retry = new PauseTransition(Duration.millis(320));
                            retry.setOnFinished(ev -> onRefreshSidebar.run());
                            retry.play();
                        }
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        uploadingFile = false;
                        attachBtn.setDisable(composerLockedByGroup);
                        setVisibleManaged(uploadBar, false);
                        stageAttachmentFile(fileToSend);
                        inputField.setText(text);
                        showTransientError("Không gửi được tệp: " + ex.getMessage());
                    });
                }
            }, "pulsedesk-upload").start();
            return;
        }

        inputField.clear();
        clearReplyTarget();
        sendTextMessageDirectly(text, replyId, replySender, replySnip);
    }

    private void sendTextMessageDirectly(String text) {
        sendTextMessageDirectly(text, "", "", "");
    }

    private void sendTextMessageDirectly(String text, String replyId, String replySender, String replySnip) {
        if (currentConv == null || uploadingFile || composerLockedByGroup) return;
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return;

        ClientSafetyFilter.Advisory adv = ClientSafetyFilter.evaluate(clean, false, false);
        if (adv.shouldBlockSend()) {
            evaluateDraftLive(clean);
            showTransientError(adv.headline());
            return;
        }

        final ConversationItem convSnapshot = currentConv;
        String msgId = "msg_" + UUID.randomUUID().toString().substring(0, 10);
        ChatMessageItem optimistic = new ChatMessageItem(
                msgId,
                convSnapshot.id(),
                session.canonicalKey(),
                session.bestDisplayName(),
                session.bestDisplayName(),
                "USER",
                clean,
                new SimpleDateFormat("HH:mm").format(new Date()),
                null,
                replyId == null ? "" : replyId,
                replySender == null ? "" : replySender,
                replySnip == null ? "" : replySnip,
                false, "", false, false, "", false
        );
        messages.add(optimistic);
        renderMessages();

        boolean mentionsSharedAi = AI_MENTION_PATTERN.matcher(clean).find();
        if (mentionsSharedAi) {
            showTransientInfo("Đã gọi @AI chung — Trợ lý AI đang trả lời trong đoạn chat...");
        }

        new Thread(() -> {
            boolean sentTcp = tcpClient.sendChatMessage(msgId, convSnapshot.id(), session, clean, null,
                    replyId, replySender, replySnip);
            if (!sentTcp) {
                var res = apiClient.sendMessageHttp(convSnapshot.id(), msgId, session, clean, null,
                        replyId, replySender, replySnip);
                if (!res.success()) {
                    Platform.runLater(() -> {
                        rejectOptimisticMessage(convSnapshot.id(), msgId);
                        showTransientError(res.message());
                    });
                } else if (mentionsSharedAi) {
                    Platform.runLater(() -> {
                        PauseTransition pt = new PauseTransition(Duration.millis(1800));
                        pt.setOnFinished(ev -> {
                            if (currentConv != null && currentConv.id().equals(convSnapshot.id())) {
                                showConversation(currentConv);
                            }
                        });
                        pt.play();
                    });
                }
            }
            Platform.runLater(() -> {
                onRefreshSidebar.run();
                if (sentTcp && messages.size() <= 2) {
                    PauseTransition retry = new PauseTransition(Duration.millis(320));
                    retry.setOnFinished(ev -> onRefreshSidebar.run());
                    retry.play();
                }
            });
        }, "pulsedesk-send").start();
    }

    private void chooseAttachmentFile() {
        if (currentConv == null || uploadingFile) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Chọn tệp đính kèm (tối đa 25 MB)");
        File file = chooser.showOpenDialog(ownerStage);
        if (file == null) return;
        if (!file.exists() || !file.isFile()) {
            showTransientError("Tệp không hợp lệ hoặc không tồn tại.");
            return;
        }
        if (file.length() > 25L * 1024L * 1024L) {
            showTransientError("Tệp vượt quá giới hạn 25 MB.");
            return;
        }
        stageAttachmentFile(file);
        inputField.requestFocus();
    }

    // ================= DIALOGS & MENU ACTIONS =================

    private void openSharedFilesDialog() {
        if (currentConv == null) return;
        Stage d = createModalStage("Kho tệp đã chia sẻ — " + currentConv.title());
        VBox listBox = new VBox(8);
        listBox.setPadding(new Insets(12));

        List<ChatMessageItem> withFiles = messages.stream()
                .filter(m -> m.attachment() != null && m.attachment().fileName() != null && !m.attachment().fileName().isBlank())
                .toList();

        if (withFiles.isEmpty()) {
            Label empty = new Label("Chưa có tệp nào được chia sẻ trong hội thoại này.");
            empty.getStyleClass().add("muted");
            listBox.getChildren().add(empty);
        } else {
            for (int i = withFiles.size() - 1; i >= 0; i--) {
                ChatMessageItem msg = withFiles.get(i);
                ChatMessageItem.AttachmentItem att = msg.attachment();
                HBox card = new HBox(10);
                card.getStyleClass().add("card");
                card.setPadding(new Insets(10, 12, 10, 12));
                card.setAlignment(Pos.CENTER_LEFT);

                VBox info = new VBox(3);
                Label fn = new Label(att.fileName());
                fn.setStyle("-fx-font-weight: bold;");
                fn.getStyleClass().add("lg-text-primary");
                fn.setWrapText(true);
                String meta = att.fileSize() + " • " + resolveSenderDisplayName(currentConv, msg.senderId(), msg.senderName())
                        + (msg.timestamp().isBlank() ? "" : " (" + msg.timestamp() + ")");
                Label metaLbl = new Label(meta);
                metaLbl.getStyleClass().add("caption");
                String sha = (att.sha256() == null || att.sha256().isBlank()) ? "Chưa có mã băm"
                        : "SHA-256: " + (att.sha256().length() > 16 ? att.sha256().substring(0, 16) + "…" : att.sha256());
                Label shaChip = new Label(sha);
                shaChip.getStyleClass().add("chip-green");
                info.getChildren().addAll(fn, metaLbl, shaChip);
                HBox.setHgrow(info, Priority.ALWAYS);

                File existing = FileTransferClient.resolveLocalFile(att);
                Button btn = new Button(existing != null ? "Mở tệp" : "Tải tệp");
                btn.getStyleClass().add("btn-secondary");
                btn.setOnAction(e -> handleOpenOrDownloadAttachment(att, btn));

                card.getChildren().addAll(UiKit.iconBox(UiKit.ICON_INVOICE, 20, "#0068FF"), info, btn);
                listBox.getChildren().add(card);
            }
        }

        ScrollPane sp = new ScrollPane(listBox);
        sp.setFitToWidth(true);
        VBox.setVgrow(sp, Priority.ALWAYS);

        Label header = new Label("Tổng số: " + withFiles.size() + " tệp");
        header.getStyleClass().add("title-md");

        VBox card = new VBox(10, header, sp);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(16));
        VBox wrap = new VBox(card);
        wrap.setPadding(new Insets(12));
        VBox.setVgrow(card, Priority.ALWAYS);
        showModal(d, UiKit.wrapAmbientBackdrop(wrap), 540, 440);
    }

    // ================= ZALO-STYLE RIGHT INFO DRAWER =================

    private VBox buildInfoDrawer() {
        infoDrawer.getStyleClass().add("chat-info-drawer");
        infoDrawer.setPrefWidth(300);
        infoDrawer.setMinWidth(280);
        infoDrawer.setMaxWidth(310);

        HBox drawerHeader = new HBox(8);
        drawerHeader.getStyleClass().add("chat-info-drawer-header");
        drawerHeader.setAlignment(Pos.CENTER_LEFT);
        drawerHeader.setPadding(new Insets(14, 14, 14, 16));

        infoDrawerTitle.setStyle("-fx-font-size: 1.077em; -fx-font-weight: bold;");
        infoDrawerTitle.getStyleClass().add("lg-text-primary");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        Button closeBtn = new Button();
        closeBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 14, "#64748B"));
        closeBtn.getStyleClass().add("icon-btn");
        closeBtn.setStyle("-fx-min-width: 28; -fx-min-height: 28; -fx-max-width: 28; -fx-max-height: 28;");
        UiKit.installTooltip(closeBtn, "Đóng bảng thông tin");
        closeBtn.setOnAction(e -> setRightPanelMode(RightPanelMode.NONE));

        drawerHeader.getChildren().addAll(infoDrawerTitle, sp, closeBtn);

        infoDrawerContent.setPadding(new Insets(12));
        infoDrawerContent.setFillWidth(true);

        ScrollPane drawerScroll = new ScrollPane(infoDrawerContent);
        drawerScroll.setFitToWidth(true);
        drawerScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        drawerScroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(drawerScroll, Priority.ALWAYS);

        infoDrawer.getChildren().addAll(drawerHeader, drawerScroll);
        setVisibleManaged(infoDrawer, false);
        return infoDrawer;
    }

    private void buildAiBoxPanel() {
        aiBoxPanel.getStyleClass().add("chat-info-drawer");
        aiBoxPanel.setPrefWidth(320);
        aiBoxPanel.setMinWidth(310);
        aiBoxPanel.setMaxWidth(330);

        HBox header = new HBox(7);
        header.getStyleClass().add("chat-info-drawer-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(12, 12, 12, 14));
        StackPane spark = UiKit.iconBox(UiKit.ICON_AI_SPARKLE, 16, "#0068FF");
        Label title = new Label("Trợ lý AI");
        title.setStyle("-fx-font-size: 1.077em; -fx-font-weight: bold;");
        title.getStyleClass().add("lg-text-primary");
        Label autoBadge = new Label("Tự lưu Trí nhớ");
        autoBadge.getStyleClass().add("chip-green");
        autoBadge.setStyle("-fx-font-size: 0.769em; -fx-padding: 2 7;");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        Button clearBtn = new Button();
        clearBtn.setGraphic(UiKit.iconBox(UiKit.ICON_TRASH, 13, "#64748B"));
        clearBtn.getStyleClass().add("icon-btn");
        clearBtn.setStyle("-fx-min-width: 26; -fx-min-height: 26; -fx-max-width: 26; -fx-max-height: 26;");
        UiKit.installTooltip(clearBtn, "Xóa lịch sử hỏi AI của đoạn chat này");
        clearBtn.setOnAction(e -> {
            if (currentConv != null) {
                aiHistoryByConv.remove(currentConv.id());
                renderAiBox();
            }
        });

        Button closeBtn = new Button();
        closeBtn.setGraphic(UiKit.iconBox(UiKit.ICON_CLOSE, 14, "#64748B"));
        closeBtn.getStyleClass().add("icon-btn");
        closeBtn.setStyle("-fx-min-width: 26; -fx-min-height: 26; -fx-max-width: 26; -fx-max-height: 26;");
        UiKit.installTooltip(closeBtn, "Đóng Chatbox Trợ lý AI");
        closeBtn.setOnAction(e -> setRightPanelMode(RightPanelMode.NONE));

        header.getChildren().addAll(spark, title, autoBadge, sp, clearBtn, closeBtn);

        // Quick task chips
        FlowPane quickPane = new FlowPane(6, 6);
        quickPane.setPadding(new Insets(10, 12, 6, 12));
        quickPane.getChildren().addAll(
                createQuickAiChip("Tóm tắt đoạn chat", () -> submitAiBoxPrompt("Tóm tắt đoạn chat này ngắn gọn theo ý chính.")),
                createQuickAiChip("Gợi ý trả lời", () -> submitAiBoxPrompt("Gợi ý 1 câu trả lời ngắn gọn, đúng trọng tâm cho đoạn chat này.")),
                createQuickAiChip("Đầu việc cần làm", () -> submitAiBoxPrompt("Liệt kê các đầu việc cần làm từ đoạn chat này.")),
                createQuickAiChip("Soạn lịch sự", () -> {
                    String draft = inputField.getText() == null ? "" : inputField.getText().trim();
                    String prompt = draft.isEmpty()
                            ? "Viết lại lịch sự tin nhắn gần nhất trong đoạn chat."
                            : "Viết lại lịch sự câu sau để gửi vào chat: " + draft;
                    submitAiBoxPrompt(prompt);
                })
        );

        aiBoxMessages.setPadding(new Insets(8, 12, 12, 12));
        aiBoxMessages.setFillWidth(true);
        aiBoxScroll.setFitToWidth(true);
        aiBoxScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        aiBoxScroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        UiKit.attachAutoScrollToBottom(aiBoxScroll, aiBoxMessages);
        VBox.setVgrow(aiBoxScroll, Priority.ALWAYS);

        aiBoxStatusLbl.getStyleClass().add("caption");
        aiBoxStatusLbl.setPadding(new Insets(0, 12, 4, 12));
        setVisibleManaged(aiBoxStatusLbl, false);

        aiBoxInput.setPromptText("Hỏi AI hoặc nhờ làm việc...");
        aiBoxInput.getStyleClass().add("zalo-composer-input");
        aiBoxInput.setStyle("-fx-font-size: 0.962em; -fx-padding: 7 10;");
        VietnameseTelexIme.install(aiBoxInput);
        HBox.setHgrow(aiBoxInput, Priority.ALWAYS);
        aiBoxInput.setOnAction(e -> {
            String p = aiBoxInput.getText();
            aiBoxInput.clear();
            submitAiBoxPrompt(p);
        });

        aiBoxSendBtn.setGraphic(UiKit.iconBox(UiKit.ICON_SEND, 13, "#FFFFFF"));
        aiBoxSendBtn.setContentDisplay(ContentDisplay.RIGHT);
        aiBoxSendBtn.setGraphicTextGap(4);
        aiBoxSendBtn.getStyleClass().add("btn-primary");
        aiBoxSendBtn.setStyle("-fx-font-size: 0.885em; -fx-padding: 7 11;");
        aiBoxSendBtn.setOnAction(e -> {
            String p = aiBoxInput.getText();
            aiBoxInput.clear();
            submitAiBoxPrompt(p);
        });

        HBox composer = new HBox(7, aiBoxInput, aiBoxSendBtn);
        composer.setAlignment(Pos.CENTER_LEFT);
        composer.setPadding(new Insets(8, 12, 12, 12));

        aiBoxPanel.getChildren().addAll(header, quickPane, aiBoxScroll, aiBoxStatusLbl, composer);
        setVisibleManaged(aiBoxPanel, false);
    }

    private Button createQuickAiChip(String label, Runnable action) {
        Button b = new Button(label);
        b.getStyleClass().add("ai-quick-task-btn");
        b.setOnAction(e -> action.run());
        return b;
    }

    private void setRightPanelMode(RightPanelMode mode) {
        RightPanelMode next = (currentConv == null) ? RightPanelMode.NONE : mode;
        boolean changed = this.rightPanelMode != next;
        this.rightPanelMode = next;
        if (next == RightPanelMode.INFO) {
            renderInfoDrawer();
            applyResponsivePaneLayout(getWidth());
            if (changed) UiKit.animateSlideInRight(infoDrawer);
        } else if (next == RightPanelMode.AI_BOX) {
            renderAiBox();
            applyResponsivePaneLayout(getWidth());
            if (changed) UiKit.animateSlideInRight(aiBoxPanel);
            Platform.runLater(aiBoxInput::requestFocus);
        } else {
            applyResponsivePaneLayout(getWidth());
        }
        if (currentConv != null) {
            renderHeader(currentConv);
        }
    }

    private void applyResponsivePaneLayout(double width) {
        boolean nextNarrow = width > 0 && width < 520.0;
        if (nextNarrow != narrowChatMode) {
            narrowChatMode = nextNarrow;
            chatHeaderBox.setPadding(nextNarrow ? new Insets(8, 10, 8, 10) : new Insets(12, 18, 12, 18));
            messagesContainer.setPadding(nextNarrow ? new Insets(10, 10, 10, 10) : new Insets(16, 18, 16, 18));
            if (currentConv != null) {
                renderHeader(currentConv);
            }
        }

        VBox activeDrawer = switch (rightPanelMode) {
            case INFO -> infoDrawer;
            case AI_BOX -> aiBoxPanel;
            case NONE -> null;
        };
        VBox inactiveDrawer = switch (rightPanelMode) {
            case INFO -> aiBoxPanel;
            case AI_BOX -> infoDrawer;
            case NONE -> null;
        };
        if (inactiveDrawer != null) {
            setVisibleManaged(inactiveDrawer, false);
        }
        if (activeDrawer == null) {
            setVisibleManaged(infoDrawer, false);
            setVisibleManaged(aiBoxPanel, false);
            setRight(null);
            if (getCenter() != chatMain) {
                setCenter(chatMain);
            }
            return;
        }

        setVisibleManaged(activeDrawer, true);
        if (ResponsiveLayout.shouldOverlayDrawer(width, 760.0)) {
            setRight(null);
            activeDrawer.setMinWidth(0);
            activeDrawer.setPrefWidth(Region.USE_COMPUTED_SIZE);
            activeDrawer.setMaxWidth(Double.MAX_VALUE);
            if (getCenter() != activeDrawer) {
                setCenter(activeDrawer);
            }
        } else {
            if (getCenter() != chatMain) {
                setCenter(chatMain);
            }
            double dw = ResponsiveLayout.drawerWidthFor(width);
            activeDrawer.setMinWidth(240);
            activeDrawer.setPrefWidth(dw);
            activeDrawer.setMaxWidth(380);
            if (getRight() != activeDrawer) {
                setRight(activeDrawer);
            }
        }
    }

    private void renderAiBox() {
        aiBoxMessages.getChildren().clear();
        if (currentConv == null) return;
        List<AiBoxEntry> entries = aiHistoryByConv.getOrDefault(currentConv.id(), List.of());
        if (entries.isEmpty()) {
            VBox welcome = new VBox(6);
            welcome.getStyleClass().add("drawer-section");
            welcome.setPadding(new Insets(12));
            Label wTitle = new Label("AI sẵn sàng làm việc trong đoạn chat này");
            wTitle.setWrapText(true);
            wTitle.setStyle("-fx-font-size: 0.962em; -fx-font-weight: bold;");
            wTitle.getStyleClass().add("lg-text-primary");
            Label wDesc = new Label("Hỏi đáp, tóm tắt, rút trích đầu việc hoặc soạn phản hồi dựa trên Trí nhớ AI toàn tổ chức. Bạn cũng có thể gõ @ai ngay trong khung chat chính.\n\nMọi trao đổi 2 chiều trong đoạn chat đều được tự động lưu vào Trí nhớ AI.");
            wDesc.setWrapText(true);
            wDesc.getStyleClass().add("caption");
            welcome.getChildren().addAll(wTitle, wDesc);
            aiBoxMessages.getChildren().add(welcome);
            return;
        }

        for (AiBoxEntry entry : entries) {
            if (entry.fromUser()) {
                Label lbl = new Label(entry.text());
                lbl.setWrapText(true);
                lbl.maxWidthProperty().bind(Bindings.max(180.0, aiBoxScroll.widthProperty().multiply(0.82)));
                lbl.getStyleClass().add("ai-box-bubble-user");
                HBox row = new HBox(lbl);
                row.setAlignment(Pos.CENTER_RIGHT);
                aiBoxMessages.getChildren().add(row);
            } else {
                VBox botCard = new VBox(6);
                botCard.maxWidthProperty().bind(Bindings.max(190.0, aiBoxScroll.widthProperty().multiply(0.88)));
                botCard.getStyleClass().add("ai-box-bubble-bot");

                Label ansLbl = new Label(entry.text());
                ansLbl.setWrapText(true);
                ansLbl.setStyle("-fx-font-size: 0.923em;");
                ansLbl.getStyleClass().add(entry.error() ? "lg-text-danger" : "lg-text-primary");
                botCard.getChildren().add(ansLbl);

                if (entry.citations() != null && !entry.citations().isEmpty()) {
                    FlowPane citPane = new FlowPane(5, 5);
                    int limit = Math.min(3, entry.citations().size());
                    for (int i = 0; i < limit; i++) {
                        AiAnswerDto.Citation cit = entry.citations().get(i);
                        if (cit.hasMessageTarget()) {
                            String rawTitle = cit.title() != null ? cit.title() : "Tin nhắn nguồn";
                            String shortTitle = rawTitle.length() > 36 ? rawTitle.substring(0, 33) + "..." : rawTitle;
                            Button srcBtn = new Button("↗ " + shortTitle);
                            srcBtn.getStyleClass().add("ai-quick-task-btn");
                            srcBtn.setStyle("-fx-font-size: 0.75em; -fx-padding: 3 8; -fx-cursor: hand; -fx-text-fill: #2563EB;");
                            String tip = "Nhấn để đi tới tin nhắn nguồn"
                                    + (cit.messageSnippet() != null && !cit.messageSnippet().isBlank() ? "\n\"" + cit.messageSnippet() + "\"" : "");
                            UiKit.installTooltip(srcBtn, tip);
                            srcBtn.setOnAction(e -> handleCitationClick(cit));
                            citPane.getChildren().add(srcBtn);
                        } else {
                            String prefix = "INHERITED_MEMORY".equalsIgnoreCase(cit.sourceType()) ? "Trí nhớ: " : "TL: ";
                            String txt = prefix + (cit.title().length() > 26 ? cit.title().substring(0, 23) + "..." : cit.title());
                            Label chip = new Label(txt);
                            chip.getStyleClass().add("chip-blue");
                            chip.setStyle("-fx-font-size: 0.731em; -fx-padding: 2 6;");
                            citPane.getChildren().add(chip);
                        }
                    }
                    botCard.getChildren().add(citPane);
                }

                if (!entry.error()) {
                    Button insertBtn = new Button("Chèn vào chat");
                    insertBtn.getStyleClass().add("ai-quick-task-btn");
                    insertBtn.setOnAction(e -> insertDraftText(extractSendableDraft(entry.text())));

                    Button sendChatBtn = new Button("Gửi vào chat");
                    sendChatBtn.getStyleClass().add("btn-secondary");
                    sendChatBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 4 10; -fx-font-weight: bold;");
                    sendChatBtn.setOnAction(e -> {
                        String clean = extractSendableDraft(entry.text());
                        if (!clean.isBlank()) sendTextMessageDirectly(clean);
                    });

                    Button copyBtn = new Button("Sao chép");
                    copyBtn.getStyleClass().add("ai-quick-task-btn");
                    copyBtn.setOnAction(e -> {
                        ClipboardContent cc = new ClipboardContent();
                        cc.putString(extractSendableDraft(entry.text()));
                        Clipboard.getSystemClipboard().setContent(cc);
                        showTransientInfo("Đã sao chép phản hồi AI.");
                    });

                    FlowPane actions = new FlowPane(5, 5, insertBtn, sendChatBtn, copyBtn);
                    botCard.getChildren().add(actions);
                }

                HBox row = new HBox(botCard);
                row.setAlignment(Pos.CENTER_LEFT);
                aiBoxMessages.getChildren().add(row);
            }
        }
        UiKit.scrollToBottom(aiBoxScroll);
    }

    private void submitAiBoxPrompt(String rawPrompt) {
        if (currentConv == null || aiBoxBusy) return;
        String prompt = rawPrompt == null ? "" : rawPrompt.trim();
        if (prompt.isEmpty()) return;

        final ConversationItem conv = currentConv;
        final String convId = conv.id();
        List<AiBoxEntry> list = aiHistoryByConv.computeIfAbsent(convId, k -> new ArrayList<>());
        List<String[]> historyPayload = new ArrayList<>();
        int start = Math.max(0, list.size() - 6);
        for (int i = start; i < list.size(); i++) {
            AiBoxEntry e = list.get(i);
            if (!e.error()) {
                historyPayload.add(new String[]{e.fromUser() ? "user" : "model", e.text()});
            }
        }
        list.add(new AiBoxEntry(true, prompt, List.of(), 0.0, false));
        aiBoxBusy = true;
        aiBoxSendBtn.setDisable(true);
        aiBoxStatusLbl.setText("Đang xử lý cùng Trí nhớ AI...");
        setVisibleManaged(aiBoxStatusLbl, true);
        renderAiBox();

        final List<String> recentSnapshot = buildRecentTranscriptLines(200);
        new Thread(() -> {
            AiAnswerDto res = apiClient.queryInChatAssistant(convId, conv.title(), prompt, historyPayload, recentSnapshot);
            Platform.runLater(() -> {
                aiBoxBusy = false;
                aiBoxSendBtn.setDisable(false);
                setVisibleManaged(aiBoxStatusLbl, false);
                List<AiBoxEntry> target = aiHistoryByConv.computeIfAbsent(convId, k -> new ArrayList<>());
                String answerText = res.answer() != null && !res.answer().isBlank()
                        ? res.answer().trim()
                        : "Không có phản hồi từ Trợ lý AI.";
                target.add(new AiBoxEntry(
                        false,
                        answerText,
                        res.citations() != null ? res.citations() : List.of(),
                        res.confidence(),
                        !res.success() || res.securityBlocked()
                ));
                if (currentConv != null && currentConv.id().equals(convId) && rightPanelMode == RightPanelMode.AI_BOX) {
                    renderAiBox();
                }
            });
        }, "pulsedesk-ai-box").start();
    }

    private void renderInfoDrawer() {
        infoDrawerContent.getChildren().clear();
        if (currentConv == null) {
            infoDrawerTitle.setText("Thông tin hội thoại");
            return;
        }
        final ConversationItem conv = currentConv;
        infoDrawerTitle.setText(conv.isGroup() ? "Thông tin nhóm" : "Thông tin hội thoại");

        LocalClientConfig cfg = ServerEndpointConfig.getLocalConfig();
        boolean isPinned = cfg.getStringSet(KEY_PINNED).contains(conv.id());
        boolean isMuted = cfg.getStringSet(KEY_MUTED).contains(conv.id());

        // --- Card 1: Hero Profile & 4 Quick Action Buttons ---
        VBox heroCard = new VBox(8);
        heroCard.getStyleClass().add("drawer-section");
        heroCard.setAlignment(Pos.CENTER);
        heroCard.setPadding(new Insets(16, 12, 14, 12));

        StackPane avatar = conv.isGroup()
                ? UiKit.createGroupAvatar(conv.title(), 62)
                : UiKit.createAvatar(conv.title(), 62, !conv.spam());

        HBox nameRow = new HBox(6);
        nameRow.setAlignment(Pos.CENTER);
        Label nameLbl = new Label(conv.title());
        nameLbl.setStyle("-fx-font-size: 1.115em; -fx-font-weight: bold;");
        nameLbl.getStyleClass().add("lg-text-primary");
        nameLbl.setWrapText(true);
        nameLbl.setAlignment(Pos.CENTER);
        nameRow.getChildren().add(nameLbl);
        if (conv.isGroup()) {
            Button editIconBtn = new Button();
            editIconBtn.setGraphic(UiKit.iconBox(UiKit.ICON_EDIT, 13, "#475569"));
            editIconBtn.getStyleClass().add("mini-clear-btn");
            UiKit.installTooltip(editIconBtn, "Đổi tên / chủ đề nhóm");
            editIconBtn.setOnAction(e -> openEditGroupDialog());
            nameRow.getChildren().add(editIconBtn);
        }

        heroCard.getChildren().addAll(avatar, nameRow);

        HBox chipsRow = new HBox(6);
        chipsRow.setAlignment(Pos.CENTER);
        if (conv.isGroup() && conv.groupCode() != null && !conv.groupCode().isBlank()) {
            Label codeChip = new Label("Mã phòng: #" + conv.groupCode());
            codeChip.getStyleClass().addAll("chip-slate", "chip-copyable");
            UiKit.installTooltip(codeChip, "Nhấn để sao chép mã phòng");
            codeChip.setOnMouseClicked(e -> {
                copyToClipboard(conv.groupCode());
                showTransientInfo("Đã sao chép mã phòng: " + conv.groupCode());
            });
            chipsRow.getChildren().add(codeChip);
        } else if (conv.subtitle() != null && conv.subtitle().contains("@")) {
            String handle = conv.subtitle().split("•")[0].trim();
            Label handleChip = new Label(handle);
            handleChip.getStyleClass().addAll("chip-blue", "chip-copyable");
            UiKit.installTooltip(handleChip, "Nhấn để sao chép @username");
            handleChip.setOnMouseClicked(e -> {
                copyToClipboard(handle);
                showTransientInfo("Đã sao chép: " + handle);
            });
            chipsRow.getChildren().add(handleChip);
        }
        String topic = (conv.issueType() == null || conv.issueType().isBlank()) ? "Tư vấn chung" : conv.issueType();
        Label topicLbl = new Label(topic);
        topicLbl.getStyleClass().add("chip-blue");
        chipsRow.getChildren().add(topicLbl);
        heroCard.getChildren().add(chipsRow);

        HBox quickRow = new HBox(10);
        quickRow.setAlignment(Pos.CENTER);
        quickRow.setPadding(new Insets(6, 0, 0, 0));

        quickRow.getChildren().add(buildQuickActionBtn(
                isMuted ? UiKit.ICON_BELL_OFF : UiKit.ICON_BELL,
                isMuted ? "Bật TB" : "Tắt TB",
                isMuted,
                () -> {
                    boolean nowMuted = ServerEndpointConfig.getLocalConfig().toggleInSet(KEY_MUTED, conv.id());
                    renderHeader(currentConv);
                    onSidebarFilterChanged.run();
                    showTransientInfo(nowMuted ? "Đã tắt thông báo hội thoại này." : "Đã bật lại thông báo hội thoại này.");
                }
        ));
        quickRow.getChildren().add(buildQuickActionBtn(
                UiKit.ICON_PIN,
                isPinned ? "Bỏ ghim" : "Ghim",
                isPinned,
                () -> {
                    boolean nowPinned = ServerEndpointConfig.getLocalConfig().toggleInSet(KEY_PINNED, conv.id());
                    renderHeader(currentConv);
                    onSidebarFilterChanged.run();
                    showTransientInfo(nowPinned ? "Đã ghim hội thoại lên đầu danh sách." : "Đã bỏ ghim hội thoại.");
                }
        ));
        quickRow.getChildren().add(buildQuickActionBtn(
                UiKit.ICON_SEARCH,
                "Tìm kiếm",
                false,
                this::openInChatSearch
        ));
        if (conv.isGroup()) {
            quickRow.getChildren().add(buildQuickActionBtn(
                    UiKit.ICON_USER_PLUS,
                    "Thêm TV",
                    false,
                    this::openInviteMembersDialog
            ));
        } else {
            quickRow.getChildren().add(buildQuickActionBtn(
                    UiKit.ICON_CHECK_SHIELD,
                    "Đã đọc",
                    false,
                    this::markCurrentConversationRead
            ));
        }
        heroCard.getChildren().add(quickRow);
        infoDrawerContent.getChildren().add(heroCard);

        // --- Card 2: Thành viên nhóm (chỉ hiển thị cho nhóm) ---
        if (conv.isGroup()) {
            String myRole = myGroupRole(conv);
            boolean iAmOwner = "OWNER".equals(myRole);
            boolean iAmAdminOrOwner = iAmOwner || "ADMIN".equals(myRole);
            boolean canAdd = !conv.onlyAdminsCanAddMembers() || iAmAdminOrOwner;
            boolean canEditInfo = !conv.onlyAdminsCanEditInfo() || iAmAdminOrOwner;

            VBox membersCard = new VBox(8);
            membersCard.getStyleClass().add("drawer-section");
            List<String> memberIds = conv.memberIds() != null ? new ArrayList<>(conv.memberIds()) : new ArrayList<>();
            List<RegisteredUserDto> directory = directoryUsersSupplier.get();
            memberIds.sort((a, b) -> Integer.compare(
                    groupRoleSortOrder(roleOfMember(conv, directory, a)),
                    groupRoleSortOrder(roleOfMember(conv, directory, b))));

            HBox mHeader = new HBox(6);
            mHeader.setAlignment(Pos.CENTER_LEFT);
            Label mTitle = new Label("Thành viên (" + memberIds.size() + ")");
            mTitle.getStyleClass().add("field-label");
            Region mSp = new Region();
            HBox.setHgrow(mSp, Priority.ALWAYS);
            Button addBtn = new Button("+ Thêm");
            addBtn.getStyleClass().add("btn-ghost");
            addBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 3 8;");
            addBtn.setDisable(!canAdd);
            UiKit.installTooltip(addBtn, canAdd ? "Thêm thành viên vào nhóm" : "Chỉ Trưởng/Phó nhóm được thêm thành viên");
            addBtn.setOnAction(e -> openInviteMembersDialog());
            mHeader.getChildren().addAll(mTitle, mSp, addBtn);
            membersCard.getChildren().add(mHeader);

            if (memberIds.isEmpty()) {
                membersCard.getChildren().add(new Label("Chưa có dữ liệu thành viên.") {{ getStyleClass().add("muted"); }});
            } else {
                int limit = showAllDrawerMembers ? memberIds.size() : Math.min(5, memberIds.size());
                for (int i = 0; i < limit; i++) {
                    String mid = memberIds.get(i);
                    RegisteredUserDto found = findUserForMemberId(directory, mid);
                    String realName = found != null
                            ? found.bestDisplayName()
                            : (session.matchesUserId(mid) ? session.bestDisplayName() : mid);
                    String handle = found != null && !found.displayHandle().isEmpty()
                            ? found.displayHandle()
                            : (session.matchesUserId(mid) && !session.displayHandle().isEmpty() ? session.displayHandle() : mid);
                    String nick = conv.nicknameFor(
                            mid,
                            found != null ? found.email() : "",
                            found != null ? found.staffId() : "",
                            found != null ? found.username() : "",
                            found != null ? found.id() : "",
                            found != null ? found.canonicalKey() : ""
                    );
                    String mRole = roleOfMember(conv, directory, mid);
                    boolean mMuted = isMemberMuted(conv, directory, mid);
                    String dispName = !nick.isBlank() ? nick : realName;
                    String sub = !nick.isBlank() ? (realName + " • " + handle) : handle;
                    String memberTargetKey = found != null ? found.serverUserId() : mid;

                    HBox mRow = new HBox(8);
                    mRow.setAlignment(Pos.CENTER_LEFT);
                    HBox nameWithBadge = new HBox(5);
                    nameWithBadge.setAlignment(Pos.CENTER_LEFT);
                    Label nLbl = new Label(dispName + (session.matchesUserId(mid) ? " (Bạn)" : ""));
                    nLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
                    nLbl.getStyleClass().add("lg-text-primary");
                    nLbl.setTextOverrun(OverrunStyle.ELLIPSIS);
                    nameWithBadge.getChildren().add(nLbl);
                    if ("OWNER".equals(mRole)) {
                        Label chip = new Label("Trưởng nhóm");
                        chip.getStyleClass().add("chip-amber");
                        nameWithBadge.getChildren().add(chip);
                    } else if ("ADMIN".equals(mRole)) {
                        Label chip = new Label("Phó nhóm");
                        chip.getStyleClass().add("chip-blue");
                        nameWithBadge.getChildren().add(chip);
                    }
                    if (mMuted) {
                        Label chip = new Label("Cấm chat");
                        chip.getStyleClass().add("chip-red");
                        nameWithBadge.getChildren().add(chip);
                    }

                    VBox mTxt = new VBox(1,
                            nameWithBadge,
                            new Label(sub) {{
                                getStyleClass().add("caption");
                                setTextOverrun(OverrunStyle.ELLIPSIS);
                            }});
                    HBox.setHgrow(mTxt, Priority.ALWAYS);

                    Button memberMenuBtn = new Button();
                    memberMenuBtn.setGraphic(UiKit.iconBox(UiKit.ICON_MORE_DOTS, 14, "#64748B"));
                    memberMenuBtn.getStyleClass().add("mini-clear-btn");
                    UiKit.installTooltip(memberMenuBtn, "Tùy chọn & phân quyền thành viên");
                    memberMenuBtn.setOnAction(e -> {
                        ContextMenu cm = buildMemberAdminMenu(conv, mid, memberTargetKey, realName, nick, mRole, mMuted, myRole);
                        if (!cm.getItems().isEmpty()) {
                            cm.show(memberMenuBtn, Side.BOTTOM, 0, 2);
                        }
                    });
                    mRow.getChildren().addAll(UiKit.createAvatar(dispName, 28, false), mTxt, memberMenuBtn);
                    membersCard.getChildren().add(mRow);
                }
                if (memberIds.size() > 5) {
                    Button toggleMoreBtn = new Button(showAllDrawerMembers
                            ? "Thu gọn"
                            : "Xem tất cả (" + memberIds.size() + ")");
                    toggleMoreBtn.getStyleClass().add("btn-ghost");
                    toggleMoreBtn.setMaxWidth(Double.MAX_VALUE);
                    toggleMoreBtn.setStyle("-fx-font-size: 0.885em; -fx-padding: 4 8;");
                    toggleMoreBtn.setOnAction(e -> {
                        showAllDrawerMembers = !showAllDrawerMembers;
                        renderInfoDrawer();
                    });
                    membersCard.getChildren().add(toggleMoreBtn);
                }
            }

            VBox grpActions = new VBox(2);
            grpActions.setPadding(new Insets(4, 0, 0, 0));
            Button editGrpRow = buildDrawerActionRow(
                    UiKit.ICON_EDIT, "Đổi tên / chủ đề nhóm", false, this::openEditGroupDialog);
            editGrpRow.setDisable(!canEditInfo);
            grpActions.getChildren().add(editGrpRow);
            grpActions.getChildren().add(buildDrawerActionRow(
                    UiKit.ICON_EDIT, "Đổi biệt danh thành viên...", false, this::openGroupNicknamesDialog));
            grpActions.getChildren().add(buildDrawerActionRow(
                    UiKit.ICON_SHIELD_ADMIN, "Quản lý thành viên & phân quyền...", false, this::openGroupMemberAdminDialog));
            if (conv.groupCode() != null && !conv.groupCode().isBlank()) {
                grpActions.getChildren().add(buildDrawerActionRow(
                        UiKit.ICON_COPY, "Sao chép mã phòng (#" + conv.groupCode() + ")", false, () -> {
                            copyToClipboard(conv.groupCode());
                            showTransientInfo("Đã sao chép mã phòng: " + conv.groupCode());
                        }));
            }
            membersCard.getChildren().add(grpActions);
            infoDrawerContent.getChildren().add(membersCard);
        }

        // (Đã gỡ thẻ Điều phối CSKH — mọi tài khoản đều là người dùng ngang nhau; vai trò nhóm vẫn giữ nguyên ở Card 2.)

        // --- Card 4: Tệp đã chia sẻ ---
        List<ChatMessageItem> withFiles = messages.stream()
                .filter(m -> m.attachment() != null && m.attachment().fileName() != null && !m.attachment().fileName().isBlank())
                .toList();

        VBox filesCard = new VBox(7);
        filesCard.getStyleClass().add("drawer-section");
        HBox fHead = new HBox(6);
        fHead.setAlignment(Pos.CENTER_LEFT);
        Label fTitle = new Label("Tệp đã chia sẻ (" + withFiles.size() + ")");
        fTitle.getStyleClass().add("field-label");
        Region fSp = new Region();
        HBox.setHgrow(fSp, Priority.ALWAYS);
        Button viewAllFilesBtn = new Button("Xem tất cả");
        viewAllFilesBtn.getStyleClass().add("btn-ghost");
        viewAllFilesBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 3 8;");
        viewAllFilesBtn.setOnAction(e -> openSharedFilesDialog());
        fHead.getChildren().addAll(fTitle, fSp, viewAllFilesBtn);
        filesCard.getChildren().add(fHead);

        if (withFiles.isEmpty()) {
            Label empty = new Label("Chưa có tệp nào được chia sẻ.");
            empty.getStyleClass().add("muted");
            filesCard.getChildren().add(empty);
        } else {
            int shown = 0;
            for (int i = withFiles.size() - 1; i >= 0 && shown < 3; i--, shown++) {
                ChatMessageItem.AttachmentItem att = withFiles.get(i).attachment();
                HBox fRow = new HBox(8);
                fRow.getStyleClass().add("drawer-file-row");
                fRow.setAlignment(Pos.CENTER_LEFT);
                VBox fMeta = new VBox(1,
                        new Label(att.fileName()) {{
                            setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
                            getStyleClass().add("lg-text-primary");
                            setTextOverrun(OverrunStyle.ELLIPSIS);
                        }},
                        new Label(att.fileSize()) {{ getStyleClass().add("caption"); }});
                HBox.setHgrow(fMeta, Priority.ALWAYS);
                fRow.getChildren().addAll(UiKit.iconBox(UiKit.ICON_FILE, 16, "#0068FF"), fMeta);
                UiKit.installTooltip(fRow, "Nhấn để mở hoặc tải " + att.fileName());
                fRow.setOnMouseClicked(e -> {
                    Button dummy = new Button();
                    handleOpenOrDownloadAttachment(att, dummy);
                });
                filesCard.getChildren().add(fRow);
            }
        }
        infoDrawerContent.getChildren().add(filesCard);

        // --- Card 5: Trợ lý AI & Tiện ích ---
        VBox utilCard = new VBox(2);
        utilCard.getStyleClass().add("drawer-section");
        Label uTitle = new Label("Trợ lý AI & Tiện ích");
        uTitle.getStyleClass().add("field-label");
        uTitle.setPadding(new Insets(0, 0, 4, 2));
        utilCard.getChildren().add(uTitle);

        Button openAiBoxRow = buildDrawerActionRow(
                UiKit.ICON_AI_SPARKLE, "Mở Chatbox Trợ lý AI", false, () -> setRightPanelMode(RightPanelMode.AI_BOX));
        utilCard.getChildren().add(openAiBoxRow);

        Button saveMemRow = buildDrawerActionRow(
                UiKit.ICON_AI_SPARKLE, "Lưu ngay vào Trí nhớ AI", false, this::distillCurrentConversation);
        UiKit.installTooltip(saveMemRow, "Mọi đoạn chat đều tự động lưu Trí nhớ AI; bấm để chưng cất ngay");
        utilCard.getChildren().add(saveMemRow);

        if (conv.isGroup()) {
            utilCard.getChildren().add(buildDrawerActionRow(
                    UiKit.ICON_CHECK_SHIELD, "Đánh dấu đã đọc", false, this::markCurrentConversationRead));
        }

        utilCard.getChildren().add(buildDrawerActionRow(
                UiKit.ICON_REFRESH, "Tải lại tin nhắn", false, () -> showConversation(currentConv)));

        utilCard.getChildren().add(buildDrawerActionRow(
                UiKit.ICON_DOWNLOAD, "Xuất lịch sử chat (.txt)...", false, this::exportTranscript));

        Label statFooter = new Label("Tin nhắn: " + messages.size() + " • Tệp: " + withFiles.size());
        statFooter.getStyleClass().add("caption");
        statFooter.setPadding(new Insets(6, 4, 0, 4));
        utilCard.getChildren().add(statFooter);
        infoDrawerContent.getChildren().add(utilCard);

        // --- Card 6: Thiết lập bảo mật & Quản lý ---
        VBox manageCard = new VBox(2);
        manageCard.getStyleClass().add("drawer-section");
        Label mgTitle = new Label("Thiết lập bảo mật & Quản lý");
        mgTitle.getStyleClass().add("field-label");
        mgTitle.setPadding(new Insets(0, 0, 4, 2));
        manageCard.getChildren().add(mgTitle);

        manageCard.getChildren().add(buildDrawerActionRow(
                UiKit.ICON_WARNING,
                conv.spam() ? "Khôi phục không phải Spam" : "Đánh dấu là Spam...",
                false,
                () -> {
                    if (conv.spam()) {
                        toggleSpam(false, "");
                    } else {
                        TextInputDialog dlg = new TextInputDialog("Đánh dấu thủ công");
                        dlg.initOwner(ownerStage);
                        dlg.setTitle("Đánh dấu là Spam");
                        dlg.setHeaderText("Đưa hội thoại \"" + conv.title() + "\" vào Mục Spam của bạn (chỉ ẩn trên tài khoản của bạn)");
                        dlg.setContentText("Lý do (tùy chọn):");
                        dlg.showAndWait().ifPresent(reason -> toggleSpam(true, reason.trim()));
                    }
                }
        ));

        manageCard.getChildren().add(buildDrawerActionRow(
                UiKit.ICON_TRASH, "Xóa lịch sử tin nhắn...", true, this::confirmClearMessages));

        if (conv.isGroup()) {
            String myRole = myGroupRole(conv);
            if ("OWNER".equals(myRole) || "ADMIN".equals(myRole)) {
                VBox permsBox = new VBox(6);
                permsBox.setPadding(new Insets(8, 4, 6, 4));
                Label pLbl = new Label("Phân quyền nhóm");
                pLbl.getStyleClass().add("field-label");

                CheckBox cbSend = new CheckBox("Chỉ Trưởng/Phó nhóm được nhắn tin");
                cbSend.setSelected(conv.onlyAdminsCanSend());
                CheckBox cbEdit = new CheckBox("Chỉ Trưởng/Phó nhóm sửa tên/ghim");
                cbEdit.setSelected(conv.onlyAdminsCanEditInfo());
                CheckBox cbAdd = new CheckBox("Chỉ Trưởng/Phó nhóm thêm TV");
                cbAdd.setSelected(conv.onlyAdminsCanAddMembers());

                Runnable savePerms = () -> new Thread(() -> {
                    var res = apiClient.updateGroupSettings(conv.id(), cbSend.isSelected(), cbEdit.isSelected(), cbAdd.isSelected());
                    Platform.runLater(() -> {
                        if (res.success() && res.group() != null) {
                            updateConversationMetadata(res.group());
                            showTransientInfo("Đã cập nhật phân quyền nhóm.");
                            onRefreshSidebar.run();
                        } else {
                            showTransientError(res.errorMessage());
                            renderInfoDrawer();
                        }
                    });
                }, "pulsedesk-grp-perms").start();
                cbSend.setOnAction(e -> savePerms.run());
                cbEdit.setOnAction(e -> savePerms.run());
                cbAdd.setOnAction(e -> savePerms.run());
                permsBox.getChildren().addAll(pLbl, cbSend, cbEdit, cbAdd);
                manageCard.getChildren().add(permsBox);
            }

            manageCard.getChildren().add(buildDrawerActionRow(
                    UiKit.ICON_LOGOUT, "Rời khỏi nhóm...", true, this::confirmLeaveGroup));
            if ("OWNER".equals(myRole)) {
                manageCard.getChildren().add(buildDrawerActionRow(
                        UiKit.ICON_TRASH, "Giải tán nhóm...", true, this::confirmDisbandGroup));
            }
        }
        infoDrawerContent.getChildren().add(manageCard);
    }

    private VBox buildQuickActionBtn(String iconPath, String labelText, boolean active, Runnable onClick) {
        Button btn = new Button();
        btn.setGraphic(UiKit.iconBox(iconPath, 17, active ? "#0068FF" : "#334155"));
        if (active) {
            btn.getStyleClass().addAll("drawer-quick-btn", "drawer-quick-btn-active");
        } else {
            btn.getStyleClass().add("drawer-quick-btn");
        }
        btn.setOnAction(e -> onClick.run());

        Label lbl = new Label(labelText);
        lbl.setStyle("-fx-font-size: 0.808em;" + (active ? " -fx-font-weight: bold;" : ""));
        lbl.getStyleClass().add(active ? "lg-text-accent" : "lg-text-secondary");
        lbl.setWrapText(true);
        lbl.setAlignment(Pos.CENTER);

        VBox wrap = new VBox(4, btn, lbl);
        wrap.setAlignment(Pos.TOP_CENTER);
        wrap.setPrefWidth(62);
        return wrap;
    }

    private Button buildDrawerActionRow(String iconPath, String text, boolean danger, Runnable onClick) {
        Button row = new Button(text);
        row.setGraphic(UiKit.iconBox(iconPath, 15, danger ? "#DC2626" : "#475569"));
        row.getStyleClass().add(danger ? "drawer-action-row-danger" : "drawer-action-row");
        row.setMaxWidth(Double.MAX_VALUE);
        row.setOnAction(e -> onClick.run());
        return row;
    }

    private void markCurrentConversationRead() {
        if (currentConv == null) return;
        final String convId = currentConv.id();
        new Thread(() -> {
            boolean ok = apiClient.markConversationRead(convId);
            Platform.runLater(() -> {
                if (ok) {
                    showTransientInfo("Đã đánh dấu hội thoại là đã đọc.");
                    onRefreshSidebar.run();
                } else {
                    showTransientError("Không thể đánh dấu đã đọc lúc này.");
                }
            });
        }, "pulsedesk-mark-read").start();
    }

    private void openEditGroupDialog() {
        if (currentConv == null || !currentConv.isGroup()) return;
        final ConversationItem conv = currentConv;
        Stage d = createModalStage("Đổi tên / chủ đề nhóm");

        TextField nameF = new TextField(conv.title());
        VietnameseTelexIme.install(nameF);
        TextField topicF = new TextField(conv.issueType() == null ? "" : conv.issueType());
        VietnameseTelexIme.install(topicF);
        Label errLbl = new Label("");
        errLbl.setWrapText(true);
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button saveBtn = new Button("Lưu thay đổi");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setOnAction(e -> {
            String newName = nameF.getText().trim();
            String newTopic = topicF.getText().trim();
            if (newName.isEmpty()) {
                errLbl.setText("Tên nhóm không được để trống.");
                return;
            }
            saveBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.updateGroupInfo(conv.id(), newName, newTopic);
                Platform.runLater(() -> {
                    saveBtn.setDisable(false);
                    if (!res.success() || res.group() == null) {
                        errLbl.setText(res.errorMessage());
                        return;
                    }
                    updateConversationMetadata(res.group());
                    showTransientInfo("Đã cập nhật thông tin nhóm thành công.");
                    onRefreshSidebar.run();
                    d.close();
                });
            }, "pulsedesk-grp-edit").start();
        });

        VBox card = new VBox(8,
                new Label("Tên nhóm") {{ getStyleClass().add("field-label"); }}, nameF,
                new Label("Chủ đề") {{ getStyleClass().add("field-label"); }}, topicF,
                errLbl, saveBtn);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        showModal(d, UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }}), 400, 260);
    }

    private void openSingleNicknameDialog(String memberId, String realName, String currentNick) {
        if (currentConv == null || !currentConv.isGroup()) return;
        final ConversationItem conv = currentConv;
        Stage d = createModalStage("Đặt biệt danh — " + realName);

        Label hint = new Label("Biệt danh chỉ hiển thị trong nhóm \"" + conv.title() + "\". Để trống để dùng lại tên gốc.");
        hint.getStyleClass().add("muted");
        hint.setWrapText(true);

        TextField nickF = new TextField(currentNick == null ? "" : currentNick);
        nickF.setPromptText("VD: Tech Lead, PM, Backend Dev...");
        VietnameseTelexIme.install(nickF);

        Label errLbl = new Label("");
        errLbl.setWrapText(true);
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button clearBtn = new Button("Xóa biệt danh");
        clearBtn.getStyleClass().add("btn-ghost");
        clearBtn.setOnAction(e -> nickF.clear());

        Button saveBtn = new Button("Lưu biệt danh");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setDefaultButton(true);
        saveBtn.setOnAction(e -> {
            String nextNick = nickF.getText() == null ? "" : nickF.getText().trim();
            saveBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.updateGroupNickname(conv.id(), memberId, nextNick);
                Platform.runLater(() -> {
                    saveBtn.setDisable(false);
                    if (!res.success() || res.group() == null) {
                        errLbl.setText(res.errorMessage());
                        return;
                    }
                    updateConversationMetadata(res.group());
                    showTransientInfo(nextNick.isEmpty()
                            ? "Đã khôi phục tên gốc cho " + realName + "."
                            : "Đã đổi biệt danh của " + realName + " thành \"" + nextNick + "\".");
                    onRefreshSidebar.run();
                    d.close();
                });
            }, "pulsedesk-grp-nick").start();
        });

        HBox actions = new HBox(8, clearBtn, saveBtn);
        HBox.setHgrow(saveBtn, Priority.ALWAYS);
        saveBtn.setMaxWidth(Double.MAX_VALUE);

        VBox card = new VBox(10,
                new Label("Thành viên: " + realName) {{ getStyleClass().add("field-label"); }},
                hint, nickF, errLbl, actions);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }});
        showModal(d, root, 420, 230);
        nickF.requestFocus();
    }

    private void openGroupNicknamesDialog() {
        if (currentConv == null || !currentConv.isGroup()) return;
        final ConversationItem conv = currentConv;
        Stage d = createModalStage("Đổi biệt danh thành viên — " + conv.title());

        Label sub = new Label("Biệt danh chỉ áp dụng bên trong nhóm này. Để trống ô để dùng lại tên thật.");
        sub.getStyleClass().add("muted");
        sub.setWrapText(true);

        List<RegisteredUserDto> directory = directoryUsersSupplier.get();
        List<String> memberIds = conv.memberIds() != null ? conv.memberIds() : List.of();
        Map<String, TextField> fieldMap = new LinkedHashMap<>();
        VBox rowsBox = new VBox(8);
        rowsBox.setPadding(new Insets(4));

        for (String mid : memberIds) {
            RegisteredUserDto found = findUserForMemberId(directory, mid);
            String realName = found != null
                    ? found.bestDisplayName()
                    : (session.matchesUserId(mid) ? session.bestDisplayName() : mid);
            String handle = found != null && !found.displayHandle().isEmpty()
                    ? found.displayHandle()
                    : (session.matchesUserId(mid) && !session.displayHandle().isEmpty() ? session.displayHandle() : mid);
            String currentNick = conv.nicknameFor(
                    mid,
                    found != null ? found.email() : "",
                    found != null ? found.staffId() : "",
                    found != null ? found.username() : "",
                    found != null ? found.id() : "",
                    found != null ? found.canonicalKey() : ""
            );
            String targetKey = found != null ? found.serverUserId() : mid;

            TextField nickField = new TextField(currentNick);
            nickField.setPromptText("Nhập biệt danh...");
            VietnameseTelexIme.install(nickField);
            nickField.setPrefWidth(210);
            fieldMap.put(targetKey, nickField);

            Button clearRowBtn = new Button("×");
            clearRowBtn.getStyleClass().add("mini-clear-btn");
            UiKit.installTooltip(clearRowBtn, "Xóa biệt danh (về tên gốc)");
            clearRowBtn.setOnAction(e -> nickField.clear());

            VBox meta = new VBox(1,
                    new Label(realName + (session.matchesUserId(mid) ? " (Bạn)" : "")) {{
                        setStyle("-fx-font-weight: bold; -fx-font-size: 0.923em;");
                        getStyleClass().add("lg-text-primary");
                        setTextOverrun(OverrunStyle.ELLIPSIS);
                    }},
                    new Label(handle) {{
                        getStyleClass().add("caption");
                        setTextOverrun(OverrunStyle.ELLIPSIS);
                    }});
            HBox.setHgrow(meta, Priority.ALWAYS);

            HBox row = new HBox(8, UiKit.createAvatar(currentNick.isBlank() ? realName : currentNick, 30, false), meta, nickField, clearRowBtn);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("card");
            row.setPadding(new Insets(8, 10, 8, 10));
            rowsBox.getChildren().add(row);
        }

        if (memberIds.isEmpty()) {
            rowsBox.getChildren().add(new Label("Chưa có dữ liệu thành viên trong nhóm.") {{ getStyleClass().add("muted"); }});
        }

        ScrollPane sp = new ScrollPane(rowsBox);
        sp.setFitToWidth(true);
        sp.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(sp, Priority.ALWAYS);

        Label errLbl = new Label("");
        errLbl.setWrapText(true);
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> d.close());

        Button saveBtn = new Button("Lưu tất cả biệt danh");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setDisable(fieldMap.isEmpty());
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setOnAction(e -> {
            Map<String, String> updates = new LinkedHashMap<>();
            for (var entry : fieldMap.entrySet()) {
                updates.put(entry.getKey(), entry.getValue().getText() == null ? "" : entry.getValue().getText().trim());
            }
            saveBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.updateGroupNicknames(conv.id(), updates);
                Platform.runLater(() -> {
                    saveBtn.setDisable(false);
                    if (!res.success() || res.group() == null) {
                        errLbl.setText(res.errorMessage());
                        return;
                    }
                    updateConversationMetadata(res.group());
                    renderMessages();
                    if (rightPanelMode == RightPanelMode.INFO) {
                        renderInfoDrawer();
                    }
                    showTransientInfo("Đã cập nhật biệt danh thành viên trong nhóm.");
                    onRefreshSidebar.run();
                    d.close();
                });
            }, "pulsedesk-grp-nicks").start();
        });

        HBox footer = new HBox(8, cancelBtn, saveBtn);
        HBox.setHgrow(saveBtn, Priority.ALWAYS);

        VBox card = new VBox(10,
                new Label("Biệt danh thành viên") {{ getStyleClass().add("title-md"); }},
                sub, sp, errLbl, footer);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        VBox wrap = new VBox(card);
        wrap.setPadding(new Insets(12));
        VBox.setVgrow(card, Priority.ALWAYS);
        StackPane root = UiKit.wrapAmbientBackdrop(wrap);
        showModal(d, root, 560, 500);
    }

    private void openInviteMembersDialog() {
        if (currentConv == null || !currentConv.isGroup()) return;
        final ConversationItem conv = currentConv;
        Stage d = createModalStage("Mời thêm thành viên — " + conv.title());

        Set<String> existingKeys = new HashSet<>();
        if (conv.memberIds() != null) {
            for (String m : conv.memberIds()) {
                existingKeys.add(UserSession.normalizeAccountKey(m));
            }
        }
        List<RegisteredUserDto> candidates = directoryUsersSupplier.get().stream()
                .filter(u -> !u.canonicalKey().equalsIgnoreCase(session.canonicalKey()))
                .filter(u -> !existingKeys.contains(u.canonicalKey())
                        && !existingKeys.contains(UserSession.normalizeAccountKey(u.serverUserId()))
                        && !existingKeys.contains(UserSession.normalizeAccountKey(u.id())))
                .toList();

        TextField filterF = new TextField();
        filterF.setPromptText("Tìm theo tên hoặc @username...");
        VietnameseTelexIme.install(filterF);

        Map<RegisteredUserDto, CheckBox> checkMap = new LinkedHashMap<>();
        VBox listBox = new VBox(6);
        for (RegisteredUserDto u : candidates) {
            String handle = u.displayHandle().isEmpty() ? "" : " (" + u.displayHandle() + ")";
            CheckBox cb = new CheckBox(u.bestDisplayName() + handle);
            checkMap.put(u, cb);
            listBox.getChildren().add(cb);
        }
        if (candidates.isEmpty()) {
            listBox.getChildren().add(new Label("Tất cả tài khoản hiện có đều đã ở trong nhóm.") {{ getStyleClass().add("muted"); }});
        }
        filterF.textProperty().addListener((o, ov, nv) -> {
            listBox.getChildren().clear();
            for (var entry : checkMap.entrySet()) {
                if (entry.getKey().matchesQuery(nv)) {
                    listBox.getChildren().add(entry.getValue());
                }
            }
        });

        ScrollPane sp = new ScrollPane(listBox);
        sp.setFitToWidth(true);
        sp.setPrefViewportHeight(190);
        VBox.setVgrow(sp, Priority.ALWAYS);

        Label errLbl = new Label("");
        errLbl.setWrapText(true);
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button inviteBtn = new Button("Mời vào nhóm");
        inviteBtn.getStyleClass().add("btn-primary");
        inviteBtn.setMaxWidth(Double.MAX_VALUE);
        inviteBtn.setDisable(candidates.isEmpty());
        inviteBtn.setOnAction(e -> {
            List<String> selected = new ArrayList<>();
            for (var entry : checkMap.entrySet()) {
                if (entry.getValue().isSelected()) {
                    selected.add(entry.getKey().serverUserId());
                }
            }
            if (selected.isEmpty()) {
                errLbl.setText("Vui lòng chọn ít nhất một thành viên.");
                return;
            }
            inviteBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.addGroupMembers(conv.id(), selected);
                Platform.runLater(() -> {
                    inviteBtn.setDisable(false);
                    if (!res.success() || res.group() == null) {
                        errLbl.setText(res.errorMessage());
                        return;
                    }
                    updateConversationMetadata(res.group());
                    showTransientInfo("Đã mời thêm " + selected.size() + " thành viên vào nhóm.");
                    onRefreshSidebar.run();
                    d.close();
                });
            }, "pulsedesk-grp-invite").start();
        });

        VBox card = new VBox(8,
                new Label("Chọn thành viên cần thêm") {{ getStyleClass().add("field-label"); }},
                filterF, sp, errLbl, inviteBtn);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        VBox wrap = new VBox(card);
        wrap.setPadding(new Insets(12));
        VBox.setVgrow(card, Priority.ALWAYS);
        showModal(d, UiKit.wrapAmbientBackdrop(wrap), 420, 390);
    }

    private void exportTranscript() {
        if (currentConv == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Xuất lịch sử hội thoại (.txt)");
        String safeTitle = FileTransferClient.sanitizeFileName(currentConv.title()).replace(' ', '_');
        chooser.setInitialFileName("PulseDesk_" + safeTitle + ".txt");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Tệp văn bản (*.txt)", "*.txt"));
        File target = chooser.showSaveDialog(ownerStage);
        if (target == null) return;

        StringBuilder sb = new StringBuilder();
        sb.append("PulseDesk — Lịch sử hội thoại: ").append(currentConv.title()).append('\n');
        sb.append("Mã hội thoại: ").append(currentConv.id()).append('\n');
        sb.append("Xuất lúc: ").append(new SimpleDateFormat("dd/MM/yyyy HH:mm:ss").format(new Date())).append('\n');
        sb.append("============================================================\n\n");
        for (ChatMessageItem m : messages) {
            sb.append('[').append(m.timestamp().isBlank() ? "--:--" : m.timestamp()).append("] ")
              .append(resolveSenderDisplayName(currentConv, m.senderId(), m.senderName())).append(": ")
              .append(m.content() == null ? "" : m.content()).append('\n');
            if (m.attachment() != null && !m.attachment().fileName().isBlank()) {
                sb.append("   [Tệp đính kèm: ").append(m.attachment().fileName())
                  .append(" (").append(m.attachment().fileSize()).append(")]\n");
            }
        }

        try {
            Files.writeString(target.toPath(), sb.toString(), StandardCharsets.UTF_8);
            showTransientInfo("Đã xuất lịch sử chat ra tệp: " + target.getName());
        } catch (Exception ex) {
            showTransientError("Không thể xuất tệp lịch sử chat: " + ex.getMessage());
        }
    }

    private void confirmClearMessages() {
        if (currentConv == null) return;
        final ConversationItem conv = currentConv;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Xóa lịch sử tin nhắn");
        confirm.setHeaderText("Xóa toàn bộ tin nhắn trong \"" + conv.title() + "\"?");
        confirm.setContentText("Hành động này sẽ xóa vĩnh viễn lịch sử tin nhắn trên máy chủ và không thể hoàn tác.");
        confirm.showAndWait().filter(btn -> btn == ButtonType.OK).ifPresent(btn -> new Thread(() -> {
            var res = apiClient.clearConversationMessages(conv.id());
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.message());
                    return;
                }
                if (currentConv != null && currentConv.id().equals(conv.id())) {
                    messages.clear();
                    renderedBubbles.clear();
                    renderMessages();
                    if (rightPanelMode == RightPanelMode.INFO) {
                        renderInfoDrawer();
                    }
                    showTransientInfo(res.message());
                }
                onRefreshSidebar.run();
            });
        }, "pulsedesk-clear-msgs").start());
    }

    private void confirmLeaveGroup() {
        if (currentConv == null || !currentConv.isGroup()) return;
        final ConversationItem conv = currentConv;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Rời khỏi nhóm");
        confirm.setHeaderText("Bạn chắc chắn muốn rời nhóm \"" + conv.title() + "\"?");
        confirm.setContentText("Nếu bạn là thành viên cuối cùng, nhóm sẽ tự động được dọn dẹp.");
        confirm.showAndWait().filter(btn -> btn == ButtonType.OK).ifPresent(btn -> new Thread(() -> {
            var res = apiClient.leaveGroup(conv.id());
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.message());
                    return;
                }
                onConversationRemoved.accept(conv.id());
            });
        }, "pulsedesk-leave-grp").start());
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
                if (!res.success() && !res.message().isBlank()) {
                    showTransientError(res.message());
                } else if (res.success() && !res.message().isBlank()) {
                    showTransientInfo(res.message());
                }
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
                dlg.initOwner(ownerStage);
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
                                else if (!res.message().isBlank()) showTransientInfo(res.message());
                                onRefreshSidebar.run();
                            });
                        }, "pulsedesk-transfer").start();
                    }
                });
            });
        }, "pulsedesk-transfer-users").start();
    }

    private void toggleSpam(boolean markSpam, String reason) {
        if (currentConv == null) return;
        final String convId = currentConv.id();
        final String safeReason = (reason == null || reason.isBlank()) ? "Đánh dấu thủ công" : reason;
        new Thread(() -> {
            boolean ok = markSpam ? apiClient.markSpam(convId, safeReason) : apiClient.unmarkSpam(convId);
            Platform.runLater(() -> {
                if (ok) {
                    updateSpamStatus(convId, markSpam, markSpam ? safeReason : "", markSpam ? 100 : 0);
                    showTransientInfo(markSpam ? "Đã chuyển hội thoại vào Mục Spam." : "Đã khôi phục hội thoại khỏi Mục Spam.");
                    onRefreshSidebar.run();
                } else {
                    showTransientError("Không thể cập nhật trạng thái Spam lúc này.");
                }
            });
        }, "pulsedesk-spam").start();
    }

    private void triggerManualCopilot() {
        if (currentConv == null) return;
        String latest = messages.stream()
                .filter(m -> !m.isSystem() && !m.isAiAssistant())
                .map(ChatMessageItem::content)
                .filter(s -> s != null && !s.isBlank())
                .reduce((a, b) -> b)
                .orElse("Cần gợi ý trả lời phù hợp với đoạn chat.");
        fetchCopilotForMessage(latest);
    }

    private void fetchCopilotForMessage(String customerMsg) {
        if (currentConv == null || customerMsg == null || customerMsg.isBlank()) return;
        final ConversationItem snap = currentConv;
        final String convType = ConversationItem.isSupportConversation(snap.id())
                ? "SUPPORT"
                : (snap.isGroup() ? "GROUP" : "DM");
        final String myNickname = snap.isGroup()
                ? snap.nicknameFor(session.canonicalKey(), session.email(), session.staffId(), session.serverUserId())
                : "";
        final List<String> recentSnapshot = buildRecentTranscriptLines(14);
        smartSuggestStatusLbl.setText("• Đang phân tích ngữ cảnh...");
        smartSuggestList.getChildren().clear();
        setVisibleManaged(smartSuggestBar, true);
        new Thread(() -> {
            CopilotSuggestionDto sug = apiClient.copilotSuggest(
                    snap.id(),
                    snap.title(),
                    convType,
                    myNickname,
                    customerMsg,
                    snap.issueType(),
                    recentSnapshot,
                    session
            );
            Platform.runLater(() -> {
                if (currentConv == null || !currentConv.id().equals(snap.id())) return;
                List<CopilotSuggestionDto.SuggestionItem> items = (sug != null && sug.suggestions() != null && !sug.suggestions().isEmpty())
                        ? sug.suggestions()
                        : ((sug != null && sug.suggestion() != null && !sug.suggestion().isBlank())
                        ? List.of(new CopilotSuggestionDto.SuggestionItem(sug.suggestion(), sug.sourceLabel(), sug.confidence()))
                        : List.of());
                if (items.isEmpty()) {
                    setVisibleManaged(smartSuggestBar, false);
                    return;
                }
                smartSuggestList.getChildren().clear();
                smartSuggestStatusLbl.setText("• " + items.size() + " gợi ý");
                int limit = Math.min(3, items.size());
                for (int i = 0; i < limit; i++) {
                    CopilotSuggestionDto.SuggestionItem item = items.get(i);
                    HBox chip = new HBox(10);
                    chip.getStyleClass().add("ai-suggest-chip");
                    chip.setAlignment(Pos.CENTER_LEFT);

                    VBox textCol = new VBox(2);
                    textCol.setMinWidth(0);
                    textCol.setPrefWidth(100);
                    HBox.setHgrow(textCol, Priority.ALWAYS);
                    Label msgLbl = new Label(item.text());
                    msgLbl.setWrapText(true);
                    msgLbl.setMinWidth(0);
                    msgLbl.setMaxWidth(Double.MAX_VALUE);
                    msgLbl.setStyle("-fx-font-size: 0.923em;");
                    msgLbl.getStyleClass().add("lg-text-primary");
                    String confText = item.confidence() > 0 ? " (" + Math.round(item.confidence() * 100) + "%)" : "";
                    Label srcLbl = new Label((item.sourceLabel() == null || item.sourceLabel().isBlank() ? "Theo vai trò & thói quen" : item.sourceLabel()) + confText);
                    srcLbl.setWrapText(true);
                    srcLbl.setMinWidth(0);
                    srcLbl.getStyleClass().add("caption");
                    srcLbl.setStyle("-fx-font-size: 0.769em;");
                    srcLbl.getStyleClass().add("lg-text-muted");
                    textCol.getChildren().addAll(msgLbl, srcLbl);

                    Button insertBtn = new Button("Chèn");
                    insertBtn.getStyleClass().add("ai-quick-task-btn");
                    insertBtn.setMinWidth(Region.USE_PREF_SIZE);
                    insertBtn.setPrefWidth(Region.USE_COMPUTED_SIZE);
                    insertBtn.setOnAction(e -> insertDraftText(item.text()));

                    Button sendNowBtn = new Button("Gửi");
                    sendNowBtn.getStyleClass().add("btn-primary");
                    sendNowBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 5 11;");
                    sendNowBtn.setMinWidth(Region.USE_PREF_SIZE);
                    sendNowBtn.setPrefWidth(Region.USE_COMPUTED_SIZE);
                    sendNowBtn.setOnAction(e -> sendTextMessageDirectly(item.text()));

                    HBox btnBox = new HBox(6, insertBtn, sendNowBtn);
                    btnBox.setAlignment(Pos.CENTER_RIGHT);
                    btnBox.setMinWidth(Region.USE_PREF_SIZE);
                    HBox.setHgrow(btnBox, Priority.NEVER);

                    chip.getChildren().addAll(textCol, btnBox);
                    smartSuggestList.getChildren().add(chip);
                }
                setVisibleManaged(smartSuggestBar, true);
            });
        }, "pulsedesk-copilot").start();
    }

    private List<String> buildRecentTranscriptLines(int maxCount) {
        List<String> out = new ArrayList<>();
        if (currentConv == null || messages.isEmpty()) return out;
        String myKey = session.canonicalKey();
        String myNick = currentConv.isGroup()
                ? currentConv.nicknameFor(myKey, session.email(), session.staffId(), session.serverUserId())
                : "";
        String myLabel = !myNick.isBlank() ? myNick : session.bestDisplayName();

        List<ChatMessageItem> valid = messages.stream()
                .filter(m -> m != null && !m.isSystem() && !m.isAiAssistant() && !m.recalled()
                        && m.content() != null && !m.content().isBlank()
                        && !m.content().trim().matches("(?iu)^@ai(?:\\b|\\s|$).*"))
                .toList();
        int start = Math.max(0, valid.size() - maxCount);
        for (int i = start; i < valid.size(); i++) {
            ChatMessageItem m = valid.get(i);
            boolean mine = !m.isAiAssistant() && isMessageFromMe(m, myKey);
            String label = mine
                    ? "BẠN - " + myLabel
                    : (m.isAiAssistant() ? "Trợ lý AI" : resolveSenderDisplayName(currentConv, m.senderId(), m.senderName()));
            String tsPart = formatTranscriptTimestamp(m.timestamp());
            String idPart = (m.id() != null && !m.id().isBlank()) ? " | #" + m.id().trim() : "";
            out.add("[" + label + tsPart + idPart + "]: " + m.content().trim());
        }
        return out;
    }

    private static String formatTranscriptTimestamp(String rawTs) {
        if (rawTs == null || rawTs.isBlank()) return "";
        String t = rawTs.trim();
        var fmt = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
        try {
            return " | " + fmt.withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.parse(t));
        } catch (Exception ignored) {
        }
        if (t.matches("\\d{2}:\\d{2}")) {
            return " | " + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) + " " + t;
        }
        return "";
    }

    private void updateMentionPopup() {
        if (currentConv == null || !inputField.isFocused()) {
            hideMentionPopup();
            return;
        }
        String text = inputField.getText() == null ? "" : inputField.getText();
        int caret = Math.max(0, Math.min(inputField.getCaretPosition(), text.length()));
        int atIdx = -1;
        for (int i = caret - 1; i >= 0; i--) {
            char ch = text.charAt(i);
            if (ch == '@') {
                if (i == 0 || Character.isWhitespace(text.charAt(i - 1))) {
                    atIdx = i;
                }
                break;
            }
            if (Character.isWhitespace(ch)) {
                break;
            }
        }
        if (atIdx < 0) {
            hideMentionPopup();
            return;
        }
        String query = text.substring(atIdx + 1, caret);
        List<MentionCandidate> candidates = buildMentionCandidates(query);
        if (candidates.isEmpty()) {
            hideMentionPopup();
            return;
        }
        mentionTokenStart = atIdx;
        activeMentionCandidates.clear();
        activeMentionCandidates.addAll(candidates);
        if (mentionSelectedIndex >= activeMentionCandidates.size()) {
            mentionSelectedIndex = 0;
        }
        renderMentionPopupItems();
        if (inputField.getScene() == null || inputField.getScene().getWindow() == null) return;
        Bounds screenBounds = inputField.localToScreen(inputField.getBoundsInLocal());
        if (screenBounds == null) return;
        mentionPopupBox.applyCss();
        mentionPopupBox.layout();
        double popupH = Math.min(280, Math.max(60, mentionPopupBox.prefHeight(300)));
        if (!mentionPopup.isShowing()) {
            mentionPopup.show(inputField, screenBounds.getMinX(), screenBounds.getMinY() - popupH - 6);
        } else {
            mentionPopup.setX(screenBounds.getMinX());
            mentionPopup.setY(screenBounds.getMinY() - popupH - 6);
        }
    }

    private List<MentionCandidate> buildMentionCandidates(String rawQuery) {
        String q = stripAccents(rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT));
        List<MentionCandidate> result = new ArrayList<>();
        if (currentConv == null) return result;

        // 1. @AI chung (cả đoạn chat đều thấy câu trả lời)
        MentionCandidate aiOpt = new MentionCandidate(
                "@AI",
                "Trợ lý AI chung",
                "Hỏi AI ngay trong đoạn chat — mọi người đều thấy",
                "AI chung",
                true,
                false
        );
        if (q.isEmpty() || "ai".contains(q) || stripAccents(aiOpt.displayName().toLowerCase(Locale.ROOT)).contains(q)) {
            result.add(aiOpt);
        }

        // 2. @all (chỉ trong nhóm)
        if (currentConv.isGroup()) {
            int count = currentConv.memberIds() != null ? currentConv.memberIds().size() : 0;
            MentionCandidate allOpt = new MentionCandidate(
                    "@all",
                    "Tất cả thành viên",
                    "Nhắc toàn bộ " + count + " thành viên trong nhóm",
                    "Nhóm",
                    false,
                    true
            );
            if (q.isEmpty() || "all".contains(q) || "tat ca".contains(q) || "moi nguoi".contains(q)) {
                result.add(allOpt);
            }
        }

        List<RegisteredUserDto> directory = directoryUsersSupplier.get();
        if (currentConv.isGroup() && currentConv.memberIds() != null) {
            Set<String> seenTokens = new HashSet<>();
            for (String memberId : currentConv.memberIds()) {
                if (memberId == null || memberId.isBlank() || session.matchesUserId(memberId)) continue;
                RegisteredUserDto u = findUserForMemberId(directory, memberId);
                String nick = currentConv.nicknameFor(
                        memberId,
                        u != null ? u.email() : "",
                        u != null ? u.staffId() : "",
                        u != null ? u.id() : ""
                );
                String fullName = (u != null && !u.fullName().isBlank()) ? u.fullName() : memberId;
                String display = !nick.isBlank() ? nick : fullName;
                String handle = buildHandleForUser(u, memberId, fullName);
                String token = "@" + handle;
                if (!seenTokens.add(token.toLowerCase(Locale.ROOT))) continue;
                String sub = token + (!nick.isBlank() ? " • " + fullName : "");
                String hay = stripAccents((display + " " + fullName + " " + handle + " " + memberId).toLowerCase(Locale.ROOT));
                if (q.isEmpty() || hay.contains(q)) {
                    result.add(new MentionCandidate(token, display, sub, "", false, false));
                }
            }
        } else if (!ConversationItem.isSupportConversation(currentConv.id())) {
            String otherId = currentConv.customerId();
            if (otherId != null && !otherId.isBlank() && !session.matchesUserId(otherId)) {
                RegisteredUserDto u = findUserForMemberId(directory, otherId);
                String fullName = (u != null && !u.fullName().isBlank()) ? u.fullName() : currentConv.title();
                String handle = buildHandleForUser(u, otherId, fullName);
                String token = "@" + handle;
                String hay = stripAccents((fullName + " " + handle + " " + otherId).toLowerCase(Locale.ROOT));
                if (q.isEmpty() || hay.contains(q)) {
                    result.add(new MentionCandidate(token, fullName, token, "", false, false));
                }
            }
        } else {
            String peerId = currentConv.customerId();
            String peerName = (currentConv.customerName() != null && !currentConv.customerName().isBlank())
                    ? currentConv.customerName() : currentConv.title();
            if (peerId != null && !peerId.isBlank()) {
                RegisteredUserDto u = findUserForMemberId(directory, peerId);
                String handle = buildHandleForUser(u, peerId, peerName);
                String token = "@" + handle;
                String hay = stripAccents((peerName + " " + handle).toLowerCase(Locale.ROOT));
                if (q.isEmpty() || hay.contains(q)) {
                    result.add(new MentionCandidate(token, peerName, token, "", false, false));
                }
            }
        }
        return result.size() > 7 ? result.subList(0, 7) : result;
    }

    private void renderMentionPopupItems() {
        mentionPopupBox.getChildren().clear();
        for (int i = 0; i < activeMentionCandidates.size(); i++) {
            MentionCandidate c = activeMentionCandidates.get(i);
            final int idx = i;
            HBox row = new HBox(9);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add(i == mentionSelectedIndex ? "mention-row-selected" : "mention-row");
            StackPane avatar = c.isAi()
                    ? UiKit.createAvatar("AI", 28, false, true)
                    : UiKit.createAvatar(c.isAll() ? "All" : c.displayName(), 28, false);
            VBox meta = new VBox(1);
            HBox.setHgrow(meta, Priority.ALWAYS);
            Label nameLbl = new Label(c.displayName());
            nameLbl.setStyle("-fx-font-size: 0.923em; -fx-font-weight: bold;");
            nameLbl.getStyleClass().add("lg-text-primary");
            Label subLbl = new Label(c.subtitle());
            subLbl.setStyle("-fx-font-size: 0.808em;");
            subLbl.getStyleClass().add("lg-text-muted");
            meta.getChildren().addAll(nameLbl, subLbl);
            row.getChildren().addAll(avatar, meta);
            if (!c.badge().isBlank()) {
                Label badge = new Label(c.badge());
                badge.getStyleClass().add(c.isAi() ? "chip-blue" : "chip-slate");
                badge.setStyle("-fx-font-size: 0.731em; -fx-padding: 2 6;");
                row.getChildren().add(badge);
            }
            row.setOnMouseEntered(e -> {
                if (mentionSelectedIndex != idx) {
                    mentionSelectedIndex = idx;
                    renderMentionPopupItems();
                }
            });
            row.setOnMouseClicked(e -> {
                e.consume();
                applyMentionCandidate(c);
            });
            mentionPopupBox.getChildren().add(row);
        }
    }

    private void applyMentionCandidate(MentionCandidate candidate) {
        if (candidate == null || mentionTokenStart < 0) {
            hideMentionPopup();
            return;
        }
        String text = inputField.getText() == null ? "" : inputField.getText();
        int caret = Math.max(mentionTokenStart, Math.min(inputField.getCaretPosition(), text.length()));
        String inserted = candidate.insertToken() + " ";
        inputField.replaceText(mentionTokenStart, caret, inserted);
        inputField.positionCaret(mentionTokenStart + inserted.length());
        hideMentionPopup();
        inputField.requestFocus();
    }

    private void hideMentionPopup() {
        mentionTokenStart = -1;
        activeMentionCandidates.clear();
        mentionSelectedIndex = 0;
        if (mentionPopup.isShowing()) {
            mentionPopup.hide();
        }
    }

    private TextFlow buildFormattedMessageText(String content, boolean isMine, boolean isAiMsg, String fontSizeCss) {
        TextFlow flow = new TextFlow();
        String cssSize = (fontSizeCss == null || fontSizeCss.isBlank()) ? "1.038em" : fontSizeCss.trim();
        GlassThemeManager.ThemeState themeSt = GlassThemeManager.getState();
        boolean dark = themeSt.effectiveDark();
        Color normalColor = dark ? Color.web("#F1F5F9") : Color.web("#0F172A");
        Color mentionColor = dark
                ? Color.web(isAiMsg ? "#67E8F9" : (isMine ? "#FDE68A" : themeSt.theme().aiAccentHex()))
                : Color.web(isAiMsg ? "#5E5CE6" : themeSt.theme().accentHex());

        Matcher m = MENTION_TOKEN_PATTERN.matcher(content);
        int cursor = 0;
        while (m.find()) {
            if (m.start() > cursor) {
                Text plain = new Text(content.substring(cursor, m.start()));
                plain.setFill(normalColor);
                plain.setStyle("-fx-font-size: " + cssSize + ";");
                flow.getChildren().add(plain);
            }
            Text tag = new Text(m.group());
            tag.setFill(mentionColor);
            tag.setStyle("-fx-font-size: " + cssSize + "; -fx-font-weight: bold;");
            flow.getChildren().add(tag);
            cursor = m.end();
        }
        if (cursor < content.length()) {
            Text tail = new Text(content.substring(cursor));
            tail.setFill(normalColor);
            tail.setStyle("-fx-font-size: " + cssSize + ";");
            flow.getChildren().add(tail);
        }
        return flow;
    }

    private boolean isMessageMentioningMe(String content) {
        if (content == null || content.isBlank()) return false;
        String lower = content.toLowerCase(Locale.ROOT);
        if (lower.contains("@all")) return true;
        if (session.username() != null && !session.username().isBlank()
                && lower.contains("@" + session.username().toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (session.email() != null && session.email().contains("@")) {
            String local = session.email().substring(0, session.email().indexOf('@')).toLowerCase(Locale.ROOT);
            if (!local.isBlank() && lower.contains("@" + local)) return true;
        }
        return false;
    }

    private static String buildHandleForUser(RegisteredUserDto u, String fallbackId, String fallbackName) {
        if (u != null && u.username() != null && !u.username().isBlank()) {
            return u.username().replaceFirst("^@+", "").trim();
        }
        String email = (u != null && u.email() != null && !u.email().isBlank()) ? u.email() : fallbackId;
        if (email != null && email.contains("@")) {
            String local = email.substring(0, email.indexOf('@')).trim();
            if (!local.isBlank()) return local.replaceAll("[^a-zA-Z0-9._-]", "");
        }
        String cleaned = stripAccents(fallbackName == null ? "user" : fallbackName).replaceAll("[^a-zA-Z0-9]+", "_");
        return cleaned.isBlank() ? "user" : cleaned.replaceAll("^_+|_+$", "");
    }

    private static String stripAccents(String input) {
        if (input == null) return "";
        String norm = Normalizer.normalize(input, Normalizer.Form.NFD);
        return norm.replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .replace('đ', 'd')
                .replace('Đ', 'D');
    }

    private void distillCurrentConversation() {
        if (currentConv == null) return;
        final String convId = currentConv.id();
        new Thread(() -> {
            var res = apiClient.distillConversation(convId);
            Platform.runLater(() -> {
                if (res.success()) showTransientInfo(res.message());
                else showTransientError(res.message());
            });
        }, "pulsedesk-distill").start();
    }

    private boolean isMessageFromMe(ChatMessageItem msg, String myKey) {
        if (msg.senderId() != null && !msg.senderId().isBlank()) {
            return session.matchesUserId(msg.senderId()) || msg.senderId().equalsIgnoreCase(myKey);
        }
        return msg.senderName() != null && msg.senderName().equalsIgnoreCase(session.bestDisplayName());
    }

    // ================= MESSAGE OPTIONS (REPLY / FORWARD / EDIT / RECALL / DELETE / PIN) =================

    private void syncPinnedMessageBanner() {
        if (currentConv == null) {
            activePinnedMsg = null;
            setVisibleManaged(pinnedMsgBanner, false);
            return;
        }
        String pinnedId = currentConv.pinnedMessageId() == null ? "" : currentConv.pinnedMessageId().trim();
        ChatMessageItem found = null;
        if (!pinnedId.isEmpty()) {
            for (ChatMessageItem m : messages) {
                if (pinnedId.equals(m.id()) && !m.recalled()) {
                    found = m;
                    break;
                }
            }
        }
        if (found == null) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                ChatMessageItem m = messages.get(i);
                if (m.pinned() && !m.recalled()) {
                    found = m;
                    break;
                }
            }
        }
        activePinnedMsg = found;
        if (found == null) {
            setVisibleManaged(pinnedMsgBanner, false);
            return;
        }
        String sender = resolveSenderDisplayName(currentConv, found.senderId(), found.senderName());
        String snip = buildReplySnippet(found);
        pinnedMsgBannerText.setText("Ghim • " + sender + ": " + snip);
        setVisibleManaged(pinnedMsgBanner, true);
    }

    private void syncComposerPermissions() {
        if (currentConv == null || !currentConv.isGroup()) {
            composerLockedByGroup = false;
            setVisibleManaged(composerLockBanner, false);
            inputField.setDisable(false);
            attachBtn.setDisable(uploadingFile);
            updateSendButtonState();
            return;
        }
        String myRole = myGroupRole(currentConv);
        boolean iAmMuted = currentConv.isMutedMember(session.email(), session.staffId(), session.serverUserId(), session.canonicalKey());
        boolean adminsOnlySend = currentConv.onlyAdminsCanSend() && "MEMBER".equals(myRole);
        composerLockedByGroup = iAmMuted || adminsOnlySend;
        if (composerLockedByGroup) {
            composerLockLabel.setText(iAmMuted
                    ? "Bạn đang bị tạm cấm gửi tin nhắn trong nhóm này."
                    : "Nhóm đang bật chế độ chỉ Trưởng nhóm hoặc Phó nhóm được gửi tin nhắn.");
            setVisibleManaged(composerLockBanner, true);
            inputField.setDisable(true);
            attachBtn.setDisable(true);
            sendBtn.setDisable(true);
        } else {
            setVisibleManaged(composerLockBanner, false);
            inputField.setDisable(false);
            attachBtn.setDisable(uploadingFile);
            updateSendButtonState();
        }
    }

    private void setReplyTarget(ChatMessageItem msg, String displaySender) {
        if (msg == null || msg.recalled()) return;
        this.replyingToMsg = msg;
        replyPreviewTitle.setText("Đang trả lời " + displaySender);
        replyPreviewSnippet.setText(buildReplySnippet(msg));
        setVisibleManaged(replyPreviewBar, true);
        inputField.requestFocus();
    }

    private void clearReplyTarget() {
        this.replyingToMsg = null;
        replyPreviewTitle.setText("");
        replyPreviewSnippet.setText("");
        setVisibleManaged(replyPreviewBar, false);
    }

    private static String buildReplySnippet(ChatMessageItem msg) {
        if (msg == null) return "";
        if (msg.recalled()) return "Tin nhắn đã được thu hồi";
        String txt = msg.content() == null ? "" : msg.content().replaceAll("\\s+", " ").trim();
        if (txt.isEmpty() && msg.attachment() != null && !msg.attachment().fileName().isBlank()) {
            return "[Tệp: " + msg.attachment().fileName() + "]";
        }
        return txt.length() > 90 ? txt.substring(0, 87) + "..." : txt;
    }

    public void setOnOpenSourceCitation(java.util.function.Consumer<AiAnswerDto.Citation> handler) {
        this.onOpenSourceCitation = handler;
    }

    public void scheduleJumpAfterLoad(String convId, String msgId, String snippet) {
        this.pendingJumpConvId = convId != null ? convId.trim() : "";
        this.pendingJumpMsgId = msgId != null ? msgId.trim() : "";
        this.pendingJumpSnippet = snippet != null ? snippet.trim() : "";
    }

    private void handleCitationClick(AiAnswerDto.Citation cit) {
        if (cit == null) return;
        String srcConv = cit.sourceConversationId() != null ? cit.sourceConversationId().trim() : "";
        if (srcConv.isBlank() || (currentConv != null && srcConv.equals(currentConv.id()))) {
            jumpToMessageOrSnippet(cit.sourceMessageId(), cit.messageSnippet());
        } else if (onOpenSourceCitation != null) {
            onOpenSourceCitation.accept(cit);
        } else {
            showTransientInfo("Tin nhắn nguồn thuộc cuộc hội thoại khác (" + srcConv + ").");
        }
    }

    public void jumpToMessageOrSnippet(String messageId, String fallbackSnippet) {
        if (messageId != null && !messageId.isBlank()) {
            for (int i = 0; i < messages.size() && i < renderedBubbles.size(); i++) {
                if (messageId.equals(messages.get(i).id()) && renderedBubbles.get(i) != null) {
                    jumpToMessage(messageId);
                    return;
                }
            }
        }
        int matchedIdx = findMessageIndexBySnippet(fallbackSnippet);
        if (matchedIdx >= 0 && matchedIdx < messages.size() && renderedBubbles.get(matchedIdx) != null) {
            String resolvedId = messages.get(matchedIdx).id();
            if (resolvedId != null && !resolvedId.isBlank()) {
                jumpToMessage(resolvedId);
            } else {
                VBox target = renderedBubbles.get(matchedIdx);
                Node row = target.getParent();
                Platform.runLater(() -> scrollToNode(row != null ? row : target));
            }
            return;
        }
        showTransientInfo("Không tìm thấy tin nhắn gốc trong lịch sử đoạn chat này.");
    }

    private int findMessageIndexBySnippet(String snippet) {
        if (snippet == null || snippet.isBlank()) return -1;
        String normSnip = normalizeForMatch(snippet);
        if (normSnip.endsWith("...")) {
            normSnip = normSnip.substring(0, normSnip.length() - 3).trim();
        }
        if (normSnip.length() < 3) return -1;

        for (int i = Math.min(messages.size(), renderedBubbles.size()) - 1; i >= 0; i--) {
            ChatMessageItem m = messages.get(i);
            if (m == null || m.isSystem() || m.isAiAssistant() || m.recalled() || m.content() == null) continue;
            String normMsg = normalizeForMatch(m.content());
            if (normMsg.contains(normSnip) || normSnip.contains(normMsg)) {
                return i;
            }
        }

        Set<String> snipTokens = new LinkedHashSet<>();
        for (String t : normSnip.split("\\s+")) {
            if (t.length() >= 2) snipTokens.add(t);
        }
        if (snipTokens.isEmpty()) return -1;

        int bestIdx = -1;
        int bestHits = 0;
        for (int i = Math.min(messages.size(), renderedBubbles.size()) - 1; i >= 0; i--) {
            ChatMessageItem m = messages.get(i);
            if (m == null || m.isSystem() || m.isAiAssistant() || m.recalled() || m.content() == null) continue;
            Set<String> msgTokens = new HashSet<>(Arrays.asList(normalizeForMatch(m.content()).split("\\s+")));
            int hits = 0;
            for (String st : snipTokens) {
                if (msgTokens.contains(st)) hits++;
            }
            if (hits > bestHits) {
                bestHits = hits;
                bestIdx = i;
            }
        }
        return (bestHits >= 2 || (snipTokens.size() == 1 && bestHits == 1)) ? bestIdx : -1;
    }

    private static String normalizeForMatch(String text) {
        if (text == null) return "";
        String nfd = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD);
        String stripped = nfd.replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .replace('\u0111', 'd').replace('\u0110', 'd')
                .toLowerCase(Locale.ROOT);
        return stripped.replaceAll("[^\\p{Alnum}]+", " ").trim();
    }

    private void jumpToMessage(String messageId) {
        if (messageId == null || messageId.isBlank()) return;
        int idx = -1;
        for (int i = 0; i < messages.size() && i < renderedBubbles.size(); i++) {
            if (messageId.equals(messages.get(i).id())) {
                idx = i;
                break;
            }
        }
        if (idx < 0 || renderedBubbles.get(idx) == null) {
            showTransientInfo("Không tìm thấy tin nhắn gốc trong lịch sử hiện tại.");
            return;
        }
        VBox target = renderedBubbles.get(idx);
        Node row = target.getParent();
        Platform.runLater(() -> scrollToNode(row != null ? row : target));
        if (!target.getStyleClass().contains("bubble-jump-highlight")) {
            target.getStyleClass().add("bubble-jump-highlight");
        }
        PauseTransition clear = new PauseTransition(Duration.millis(1600));
        clear.setOnFinished(e -> target.getStyleClass().remove("bubble-jump-highlight"));
        clear.playFromStart();
    }

    private record MsgActionEntry(
            String label,
            String iconPath,
            boolean danger,
            boolean separatorBefore,
            Runnable action
    ) {}

    private HBox buildMessageActionBar(ChatMessageItem msg, VBox bubble, String displaySender) {
        HBox bar = new HBox(2);
        bar.getStyleClass().add("msg-action-bar");
        bar.setAlignment(Pos.CENTER);
        bar.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        bar.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        bar.setVisible(false);
        bar.setOpacity(0.0);

        boolean darkTheme = GlassThemeManager.getState().effectiveDark();
        String actionIconHex = darkTheme ? "#E2E8F0" : "#475569";

        if (!msg.recalled()) {
            Button replyBtn = new Button();
            replyBtn.setGraphic(UiKit.iconBox(UiKit.ICON_REPLY, 13, actionIconHex));
            replyBtn.getStyleClass().add("msg-action-btn");
            UiKit.installTooltip(replyBtn, "Trả lời");
            replyBtn.setOnAction(e -> {
                closeActiveMessageMenu();
                setReplyTarget(msg, displaySender);
            });

            Button fwdBtn = new Button();
            fwdBtn.setGraphic(UiKit.iconBox(UiKit.ICON_FORWARD, 13, actionIconHex));
            fwdBtn.getStyleClass().add("msg-action-btn");
            UiKit.installTooltip(fwdBtn, "Chuyển tiếp");
            fwdBtn.setOnAction(e -> {
                closeActiveMessageMenu();
                openForwardMessageDialog(msg, displaySender);
            });
            bar.getChildren().addAll(replyBtn, fwdBtn);
        }

        Button moreBtn = new Button();
        moreBtn.setGraphic(UiKit.iconBox(UiKit.ICON_MORE_DOTS, 13, actionIconHex));
        moreBtn.getStyleClass().add("msg-action-btn");
        UiKit.installTooltip(moreBtn, "Tùy chọn tin nhắn");
        moreBtn.setOnAction(e -> {
            e.consume();
            boolean alreadyOpenForBtn = Boolean.TRUE.equals(bar.getProperties().get("menuOpen"))
                    && activeMessageMenuDismiss != null;
            if (alreadyOpenForBtn) {
                closeActiveMessageMenu();
                return;
            }
            HBox rowRef = bar.getParent() instanceof HBox h ? h : null;
            showMessageActionMenu(moreBtn, 0, 0, bar, rowRef, msg, displaySender, false);
        });
        bar.getChildren().add(moreBtn);
        return bar;
    }

    private void closeActiveMessageMenu() {
        Runnable dismiss = activeMessageMenuDismiss;
        activeMessageMenuDismiss = null;
        if (dismiss != null) {
            dismiss.run();
        }
    }

    static double[] computeOverlayMenuPosition(
            double anchorMinX,
            double anchorMaxX,
            double anchorMinY,
            double anchorMaxY,
            double menuW,
            double menuH,
            double sceneW,
            double sceneH,
            boolean fromPoint
    ) {
        double safeSceneW = Math.max(menuW + 16.0, sceneW);
        double safeSceneH = Math.max(menuH + 16.0, sceneH);
        double x;
        double y;
        if (fromPoint) {
            x = anchorMinX;
            y = anchorMinY;
        } else {
            x = (anchorMinX + menuW <= safeSceneW - 8.0) ? anchorMinX : (anchorMaxX - menuW);
            double downY = anchorMaxY + 2.0;
            double upY = anchorMinY - menuH - 4.0;
            y = (downY + menuH <= safeSceneH - 8.0 || upY < 8.0) ? downY : upY;
        }
        x = Math.max(8.0, Math.min(x, safeSceneW - menuW - 8.0));
        y = Math.max(8.0, Math.min(y, safeSceneH - menuH - 8.0));
        return new double[]{x, y};
    }

    private void showMessageActionMenu(
            Node anchorNode,
            double screenX,
            double screenY,
            HBox actionBar,
            HBox rowRef,
            ChatMessageItem msg,
            String displaySender,
            boolean fromPoint
    ) {
        closeActiveMessageMenu();
        List<MsgActionEntry> entries = buildMessageActionEntries(msg, displaySender);
        if (entries.isEmpty()) return;

        Scene sc = (anchorNode != null && anchorNode.getScene() != null) ? anchorNode.getScene() : getScene();
        if (sc != null && sc.getRoot() instanceof StackPane sceneRoot) {
            if (actionBar != null) {
                actionBar.getProperties().put("menuOpen", Boolean.TRUE);
                actionBar.setVisible(true);
                actionBar.setOpacity(1.0);
            }

            boolean darkTheme = GlassThemeManager.getState().effectiveDark();
            String itemIconHex = darkTheme ? "#CBD5E1" : "#475569";

            Pane layer = new Pane();
            layer.setStyle("-fx-background-color: transparent;");
            layer.setPickOnBounds(true);

            VBox card = new VBox(2);
            card.getStyleClass().add("msg-context-card");
            card.setManaged(false);
            card.setMinWidth(210);
            card.setMaxWidth(260);

            for (MsgActionEntry entry : entries) {
                if (entry.separatorBefore()) {
                    Region sep = new Region();
                    sep.getStyleClass().add("msg-context-sep");
                    VBox.setMargin(sep, new Insets(3, 4, 3, 4));
                    card.getChildren().add(sep);
                }
                Button itemBtn = new Button(entry.label());
                itemBtn.getStyleClass().add("msg-context-item");
                if (entry.danger()) {
                    itemBtn.getStyleClass().add("msg-context-item-danger");
                }
                itemBtn.setGraphic(UiKit.iconBox(entry.iconPath(), 14, entry.danger() ? "#EF4444" : itemIconHex));
                itemBtn.setGraphicTextGap(9);
                itemBtn.setMaxWidth(Double.MAX_VALUE);
                itemBtn.setAlignment(Pos.CENTER_LEFT);
                itemBtn.setOnAction(ev -> {
                    closeActiveMessageMenu();
                    entry.action().run();
                });
                card.getChildren().add(itemBtn);
            }

            layer.getChildren().add(card);
            sceneRoot.getChildren().add(layer);
            layer.toFront();

            card.applyCss();
            card.autosize();
            double menuW = Math.max(210.0, card.prefWidth(-1));
            double menuH = Math.max(40.0, card.prefHeight(menuW));
            card.resize(menuW, menuH);

            double sceneW = sc.getWidth() > 0 ? sc.getWidth() : sceneRoot.getWidth();
            double sceneH = sc.getHeight() > 0 ? sc.getHeight() : sceneRoot.getHeight();

            double[] pos;
            if (fromPoint) {
                Point2D localPt = sceneRoot.screenToLocal(screenX, screenY);
                double px = localPt != null ? localPt.getX() : sceneW / 2.0;
                double py = localPt != null ? localPt.getY() : sceneH / 2.0;
                pos = computeOverlayMenuPosition(px, px, py, py, menuW, menuH, sceneW, sceneH, true);
            } else {
                Bounds b = anchorNode != null ? anchorNode.localToScene(anchorNode.getBoundsInLocal()) : null;
                double minX = b != null ? b.getMinX() : (sceneW - menuW) / 2.0;
                double maxX = b != null ? b.getMaxX() : minX;
                double minY = b != null ? b.getMinY() : (sceneH - menuH) / 2.0;
                double maxY = b != null ? b.getMaxY() : minY;
                pos = computeOverlayMenuPosition(minX, maxX, minY, maxY, menuW, menuH, sceneW, sceneH, false);
            }
            card.relocate(Math.round(pos[0]), Math.round(pos[1]));

            layer.addEventFilter(MouseEvent.MOUSE_PRESSED, ev -> {
                Point2D pt = card.sceneToLocal(ev.getSceneX(), ev.getSceneY());
                if (pt == null || !card.contains(pt)) {
                    ev.consume();
                    closeActiveMessageMenu();
                }
            });

            EventHandler<KeyEvent> escHandler = ev -> {
                if (ev.getCode() == KeyCode.ESCAPE) {
                    ev.consume();
                    closeActiveMessageMenu();
                }
            };
            sc.addEventFilter(KeyEvent.KEY_PRESSED, escHandler);

            activeMessageMenuDismiss = () -> {
                sc.removeEventFilter(KeyEvent.KEY_PRESSED, escHandler);
                sceneRoot.getChildren().remove(layer);
                if (actionBar != null) {
                    actionBar.getProperties().put("menuOpen", Boolean.FALSE);
                    boolean stillHover = rowRef != null && rowRef.isHover();
                    actionBar.setVisible(stillHover);
                    actionBar.setOpacity(stillHover ? 1.0 : 0.0);
                }
            };
            UiKit.animatePopupEnter(card);
            return;
        }

        // Fallback if detached from StackPane root
        ContextMenu cm = buildMessageContextMenu(entries);
        if (!cm.getItems().isEmpty() && anchorNode != null) {
            if (actionBar != null) {
                actionBar.getProperties().put("menuOpen", Boolean.TRUE);
                actionBar.setVisible(true);
                actionBar.setOpacity(1.0);
            }
            cm.setOnHidden(e -> {
                activeMessageMenuDismiss = null;
                if (actionBar != null) {
                    actionBar.getProperties().put("menuOpen", Boolean.FALSE);
                    boolean stillHover = rowRef != null && rowRef.isHover();
                    actionBar.setVisible(stillHover);
                    actionBar.setOpacity(stillHover ? 1.0 : 0.0);
                }
            });
            activeMessageMenuDismiss = cm::hide;
            if (fromPoint) {
                cm.show(anchorNode, screenX, screenY);
            } else {
                cm.show(anchorNode, Side.BOTTOM, 0, 0);
            }
        }
    }

    private List<MsgActionEntry> buildMessageActionEntries(ChatMessageItem msg, String displaySender) {
        List<MsgActionEntry> entries = new ArrayList<>();
        boolean isMine = isMessageFromMe(msg, session.canonicalKey());
        boolean canMod = canModerateClientMessage(currentConv, msg);
        boolean canPin = currentConv == null || !currentConv.isGroup()
                || !currentConv.onlyAdminsCanEditInfo() || !"MEMBER".equals(myGroupRole(currentConv));

        if (!msg.recalled()) {
            entries.add(new MsgActionEntry("Trả lời", UiKit.ICON_REPLY, false, false,
                    () -> setReplyTarget(msg, displaySender)));
            entries.add(new MsgActionEntry("Chuyển tiếp...", UiKit.ICON_FORWARD, false, false,
                    () -> openForwardMessageDialog(msg, displaySender)));

            if (msg.content() != null && !msg.content().isBlank()) {
                entries.add(new MsgActionEntry("Sao chép nội dung", UiKit.ICON_COPY, false, false, () -> {
                    copyToClipboard(msg.content());
                    showTransientInfo("Đã sao chép nội dung tin nhắn.");
                }));
            }

            if (canPin) {
                boolean isCurrentlyPinned = msg.pinned()
                        || (currentConv != null && Objects.equals(msg.id(), currentConv.pinnedMessageId()));
                entries.add(new MsgActionEntry(
                        isCurrentlyPinned ? "Bỏ ghim tin nhắn" : "Ghim tin nhắn",
                        UiKit.ICON_PIN, false, false,
                        () -> togglePinMessage(msg, !isCurrentlyPinned)));
            }

            if (msg.content() != null && !msg.content().isBlank()) {
                entries.add(new MsgActionEntry("Lưu vào Trí nhớ AI...", UiKit.ICON_AI_SPARKLE, false, false,
                        () -> openSaveMemoryFromMessageDialog(msg)));
            }

            boolean addedModSeparator = false;
            if (isMine && msg.content() != null && !msg.content().isBlank()) {
                entries.add(new MsgActionEntry("Chỉnh sửa...", UiKit.ICON_EDIT, false, true,
                        () -> openEditMessageDialog(msg)));
                addedModSeparator = true;
            }
            if (canMod) {
                entries.add(new MsgActionEntry("Thu hồi tin nhắn", UiKit.ICON_UNDO, true, !addedModSeparator,
                        () -> confirmRecallMessage(msg)));
                addedModSeparator = true;
            }
            if (canMod) {
                entries.add(new MsgActionEntry("Xóa tin nhắn", UiKit.ICON_TRASH, true, !addedModSeparator,
                        () -> confirmDeleteMessage(msg)));
            }
        } else if (canMod) {
            entries.add(new MsgActionEntry("Xóa tin nhắn", UiKit.ICON_TRASH, true, false,
                    () -> confirmDeleteMessage(msg)));
        }
        return entries;
    }

    private ContextMenu buildMessageContextMenu(List<MsgActionEntry> entries) {
        ContextMenu cm = new ContextMenu();
        for (MsgActionEntry entry : entries) {
            if (entry.separatorBefore()) {
                cm.getItems().add(new SeparatorMenuItem());
            }
            MenuItem item = new MenuItem(entry.label());
            item.setOnAction(e -> entry.action().run());
            cm.getItems().add(item);
        }
        return cm;
    }

    private void togglePinMessage(ChatMessageItem msg, boolean pin) {
        if (currentConv == null || msg == null) return;
        final String convId = currentConv.id();
        new Thread(() -> {
            var res = apiClient.pinMessage(convId, msg.id(), pin);
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.errorMessage());
                    return;
                }
                for (int i = 0; i < messages.size(); i++) {
                    if (Objects.equals(messages.get(i).id(), msg.id())) {
                        messages.set(i, messages.get(i).withPinned(pin));
                    }
                }
                if (res.group() != null) {
                    updateConversationMetadata(res.group());
                }
                renderMessages();
                syncPinnedMessageBanner();
                showTransientInfo(pin ? "Đã ghim tin nhắn." : "Đã bỏ ghim tin nhắn.");
                onRefreshSidebar.run();
            });
        }, "pulsedesk-pin-msg").start();
    }

    private void confirmRecallMessage(ChatMessageItem msg) {
        if (currentConv == null || msg == null) return;
        final String convId = currentConv.id();
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Thu hồi tin nhắn");
        confirm.setHeaderText("Thu hồi tin nhắn này cho mọi người?");
        confirm.setContentText("Nội dung gốc sẽ được thay bằng \"Tin nhắn đã được thu hồi\".");
        confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> new Thread(() -> {
            var res = apiClient.recallMessage(convId, msg.id());
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.message());
                    return;
                }
                applyMessageUpdated(msg.withRecalled(session.bestDisplayName()));
                showTransientInfo(res.message());
                onRefreshSidebar.run();
            });
        }, "pulsedesk-recall-msg").start());
    }

    private void confirmDeleteMessage(ChatMessageItem msg) {
        if (currentConv == null || msg == null) return;
        final String convId = currentConv.id();
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Xóa tin nhắn");
        confirm.setHeaderText("Xóa vĩnh viễn tin nhắn này?");
        confirm.setContentText("Hành động này không thể hoàn tác.");
        confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> new Thread(() -> {
            var res = apiClient.deleteMessage(convId, msg.id());
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.message());
                    return;
                }
                applyMessageDeleted(convId, msg.id());
                showTransientInfo(res.message());
                onRefreshSidebar.run();
            });
        }, "pulsedesk-del-msg").start());
    }

    private void openEditMessageDialog(ChatMessageItem msg) {
        if (currentConv == null || msg == null || msg.recalled()) return;
        final String convId = currentConv.id();
        Stage d = createModalStage("Chỉnh sửa tin nhắn");

        TextArea area = new TextArea(msg.content());
        area.setWrapText(true);
        area.setPrefRowCount(4);
        VietnameseTelexIme.install(area);

        Label errLbl = new Label("");
        errLbl.setWrapText(true);
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> d.close());

        Button saveBtn = new Button("Lưu chỉnh sửa");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setOnAction(e -> {
            String nextText = area.getText() == null ? "" : area.getText().trim();
            if (nextText.isEmpty()) {
                errLbl.setText("Nội dung tin nhắn không được để trống.");
                return;
            }
            saveBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.editMessage(convId, msg.id(), nextText);
                Platform.runLater(() -> {
                    saveBtn.setDisable(false);
                    if (!res.success()) {
                        errLbl.setText(res.message());
                        return;
                    }
                    applyMessageUpdated(msg.withEdited(nextText));
                    showTransientInfo(res.message());
                    onRefreshSidebar.run();
                    d.close();
                });
            }, "pulsedesk-edit-msg").start();
        });

        HBox footer = new HBox(8, cancelBtn, saveBtn);
        HBox.setHgrow(saveBtn, Priority.ALWAYS);

        VBox card = new VBox(10,
                new Label("Chỉnh sửa nội dung tin nhắn") {{ getStyleClass().add("field-label"); }},
                area, errLbl, footer);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        StackPane root = UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }});
        showModal(d, root, 440, 260);
        area.requestFocus();
    }

    private void openForwardMessageDialog(ChatMessageItem msg, String displaySender) {
        if (currentConv == null || msg == null || msg.recalled()) return;
        final ConversationItem srcConv = currentConv;
        Stage d = createModalStage("Chuyển tiếp tin nhắn");

        VBox preview = new VBox(2);
        preview.getStyleClass().add("reply-preview-bar");
        preview.getChildren().addAll(
                new Label("Từ " + displaySender) {{
                    setStyle("-fx-font-size: 0.846em; -fx-font-weight: bold;");
                    getStyleClass().add("lg-text-accent");
                }},
                new Label(buildReplySnippet(msg)) {{
                    getStyleClass().add("caption");
                    setWrapText(true);
                }}
        );

        TextField searchF = new TextField();
        searchF.setPromptText("Tìm nhóm hoặc người nhận...");
        VietnameseTelexIme.install(searchF);

        TextField noteF = new TextField();
        noteF.setPromptText("Thêm lời nhắn kèm theo (tùy chọn)...");
        VietnameseTelexIme.install(noteF);

        List<ConversationItem> allTargets = conversationsSupplier.get().stream()
                .filter(c -> c != null && !c.spam() && !Objects.equals(c.id(), srcConv.id()))
                .toList();
        Set<String> selectedIds = new LinkedHashSet<>();
        VBox listBox = new VBox(6);

        Button sendFwdBtn = new Button("Chuyển tiếp (0)");
        sendFwdBtn.getStyleClass().add("btn-primary");
        sendFwdBtn.setMaxWidth(Double.MAX_VALUE);
        sendFwdBtn.setDisable(true);

        Runnable syncBtn = () -> {
            sendFwdBtn.setText("Chuyển tiếp (" + selectedIds.size() + ")");
            sendFwdBtn.setDisable(selectedIds.isEmpty());
        };
        Runnable renderRows = () -> {
            listBox.getChildren().clear();
            String q = searchF.getText() == null ? "" : searchF.getText().trim().toLowerCase(Locale.ROOT);
            int shown = 0;
            for (ConversationItem c : allTargets) {
                String haystack = (c.title() + " " + (c.subtitle() == null ? "" : c.subtitle()) + " " + (c.groupCode() == null ? "" : c.groupCode())).toLowerCase(Locale.ROOT);
                if (!q.isEmpty() && !haystack.contains(q)) continue;
                shown++;
                boolean sel = selectedIds.contains(c.id());
                CheckBox cb = new CheckBox();
                cb.setSelected(sel);
                cb.setMouseTransparent(true);
                StackPane av = c.isGroup() ? UiKit.createGroupAvatar(c.title(), 32) : UiKit.createAvatar(c.title(), 32, false);
                VBox meta = new VBox(1,
                        new Label(c.title()) {{ setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;"); getStyleClass().add("lg-text-primary"); }},
                        new Label(c.isGroup() ? ("Nhóm • #" + c.groupCode()) : (c.subtitle() == null ? "Trò chuyện riêng" : c.subtitle())) {{ getStyleClass().add("caption"); }});
                HBox.setHgrow(meta, Priority.ALWAYS);
                HBox row = new HBox(10, cb, av, meta);
                row.setAlignment(Pos.CENTER_LEFT);
                row.getStyleClass().add(sel ? "member-row-selected" : "member-row");
                row.setOnMouseClicked(e -> {
                    boolean next = !selectedIds.contains(c.id());
                    if (next) {
                        selectedIds.add(c.id());
                        row.getStyleClass().setAll("member-row-selected");
                    } else {
                        selectedIds.remove(c.id());
                        row.getStyleClass().setAll("member-row");
                    }
                    cb.setSelected(next);
                    syncBtn.run();
                });
                listBox.getChildren().add(row);
            }
            if (shown == 0) {
                listBox.getChildren().add(new Label("Không có hội thoại đích phù hợp.") {{ getStyleClass().add("muted"); }});
            }
        };
        searchF.textProperty().addListener((o, ov, nv) -> renderRows.run());
        renderRows.run();

        ScrollPane sp = new ScrollPane(listBox);
        sp.setFitToWidth(true);
        sp.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(sp, Priority.ALWAYS);

        Label errLbl = new Label("");
        errLbl.setWrapText(true);
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> d.close());
        sendFwdBtn.setOnAction(e -> {
            sendFwdBtn.setDisable(true);
            String note = noteF.getText() == null ? "" : noteF.getText().trim();
            List<String> targets = new ArrayList<>(selectedIds);
            new Thread(() -> {
                var res = apiClient.forwardMessage(srcConv.id(), msg.id(), targets, note);
                Platform.runLater(() -> {
                    if (!res.success()) {
                        errLbl.setText(res.message());
                        syncBtn.run();
                        return;
                    }
                    showTransientInfo(res.message());
                    onRefreshSidebar.run();
                    d.close();
                });
            }, "pulsedesk-fwd-msg").start();
        });

        HBox footer = new HBox(8, cancelBtn, sendFwdBtn);
        HBox.setHgrow(sendFwdBtn, Priority.ALWAYS);

        VBox card = new VBox(9,
                new Label("Chuyển tiếp tin nhắn") {{ getStyleClass().add("title-md"); }},
                preview, searchF, sp, noteF, errLbl, footer);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        VBox wrap = new VBox(card);
        wrap.setPadding(new Insets(12));
        VBox.setVgrow(card, Priority.ALWAYS);
        showModal(d, UiKit.wrapAmbientBackdrop(wrap), 470, 540);
    }

    private void openSaveMemoryFromMessageDialog(ChatMessageItem msg) {
        if (currentConv == null || msg == null || msg.recalled()) return;
        Stage d = createModalStage("Lưu vào Trí nhớ AI");

        String suggestedQ = "";
        int idx = messages.indexOf(msg);
        if (idx > 0) {
            for (int i = idx - 1; i >= 0; i--) {
                ChatMessageItem prev = messages.get(i);
                if (!prev.isSystem() && !prev.recalled() && prev.content() != null && !prev.content().isBlank()
                        && !Objects.equals(prev.senderId(), msg.senderId())) {
                    suggestedQ = prev.content().trim();
                    break;
                }
            }
        }
        if (suggestedQ.isBlank()) {
            suggestedQ = "Câu hỏi liên quan đến nội dung trong \"" + currentConv.title() + "\"";
        }

        TextField qField = new TextField(suggestedQ);
        VietnameseTelexIme.install(qField);
        TextArea aField = new TextArea(msg.content());
        aField.setWrapText(true);
        aField.setPrefRowCount(4);
        VietnameseTelexIme.install(aField);

        ComboBox<String> catBox = new ComboBox<>();
        catBox.getItems().addAll("Kỹ thuật & Vận hành", "Bảo hành & Đổi trả", "Hóa đơn VAT", "Giao nhận", "Kinh nghiệm Tư vấn CSKH");
        catBox.getSelectionModel().select(0);
        catBox.setMaxWidth(Double.MAX_VALUE);

        ComboBox<String> scopeBox = new ComboBox<>();
        scopeBox.getItems().addAll("PUBLIC_CUSTOMER", "INTERNAL_ONLY");
        scopeBox.getSelectionModel().select(currentConv.isGroup() ? "INTERNAL_ONLY" : "PUBLIC_CUSTOMER");
        scopeBox.setMaxWidth(Double.MAX_VALUE);

        Label errLbl = new Label("");
        errLbl.setStyle("-fx-font-size: 0.923em;");
        errLbl.getStyleClass().add("lg-text-danger");

        Button saveBtn = new Button("Lưu tri thức");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setOnAction(e -> {
            String q = qField.getText().trim();
            String a = aField.getText().trim();
            if (q.isEmpty() || a.isEmpty()) {
                errLbl.setText("Vui lòng nhập đủ câu hỏi và câu trả lời.");
                return;
            }
            saveBtn.setDisable(true);
            new Thread(() -> {
                var res = apiClient.captureOrgMemory(q, a, catBox.getValue(), scopeBox.getValue(), session);
                Platform.runLater(() -> {
                    saveBtn.setDisable(false);
                    if (!res.success()) {
                        errLbl.setText(res.message());
                        return;
                    }
                    showTransientInfo(res.message());
                    d.close();
                });
            }, "pulsedesk-save-mem").start();
        });

        Button cancelBtn = new Button("Hủy");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> d.close());
        HBox footer = new HBox(8, cancelBtn, saveBtn);
        HBox.setHgrow(saveBtn, Priority.ALWAYS);

        VBox card = new VBox(8,
                new Label("Câu hỏi / Ngữ cảnh") {{ getStyleClass().add("field-label"); }}, qField,
                new Label("Câu trả lời / Hướng xử lý") {{ getStyleClass().add("field-label"); }}, aField,
                new HBox(10,
                        new VBox(4, new Label("Danh mục") {{ getStyleClass().add("field-label"); }}, catBox) {{ HBox.setHgrow(this, Priority.ALWAYS); }},
                        new VBox(4, new Label("Phạm vi") {{ getStyleClass().add("field-label"); }}, scopeBox) {{ HBox.setHgrow(this, Priority.ALWAYS); }}),
                errLbl, footer);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        showModal(d, UiKit.wrapAmbientBackdrop(new VBox(card) {{ setPadding(new Insets(12)); }}), 500, 380);
    }

    // ================= GROUP MEMBER ADMIN & PERMISSIONS =================

    private String myGroupRole(ConversationItem conv) {
        if (conv == null || !conv.isGroup()) return "MEMBER";
        return conv.roleOf(session.email(), session.staffId(), session.serverUserId(), session.canonicalKey());
    }

    private static String roleOfMember(ConversationItem conv, List<RegisteredUserDto> directory, String memberId) {
        if (conv == null || !conv.isGroup()) return "MEMBER";
        RegisteredUserDto u = findUserForMemberId(directory, memberId);
        return conv.roleOf(
                memberId,
                u != null ? u.email() : "",
                u != null ? u.staffId() : "",
                u != null ? u.username() : "",
                u != null ? u.id() : "",
                u != null ? u.canonicalKey() : ""
        );
    }

    private static boolean isMemberMuted(ConversationItem conv, List<RegisteredUserDto> directory, String memberId) {
        if (conv == null || !conv.isGroup()) return false;
        RegisteredUserDto u = findUserForMemberId(directory, memberId);
        return conv.isMutedMember(
                memberId,
                u != null ? u.email() : "",
                u != null ? u.staffId() : "",
                u != null ? u.username() : "",
                u != null ? u.id() : "",
                u != null ? u.canonicalKey() : ""
        );
    }

    private static int groupRoleSortOrder(String role) {
        return switch (role == null ? "MEMBER" : role.toUpperCase(Locale.ROOT)) {
            case "OWNER" -> 0;
            case "ADMIN" -> 1;
            default -> 2;
        };
    }

    private boolean canModerateClientMessage(ConversationItem conv, ChatMessageItem msg) {
        if (msg == null) return false;
        if (isMessageFromMe(msg, session.canonicalKey())) return true;
        if (conv != null && conv.isGroup()) {
            String myRole = myGroupRole(conv);
            if ("OWNER".equals(myRole)) return true;
            if ("ADMIN".equals(myRole)) {
                String senderRole = roleOfMember(conv, directoryUsersSupplier.get(), msg.senderId());
                return "MEMBER".equals(senderRole);
            }
        }
        return false;
    }

    private ContextMenu buildMemberAdminMenu(
            ConversationItem conv,
            String mid,
            String targetKey,
            String realName,
            String currentNick,
            String mRole,
            boolean mMuted,
            String myRole
    ) {
        ContextMenu cm = new ContextMenu();
        MenuItem nickItem = new MenuItem("Đặt biệt danh trong nhóm...");
        nickItem.setOnAction(e -> openSingleNicknameDialog(targetKey, realName, currentNick));
        cm.getItems().add(nickItem);

        boolean isSelf = session.matchesUserId(mid) || session.matchesUserId(targetKey);
        if (isSelf) return cm;

        boolean iAmOwner = "OWNER".equals(myRole);
        boolean iAmAdmin = "ADMIN".equals(myRole);
        boolean canManageTarget = iAmOwner || (iAmAdmin && "MEMBER".equals(mRole));

        if (iAmOwner && !"OWNER".equals(mRole)) {
            cm.getItems().add(new SeparatorMenuItem());
            boolean isTargetAdmin = "ADMIN".equals(mRole);
            MenuItem roleItem = new MenuItem(isTargetAdmin ? "Gỡ quyền Phó nhóm" : "Bổ nhiệm Phó nhóm");
            roleItem.setOnAction(e -> runGroupAdminAction(
                    () -> apiClient.updateGroupMemberRole(conv.id(), targetKey, isTargetAdmin ? "MEMBER" : "ADMIN"),
                    isTargetAdmin ? ("Đã gỡ quyền Phó nhóm của " + realName + ".") : ("Đã bổ nhiệm " + realName + " làm Phó nhóm.")
            ));
            MenuItem transferItem = new MenuItem("Chuyển quyền Trưởng nhóm...");
            transferItem.setOnAction(e -> confirmTransferOwner(conv, targetKey, realName));
            cm.getItems().addAll(roleItem, transferItem);
        }

        if (canManageTarget && !"OWNER".equals(mRole)) {
            cm.getItems().add(new SeparatorMenuItem());
            MenuItem muteItem = new MenuItem(mMuted ? "Bỏ cấm nhắn tin" : "Cấm nhắn tin trong nhóm");
            muteItem.setOnAction(e -> runGroupAdminAction(
                    () -> apiClient.setGroupMemberMuted(conv.id(), targetKey, !mMuted),
                    mMuted ? ("Đã bỏ cấm chat cho " + realName + ".") : ("Đã cấm chat " + realName + " trong nhóm.")
            ));
            MenuItem kickItem = new MenuItem("Xóa khỏi nhóm...");
            kickItem.setOnAction(e -> confirmRemoveMember(conv, targetKey, realName));
            cm.getItems().addAll(muteItem, kickItem);
        }
        return cm;
    }

    private void openGroupMemberAdminDialog() {
        if (currentConv == null || !currentConv.isGroup()) return;
        Stage d = createModalStage("Quản lý thành viên & phân quyền — " + currentConv.title());
        VBox rowsBox = new VBox(8);
        rowsBox.setPadding(new Insets(4));
        VBox permsCard = new VBox(6);
        permsCard.getStyleClass().add("card");
        permsCard.setPadding(new Insets(10, 12, 10, 12));
        HBox dangerBox = new HBox(8);

        Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            ConversationItem conv = currentConv;
            if (conv == null || !conv.isGroup()) {
                d.close();
                return;
            }
            String myRole = myGroupRole(conv);
            boolean iAmOwner = "OWNER".equals(myRole);
            boolean iAmAdminOrOwner = iAmOwner || "ADMIN".equals(myRole);

            List<RegisteredUserDto> directory = directoryUsersSupplier.get();
            List<String> memberIds = new ArrayList<>(conv.memberIds() != null ? conv.memberIds() : List.of());
            memberIds.sort((a, b) -> Integer.compare(
                    groupRoleSortOrder(roleOfMember(conv, directory, a)),
                    groupRoleSortOrder(roleOfMember(conv, directory, b))));

            rowsBox.getChildren().clear();
            for (String mid : memberIds) {
                RegisteredUserDto found = findUserForMemberId(directory, mid);
                String realName = found != null ? found.bestDisplayName() : (session.matchesUserId(mid) ? session.bestDisplayName() : mid);
                String handle = found != null && !found.displayHandle().isEmpty() ? found.displayHandle() : mid;
                String nick = conv.nicknameFor(mid,
                        found != null ? found.email() : "",
                        found != null ? found.staffId() : "",
                        found != null ? found.username() : "",
                        found != null ? found.id() : "",
                        found != null ? found.canonicalKey() : "");
                String mRole = roleOfMember(conv, directory, mid);
                boolean mMuted = isMemberMuted(conv, directory, mid);
                String targetKey = found != null ? found.serverUserId() : mid;
                boolean isSelf = session.matchesUserId(mid) || session.matchesUserId(targetKey);

                HBox nameRow = new HBox(6);
                nameRow.setAlignment(Pos.CENTER_LEFT);
                Label nLbl = new Label((nick.isBlank() ? realName : nick) + (isSelf ? " (Bạn)" : ""));
                nLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 0.962em;");
                nLbl.getStyleClass().add("lg-text-primary");
                nameRow.getChildren().add(nLbl);
                if ("OWNER".equals(mRole)) {
                    Label chip = new Label("Trưởng nhóm");
                    chip.getStyleClass().add("chip-amber");
                    nameRow.getChildren().add(chip);
                } else if ("ADMIN".equals(mRole)) {
                    Label chip = new Label("Phó nhóm");
                    chip.getStyleClass().add("chip-blue");
                    nameRow.getChildren().add(chip);
                }
                if (mMuted) {
                    Label chip = new Label("Cấm chat");
                    chip.getStyleClass().add("chip-red");
                    nameRow.getChildren().add(chip);
                }
                VBox meta = new VBox(1, nameRow, new Label(nick.isBlank() ? handle : (realName + " • " + handle)) {{ getStyleClass().add("caption"); }});
                HBox.setHgrow(meta, Priority.ALWAYS);

                HBox actions = new HBox(4);
                actions.setAlignment(Pos.CENTER_RIGHT);
                Button actBtn = new Button("Thao tác ▾");
                actBtn.getStyleClass().add("btn-ghost");
                actBtn.setStyle("-fx-font-size: 0.846em; -fx-padding: 4 8;");
                actBtn.setOnAction(e -> {
                    ContextMenu cm = buildMemberAdminMenu(conv, mid, targetKey, realName, nick, mRole, mMuted, myRole);
                    cm.show(actBtn, Side.BOTTOM, 0, 2);
                });
                actions.getChildren().add(actBtn);

                HBox row = new HBox(9, UiKit.createAvatar(nick.isBlank() ? realName : nick, 32, false), meta, actions);
                row.setAlignment(Pos.CENTER_LEFT);
                row.getStyleClass().add("card");
                row.setPadding(new Insets(8, 10, 8, 10));
                rowsBox.getChildren().add(row);
            }

            permsCard.getChildren().clear();
            Label pTitle = new Label("Quyền hạn trong nhóm (" + (iAmOwner ? "Bạn là Trưởng nhóm" : (iAmAdminOrOwner ? "Bạn là Phó nhóm" : "Bạn là Thành viên")) + ")");
            pTitle.getStyleClass().add("field-label");
            permsCard.getChildren().add(pTitle);
            CheckBox cbSend = new CheckBox("Chỉ Trưởng nhóm / Phó nhóm được gửi tin nhắn");
            cbSend.setSelected(conv.onlyAdminsCanSend());
            cbSend.setDisable(!iAmAdminOrOwner);
            CheckBox cbEdit = new CheckBox("Chỉ Trưởng nhóm / Phó nhóm được sửa tên, chủ đề & ghim tin");
            cbEdit.setSelected(conv.onlyAdminsCanEditInfo());
            cbEdit.setDisable(!iAmAdminOrOwner);
            CheckBox cbAdd = new CheckBox("Chỉ Trưởng nhóm / Phó nhóm được thêm thành viên mới");
            cbAdd.setSelected(conv.onlyAdminsCanAddMembers());
            cbAdd.setDisable(!iAmAdminOrOwner);
            if (iAmAdminOrOwner) {
                Runnable save = () -> runGroupAdminAction(
                        () -> apiClient.updateGroupSettings(conv.id(), cbSend.isSelected(), cbEdit.isSelected(), cbAdd.isSelected()),
                        "Đã cập nhật phân quyền nhóm."
                );
                cbSend.setOnAction(e -> save.run());
                cbEdit.setOnAction(e -> save.run());
                cbAdd.setOnAction(e -> save.run());
            }
            permsCard.getChildren().addAll(cbSend, cbEdit, cbAdd);

            dangerBox.getChildren().clear();
            Button refreshBtn = new Button("Làm mới");
            refreshBtn.getStyleClass().add("btn-secondary");
            refreshBtn.setOnAction(e -> rebuildRef[0].run());
            dangerBox.getChildren().add(refreshBtn);
            if (iAmOwner) {
                Button disbandBtn = new Button("Giải tán nhóm...");
                disbandBtn.getStyleClass().add("btn-danger");
                disbandBtn.setOnAction(e -> {
                    d.close();
                    confirmDisbandGroup();
                });
                dangerBox.getChildren().add(disbandBtn);
            }
            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            Button closeBtn = new Button("Đóng");
            closeBtn.getStyleClass().add("btn-ghost");
            closeBtn.setOnAction(e -> d.close());
            dangerBox.getChildren().addAll(sp, closeBtn);
        };
        rebuildRef[0].run();

        ScrollPane sp = new ScrollPane(rowsBox);
        sp.setFitToWidth(true);
        sp.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(sp, Priority.ALWAYS);

        VBox card = new VBox(10,
                new Label("Quản lý thành viên & phân quyền") {{ getStyleClass().add("title-md"); }},
                permsCard, sp, dangerBox);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(18));
        VBox wrap = new VBox(card);
        wrap.setPadding(new Insets(12));
        VBox.setVgrow(card, Priority.ALWAYS);
        showModal(d, UiKit.wrapAmbientBackdrop(wrap), 580, 560);
    }

    private void confirmTransferOwner(ConversationItem conv, String targetKey, String realName) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Chuyển quyền Trưởng nhóm");
        confirm.setHeaderText("Chuyển quyền Trưởng nhóm cho \"" + realName + "\"?");
        confirm.setContentText("Sau khi chuyển, bạn sẽ trở thành Phó nhóm.");
        confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b ->
                runGroupAdminAction(() -> apiClient.transferGroupOwner(conv.id(), targetKey),
                        "Đã chuyển quyền Trưởng nhóm cho " + realName + "."));
    }

    private void confirmRemoveMember(ConversationItem conv, String targetKey, String realName) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Xóa thành viên khỏi nhóm");
        confirm.setHeaderText("Xóa \"" + realName + "\" khỏi nhóm \"" + conv.title() + "\"?");
        confirm.setContentText("Thành viên này sẽ không còn truy cập được tin nhắn nhóm.");
        confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b ->
                runGroupAdminAction(() -> apiClient.removeGroupMember(conv.id(), targetKey),
                        "Đã xóa " + realName + " khỏi nhóm."));
    }

    private void confirmDisbandGroup() {
        if (currentConv == null || !currentConv.isGroup()) return;
        final ConversationItem conv = currentConv;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerStage);
        confirm.setTitle("Giải tán nhóm");
        confirm.setHeaderText("Giải tán vĩnh viễn nhóm \"" + conv.title() + "\"?");
        confirm.setContentText("Toàn bộ tin nhắn và danh sách thành viên sẽ bị xóa cho tất cả mọi người.");
        confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> new Thread(() -> {
            var res = apiClient.disbandGroup(conv.id());
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.message());
                    return;
                }
                onConversationRemoved.accept(conv.id());
            });
        }, "pulsedesk-disband-grp").start());
    }

    private void runGroupAdminAction(Supplier<PulseApiClient.GroupResponse> call, String successMsg) {
        new Thread(() -> {
            var res = call.get();
            Platform.runLater(() -> {
                if (!res.success()) {
                    showTransientError(res.errorMessage());
                    return;
                }
                if (res.group() != null) {
                    updateConversationMetadata(res.group());
                }
                if (rightPanelMode == RightPanelMode.INFO) {
                    renderInfoDrawer();
                }
                showTransientInfo(successMsg);
                onRefreshSidebar.run();
            });
        }, "pulsedesk-grp-admin").start();
    }

    private String resolveSenderDisplayName(ConversationItem conv, String senderId, String fallbackName) {
        if (conv != null && conv.isGroup()) {
            RegisteredUserDto found = findUserForMemberId(directoryUsersSupplier.get(), senderId);
            String nick = conv.nicknameFor(
                    senderId,
                    found != null ? found.email() : "",
                    found != null ? found.staffId() : "",
                    found != null ? found.username() : "",
                    found != null ? found.id() : "",
                    found != null ? found.canonicalKey() : "",
                    fallbackName
            );
            if (!nick.isBlank()) {
                return nick;
            }
        }
        return (fallbackName == null || fallbackName.isBlank()) ? "Thành viên" : fallbackName;
    }

    private static RegisteredUserDto findUserForMemberId(List<RegisteredUserDto> users, String memberId) {
        if (users == null || memberId == null || memberId.isBlank()) return null;
        String norm = UserSession.normalizeAccountKey(memberId);
        for (RegisteredUserDto u : users) {
            if (memberId.equalsIgnoreCase(u.email())
                    || memberId.equalsIgnoreCase(u.staffId())
                    || memberId.equalsIgnoreCase(u.id())
                    || memberId.equalsIgnoreCase(u.username())
                    || norm.equals(u.canonicalKey())) {
                return u;
            }
        }
        return null;
    }

    private Stage createModalStage(String title) {
        Stage d = new Stage();
        d.initOwner(ownerStage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle(title);
        return d;
    }

    private void showModal(Stage d, javafx.scene.Parent root, double width, double height) {
        Rectangle2D vb = Screen.getPrimary().getVisualBounds();
        double[] sz = ResponsiveLayout.clampModalSize(width, height, vb.getWidth(), vb.getHeight());
        Scene sc = new Scene(root, sz[0], sz[1]);
        var css = getClass().getResource("/styles/pulsedesk.css");
        if (css != null) sc.getStylesheets().add(css.toExternalForm());
        UiKit.enhanceScene(sc);
        d.setResizable(true);
        d.setScene(sc);
        d.show();
    }

    private static void copyToClipboard(String text) {
        ClipboardContent cc = new ClipboardContent();
        cc.putString(text == null ? "" : text);
        Clipboard.getSystemClipboard().setContent(cc);
    }

    private static void setVisibleManaged(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }
}
