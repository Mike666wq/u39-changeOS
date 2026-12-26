package local.u39.containers;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * v10.3.0 「小 A」 Free-Draggable / Resizable Page-Aware Floating Ops Agent Window (inspired by Alma).
 * - Mounted above both pages and InspectorDrawer with transparent touch-passthrough outside the window.
 * - Free-draggable collapsed pill (✦ 小 A) with optional magnetic edge snap, draggable window header (⋮⋮ ✦ 小 A),
 *   corner resize handle (◢), IME avoidance, and SharedPreferences-persisted clamped geometry.
 * - 5 mutually exclusive inline panels: CHAT | MODELS (dedicated switcher/catalog) | THREADS | SKILLS | CONFIG.
 * - Rich native Markdown, grouped collapsible tool summaries, live stream speed & context token meter,
 *   [快捷指令 | 常用语] popup, node-scoped thread filter, and smart auto-scroll.
 */
final class OpsAgentOverlay extends FrameLayout {

    private enum Panel { CHAT, MODELS, THREADS, SKILLS, CONFIG }

    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final OpsAgentConfigStore configStore;
    private final OpsThreadStore threadStore;
    private final OpsSkillCatalog skillCatalog;
    private final OpsAgentEngine engine;
    private final Supplier<OpsPageContext> contextSupplier;
    private final Consumer<String> onRunInTerminal;

    private OpsAgentConfigStore.Config config;
    private OpsPageContext currentCtx;
    private OpsThreadStore.ThreadData activeThread;
    private boolean expanded = false;
    private int sizeMode = 1; // 0 = compact, 1 = normal, 2 = wide
    private int savedWinX = -1, savedWinY = -1, savedWinW = -1, savedWinH = -1;
    private int winX = -1, winY = -1, winW = -1, winH = -1;
    private int bubbleX = -1, bubbleY = -1;
    private int lastImeBottomPx = 0;
    private ValueAnimator bubbleSnapAnim;
    private final int touchSlop;
    private Panel activePanel = Panel.CHAT;
    private boolean waitingApproval = false;
    private String lastUserPrompt = "";
    private String selectedModelGroup = "全部";
    private String threadNodeFilter = "全部";
    private boolean slashShowingPhrases = false;

    private final LinearLayout fabPill;
    private final View fabDot;
    private final TextView fabTv;

    private final LinearLayout winCard;
    private final TextView modelBadgeTv;
    private final Button threadsNavBtn, skillsNavBtn, configNavBtn;
    private final TextView ctxBadgeTv;
    private final TextView streamSpeedTv;
    private final Button ctxTogglePill;
    private final FrameLayout ctxMeterBar;
    private final View ctxMeterFill;

    private final ScrollView modelsScroll;
    private LinearLayout modelsProvidersBar;
    private TextView modelsRouteBannerTv;
    private EditText modelsSearchEt;
    private LinearLayout modelGroupBar;
    private TextView addedModelsTitleTv, fetchedStatusTv;
    private Button fetchModelsBtn;
    private LinearLayout addedModelsBox, fetchedSection, fetchedListBox;
    private List<String> fetchedModels = Collections.emptyList();
    private boolean fetchingModels = false;
    private final OpsLlmClient modelsClient = new OpsLlmClient();

    private final ScrollView threadsScroll;
    private final LinearLayout threadsListBox;

    private final ScrollView skillsScroll;
    private final LinearLayout skillsListBox;

    private final ScrollView configScroll;
    private LinearLayout cfgProvidersBar;
    private EditText cfgProviderNameEt, cfgBaseUrlEt, cfgRemoteUrlEt, cfgApiKeyEt;
    private CheckBox cfgStrictCb, cfgEdgeSnapCb, cfgImeAvoidCb;
    private TextView cfgRoutePreviewTv, cfgKeyHintTv, cfgModelSummaryTv;
    private Button cfgDeleteProviderBtn;
    private LinearLayout cfgMcpListBox;
    private final Runnable homeGwListener;

    private final LinearLayout chatArea;
    private final ScrollView chatScroll;
    private final LinearLayout chatList;
    private final Button scrollBottomBtn;
    private final LinearLayout slashPopupBox;
    private LinearLayout slashTabsListBox;
    private Button slashTabCmdBtn, slashTabPhraseBtn, slashAddPhraseBtn;
    private LinearLayout emptyStateBox;

    private final EditText inputEt;
    private final Button sendBtn;

    private LinearLayout streamingAssistantCard;
    private LinearLayout streamingMdHost;
    private TextView streamingPlainTv;
    private final StringBuilder streamingBuf = new StringBuilder();
    private long lastStreamFlushMs = 0L;
    private long streamFirstTokenMs = 0L;
    private int streamCharCount = 0;
    private long lastSpeedFlushMs = 0L;

    private LinearLayout activeThinkingWrap;
    private TextView activeThinkingHeadTv;
    private TextView activeThinkingBodyTv;
    private final StringBuilder reasoningBuf = new StringBuilder();

    private LinearLayout turnToolGroupCard;
    private TextView turnToolGroupHead;
    private LinearLayout turnToolGroupBody;
    private int turnToolCount = 0;
    private int turnToolFailCount = 0;
    private String turnLastToolLabel = "";
    private long turnStartMs = 0L;

    OpsAgentOverlay(Context ctx,
                    ThemePalette p,
                    ExecutorService bg,
                    Handler ui,
                    OpsAgentConfigStore configStore,
                    OpsThreadStore threadStore,
                    OpsSkillCatalog skillCatalog,
                    OpsAgentEngine engine,
                    Supplier<OpsPageContext> contextSupplier,
                    Consumer<String> onRunInTerminal) {
        super(ctx);
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.homeGwListener = () -> ui.post(this::refreshRouteIndicators);
        this.configStore = configStore;
        this.threadStore = threadStore;
        this.skillCatalog = skillCatalog;
        this.engine = engine;
        this.contextSupplier = contextSupplier;
        this.onRunInTerminal = onRunInTerminal;
        this.config = configStore.loadConfig();
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        int[] savedBubble = configStore.loadBubblePos();
        if (savedBubble != null) {
            bubbleX = savedBubble[0];
            bubbleY = savedBubble[1];
        }
        int[] savedWin = configStore.loadWindowGeometry();
        if (savedWin != null) {
            savedWinX = savedWin[0];
            savedWinY = savedWin[1];
            savedWinW = savedWin[2];
            savedWinH = savedWin[3];
            winX = savedWinX;
            winY = savedWinY;
            winW = savedWinW;
            winH = savedWinH;
        }

        // Touch passthrough outside pill & floating window!
        setClickable(false);
        setFocusable(false);
        setBackgroundColor(0x00000000);

        // 1. Smart Collapsed Free-Draggable Floating Pill
        fabPill = new LinearLayout(ctx);
        fabPill.setOrientation(LinearLayout.HORIZONTAL);
        fabPill.setGravity(Gravity.CENTER_VERTICAL);
        fabPill.setClickable(true);
        fabPill.setFocusable(true);
        fabPill.setElevation(UiKit.dp(ctx, 8));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(p.CARD_ELEVATED);
        pillBg.setCornerRadius(UiKit.dp(ctx, 22));
        pillBg.setStroke(UiKit.dp(ctx, 1), UiKit.withAlpha(p.ACCENT, 180));
        fabPill.setBackground(pillBg);
        fabPill.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 16), UiKit.dp(ctx, 10));
        fabDot = UiKit.dot(ctx, p.WARN, 8, 7);
        fabPill.addView(fabDot);
        fabTv = UiKit.text(ctx, "✦ 小 A", 13, p.FG, true);
        fabTv.setSingleLine(true);
        fabPill.addView(fabTv);
        fabPill.setContentDescription("打开小 A 浮窗");
        fabPill.setOnClickListener(v -> expand());
        attachBubbleDrag(fabPill);
        addView(fabPill);

        // 2. Expanded Non-Blocking Free-Draggable / Resizable Floating Window Card
        winCard = new LinearLayout(ctx);
        winCard.setOrientation(LinearLayout.VERTICAL);
        winCard.setClickable(true);
        winCard.setFocusable(true);
        winCard.setElevation(UiKit.dp(ctx, 16));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(p.CARD_ELEVATED);
        cardBg.setCornerRadius(UiKit.dp(ctx, 14));
        cardBg.setStroke(UiKit.dp(ctx, 1), UiKit.withAlpha(p.ACCENT, 150));
        winCard.setBackground(cardBg);
        winCard.setVisibility(View.GONE);

        // Header (drag handle)
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(p.SIDEBAR_BG);
        header.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 7), UiKit.dp(ctx, 6), UiKit.dp(ctx, 7));

        LinearLayout titleLine = new LinearLayout(ctx);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView gripTv = UiKit.text(ctx, "⋮⋮ ✦ 小 A", 12, p.ACCENT, true);
        gripTv.setSingleLine(true);
        titleLine.addView(gripTv, UiKit.gapEnd(ctx, 5));
        modelBadgeTv = UiKit.text(ctx, formatModelBadge(), 11, p.ACCENT, true);
        modelBadgeTv.setBackground(UiKit.roundBg(
                UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 20),
                UiKit.dp(ctx, 10),
                UiKit.withAlpha(p.ACCENT, 130),
                UiKit.dp(ctx, 1)));
        modelBadgeTv.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 3), UiKit.dp(ctx, 8), UiKit.dp(ctx, 3));
        modelBadgeTv.setSingleLine(true);
        modelBadgeTv.setEllipsize(TextUtils.TruncateAt.END);
        modelBadgeTv.setContentDescription("切换或管理模型");
        modelBadgeTv.setOnClickListener(v -> {
            if (activePanel == Panel.MODELS) {
                switchPanel(Panel.CHAT);
            } else {
                switchPanel(Panel.MODELS);
                if (fetchedModels.isEmpty() && configStore.isProviderConfigured(config)) {
                    fetchModelsFromUi();
                }
            }
        });
        titleLine.addView(modelBadgeTv);
        header.addView(titleLine, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        threadsNavBtn = miniHeaderBtn(ctx, "会话");
        threadsNavBtn.setOnClickListener(v -> switchPanel(activePanel == Panel.THREADS ? Panel.CHAT : Panel.THREADS));
        header.addView(threadsNavBtn, UiKit.gapEnd(ctx, 2));

        skillsNavBtn = miniHeaderBtn(ctx, "技能");
        skillsNavBtn.setOnClickListener(v -> switchPanel(activePanel == Panel.SKILLS ? Panel.CHAT : Panel.SKILLS));
        header.addView(skillsNavBtn, UiKit.gapEnd(ctx, 2));

        configNavBtn = miniHeaderBtn(ctx, "设置");
        configNavBtn.setOnClickListener(v -> switchPanel(activePanel == Panel.CONFIG ? Panel.CHAT : Panel.CONFIG));
        header.addView(configNavBtn, UiKit.gapEnd(ctx, 2));

        Button sizeBtn = miniHeaderBtn(ctx, "⤢");
        sizeBtn.setContentDescription("切换小窗尺寸");
        sizeBtn.setOnClickListener(v -> {
            sizeMode = (sizeMode + 1) % 3;
            applyWindowPreset();
        });
        header.addView(sizeBtn, UiKit.gapEnd(ctx, 2));

        Button minBtn = miniHeaderBtn(ctx, "—");
        minBtn.setContentDescription("收起小 A 浮窗");
        minBtn.setOnClickListener(v -> collapse());
        header.addView(minBtn);

        attachWindowDrag(header);
        attachWindowDrag(titleLine);
        attachWindowDrag(modelBadgeTv);

        winCard.addView(header);
        winCard.addView(UiKit.divider(ctx, p, false));

        // Compact Single-Line Context Strip
        LinearLayout ctxBar = new LinearLayout(ctx);
        ctxBar.setOrientation(LinearLayout.HORIZONTAL);
        ctxBar.setGravity(Gravity.CENTER_VERTICAL);
        ctxBar.setBackgroundColor(UiKit.withAlpha(p.ACCENT, p.dark ? 20 : 11));
        ctxBar.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 5), UiKit.dp(ctx, 8), UiKit.dp(ctx, 5));

        ctxBadgeTv = UiKit.mono(ctx, "📍 控制台", 10, p.FG);
        ctxBadgeTv.setSingleLine(true);
        ctxBadgeTv.setEllipsize(TextUtils.TruncateAt.END);
        ctxBar.addView(ctxBadgeTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        streamSpeedTv = UiKit.mono(ctx, "", 9, p.INFO);
        streamSpeedTv.setBackground(UiKit.roundBg(UiKit.withAlpha(p.INFO, p.dark ? 36 : 20),
                UiKit.dp(ctx, 6), UiKit.withAlpha(p.INFO, 110), UiKit.dp(ctx, 1)));
        streamSpeedTv.setPadding(UiKit.dp(ctx, 5), UiKit.dp(ctx, 1), UiKit.dp(ctx, 5), UiKit.dp(ctx, 1));
        streamSpeedTv.setVisibility(View.GONE);
        ctxBar.addView(streamSpeedTv, UiKit.gapEnd(ctx, 4));

        ctxTogglePill = miniHeaderBtn(ctx, config.attachPageContext ? "上下文: 开" : "上下文: 关");
        ctxTogglePill.setOnClickListener(v -> {
            config = config.withProvider(config.baseUrl, config.policyMode, !config.attachPageContext);
            configStore.saveConfig(config);
            updateContextStrip();
        });
        ctxBar.addView(ctxTogglePill, UiKit.gapEnd(ctx, 0));
        winCard.addView(ctxBar);

        // 3dp Context Token Water-Level Meter
        ctxMeterBar = new FrameLayout(ctx);
        ctxMeterBar.setBackgroundColor(UiKit.withAlpha(p.EDGE, p.dark ? 80 : 50));
        ctxMeterFill = new View(ctx);
        ctxMeterFill.setBackgroundColor(p.ACCENT);
        ctxMeterBar.addView(ctxMeterFill, new LayoutParams(0, LayoutParams.MATCH_PARENT));
        winCard.addView(ctxMeterBar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 3)));
        winCard.addView(UiKit.divider(ctx, p, false));

        // Panels host
        FrameLayout panelHost = new FrameLayout(ctx);

        // Panel M: Dedicated Inline Model Switcher & Catalog
        modelsScroll = buildModelsPanel(ctx);
        modelsScroll.setVisibility(View.GONE);
        panelHost.addView(modelsScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Panel A: Threads
        threadsScroll = new ScrollView(ctx);
        threadsListBox = new LinearLayout(ctx);
        threadsListBox.setOrientation(LinearLayout.VERTICAL);
        threadsListBox.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14));
        threadsScroll.addView(threadsListBox);
        threadsScroll.setVisibility(View.GONE);
        panelHost.addView(threadsScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Panel B: Skills
        skillsScroll = new ScrollView(ctx);
        skillsListBox = new LinearLayout(ctx);
        skillsListBox.setOrientation(LinearLayout.VERTICAL);
        skillsListBox.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14));
        skillsScroll.addView(skillsListBox);
        skillsScroll.setVisibility(View.GONE);
        panelHost.addView(skillsScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Panel C: Config (Alma-style Provider + Fetch Models)
        configScroll = buildConfigPanel(ctx);
        configScroll.setVisibility(View.GONE);
        panelHost.addView(configScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Panel D: Chat Area
        chatArea = new LinearLayout(ctx);
        chatArea.setOrientation(LinearLayout.VERTICAL);

        FrameLayout chatScrollWrap = new FrameLayout(ctx);
        chatScroll = new ScrollView(ctx);
        chatScroll.setFillViewport(true);
        chatList = new LinearLayout(ctx);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14));
        chatScroll.addView(chatList);
        chatScrollWrap.addView(chatScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        scrollBottomBtn = UiKit.button(ctx, p, "↓ 回到底部", UiKit.BtnStyle.SECONDARY, true);
        scrollBottomBtn.setTextSize(10);
        scrollBottomBtn.setElevation(UiKit.dp(ctx, 4));
        scrollBottomBtn.setVisibility(View.GONE);
        scrollBottomBtn.setOnClickListener(v -> scrollToBottom(true));
        LayoutParams sblp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sblp.gravity = Gravity.BOTTOM | Gravity.END;
        sblp.setMarginEnd(UiKit.dp(ctx, 10));
        sblp.bottomMargin = UiKit.dp(ctx, 8);
        chatScrollWrap.addView(scrollBottomBtn, sblp);
        chatScroll.setOnScrollChangeListener((v, sx, sy, osx, osy) -> updateScrollBottomPill());

        chatArea.addView(chatScrollWrap, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // Inline Slash Quick-Command Popup
        slashPopupBox = buildSlashPopup(ctx);
        slashPopupBox.setVisibility(View.GONE);
        chatArea.addView(slashPopupBox);

        chatArea.addView(UiKit.divider(ctx, p, false));
        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(p.SIDEBAR_BG);
        inputRow.setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 6), UiKit.dp(ctx, 8), UiKit.dp(ctx, 4));

        Button slashBtn = miniHeaderBtn(ctx, "/");
        slashBtn.setContentDescription("快捷指令");
        slashBtn.setTextSize(12);
        slashBtn.setOnClickListener(v -> {
            boolean show = slashPopupBox.getVisibility() != View.VISIBLE;
            slashPopupBox.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) renderSlashPopupContent();
        });
        inputRow.addView(slashBtn, UiKit.gapEnd(ctx, 5));

        inputEt = UiKit.input(ctx, p, "问小 A 当前页面，或点 / 用快捷指令…", false);
        inputEt.setTextSize(12);
        inputEt.setMaxLines(3);
        inputEt.setImeOptions(EditorInfo.IME_ACTION_SEND);
        inputEt.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                onSendOrStop(null);
                return true;
            }
            return false;
        });
        inputRow.addView(inputEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        sendBtn = UiKit.button(ctx, p, "发送", UiKit.BtnStyle.PRIMARY, true);
        sendBtn.setOnClickListener(v -> onSendOrStop(null));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(UiKit.dp(ctx, 6));
        inputRow.addView(sendBtn, slp);
        chatArea.addView(inputRow);
        panelHost.addView(chatArea, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        winCard.addView(panelHost, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // Slim footer strip with corner resize handle (◢) so it never overlaps Send
        LinearLayout winFooter = new LinearLayout(ctx);
        winFooter.setOrientation(LinearLayout.HORIZONTAL);
        winFooter.setGravity(Gravity.CENTER_VERTICAL);
        winFooter.setBackgroundColor(p.SIDEBAR_BG);
        winFooter.setPadding(UiKit.dp(ctx, 10), 0, 0, 0);
        TextView hintTv = UiKit.mono(ctx, "拖动标题移动 · 右下角缩放", 9, p.MUTED);
        hintTv.setSingleLine(true);
        hintTv.setEllipsize(TextUtils.TruncateAt.END);
        winFooter.addView(hintTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView resizeHandle = UiKit.text(ctx, "◢", 13, p.ACCENT, true);
        resizeHandle.setGravity(Gravity.BOTTOM | Gravity.END);
        resizeHandle.setMinWidth(UiKit.dp(ctx, 28));
        resizeHandle.setMinHeight(UiKit.dp(ctx, 22));
        resizeHandle.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 1), UiKit.dp(ctx, 6), UiKit.dp(ctx, 2));
        resizeHandle.setClickable(true);
        resizeHandle.setContentDescription("缩放小 A 浮窗");
        attachResizeHandle(resizeHandle);
        winFooter.addView(resizeHandle);
        winCard.addView(winFooter);

        addView(winCard);

        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                post(this::applyLayoutForConfig);
            }
        });
        setOnApplyWindowInsetsListener((v, insets) -> {
            int imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
            if (imeBottom != lastImeBottomPx) {
                lastImeBottomPx = imeBottom;
                post(this::applyLayoutForConfig);
            }
            return insets;
        });

        loadInitialThread();
        syncStatusIndicator();
        applyLayoutForConfig();
        try {
            HomeGatewayManager.shared().addListener(homeGwListener);
        } catch (Throwable ignored) { }
    }

    private void loadInitialThread() {
        List<OpsThreadStore.ThreadSummary> list = threadStore != null ? threadStore.listThreads() : Collections.emptyList();
        if (!list.isEmpty()) {
            OpsThreadStore.ThreadData loaded = threadStore.loadThread(list.get(0).id);
            if (loaded != null) {
                bindThread(loaded);
                return;
            }
        }
        String nodeName = currentCtx != null ? currentCtx.activeNodeName : "";
        OpsThreadStore.ThreadData fresh = threadStore != null
                ? threadStore.createThread(nodeName)
                : new OpsThreadStore.ThreadData(new OpsThreadStore.ThreadSummary("mem", "新对话", System.currentTimeMillis(), nodeName, 0),
                        new ArrayList<>(), new ArrayList<>());
        bindThread(fresh);
    }

    private void bindThread(OpsThreadStore.ThreadData td) {
        this.activeThread = td;
        engine.restoreHistory(td.llmHistory);
        chatList.removeAllViews();
        emptyStateBox = null;
        streamingAssistantCard = null;
        activeThinkingWrap = null;
        resetTurnToolGroup();
        lastUserPrompt = "";
        updateContextStrip();

        if (td.uiEntries.isEmpty()) {
            renderEmptyState();
            return;
        }
        List<OpsThreadStore.UiEntry> toolBatch = new ArrayList<>();
        for (OpsThreadStore.UiEntry e : td.uiEntries) {
            if ("TOOL".equals(e.kind)) {
                toolBatch.add(e);
                continue;
            }
            if (!toolBatch.isEmpty()) {
                addSavedToolGroup(toolBatch);
                toolBatch.clear();
            }
            if ("USER".equals(e.kind)) {
                lastUserPrompt = e.text;
                addUserBubble(e.text);
            } else if ("REASONING".equals(e.kind)) {
                addCollapsedThinkingPill(e.text);
            } else if ("ASSISTANT".equals(e.kind)) {
                LinearLayout card = createAssistantCard();
                LinearLayout mdHost = card.findViewWithTag("md");
                renderFinalMarkdown(card, mdHost, e.text, e.meta);
            } else if ("ERROR".equals(e.kind)) {
                addErrorBubble(e.text);
            }
        }
        if (!toolBatch.isEmpty()) {
            addSavedToolGroup(toolBatch);
        }
        scrollToBottom(true);
    }

    private void startNewThread() {
        if (engine.isRunning()) {
            toast("请先停止当前任务");
            return;
        }
        String nodeName = currentCtx != null ? currentCtx.activeNodeName : "";
        OpsThreadStore.ThreadData fresh = threadStore != null
                ? threadStore.createThread(nodeName)
                : new OpsThreadStore.ThreadData(
                        new OpsThreadStore.ThreadSummary("mem", "新对话", System.currentTimeMillis(), nodeName, 0),
                        new ArrayList<>(), new ArrayList<>());
        bindThread(fresh);
        switchPanel(Panel.CHAT);
        toast("已开启新对话");
    }

    private void updateContextStrip() {
        OpsWindowLayout.ContextUsage usage = OpsWindowLayout.estimateContextUsage(
                engine.snapshotHistory(), OpsWindowLayout.DEFAULT_CONTEXT_BUDGET);
        if (ctxTogglePill != null) {
            if (config.attachPageContext) {
                ctxTogglePill.setText("上下文: 开 · " + usage.percent + "%");
            } else {
                ctxTogglePill.setText("上下文: 关");
            }
        }
        if (ctxMeterBar != null && ctxMeterFill != null) {
            int col = usage.level == 2 ? p.ERROR : (usage.level == 1 ? p.WARN : p.ACCENT);
            ctxMeterFill.setBackgroundColor(col);
            final int pct = usage.percent;
            ctxMeterBar.post(() -> {
                int bw = ctxMeterBar.getWidth();
                if (bw <= 0) return;
                int fillW = pct <= 0 ? 0 : Math.max(UiKit.dp(getContext(), 4), Math.round(bw * (pct / 100f)));
                LayoutParams lp = new LayoutParams(fillW, LayoutParams.MATCH_PARENT);
                ctxMeterFill.setLayoutParams(lp);
            });
        }
    }

    private LinearLayout buildSlashPopup(Context ctx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 10), UiKit.withAlpha(p.ACCENT, 140), UiKit.dp(ctx, 1)));
        box.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 6), UiKit.dp(ctx, 8), UiKit.dp(ctx, 6));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        int m = UiKit.dp(ctx, 6);
        blp.setMargins(m, m, m, 2);
        box.setLayoutParams(blp);

        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        slashTabCmdBtn = miniHeaderBtn(ctx, "快捷指令");
        slashTabCmdBtn.setOnClickListener(v -> {
            slashShowingPhrases = false;
            renderSlashPopupContent();
        });
        tabRow.addView(slashTabCmdBtn, UiKit.gapEnd(ctx, 4));
        slashTabPhraseBtn = miniHeaderBtn(ctx, "常用语");
        slashTabPhraseBtn.setOnClickListener(v -> {
            slashShowingPhrases = true;
            renderSlashPopupContent();
        });
        tabRow.addView(slashTabPhraseBtn, UiKit.gapEnd(ctx, 4));
        tabRow.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        slashAddPhraseBtn = miniHeaderBtn(ctx, "+ 新增");
        slashAddPhraseBtn.setOnClickListener(v -> promptAddQuickPhrase());
        tabRow.addView(slashAddPhraseBtn);
        box.addView(tabRow, UiKit.gapBottom(ctx, 5));

        ScrollView listSv = new ScrollView(ctx);
        slashTabsListBox = new LinearLayout(ctx);
        slashTabsListBox.setOrientation(LinearLayout.VERTICAL);
        listSv.addView(slashTabsListBox);
        box.addView(listSv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        renderSlashPopupContent();
        return box;
    }

    private void renderSlashPopupContent() {
        if (slashTabsListBox == null) return;
        Context ctx = getContext();
        slashTabsListBox.removeAllViews();
        slashTabCmdBtn.setTextColor(!slashShowingPhrases ? p.ACCENT : p.MUTED);
        slashTabPhraseBtn.setTextColor(slashShowingPhrases ? p.ACCENT : p.MUTED);
        slashAddPhraseBtn.setVisibility(slashShowingPhrases ? View.VISIBLE : View.GONE);

        if (!slashShowingPhrases) {
            for (OpsWindowLayout.SlashCommand sc : OpsWindowLayout.slashCommands()) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 5), UiKit.dp(ctx, 6), UiKit.dp(ctx, 5));
                row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), p.EDGE, UiKit.dp(ctx, 1)));

                TextView cmdTv = UiKit.mono(ctx, sc.command, 11, p.ACCENT);
                cmdTv.setMinWidth(UiKit.dp(ctx, 58));
                row.addView(cmdTv, UiKit.gapEnd(ctx, 6));

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                col.addView(UiKit.text(ctx, sc.title, 11, p.FG, true));
                TextView dtv = UiKit.text(ctx, sc.desc, 9, p.MUTED, false);
                dtv.setSingleLine(true);
                dtv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(dtv);
                row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                row.setOnClickListener(v -> {
                    slashPopupBox.setVisibility(View.GONE);
                    if (sc.isNewThread) {
                        inputEt.setText("");
                        startNewThread();
                    } else {
                        inputEt.setText(sc.prompt);
                        onSendOrStop(sc.skillAddon);
                    }
                });
                slashTabsListBox.addView(row, UiKit.gapBottom(ctx, 3));
            }
            return;
        }

        List<String> phrases = configStore.loadQuickPhrases();
        if (phrases.isEmpty()) {
            slashTabsListBox.addView(UiKit.text(ctx, "暂无常用语，点右上角「+ 新增」添加。", 10, p.MUTED, false));
            return;
        }
        for (int i = 0; i < phrases.size(); i++) {
            final int idx = i;
            final String phrase = phrases.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 5), UiKit.dp(ctx, 4), UiKit.dp(ctx, 5));
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), p.EDGE, UiKit.dp(ctx, 1)));
            TextView tv = UiKit.text(ctx, phrase, 11, p.FG, false);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button del = miniHeaderBtn(ctx, "×");
            del.setOnClickListener(v -> {
                List<String> next = new ArrayList<>(configStore.loadQuickPhrases());
                if (idx >= 0 && idx < next.size()) next.remove(idx);
                configStore.saveQuickPhrases(next);
                renderSlashPopupContent();
            });
            row.addView(del);
            row.setOnClickListener(v -> {
                slashPopupBox.setVisibility(View.GONE);
                inputEt.setText(phrase);
                onSendOrStop(null);
            });
            slashTabsListBox.addView(row, UiKit.gapBottom(ctx, 3));
        }
    }

    private void promptAddQuickPhrase() {
        EditText et = UiKit.input(getContext(), p, "输入常用运维提问或指令…", false);
        new AlertDialog.Builder(getContext(), p.dialogTheme)
                .setTitle("新增常用语")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    String txt = et.getText().toString().trim();
                    if (txt.isEmpty()) return;
                    List<String> next = new ArrayList<>(configStore.loadQuickPhrases());
                    if (!next.contains(txt)) next.add(txt);
                    configStore.saveQuickPhrases(next);
                    slashShowingPhrases = true;
                    renderSlashPopupContent();
                    toast("已添加常用语");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void persistActiveThread() {
        if (threadStore == null || activeThread == null) return;
        String nodeName = currentCtx != null && !currentCtx.activeNodeName.isEmpty()
                ? currentCtx.activeNodeName : activeThread.summary.activeNodeName;
        OpsThreadStore.ThreadSummary sum = new OpsThreadStore.ThreadSummary(
                activeThread.summary.id,
                activeThread.summary.title,
                System.currentTimeMillis(),
                nodeName,
                activeThread.uiEntries.size());
        OpsThreadStore.ThreadData snap = new OpsThreadStore.ThreadData(
                sum, activeThread.uiEntries, engine.snapshotHistory());
        this.activeThread = snap;
        bg.execute(() -> threadStore.saveThread(snap));
    }

    private void appendUiEntry(String kind, String text, String meta) {
        if (activeThread == null) return;
        activeThread.uiEntries.add(new OpsThreadStore.UiEntry(kind, text, meta, System.currentTimeMillis()));
    }

    private void switchPanel(Panel next) {
        activePanel = next;
        if (slashPopupBox != null) slashPopupBox.setVisibility(View.GONE);
        chatArea.setVisibility(next == Panel.CHAT ? View.VISIBLE : View.GONE);
        modelsScroll.setVisibility(next == Panel.MODELS ? View.VISIBLE : View.GONE);
        threadsScroll.setVisibility(next == Panel.THREADS ? View.VISIBLE : View.GONE);
        skillsScroll.setVisibility(next == Panel.SKILLS ? View.VISIBLE : View.GONE);
        configScroll.setVisibility(next == Panel.CONFIG ? View.VISIBLE : View.GONE);
        threadsNavBtn.setTextColor(next == Panel.THREADS ? p.ACCENT : p.FG);
        skillsNavBtn.setTextColor(next == Panel.SKILLS ? p.ACCENT : p.FG);
        configNavBtn.setTextColor(next == Panel.CONFIG ? p.ACCENT : p.FG);

        if (next == Panel.MODELS) {
            renderProviderBars();
            renderModelGroupChips();
            renderAddedModels();
            renderFetchedModels();
            updateFetchedSectionHint();
            refreshRouteIndicators();
        } else if (next == Panel.THREADS) {
            renderThreadsPanel();
        } else if (next == Panel.SKILLS) {
            renderSkillsPanel();
        } else if (next == Panel.CONFIG) {
            syncConfigInputsFromState();
        }
    }

    private void syncConfigInputsFromState() {
        if (cfgProviderNameEt != null) cfgProviderNameEt.setText(config.providerName);
        if (cfgBaseUrlEt != null) cfgBaseUrlEt.setText(config.baseUrl);
        if (cfgRemoteUrlEt != null) cfgRemoteUrlEt.setText(config.remoteBaseUrl);
        if (cfgApiKeyEt != null) cfgApiKeyEt.setText("");
        if (cfgStrictCb != null) cfgStrictCb.setChecked(config.policyMode == OpsApprovalGate.PolicyMode.STRICT);
        if (cfgEdgeSnapCb != null) cfgEdgeSnapCb.setChecked(configStore.isEdgeSnapEnabled());
        if (cfgImeAvoidCb != null) cfgImeAvoidCb.setChecked(configStore.isImeAvoidEnabled());
        renderProviderBars();
        syncConfigHints();
        syncConfigModelSummary();
        refreshRouteIndicators();
        renderMcpServers();
    }

    private void renderThreadsPanel() {
        threadsListBox.removeAllViews();
        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.text(getContext(), "历史会话", 13, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button newBtn = UiKit.button(getContext(), p, "+ 新建对话", UiKit.BtnStyle.PRIMARY, true);
        newBtn.setOnClickListener(v -> startNewThread());
        top.addView(newBtn);
        threadsListBox.addView(top, UiKit.gapBottom(getContext(), 8));

        List<OpsThreadStore.ThreadSummary> all = threadStore != null ? threadStore.listThreads() : Collections.emptyList();
        String activeNode = currentCtx != null ? currentCtx.activeNodeName : "";
        List<String> nodeTags = OpsWindowLayout.extractThreadNodes(all, activeNode);
        if (!nodeTags.contains(threadNodeFilter)) threadNodeFilter = "全部";
        if (nodeTags.size() > 1) {
            LinearLayout chipRow = new LinearLayout(getContext());
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            for (String tag : nodeTags) {
                boolean sel = tag.equals(threadNodeFilter);
                TextView chip = UiKit.text(getContext(), tag, 10, sel ? p.ACCENT : p.MUTED, sel);
                chip.setBackground(UiKit.roundBg(
                        sel ? UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24) : p.CARD,
                        UiKit.dp(getContext(), 10),
                        sel ? p.ACCENT : p.EDGE,
                        UiKit.dp(getContext(), 1)));
                chip.setPadding(UiKit.dp(getContext(), 9), UiKit.dp(getContext(), 4),
                        UiKit.dp(getContext(), 9), UiKit.dp(getContext(), 4));
                chip.setOnClickListener(v -> {
                    threadNodeFilter = tag;
                    renderThreadsPanel();
                });
                chipRow.addView(chip, UiKit.gapEnd(getContext(), 5));
            }
            threadsListBox.addView(UiKit.scrollableRow(getContext(), chipRow), UiKit.gapBottom(getContext(), 8));
        }

        List<OpsThreadStore.ThreadSummary> list = OpsWindowLayout.filterThreadsByNode(all, threadNodeFilter);
        if (list.isEmpty()) {
            threadsListBox.addView(UiKit.text(getContext(),
                    all.isEmpty() ? "暂无已保存会话，发送第一条消息后会自动存档。" : ("节点「" + threadNodeFilter + "」暂无历史会话。"),
                    11, p.MUTED, false));
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        for (OpsThreadStore.ThreadSummary s : list) {
            boolean isCur = activeThread != null && s.id.equals(activeThread.summary.id);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(isCur ? UiKit.withAlpha(p.ACCENT, p.dark ? 34 : 18) : p.CARD,
                    UiKit.dp(getContext(), 8), isCur ? p.ACCENT : p.EDGE, UiKit.dp(getContext(), 1)));
            row.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8),
                    UiKit.dp(getContext(), 6), UiKit.dp(getContext(), 8));

            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tt = UiKit.text(getContext(), (isCur ? "● " : "") + s.title, 12, isCur ? p.ACCENT : p.FG, true);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tt);
            String meta = fmt.format(new Date(s.updatedAtMs))
                    + (s.activeNodeName.isEmpty() ? "" : (" · " + s.activeNodeName))
                    + " · " + s.messageCount + " 条消息";
            col.addView(UiKit.mono(getContext(), meta, 10, p.MUTED), UiKit.gapTop(getContext(), 2));
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button delBtn = miniHeaderBtn(getContext(), "×");
            delBtn.setOnClickListener(v -> {
                if (engine.isRunning() && isCur) { toast("请先停止当前任务"); return; }
                threadStore.deleteThread(s.id);
                if (isCur) loadInitialThread();
                renderThreadsPanel();
            });
            row.addView(delBtn);

            row.setOnClickListener(v -> {
                if (engine.isRunning()) { toast("请先停止当前任务"); return; }
                OpsThreadStore.ThreadData td = threadStore.loadThread(s.id);
                if (td != null) {
                    bindThread(td);
                    switchPanel(Panel.CHAT);
                }
            });
            threadsListBox.addView(row, UiKit.gapBottom(getContext(), 6));
        }
    }

    private void renderSkillsPanel() {
        skillsListBox.removeAllViews();
        skillsListBox.addView(UiKit.text(getContext(), "运维技能剧本 (Skills)", 13, p.FG, true));
        skillsListBox.addView(UiKit.text(getContext(),
                "点击任意剧本立即执行标准化 SOP；支持在 <home>/ops_skills/*.md 扩展自定义技能。",
                10, p.MUTED, false), UiKit.gapTop(getContext(), 2));

        List<OpsSkillCatalog.Skill> skills = skillCatalog != null ? skillCatalog.listAll() : OpsSkillCatalog.builtIns();
        for (OpsSkillCatalog.Skill sk : skills) {
            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(getContext(), 10), p.EDGE, UiKit.dp(getContext(), 1)));
            card.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8),
                    UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8));

            LinearLayout hr = new LinearLayout(getContext());
            hr.setOrientation(LinearLayout.HORIZONTAL);
            hr.setGravity(Gravity.CENTER_VERTICAL);
            hr.addView(UiKit.text(getContext(), sk.title, 12, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            hr.addView(UiKit.badge(getContext(), sk.custom ? "自定义" : "SOP",
                    sk.custom ? p.INFO : p.ACCENT,
                    UiKit.withAlpha(sk.custom ? p.INFO : p.ACCENT, 26)));
            card.addView(hr);
            card.addView(UiKit.text(getContext(), sk.desc, 11, p.MUTED, false), UiKit.gapTop(getContext(), 3));
            card.setOnClickListener(v -> {
                switchPanel(Panel.CHAT);
                inputEt.setText(sk.prompt);
                onSendOrStop(sk.systemAddon);
            });
            skillsListBox.addView(card, UiKit.gapTop(getContext(), 8));
        }
    }

    private ScrollView buildModelsPanel(Context ctx) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 16));

        // Header action bar
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.text(ctx, "切换与管理模型", 13, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button backBtn = miniHeaderBtn(ctx, "返回");
        backBtn.setOnClickListener(v -> switchPanel(Panel.CHAT));
        top.addView(backBtn);
        box.addView(top);

        // Provider switcher bar
        modelsProvidersBar = new LinearLayout(ctx);
        modelsProvidersBar.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(UiKit.scrollableRow(ctx, modelsProvidersBar), UiKit.gapTop(ctx, 6));

        modelsRouteBannerTv = UiKit.mono(ctx, "", 10, p.INFO);
        modelsRouteBannerTv.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 6), UiKit.dp(ctx, 9), UiKit.dp(ctx, 6));
        modelsRouteBannerTv.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        box.addView(modelsRouteBannerTv, UiKit.gapTop(ctx, 6));

        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        fetchModelsBtn = UiKit.button(ctx, p, "↻ 拉取列表", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        fetchModelsBtn.setOnClickListener(v -> fetchModelsFromUi());
        actionRow.addView(fetchModelsBtn, UiKit.gapEnd(ctx, 6));
        Button manualAddBtn = UiKit.button(ctx, p, "+ 手动", UiKit.BtnStyle.SECONDARY, true);
        manualAddBtn.setOnClickListener(v -> promptManualAddModel());
        actionRow.addView(manualAddBtn, UiKit.gapEnd(ctx, 6));
        Button goCfgBtn = UiKit.button(ctx, p, "服务商设置", UiKit.BtnStyle.SECONDARY, true);
        goCfgBtn.setOnClickListener(v -> switchPanel(Panel.CONFIG));
        actionRow.addView(goCfgBtn);
        box.addView(UiKit.scrollableRow(ctx, actionRow), UiKit.gapTop(ctx, 8));

        // Unified search box
        modelsSearchEt = UiKit.input(ctx, p, "搜索模型 ID / 厂商前缀（如 glm / qwen / gpt / deepseek）", true);
        modelsSearchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                renderAddedModels();
                renderFetchedModels();
            }
        });
        box.addView(modelsSearchEt, UiKit.gapTop(ctx, 8));

        // Horizontal namespace filter chips
        modelGroupBar = new LinearLayout(ctx);
        modelGroupBar.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(UiKit.scrollableRow(ctx, modelGroupBar), UiKit.gapTop(ctx, 7));

        // Section 1: Enabled models
        addedModelsTitleTv = UiKit.text(ctx, "已启用模型 (" + config.enabledModels.size() + ")", 12, p.FG, true);
        box.addView(addedModelsTitleTv, UiKit.gapTop(ctx, 10));
        addedModelsBox = new LinearLayout(ctx);
        addedModelsBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(addedModelsBox, UiKit.gapTop(ctx, 6));

        // Section 2: Provider catalog
        box.addView(UiKit.divider(ctx, p, false), UiKit.gapTop(ctx, 12));
        fetchedSection = new LinearLayout(ctx);
        fetchedSection.setOrientation(LinearLayout.VERTICAL);
        fetchedSection.addView(UiKit.text(ctx, "服务商模型目录", 12, p.FG, true));
        fetchedStatusTv = UiKit.mono(ctx, "", 10, p.MUTED);
        fetchedSection.addView(fetchedStatusTv, UiKit.gapTop(ctx, 3));
        fetchedListBox = new LinearLayout(ctx);
        fetchedListBox.setOrientation(LinearLayout.VERTICAL);
        fetchedSection.addView(fetchedListBox, UiKit.gapTop(ctx, 6));
        box.addView(fetchedSection, UiKit.gapTop(ctx, 10));

        sv.addView(box);
        renderModelGroupChips();
        renderAddedModels();
        updateFetchedSectionHint();
        renderFetchedModels();
        return sv;
    }

    private ScrollView buildConfigPanel(Context ctx) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 16));

        box.addView(UiKit.text(ctx, "1. 服务商与双地址（OpenAI 兼容）", 13, p.FG, true));
        box.addView(UiKit.text(ctx, "支持多服务商切换；同一服务商可同时填局域网主地址与外网备用地址，离家自动识别切换。",
                10, p.MUTED, false), UiKit.gapTop(ctx, 2));

        cfgProvidersBar = new LinearLayout(ctx);
        cfgProvidersBar.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(UiKit.scrollableRow(ctx, cfgProvidersBar), UiKit.gapTop(ctx, 8));

        LinearLayout presetsRow = new LinearLayout(ctx);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (OpsAgentConfigStore.ProviderPreset pr : OpsAgentConfigStore.presets()) {
            Button b = UiKit.button(ctx, p, pr.label, UiKit.BtnStyle.SECONDARY, true);
            b.setOnClickListener(v -> {
                if (cfgProviderNameEt != null && cfgProviderNameEt.getText().toString().trim().isEmpty()) {
                    cfgProviderNameEt.setText(pr.label);
                }
                if (!pr.baseUrl.isEmpty()) cfgBaseUrlEt.setText(pr.baseUrl);
                syncConfigHints();
                refreshRouteIndicators();
                toast("已填入 " + pr.label + " Base URL");
            });
            presetsRow.addView(b, UiKit.gapEnd(ctx, 5));
        }
        box.addView(UiKit.scrollableRow(ctx, presetsRow), UiKit.gapTop(ctx, 8));

        box.addView(UiKit.text(ctx, "服务商名称", 11, p.MUTED, true), UiKit.gapTop(ctx, 8));
        cfgProviderNameEt = UiKit.input(ctx, p, "如 家中 Mint / OpenAI / DeepSeek", true);
        cfgProviderNameEt.setText(config.providerName);
        box.addView(cfgProviderNameEt, UiKit.gapTop(ctx, 4));

        TextWatcher routeWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                syncConfigHints();
                refreshRouteIndicators();
            }
        };

        box.addView(UiKit.text(ctx, "主地址 / 局域网 Base URL", 11, p.MUTED, true), UiKit.gapTop(ctx, 8));
        cfgBaseUrlEt = UiKit.input(ctx, p, "http://mint:3425/v1 或 https://api.openai.com/v1", true);
        cfgBaseUrlEt.setText(config.baseUrl);
        cfgBaseUrlEt.addTextChangedListener(routeWatcher);
        box.addView(cfgBaseUrlEt, UiKit.gapTop(ctx, 4));

        box.addView(UiKit.text(ctx, "在外 / 外网备用 Base URL（可选，离家自动切换）", 11, p.MUTED, true), UiKit.gapTop(ctx, 8));
        cfgRemoteUrlEt = UiKit.input(ctx, p, "如 https://ai.example.com/v1 或 http://10.144.144.13:3425/v1", true);
        cfgRemoteUrlEt.setText(config.remoteBaseUrl);
        cfgRemoteUrlEt.addTextChangedListener(routeWatcher);
        box.addView(cfgRemoteUrlEt, UiKit.gapTop(ctx, 4));

        cfgRoutePreviewTv = UiKit.mono(ctx, "", 10, p.INFO);
        cfgRoutePreviewTv.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
        cfgRoutePreviewTv.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        box.addView(cfgRoutePreviewTv, UiKit.gapTop(ctx, 6));

        box.addView(UiKit.text(ctx, "API Key（局域网 Ollama 可留空）", 11, p.MUTED, true), UiKit.gapTop(ctx, 8));
        cfgApiKeyEt = UiKit.input(ctx, p, "sk-...", true);
        cfgApiKeyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(cfgApiKeyEt, UiKit.gapTop(ctx, 4));

        cfgKeyHintTv = UiKit.mono(ctx, "", 10, p.MUTED);
        box.addView(cfgKeyHintTv, UiKit.gapTop(ctx, 3));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        cfgDeleteProviderBtn = UiKit.button(ctx, p, "删除服务商", UiKit.BtnStyle.DANGER, true);
        cfgDeleteProviderBtn.setOnClickListener(v -> confirmDeleteActiveProvider());
        btnRow.addView(cfgDeleteProviderBtn, UiKit.gapEnd(ctx, 5));
        Button clearKeyBtn = UiKit.button(ctx, p, "清除 Key", UiKit.BtnStyle.DANGER, true);
        clearKeyBtn.setOnClickListener(v -> {
            configStore.clearApiKey(config.providerId);
            cfgApiKeyEt.setText("");
            syncConfigHints();
            syncStatusIndicator();
            toast("已清除当前服务商加密保存的 API Key");
        });
        btnRow.addView(clearKeyBtn, UiKit.gapEnd(ctx, 5));
        Button auditBtn = UiKit.button(ctx, p, "审计日志", UiKit.BtnStyle.SECONDARY, true);
        auditBtn.setOnClickListener(v -> showAuditDialog());
        btnRow.addView(auditBtn, UiKit.gapEnd(ctx, 5));
        Button saveBtn = UiKit.button(ctx, p, "保存服务商", UiKit.BtnStyle.PRIMARY, true);
        saveBtn.setOnClickListener(v -> saveProviderFromUi(false));
        btnRow.addView(saveBtn);
        box.addView(UiKit.scrollableRow(ctx, btnRow), UiKit.gapTop(ctx, 8));

        // 2. Model Management Shortcut Card
        box.addView(UiKit.divider(ctx, p, false), UiKit.gapTop(ctx, 12));
        box.addView(UiKit.text(ctx, "2. 模型管理", 12, p.FG, true), UiKit.gapTop(ctx, 10));
        LinearLayout modelCard = new LinearLayout(ctx);
        modelCard.setOrientation(LinearLayout.HORIZONTAL);
        modelCard.setGravity(Gravity.CENTER_VERTICAL);
        modelCard.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 10), p.EDGE, UiKit.dp(ctx, 1)));
        modelCard.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 8), UiKit.dp(ctx, 8));
        cfgModelSummaryTv = UiKit.mono(ctx, "", 10, p.FG);
        cfgModelSummaryTv.setSingleLine(true);
        cfgModelSummaryTv.setEllipsize(TextUtils.TruncateAt.END);
        modelCard.addView(cfgModelSummaryTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button openModelsBtn = UiKit.button(ctx, p, "切换 / 管理模型 →", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        openModelsBtn.setOnClickListener(v -> {
            switchPanel(Panel.MODELS);
            if (fetchedModels.isEmpty() && configStore.isProviderConfigured(config)) {
                fetchModelsFromUi();
            }
        });
        modelCard.addView(openModelsBtn, UiKit.gapEnd(ctx, 0));
        box.addView(modelCard, UiKit.gapTop(ctx, 6));

        // 3. Floating Window & Approval Preferences
        box.addView(UiKit.divider(ctx, p, false), UiKit.gapTop(ctx, 12));
        box.addView(UiKit.text(ctx, "3. 浮窗与审批偏好", 12, p.FG, true), UiKit.gapTop(ctx, 10));

        cfgStrictCb = new CheckBox(ctx);
        cfgStrictCb.setText("严格审批模式（L0 只读也逐次手动确认）");
        cfgStrictCb.setTextSize(11);
        cfgStrictCb.setTextColor(p.FG);
        cfgStrictCb.setChecked(config.policyMode == OpsApprovalGate.PolicyMode.STRICT);
        cfgStrictCb.setOnCheckedChangeListener((btn, checked) -> {
            OpsApprovalGate.PolicyMode pm = checked ? OpsApprovalGate.PolicyMode.STRICT : OpsApprovalGate.PolicyMode.STANDARD;
            config = config.withProvider(config.baseUrl, pm, config.attachPageContext);
            configStore.saveConfig(config);
        });
        box.addView(cfgStrictCb, UiKit.gapTop(ctx, 4));

        cfgEdgeSnapCb = new CheckBox(ctx);
        cfgEdgeSnapCb.setText("浮标松手自动磁吸左右边缘");
        cfgEdgeSnapCb.setTextSize(11);
        cfgEdgeSnapCb.setTextColor(p.FG);
        cfgEdgeSnapCb.setChecked(configStore.isEdgeSnapEnabled());
        cfgEdgeSnapCb.setOnCheckedChangeListener((btn, checked) -> configStore.setEdgeSnapEnabled(checked));
        box.addView(cfgEdgeSnapCb, UiKit.gapTop(ctx, 2));

        cfgImeAvoidCb = new CheckBox(ctx);
        cfgImeAvoidCb.setText("软键盘弹出时自动避让浮窗");
        cfgImeAvoidCb.setTextSize(11);
        cfgImeAvoidCb.setTextColor(p.FG);
        cfgImeAvoidCb.setChecked(configStore.isImeAvoidEnabled());
        cfgImeAvoidCb.setOnCheckedChangeListener((btn, checked) -> {
            configStore.setImeAvoidEnabled(checked);
            applyLayoutForConfig();
        });
        box.addView(cfgImeAvoidCb, UiKit.gapTop(ctx, 2));

        Button resetGeoBtn = UiKit.button(ctx, p, "重置浮窗与浮标位置", UiKit.BtnStyle.SECONDARY, true);
        resetGeoBtn.setOnClickListener(v -> {
            configStore.clearWindowAndBubbleGeometry();
            savedWinX = -1; savedWinY = -1; savedWinW = -1; savedWinH = -1;
            winX = -1; winY = -1; winW = -1; winH = -1;
            bubbleX = -1; bubbleY = -1;
            sizeMode = 1;
            applyLayoutForConfig();
            toast("已重置小 A 浮窗与浮标位置");
        });
        box.addView(resetGeoBtn, UiKit.gapTop(ctx, 8));

        // 4. MCP Tool Servers (Streamable HTTP)
        box.addView(UiKit.divider(ctx, p, false), UiKit.gapTop(ctx, 12));
        LinearLayout mcpHeadRow = new LinearLayout(ctx);
        mcpHeadRow.setOrientation(LinearLayout.HORIZONTAL);
        mcpHeadRow.setGravity(Gravity.CENTER_VERTICAL);
        mcpHeadRow.addView(UiKit.text(ctx, "4. MCP 工具（Streamable HTTP）", 12, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button addMcpBtn = UiKit.button(ctx, p, "+ 添加 MCP", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        addMcpBtn.setOnClickListener(v -> showMcpServerDialog(null));
        mcpHeadRow.addView(addMcpBtn);
        box.addView(mcpHeadRow, UiKit.gapTop(ctx, 10));
        box.addView(UiKit.text(ctx,
                "接入外部 Streamable HTTP MCP 服务（如 OpenWebUI 笔记 / Magpie Hub）。L0 自动，L1/L2 沿用审批门控。",
                10, p.MUTED, false), UiKit.gapTop(ctx, 2));
        cfgMcpListBox = new LinearLayout(ctx);
        cfgMcpListBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(cfgMcpListBox, UiKit.gapTop(ctx, 6));

        sv.addView(box);
        renderProviderBars();
        syncConfigHints();
        syncConfigModelSummary();
        refreshRouteIndicators();
        renderMcpServers();
        return sv;
    }

    private String resolveMcpEffectiveUrl(String lanUrl, String remoteUrl) {
        return currentResolvedEndpoint(lanUrl, remoteUrl).url;
    }

    private void renderMcpServers() {
        if (cfgMcpListBox == null) return;
        Context ctx = getContext();
        cfgMcpListBox.removeAllViews();
        McpServerStore store = engine != null ? engine.mcpServerStore() : null;
        if (store == null) {
            cfgMcpListBox.addView(UiKit.text(ctx, "MCP 存储尚未初始化", 10, p.MUTED, false));
            return;
        }
        List<McpServerStore.McpServerProfile> list = store.list();
        if (list.isEmpty()) {
            cfgMcpListBox.addView(UiKit.text(ctx,
                    "尚未配置 MCP 服务器。点右上角「+ 添加 MCP」可一键套用 OpenWebUI :18766 或 Magpie Hub :3425 预设。",
                    10, p.MUTED, false));
            return;
        }
        for (McpServerStore.McpServerProfile s : list) {
            int activeCnt = McpServerStore.selectActiveTools(s).size();
            int cachedCnt = s.cachedTools.size();
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 10),
                    s.enabled ? UiKit.withAlpha(p.ACCENT, 110) : p.EDGE, UiKit.dp(ctx, 1)));
            card.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView nameTv = UiKit.text(ctx, s.name, 12, p.FG, true);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(nameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            int badgeCol = s.enabled ? p.SUCCESS : p.MUTED;
            topRow.addView(UiKit.badge(ctx, s.enabled ? "已启用" : "已停用",
                    badgeCol, UiKit.withAlpha(badgeCol, 28)));
            card.addView(topRow);

            String urlInfo = s.url + (s.remoteUrl.isEmpty() ? "" : (" · 在外: " + s.remoteUrl));
            TextView urlTv = UiKit.mono(ctx, urlInfo, 10, p.MUTED);
            urlTv.setSingleLine(true);
            urlTv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(urlTv, UiKit.gapTop(ctx, 3));

            boolean hasTok = configStore.hasMcpToken(s.id);
            String meta = s.preset.label + " · 生效 " + activeCnt + "/" + cachedCnt + " 个工具"
                    + (hasTok ? " · 已加密 Token" : " · 无 Token");
            card.addView(UiKit.mono(ctx, meta, 10, p.INFO), UiKit.gapTop(ctx, 2));

            LinearLayout actRow = new LinearLayout(ctx);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            actRow.setGravity(Gravity.END);
            Button toggleBtn = UiKit.button(ctx, p, s.enabled ? "停用" : "启用", UiKit.BtnStyle.SECONDARY, true);
            toggleBtn.setOnClickListener(v -> {
                store.setEnabled(s.id, !s.enabled);
                renderMcpServers();
            });
            actRow.addView(toggleBtn, UiKit.gapEnd(ctx, 5));
            Button editBtn = UiKit.button(ctx, p, "编辑 / 测试", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            editBtn.setOnClickListener(v -> showMcpServerDialog(s));
            actRow.addView(editBtn, UiKit.gapEnd(ctx, 5));
            Button delBtn = UiKit.button(ctx, p, "删除", UiKit.BtnStyle.DANGER, true);
            delBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                    .setTitle("删除 MCP 服务器")
                    .setMessage("确认删除「" + s.name + "」及其加密保存的 Bearer Token？")
                    .setPositiveButton("删除", (d, w) -> {
                        store.remove(s.id);
                        configStore.clearMcpToken(s.id);
                        renderMcpServers();
                        toast("已删除 MCP：" + s.name);
                    })
                    .setNegativeButton("取消", null)
                    .show());
            actRow.addView(delBtn);
            card.addView(actRow, UiKit.gapTop(ctx, 6));

            cfgMcpListBox.addView(card, UiKit.gapBottom(ctx, 6));
        }
    }

    private void showMcpServerDialog(McpServerStore.McpServerProfile existing) {
        McpServerStore store = engine != null ? engine.mcpServerStore() : null;
        McpClient client = engine != null ? engine.mcpClient() : null;
        if (store == null || client == null) {
            toast("MCP 引擎未就绪");
            return;
        }
        Context ctx = getContext();
        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 10));

        final String[] editId = { existing != null ? existing.id : "" };
        final McpServerStore.ToolPreset[] selPreset = { existing != null ? existing.preset : McpServerStore.ToolPreset.CORE_NOTES };
        final List<McpServerStore.McpToolDef> workingTools = new ArrayList<>(existing != null ? existing.cachedTools : Collections.emptyList());
        final java.util.LinkedHashSet<String> customSelected = new java.util.LinkedHashSet<>(existing != null ? existing.customEnabledTools : Collections.emptyList());

        EditText etName = UiKit.input(ctx, p, "服务器名称（如 OpenWebUI MCP）", true);
        EditText etUrl = UiKit.input(ctx, p, "局域网 URL，如 http://192.168.31.60:18766/mcp", true);
        EditText etRemote = UiKit.input(ctx, p, "在外 EasyTier URL（可选），如 http://10.144.144.13:18766/mcp", true);
        EditText etToken = UiKit.input(ctx, p, existing != null && configStore.hasMcpToken(existing.id)
                ? "已硬件加密保存（留空保持不变）" : "Bearer Token（可选，硬件加密保存）", true);
        etToken.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        if (existing != null) {
            etName.setText(existing.name);
            etUrl.setText(existing.url);
            etRemote.setText(existing.remoteUrl);
        }

        // One-click presets
        body.addView(UiKit.text(ctx, "快速预设", 10, p.MUTED, true));
        LinearLayout presetRow = new LinearLayout(ctx);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        final Runnable[] refreshModeUi = new Runnable[1];
        for (McpServerStore.McpServerProfile pr : McpServerStore.presets()) {
            Button pb = UiKit.button(ctx, p, pr.id.equals("openwebui") ? "OpenWebUI :18766"
                    : (pr.id.equals("magpie") ? "Magpie Hub :3425" : "自定义"), UiKit.BtnStyle.SECONDARY, true);
            pb.setOnClickListener(v -> {
                if (existing == null) editId[0] = pr.id.equals("custom") ? "" : pr.id;
                etName.setText(pr.name);
                etUrl.setText(pr.url);
                etRemote.setText(pr.remoteUrl);
                selPreset[0] = pr.preset;
                if (refreshModeUi[0] != null) refreshModeUi[0].run();
            });
            presetRow.addView(pb, UiKit.gapEnd(ctx, 5));
        }
        body.addView(UiKit.scrollableRow(ctx, presetRow), UiKit.gapTop(ctx, 4));

        body.addView(UiKit.text(ctx, "名称", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        body.addView(etName, UiKit.gapTop(ctx, 3));
        body.addView(UiKit.text(ctx, "局域网 Streamable HTTP URL", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        body.addView(etUrl, UiKit.gapTop(ctx, 3));
        body.addView(UiKit.text(ctx, "在外 EasyTier URL（可选，离家自动切换）", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        body.addView(etRemote, UiKit.gapTop(ctx, 3));
        body.addView(UiKit.text(ctx, "Bearer Token（硬件加密，不落明文）", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        body.addView(etToken, UiKit.gapTop(ctx, 3));

        // Tool preset selector
        body.addView(UiKit.text(ctx, "工具暴露策略（防上下文膨胀）", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        LinearLayout modeRow = new LinearLayout(ctx);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] modeChips = new TextView[McpServerStore.ToolPreset.values().length];
        LinearLayout customToolsBox = new LinearLayout(ctx);
        customToolsBox.setOrientation(LinearLayout.VERTICAL);

        Runnable rebuildCustomList = () -> {
            customToolsBox.removeAllViews();
            if (selPreset[0] != McpServerStore.ToolPreset.CUSTOM) {
                customToolsBox.setVisibility(View.GONE);
                return;
            }
            customToolsBox.setVisibility(View.VISIBLE);
            if (workingTools.isEmpty()) {
                customToolsBox.addView(UiKit.text(ctx, "请先点击下方「测试连接并拉取工具列表」后勾选工具。", 10, p.MUTED, false));
                return;
            }
            for (McpServerStore.McpToolDef td : workingTools) {
                CheckBox cb = new CheckBox(ctx);
                OpsApprovalGate.RiskLevel rl = McpServerStore.classifyToolRisk(td.name);
                String tag = rl == OpsApprovalGate.RiskLevel.L2_HIGH ? "[L2] "
                        : (rl == OpsApprovalGate.RiskLevel.L1_CHANGE ? "[L1] " : "[L0] ");
                cb.setText(tag + td.name);
                cb.setTextSize(10.5f);
                cb.setTextColor(p.FG);
                cb.setChecked(customSelected.contains(td.name));
                cb.setOnCheckedChangeListener((b, chk) -> {
                    if (chk) customSelected.add(td.name);
                    else customSelected.remove(td.name);
                });
                customToolsBox.addView(cb);
            }
        };

        refreshModeUi[0] = () -> {
            McpServerStore.ToolPreset[] vals = McpServerStore.ToolPreset.values();
            for (int i = 0; i < vals.length; i++) {
                boolean sel = vals[i] == selPreset[0];
                modeChips[i].setTextColor(sel ? p.ACCENT : p.MUTED);
                modeChips[i].setBackground(UiKit.roundBg(
                        sel ? UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24) : p.CARD,
                        UiKit.dp(ctx, 10), sel ? p.ACCENT : p.EDGE, UiKit.dp(ctx, 1)));
            }
            rebuildCustomList.run();
        };

        McpServerStore.ToolPreset[] allPresets = McpServerStore.ToolPreset.values();
        for (int i = 0; i < allPresets.length; i++) {
            final McpServerStore.ToolPreset tp = allPresets[i];
            TextView chip = UiKit.text(ctx, tp.label, 10, p.MUTED, true);
            chip.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 5), UiKit.dp(ctx, 9), UiKit.dp(ctx, 5));
            chip.setOnClickListener(v -> {
                selPreset[0] = tp;
                refreshModeUi[0].run();
            });
            modeChips[i] = chip;
            modeRow.addView(chip, UiKit.gapEnd(ctx, 5));
        }
        body.addView(UiKit.scrollableRow(ctx, modeRow), UiKit.gapTop(ctx, 4));

        // Test connection & fetch tools button
        TextView testStatusTv = UiKit.mono(ctx,
                workingTools.isEmpty() ? "尚未拉取工具列表" : ("已缓存 " + workingTools.size() + " 个工具"),
                10, workingTools.isEmpty() ? p.MUTED : p.SUCCESS);
        Button testBtn = UiKit.button(ctx, p, "↻ 测试连接并拉取工具列表", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        testBtn.setOnClickListener(v -> {
            String u = etUrl.getText().toString().trim();
            String ru = etRemote.getText().toString().trim();
            String eff = resolveMcpEffectiveUrl(u, ru);
            if (eff.isEmpty()) {
                toast("请先填写 MCP URL");
                return;
            }
            String typedTok = etToken.getText().toString().trim();
            String tok = !typedTok.isEmpty() ? typedTok
                    : (existing != null ? configStore.getMcpToken(existing.id) : "");
            testBtn.setEnabled(false);
            testStatusTv.setText("正在连接 " + eff + " …");
            testStatusTv.setTextColor(p.INFO);
            bg.execute(() -> {
                try {
                    McpClient.InitResult init = client.initialize(eff, tok, 30);
                    List<McpServerStore.McpToolDef> fetched = client.listTools(eff, tok, 30);
                    ui.post(() -> {
                        testBtn.setEnabled(true);
                        workingTools.clear();
                        workingTools.addAll(fetched);
                        if (customSelected.isEmpty()) {
                            for (McpServerStore.McpToolDef td : fetched) {
                                if (McpServerStore.isCoreNotesTool(td.name)) customSelected.add(td.name);
                            }
                        }
                        String srvInfo = init.serverName.isEmpty() ? "MCP" : (init.serverName + " " + init.serverVersion).trim();
                        testStatusTv.setText("✓ 连接成功（" + srvInfo + "）· 拉取到 " + fetched.size() + " 个工具");
                        testStatusTv.setTextColor(p.SUCCESS);
                        rebuildCustomList.run();
                    });
                } catch (Exception ex) {
                    String err = OpsPageContext.redactSecrets(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                    ui.post(() -> {
                        testBtn.setEnabled(true);
                        testStatusTv.setText("✕ 连接失败：" + err);
                        testStatusTv.setTextColor(p.ERROR);
                    });
                }
            });
        });
        body.addView(testBtn, UiKit.gapTop(ctx, 8));
        body.addView(testStatusTv, UiKit.gapTop(ctx, 4));
        body.addView(customToolsBox, UiKit.gapTop(ctx, 6));

        refreshModeUi[0].run();
        sv.addView(body);

        AlertDialog dlg = new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle(existing == null ? "添加 MCP 服务器" : "编辑 MCP 服务器")
                .setView(sv)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(di -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String nm = etName.getText().toString().trim();
            String u = etUrl.getText().toString().trim();
            String ru = etRemote.getText().toString().trim();
            if (u.isEmpty() || !(u.startsWith("http://") || u.startsWith("https://"))) {
                toast("请输入有效的 http:// 或 https:// MCP 地址");
                return;
            }
            if (!ru.isEmpty() && !(ru.startsWith("http://") || ru.startsWith("https://"))) {
                toast("在外备用地址必须以 http:// 或 https:// 开头");
                return;
            }
            String id = !editId[0].isEmpty() ? editId[0]
                    : (existing != null ? existing.id : McpServerStore.sanitizeSlug(nm));
            boolean en = existing == null || existing.enabled;
            int timeout = existing != null ? existing.timeoutSec : McpServerStore.DEFAULT_TIMEOUT_SEC;
            McpServerStore.McpServerProfile saved = store.upsert(new McpServerStore.McpServerProfile(
                    id, nm.isEmpty() ? "MCP Server" : nm, u, ru, en, selPreset[0],
                    new ArrayList<>(customSelected), new ArrayList<>(workingTools), timeout));
            String tok = etToken.getText().toString().trim();
            if (!tok.isEmpty()) {
                if (!configStore.setMcpToken(saved.id, tok)) {
                    toast("Token 加密保存失败：" + configStore.lastError());
                    return;
                }
            }
            dlg.dismiss();
            renderMcpServers();
            toast("已保存 MCP：" + saved.name);
        }));
        dlg.show();
    }

    private OpsAgentConfigStore.ResolvedEndpoint currentResolvedEndpoint(String baseUrl, String remoteUrl) {
        boolean isAway = false;
        boolean gwActive = false;
        String lanIp = "192.168.31.60";
        int httpPort = -1;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
            HomeGatewayStore.Config gwCfg = hgm.config();
            gwActive = hgm.isRunning() && gwCfg.autoProxyXiaoA;
            lanIp = gwCfg.gatewayLanIp;
            httpPort = hgm.activeHttpProxyPort();
        } catch (Throwable ignored) { }
        return OpsAgentConfigStore.resolveEndpoint(baseUrl, remoteUrl, isAway, gwActive, lanIp, httpPort);
    }

    private void refreshRouteIndicators() {
        if (cfgRoutePreviewTv != null) {
            String base = cfgBaseUrlEt != null ? cfgBaseUrlEt.getText().toString().trim() : config.baseUrl;
            String remote = cfgRemoteUrlEt != null ? cfgRemoteUrlEt.getText().toString().trim() : config.remoteBaseUrl;
            OpsAgentConfigStore.ResolvedEndpoint res = currentResolvedEndpoint(base, remote);
            int col = res.unreachableWarning ? p.WARN : (res.usingRemote || res.viaHomeGateway ? p.SUCCESS : p.INFO);
            String prefix = res.unreachableWarning ? "⚠ " : "✓ ";
            cfgRoutePreviewTv.setText(prefix + res.modeTag + "\n" + res.detail);
            cfgRoutePreviewTv.setTextColor(col);
            cfgRoutePreviewTv.setBackground(UiKit.roundBg(
                    UiKit.withAlpha(col, p.dark ? 24 : 16),
                    UiKit.dp(getContext(), 8),
                    UiKit.withAlpha(col, 90),
                    UiKit.dp(getContext(), 1)));
        }
        if (modelsRouteBannerTv != null) {
            OpsAgentConfigStore.ResolvedEndpoint res = currentResolvedEndpoint(config.baseUrl, config.remoteBaseUrl);
            int col = res.unreachableWarning ? p.WARN : (res.usingRemote || res.viaHomeGateway ? p.SUCCESS : p.INFO);
            String prefix = res.unreachableWarning ? "⚠ " : "● ";
            modelsRouteBannerTv.setText(prefix + config.providerName + " · " + res.modeTag + "\n" + res.detail);
            modelsRouteBannerTv.setTextColor(col);
            modelsRouteBannerTv.setBackground(UiKit.roundBg(
                    UiKit.withAlpha(col, p.dark ? 24 : 16),
                    UiKit.dp(getContext(), 8),
                    UiKit.withAlpha(col, 90),
                    UiKit.dp(getContext(), 1)));
        }
    }

    private void renderProviderBars() {
        List<OpsAgentConfigStore.ProviderProfile> list = configStore.loadProviders();
        if (cfgDeleteProviderBtn != null) {
            cfgDeleteProviderBtn.setVisibility(list.size() > 1 ? View.VISIBLE : View.GONE);
        }
        fillProviderBar(cfgProvidersBar, list, true);
        fillProviderBar(modelsProvidersBar, list, false);
    }

    private void fillProviderBar(LinearLayout bar, List<OpsAgentConfigStore.ProviderProfile> list, boolean showAddBtn) {
        if (bar == null) return;
        Context ctx = getContext();
        bar.removeAllViews();
        for (OpsAgentConfigStore.ProviderProfile pr : list) {
            boolean active = pr.id.equals(config.providerId);
            TextView pill = UiKit.text(ctx, (active ? "● " : "○ ") + pr.name, 10, active ? p.ACCENT : p.MUTED, active);
            pill.setBackground(UiKit.roundBg(
                    active ? UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24) : p.CARD,
                    UiKit.dp(ctx, 10),
                    active ? p.ACCENT : p.EDGE,
                    UiKit.dp(ctx, 1)));
            pill.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 5), UiKit.dp(ctx, 9), UiKit.dp(ctx, 5));
            pill.setOnClickListener(v -> {
                if (!active) switchActiveProvider(pr.id);
            });
            bar.addView(pill, UiKit.gapEnd(ctx, 5));
        }
        if (showAddBtn) {
            TextView add = UiKit.text(ctx, "+ 新增", 10, p.SUCCESS, true);
            add.setBackground(UiKit.roundBg(
                    UiKit.withAlpha(p.SUCCESS, p.dark ? 30 : 18),
                    UiKit.dp(ctx, 10),
                    UiKit.withAlpha(p.SUCCESS, 120),
                    UiKit.dp(ctx, 1)));
            add.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 5), UiKit.dp(ctx, 9), UiKit.dp(ctx, 5));
            add.setOnClickListener(v -> promptAddProviderDialog());
            bar.addView(add);
        }
    }

    private void switchActiveProvider(String providerId) {
        configStore.setActiveProvider(providerId);
        config = configStore.loadConfig();
        fetchedModels = Collections.emptyList();
        modelBadgeTv.setText(formatModelBadge());
        syncConfigInputsFromState();
        renderModelGroupChips();
        renderAddedModels();
        renderFetchedModels();
        updateFetchedSectionHint();
        syncStatusIndicator();
        toast("已切换服务商：" + config.providerName);
    }

    private void promptAddProviderDialog() {
        Context ctx = getContext();
        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 10));

        EditText etName = UiKit.input(ctx, p, "服务商名称（如 OpenAI / 外网中转）", true);
        EditText etUrl = UiKit.input(ctx, p, "主地址 / 局域网 Base URL", true);
        EditText etRemote = UiKit.input(ctx, p, "在外备用 Base URL（可选）", true);

        LinearLayout presetsRow = new LinearLayout(ctx);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (OpsAgentConfigStore.ProviderPreset pr : OpsAgentConfigStore.presets()) {
            Button b = UiKit.button(ctx, p, pr.label, UiKit.BtnStyle.SECONDARY, true);
            b.setOnClickListener(v -> {
                if (etName.getText().toString().trim().isEmpty()) etName.setText(pr.label);
                if (!pr.baseUrl.isEmpty()) etUrl.setText(pr.baseUrl);
            });
            presetsRow.addView(b, UiKit.gapEnd(ctx, 5));
        }
        body.addView(UiKit.scrollableRow(ctx, presetsRow), UiKit.gapBottom(ctx, 8));
        body.addView(UiKit.text(ctx, "名称", 10, p.MUTED, true));
        body.addView(etName, UiKit.gapTop(ctx, 3));
        body.addView(UiKit.text(ctx, "主地址 / 局域网 Base URL", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        body.addView(etUrl, UiKit.gapTop(ctx, 3));
        body.addView(UiKit.text(ctx, "在外 / 外网备用 Base URL（可选）", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        body.addView(etRemote, UiKit.gapTop(ctx, 3));
        sv.addView(body);

        AlertDialog dlg = new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("新增服务商")
                .setView(sv)
                .setPositiveButton("添加并切换", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(di -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String base = etUrl.getText().toString().trim();
            String remote = etRemote.getText().toString().trim();
            try {
                OpsAgentConfigStore.normalizeModelsUrl(base);
                if (!remote.isEmpty()) OpsAgentConfigStore.normalizeModelsUrl(remote);
            } catch (IllegalArgumentException ex) {
                toast(ex.getMessage());
                return;
            }
            OpsAgentConfigStore.ProviderProfile np = configStore.addNewProvider(
                    etName.getText().toString().trim(), base, remote);
            dlg.dismiss();
            switchActiveProvider(np.id);
        }));
        dlg.show();
    }

    private void confirmDeleteActiveProvider() {
        List<OpsAgentConfigStore.ProviderProfile> list = configStore.loadProviders();
        if (list.size() <= 1) {
            toast("至少保留一个服务商");
            return;
        }
        String delId = config.providerId;
        String delName = config.providerName;
        new AlertDialog.Builder(getContext(), p.dialogTheme)
                .setTitle("删除服务商")
                .setMessage("确认删除「" + delName + "」及其加密保存的 API Key？")
                .setPositiveButton("删除", (d, w) -> {
                    if (configStore.deleteProvider(delId)) {
                        config = configStore.loadConfig();
                        fetchedModels = Collections.emptyList();
                        modelBadgeTv.setText(formatModelBadge());
                        syncConfigInputsFromState();
                        renderModelGroupChips();
                        renderAddedModels();
                        renderFetchedModels();
                        updateFetchedSectionHint();
                        syncStatusIndicator();
                        toast("已删除服务商：" + delName);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void syncConfigModelSummary() {
        if (cfgModelSummaryTv == null) return;
        OpsWindowLayout.ModelDisplay md = OpsWindowLayout.parseModelDisplay(config.model);
        String cur = md.shortName.isEmpty() ? "未选模型" : md.shortName;
        cfgModelSummaryTv.setText("当前：" + cur + " · 已启用 " + config.enabledModels.size() + " 个");
    }

    private void updateFetchedSectionHint() {
        if (fetchedStatusTv == null || fetchingModels) return;
        if (!fetchedModels.isEmpty()) {
            fetchedStatusTv.setText("已拉取 " + fetchedModels.size() + " 个模型（点卡片直接启用并切换）");
            fetchedStatusTv.setTextColor(p.SUCCESS);
        } else if (!configStore.isProviderConfigured(config)) {
            fetchedStatusTv.setText("请先在「服务商设置」保存 Base URL 与 API Key");
            fetchedStatusTv.setTextColor(p.WARN);
        } else {
            fetchedStatusTv.setText("点击「↻ 拉取列表」获取当前服务商可用模型");
            fetchedStatusTv.setTextColor(p.MUTED);
        }
    }

    private void renderEmptyState() {
        chatList.removeAllViews();
        emptyStateBox = new LinearLayout(getContext());
        emptyStateBox.setOrientation(LinearLayout.VERTICAL);
        emptyStateBox.setPadding(UiKit.dp(getContext(), 4), UiKit.dp(getContext(), 6),
                UiKit.dp(getContext(), 4), UiKit.dp(getContext(), 6));

        LinearLayout hero = new LinearLayout(getContext());
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(getContext(), 10), p.EDGE, UiKit.dp(getContext(), 1)));
        hero.setPadding(UiKit.dp(getContext(), 12), UiKit.dp(getContext(), 10),
                UiKit.dp(getContext(), 12), UiKit.dp(getContext(), 10));
        hero.addView(UiKit.text(getContext(), "✦ 小 A · 页面感知集群运维助手", 13, p.FG, true));
        hero.addView(UiKit.text(getContext(),
                "已直连本机 UML 与全部纳管 Linux 节点。L0 只读自动执行，L1 变更卡片审批，L2 高危逐次确认。",
                11, p.MUTED, false), UiKit.gapTop(getContext(), 3));
        emptyStateBox.addView(hero);

        // Quick Skills
        emptyStateBox.addView(UiKit.text(getContext(), "常用运维剧本", 11, p.ACCENT, true), UiKit.gapTop(getContext(), 10));
        LinearLayout skRow = new LinearLayout(getContext());
        skRow.setOrientation(LinearLayout.HORIZONTAL);
        List<OpsSkillCatalog.Skill> built = OpsSkillCatalog.builtIns();
        for (int i = 0; i < Math.min(3, built.size()); i++) {
            final OpsSkillCatalog.Skill sk = built.get(i);
            Button b = UiKit.button(getContext(), p, sk.title, UiKit.BtnStyle.ACCENT_OUTLINE, true);
            b.setTextSize(10.5f);
            b.setOnClickListener(v -> {
                inputEt.setText(sk.prompt);
                onSendOrStop(sk.systemAddon);
            });
            skRow.addView(b, UiKit.gapEnd(getContext(), 6));
        }
        emptyStateBox.addView(UiKit.scrollableRow(getContext(), skRow), UiKit.gapTop(getContext(), 6));

        // Contextual Prompts
        if (currentCtx != null && !currentCtx.quickPrompts.isEmpty()) {
            emptyStateBox.addView(UiKit.text(getContext(), "基于当前页面的快捷提问", 11, p.MUTED, true),
                    UiKit.gapTop(getContext(), 10));
            for (String qp : currentCtx.quickPrompts) {
                TextView chip = UiKit.text(getContext(), "→ " + qp, 11, p.FG, false);
                chip.setBackground(UiKit.roundBg(p.BG, UiKit.dp(getContext(), 8), p.EDGE, UiKit.dp(getContext(), 1)));
                chip.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8),
                        UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8));
                chip.setOnClickListener(v -> {
                    inputEt.setText(qp);
                    onSendOrStop(null);
                });
                emptyStateBox.addView(chip, UiKit.gapTop(getContext(), 6));
            }
        }
        chatList.addView(emptyStateBox);
    }

    private void removeEmptyState() {
        if (emptyStateBox != null) {
            chatList.removeView(emptyStateBox);
            emptyStateBox = null;
        }
    }

    private String formatModelBadge() {
        OpsWindowLayout.ModelDisplay md = OpsWindowLayout.parseModelDisplay(config.model);
        return md.shortName.isEmpty() ? "◈ 未选模型 ▾" : ("◈ " + md.shortName + " ▾");
    }

    private void syncConfigHints() {
        if (cfgKeyHintTv == null) return;
        String typedUrl = cfgBaseUrlEt != null ? cfgBaseUrlEt.getText().toString().trim() : config.baseUrl;
        boolean local = new OpsAgentConfigStore.Config(typedUrl, "", config.policyMode,
                config.attachPageContext, config.maxSteps, config.temperature).isLocalEndpoint();
        if (configStore.hasApiKey(config.providerId)) {
            cfgKeyHintTv.setText("✓ 已加密保存 API Key（输入框留空则保持不变）");
            cfgKeyHintTv.setTextColor(p.SUCCESS);
        } else if (local) {
            cfgKeyHintTv.setText("局域网地址：API Key 可留空");
            cfgKeyHintTv.setTextColor(p.INFO);
        } else {
            cfgKeyHintTv.setText("尚未配置 API Key");
            cfgKeyHintTv.setTextColor(p.WARN);
        }
    }

    private boolean saveProviderFromUi(boolean silent) {
        String name = cfgProviderNameEt != null ? cfgProviderNameEt.getText().toString().trim() : config.providerName;
        String baseUrl = cfgBaseUrlEt.getText().toString().trim();
        String remoteUrl = cfgRemoteUrlEt != null ? cfgRemoteUrlEt.getText().toString().trim() : config.remoteBaseUrl;
        try {
            OpsAgentConfigStore.normalizeModelsUrl(baseUrl);
            if (!remoteUrl.isEmpty()) OpsAgentConfigStore.normalizeModelsUrl(remoteUrl);
        } catch (IllegalArgumentException ex) {
            toast(ex.getMessage());
            return false;
        }
        OpsApprovalGate.PolicyMode pm = cfgStrictCb.isChecked()
                ? OpsApprovalGate.PolicyMode.STRICT
                : OpsApprovalGate.PolicyMode.STANDARD;
        config = config.withProviderDetails(name, baseUrl, remoteUrl, pm, config.attachPageContext);
        configStore.saveConfig(config);
        int len = cfgApiKeyEt.getText().length();
        if (len > 0) {
            char[] k = new char[len];
            cfgApiKeyEt.getText().getChars(0, len, k, 0);
            cfgApiKeyEt.getText().clear();
            boolean ok = configStore.saveApiKey(config.providerId, k);
            java.util.Arrays.fill(k, '\0');
            if (!ok) {
                toast("API Key 加密保存失败: " + configStore.lastError());
                return false;
            }
        }
        modelBadgeTv.setText(formatModelBadge());
        renderProviderBars();
        syncConfigHints();
        syncStatusIndicator();
        refreshRouteIndicators();
        if (!silent) {
            toast(config.model.isEmpty()
                    ? "已保存服务商！接下来请点「获取模型列表」按需添加模型"
                    : "已保存服务商配置");
        }
        return true;
    }

    private void fetchModelsFromUi() {
        if (fetchingModels) return;
        String rawBaseUrl = (activePanel == Panel.CONFIG && cfgBaseUrlEt != null)
                ? cfgBaseUrlEt.getText().toString().trim()
                : config.baseUrl;
        String rawRemoteUrl = (activePanel == Panel.CONFIG && cfgRemoteUrlEt != null)
                ? cfgRemoteUrlEt.getText().toString().trim()
                : config.remoteBaseUrl;
        String effectiveBase = currentResolvedEndpoint(rawBaseUrl, rawRemoteUrl).url;
        String endpoint;
        try {
            endpoint = OpsAgentConfigStore.normalizeModelsUrl(effectiveBase);
        } catch (IllegalArgumentException ex) {
            toast(ex.getMessage());
            return;
        }
        String typedKey = (cfgApiKeyEt != null) ? cfgApiKeyEt.getText().toString().trim() : "";
        if (activePanel == Panel.CONFIG) saveProviderFromUi(true);
        String keyToUse = typedKey.isEmpty() ? configStore.loadApiKey(config.providerId) : typedKey;

        fetchingModels = true;
        if (fetchModelsBtn != null) {
            fetchModelsBtn.setEnabled(false);
            fetchModelsBtn.setText("拉取中…");
        }
        if (fetchedStatusTv != null) {
            fetchedStatusTv.setText("正在请求 " + endpoint + " …");
            fetchedStatusTv.setTextColor(p.INFO);
        }
        if (fetchedListBox != null) fetchedListBox.removeAllViews();

        bg.execute(() -> {
            try {
                List<String> list = modelsClient.fetchModels(effectiveBase, keyToUse);
                ui.post(() -> {
                    fetchingModels = false;
                    if (fetchModelsBtn != null) {
                        fetchModelsBtn.setEnabled(true);
                        fetchModelsBtn.setText("↻ 拉取列表");
                    }
                    fetchedModels = list;
                    if (fetchedStatusTv != null) {
                        if (list.isEmpty()) {
                            fetchedStatusTv.setText("接口返回成功，但模型列表为空，可点「+ 手动」。");
                            fetchedStatusTv.setTextColor(p.WARN);
                        } else {
                            fetchedStatusTv.setText("已拉取 " + list.size() + " 个模型（点卡片直接启用并切换）");
                            fetchedStatusTv.setTextColor(p.SUCCESS);
                        }
                    }
                    renderModelGroupChips();
                    renderAddedModels();
                    renderFetchedModels();
                });
            } catch (Exception ex) {
                String msg = OpsPageContext.redactSecrets(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                ui.post(() -> {
                    fetchingModels = false;
                    if (fetchModelsBtn != null) {
                        fetchModelsBtn.setEnabled(true);
                        fetchModelsBtn.setText("↻ 拉取列表");
                    }
                    if (fetchedStatusTv != null) {
                        fetchedStatusTv.setText("拉取失败：" + msg);
                        fetchedStatusTv.setTextColor(p.ERROR);
                    }
                    if (fetchedListBox != null) fetchedListBox.removeAllViews();
                });
            }
        });
    }

    private void promptManualAddModel() {
        EditText et = UiKit.input(getContext(), p, "输入模型 ID（如 deepseek-chat / qwen2.5:7b）", true);
        new AlertDialog.Builder(getContext(), p.dialogTheme)
                .setTitle("手动添加模型")
                .setView(et)
                .setPositiveButton("添加并启用", (d, w) -> {
                    String m = et.getText().toString().trim();
                    if (!m.isEmpty()) addEnabledModel(m, true, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void addEnabledModel(String modelId, boolean makeActive, boolean backToChat) {
        if (modelId == null || modelId.trim().isEmpty()) return;
        String id = modelId.trim();
        List<String> next = new ArrayList<>(config.enabledModels);
        if (!next.contains(id)) next.add(id);
        String nextActive = (makeActive || config.model.isEmpty()) ? id : config.model;
        config = config.withModels(next, nextActive);
        configStore.saveConfig(config);
        modelBadgeTv.setText(formatModelBadge());
        syncConfigModelSummary();
        syncStatusIndicator();
        renderModelGroupChips();
        renderAddedModels();
        renderFetchedModels();
        toast(nextActive.equals(id) ? ("已切换至：" + OpsWindowLayout.parseModelDisplay(id).shortName) : ("已添加模型：" + id));
        if (backToChat && activePanel == Panel.MODELS) switchPanel(Panel.CHAT);
    }

    private void removeEnabledModel(String modelId) {
        List<String> next = new ArrayList<>(config.enabledModels);
        next.remove(modelId);
        String nextActive = config.model.equals(modelId)
                ? (next.isEmpty() ? "" : next.get(0)) : config.model;
        config = config.withModels(next, nextActive);
        configStore.saveConfig(config);
        modelBadgeTv.setText(formatModelBadge());
        syncConfigModelSummary();
        syncStatusIndicator();
        renderModelGroupChips();
        renderAddedModels();
        renderFetchedModels();
    }

    private void renderModelGroupChips() {
        if (modelGroupBar == null) return;
        modelGroupBar.removeAllViews();
        List<String> groups = OpsWindowLayout.extractModelGroups(config.enabledModels, fetchedModels);
        if (!groups.contains(selectedModelGroup)) selectedModelGroup = "全部";
        for (String g : groups) {
            boolean sel = g.equals(selectedModelGroup);
            TextView chip = UiKit.text(getContext(), g, 10, sel ? p.ACCENT : p.MUTED, sel);
            chip.setBackground(UiKit.roundBg(
                    sel ? UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24) : p.CARD,
                    UiKit.dp(getContext(), 10),
                    sel ? p.ACCENT : p.EDGE,
                    UiKit.dp(getContext(), 1)));
            chip.setPadding(UiKit.dp(getContext(), 9), UiKit.dp(getContext(), 4),
                    UiKit.dp(getContext(), 9), UiKit.dp(getContext(), 4));
            chip.setOnClickListener(v -> {
                selectedModelGroup = g;
                renderModelGroupChips();
                renderAddedModels();
                renderFetchedModels();
            });
            modelGroupBar.addView(chip, UiKit.gapEnd(getContext(), 5));
        }
    }

    private void renderAddedModels() {
        if (addedModelsBox == null) return;
        addedModelsBox.removeAllViews();
        if (addedModelsTitleTv != null) addedModelsTitleTv.setText("已启用模型 (" + config.enabledModels.size() + ")");
        if (config.enabledModels.isEmpty()) {
            addedModelsBox.addView(UiKit.text(getContext(),
                    "尚未添加模型。点击上方「↻ 拉取列表」获取并选用，或「+ 手动」。", 10, p.MUTED, false));
            return;
        }
        String kw = modelsSearchEt != null ? modelsSearchEt.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
        int shown = 0;
        for (String m : config.enabledModels) {
            if (!OpsWindowLayout.matchesModelGroup(m, selectedModelGroup)) continue;
            if (!kw.isEmpty() && !m.toLowerCase(Locale.ROOT).contains(kw)) continue;
            shown++;
            boolean active = m.equals(config.model);
            OpsWindowLayout.ModelDisplay md = OpsWindowLayout.parseModelDisplay(m);

            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(UiKit.roundBg(
                    active ? UiKit.withAlpha(p.ACCENT, p.dark ? 40 : 22) : p.CARD,
                    UiKit.dp(getContext(), 10),
                    active ? p.ACCENT : p.EDGE,
                    UiKit.dp(getContext(), 1)));
            card.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8),
                    UiKit.dp(getContext(), 6), UiKit.dp(getContext(), 8));

            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);

            LinearLayout titleRow = new LinearLayout(getContext());
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView nameTv = UiKit.text(getContext(), md.shortName, 12, active ? p.ACCENT : p.FG, true);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            titleRow.addView(nameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (!md.providerTag.isEmpty()) {
                titleRow.addView(UiKit.badge(getContext(), md.providerTag, p.MUTED,
                        UiKit.withAlpha(p.EDGE, p.dark ? 90 : 60)), UiKit.gapEnd(getContext(), 4));
            }
            if (active) {
                titleRow.addView(UiKit.badge(getContext(), "● 当前", p.ACCENT,
                        UiKit.withAlpha(p.ACCENT, 30)));
            }
            col.addView(titleRow);

            TextView idTv = UiKit.mono(getContext(), md.fullId, 9, p.MUTED);
            idTv.setSingleLine(true);
            idTv.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(idTv, UiKit.gapTop(getContext(), 2));

            card.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button rmBtn = miniHeaderBtn(getContext(), "×");
            rmBtn.setOnClickListener(v -> removeEnabledModel(m));
            card.addView(rmBtn, UiKit.gapEnd(getContext(), 0));
            card.setOnClickListener(v -> {
                config = config.withActiveModel(m);
                configStore.saveConfig(config);
                modelBadgeTv.setText(formatModelBadge());
                syncConfigModelSummary();
                syncStatusIndicator();
                toast("已切换至：" + md.shortName);
                switchPanel(Panel.CHAT);
            });
            addedModelsBox.addView(card, UiKit.gapBottom(getContext(), 6));
        }
        if (shown == 0) {
            addedModelsBox.addView(UiKit.text(getContext(), "当前筛选下无已启用模型", 10, p.MUTED, false));
        }
    }

    private void renderFetchedModels() {
        if (fetchedListBox == null) return;
        fetchedListBox.removeAllViews();
        if (fetchedModels.isEmpty()) return;
        String kw = modelsSearchEt != null ? modelsSearchEt.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
        int matched = 0, shown = 0;
        for (String m : fetchedModels) {
            if (!OpsWindowLayout.matchesModelGroup(m, selectedModelGroup)) continue;
            if (!kw.isEmpty() && !m.toLowerCase(Locale.ROOT).contains(kw)) continue;
            matched++;
            if (shown >= 50) continue;
            shown++;
            boolean added = config.enabledModels.contains(m);
            OpsWindowLayout.ModelDisplay md = OpsWindowLayout.parseModelDisplay(m);

            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(getContext(), 8), p.EDGE, UiKit.dp(getContext(), 1)));
            row.setPadding(UiKit.dp(getContext(), 9), UiKit.dp(getContext(), 6),
                    UiKit.dp(getContext(), 6), UiKit.dp(getContext(), 6));

            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView tv = UiKit.text(getContext(), md.shortName, 11, p.FG, true);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (!md.providerTag.isEmpty()) {
                top.addView(UiKit.badge(getContext(), md.providerTag, p.MUTED,
                        UiKit.withAlpha(p.EDGE, p.dark ? 90 : 60)));
            }
            col.addView(top);
            TextView sub = UiKit.mono(getContext(), md.fullId, 9, p.MUTED);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(sub, UiKit.gapTop(getContext(), 1));
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button toggleBtn = UiKit.button(getContext(), p, added ? "✓ 已添加" : "+ 添加",
                    added ? UiKit.BtnStyle.SECONDARY : UiKit.BtnStyle.ACCENT_OUTLINE, true);
            toggleBtn.setTextSize(10);
            toggleBtn.setOnClickListener(v -> {
                if (added) removeEnabledModel(m);
                else addEnabledModel(m, false, false);
            });
            row.addView(toggleBtn, UiKit.gapEnd(getContext(), 0));
            row.setOnClickListener(v -> addEnabledModel(m, true, true));
            fetchedListBox.addView(row, UiKit.gapBottom(getContext(), 5));
        }
        if (matched == 0) {
            fetchedListBox.addView(UiKit.text(getContext(), "未匹配到符合条件的模型", 10, p.MUTED, false));
        } else if (matched > shown) {
            fetchedListBox.addView(UiKit.mono(getContext(),
                    "… 还有 " + (matched - shown) + " 个匹配项，输入关键词或选厂商标签缩小范围", 10, p.MUTED));
        }
    }

    void refreshPageContext(OpsPageContext ctx) {
        if (ctx == null) return;
        this.currentCtx = ctx;
        if (ctxBadgeTv != null) ctxBadgeTv.setText("📍 " + ctx.badgeSummary());
        if (emptyStateBox != null && activeThread != null && activeThread.uiEntries.isEmpty()) {
            renderEmptyState();
        }
    }

    boolean isExpanded() { return expanded; }

    void expand() {
        expanded = true;
        fabPill.setVisibility(View.GONE);
        winCard.setVisibility(View.VISIBLE);
        bringToFront();
        applyLayoutForConfig();
        if (contextSupplier != null) refreshPageContext(contextSupplier.get());
        if (!configStore.isReady(config)) switchPanel(Panel.CONFIG);
        else switchPanel(Panel.CHAT);
    }

    void openWithPrompt(String prompt) {
        expand();
        if (prompt != null && !prompt.trim().isEmpty() && inputEt != null) {
            inputEt.setText(prompt.trim());
            inputEt.setSelection(inputEt.getText().length());
            inputEt.requestFocus();
        }
    }

    void collapse() {
        expanded = false;
        winCard.setVisibility(View.GONE);
        fabPill.setVisibility(View.VISIBLE);
        applyLayoutForConfig();
        syncStatusIndicator();
    }

    private int viewportWidth() {
        int w = getWidth();
        return w > 0 ? w : getContext().getResources().getDisplayMetrics().widthPixels;
    }

    private int viewportHeight() {
        int h = getHeight();
        return h > 0 ? h : getContext().getResources().getDisplayMetrics().heightPixels;
    }

    private int[] presetWindowSize(Context ctx, int vw, int vh) {
        boolean compact = UiKit.isCompact(ctx);
        int w, h;
        if (compact) {
            w = (int) (vw * 0.94f);
            h = (int) (vh * (sizeMode == 2 ? 0.84f : (sizeMode == 0 ? 0.56f : 0.72f)));
        } else {
            int targetW = sizeMode == 2 ? UiKit.dp(ctx, 560) : (sizeMode == 0 ? UiKit.dp(ctx, 390) : UiKit.dp(ctx, 460));
            w = Math.min(targetW, (int) (vw * 0.68f));
            h = (int) (vh * (sizeMode == 2 ? 0.88f : (sizeMode == 0 ? 0.64f : 0.80f)));
        }
        return new int[]{w, h};
    }

    private void applyWindowPreset() {
        Context ctx = getContext();
        int vw = viewportWidth();
        int vh = viewportHeight();
        int margin = UiKit.dp(ctx, 4);
        int[] preset = presetWindowSize(ctx, vw, vh);
        int anchorX = savedWinX >= 0 ? savedWinX : (vw - preset[0] - UiKit.dp(ctx, 14));
        int anchorY = savedWinY >= 0 ? savedWinY : (vh - preset[1] - UiKit.dp(ctx, UiKit.isCompact(ctx) ? 66 : 34));
        OpsWindowLayout.RectState st = OpsWindowLayout.clampWindow(
                anchorX, anchorY, preset[0], preset[1],
                vw, vh,
                UiKit.dp(ctx, 320), UiKit.dp(ctx, 320),
                (int) (vw * 0.94f), (int) (vh * 0.90f),
                margin);
        savedWinX = st.x;
        savedWinY = st.y;
        savedWinW = st.width;
        savedWinH = st.height;
        configStore.saveWindowGeometry(savedWinX, savedWinY, savedWinW, savedWinH);
        applyLayoutForConfig();
    }

    private void applyWindowLayoutParams() {
        LayoutParams wlp = new LayoutParams(winW, winH);
        wlp.gravity = Gravity.TOP | Gravity.START;
        wlp.leftMargin = winX;
        wlp.topMargin = winY;
        winCard.setLayoutParams(wlp);
    }

    private void applyBubbleLayoutParams() {
        LayoutParams flp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        flp.gravity = Gravity.TOP | Gravity.START;
        flp.leftMargin = bubbleX;
        flp.topMargin = bubbleY;
        fabPill.setLayoutParams(flp);
    }

    void applyLayoutForConfig() {
        Context ctx = getContext();
        boolean compact = UiKit.isCompact(ctx);
        int vw = viewportWidth();
        int vh = viewportHeight();
        int margin = UiKit.dp(ctx, 6);

        int bw = fabPill.getWidth() > 0 ? fabPill.getWidth() : UiKit.dp(ctx, 96);
        int bh = fabPill.getHeight() > 0 ? fabPill.getHeight() : UiKit.dp(ctx, 40);
        int defBx = vw - bw - UiKit.dp(ctx, 16);
        int defBy = vh - bh - UiKit.dp(ctx, compact ? 72 : 36);
        int[] bc = OpsWindowLayout.clampBubble(
                bubbleX >= 0 ? bubbleX : defBx,
                bubbleY >= 0 ? bubbleY : defBy,
                bw, bh, vw, vh, margin);
        bubbleX = bc[0];
        bubbleY = bc[1];
        applyBubbleLayoutParams();

        int[] preset = presetWindowSize(ctx, vw, vh);
        int targetW = savedWinW > 0 ? savedWinW : preset[0];
        int targetH = savedWinH > 0 ? savedWinH : preset[1];
        int defWx = compact ? Math.max(8, (vw - targetW) / 2) : (vw - targetW - UiKit.dp(ctx, 14));
        int defWy = vh - targetH - UiKit.dp(ctx, compact ? 66 : 34);
        OpsWindowLayout.RectState canonical = OpsWindowLayout.clampWindow(
                savedWinX >= 0 ? savedWinX : defWx,
                savedWinY >= 0 ? savedWinY : defWy,
                targetW, targetH,
                vw, vh,
                UiKit.dp(ctx, 320), UiKit.dp(ctx, 320),
                (int) (vw * 0.94f), (int) (vh * 0.90f),
                UiKit.dp(ctx, 4));
        int imePx = (configStore.isImeAvoidEnabled() && lastImeBottomPx > 0) ? lastImeBottomPx : 0;
        OpsWindowLayout.RectState shown = OpsWindowLayout.adjustWindowForIme(
                canonical, vw, vh, imePx,
                UiKit.dp(ctx, 320), UiKit.dp(ctx, 320),
                (int) (vw * 0.94f), (int) (vh * 0.90f),
                UiKit.dp(ctx, 4));
        winX = shown.x;
        winY = shown.y;
        winW = shown.width;
        winH = shown.height;
        applyWindowLayoutParams();
    }

    private void attachBubbleDrag(View target) {
        final float[] down = new float[2];
        final int[] start = new int[2];
        final boolean[] dragging = new boolean[1];
        target.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (bubbleSnapAnim != null) {
                        bubbleSnapAnim.cancel();
                        bubbleSnapAnim = null;
                    }
                    down[0] = ev.getRawX();
                    down[1] = ev.getRawY();
                    start[0] = bubbleX;
                    start[1] = bubbleY;
                    dragging[0] = false;
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - down[0];
                    float dy = ev.getRawY() - down[1];
                    if (!dragging[0] && Math.hypot(dx, dy) > touchSlop) {
                        dragging[0] = true;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (dragging[0]) {
                        int bw = fabPill.getWidth() > 0 ? fabPill.getWidth() : UiKit.dp(getContext(), 96);
                        int bh = fabPill.getHeight() > 0 ? fabPill.getHeight() : UiKit.dp(getContext(), 40);
                        int[] c = OpsWindowLayout.clampBubble(
                                Math.round(start[0] + dx),
                                Math.round(start[1] + dy),
                                bw, bh, viewportWidth(), viewportHeight(), UiKit.dp(getContext(), 6));
                        bubbleX = c[0];
                        bubbleY = c[1];
                        applyBubbleLayoutParams();
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging[0]) {
                        dragging[0] = false;
                        int bw = fabPill.getWidth() > 0 ? fabPill.getWidth() : UiKit.dp(getContext(), 96);
                        int bh = fabPill.getHeight() > 0 ? fabPill.getHeight() : UiKit.dp(getContext(), 40);
                        if (configStore.isEdgeSnapEnabled()) {
                            int[] snapped = OpsWindowLayout.snapBubbleToEdge(
                                    bubbleX, bubbleY, bw, bh,
                                    viewportWidth(), viewportHeight(), UiKit.dp(getContext(), 6));
                            bubbleY = snapped[1];
                            final int fromX = bubbleX;
                            final int toX = snapped[0];
                            configStore.saveBubblePos(toX, bubbleY);
                            bubbleSnapAnim = ValueAnimator.ofInt(fromX, toX);
                            bubbleSnapAnim.setDuration(160L);
                            bubbleSnapAnim.setInterpolator(new DecelerateInterpolator());
                            bubbleSnapAnim.addUpdateListener(anim -> {
                                bubbleX = (Integer) anim.getAnimatedValue();
                                applyBubbleLayoutParams();
                            });
                            bubbleSnapAnim.start();
                        } else {
                            configStore.saveBubblePos(bubbleX, bubbleY);
                        }
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        });
    }

    private void attachWindowDrag(View handle) {
        final float[] down = new float[2];
        final int[] start = new int[2];
        final boolean[] dragging = new boolean[1];
        handle.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX();
                    down[1] = ev.getRawY();
                    start[0] = winX;
                    start[1] = winY;
                    dragging[0] = false;
                    return handle == v && !v.hasOnClickListeners();
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - down[0];
                    float dy = ev.getRawY() - down[1];
                    if (!dragging[0] && Math.hypot(dx, dy) > touchSlop) {
                        dragging[0] = true;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (dragging[0]) {
                        int vw = viewportWidth();
                        int vh = viewportHeight();
                        int usableH = (configStore.isImeAvoidEnabled() && lastImeBottomPx > 0)
                                ? Math.max(1, vh - lastImeBottomPx) : vh;
                        OpsWindowLayout.RectState st = OpsWindowLayout.clampWindow(
                                Math.round(start[0] + dx),
                                Math.round(start[1] + dy),
                                winW, winH,
                                vw, usableH,
                                UiKit.dp(getContext(), 320), Math.min(UiKit.dp(getContext(), 320), Math.max(1, usableH - UiKit.dp(getContext(), 8))),
                                (int) (vw * 0.94f), Math.min((int) (vh * 0.90f), Math.max(1, usableH - UiKit.dp(getContext(), 8))),
                                UiKit.dp(getContext(), 4));
                        winX = st.x;
                        winY = st.y;
                        winW = st.width;
                        winH = st.height;
                        savedWinX = winX;
                        savedWinY = winY;
                        savedWinW = winW;
                        savedWinH = winH;
                        applyWindowLayoutParams();
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging[0]) {
                        dragging[0] = false;
                        configStore.saveWindowGeometry(savedWinX, savedWinY, savedWinW, savedWinH);
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        });
    }

    private void attachResizeHandle(View handle) {
        final float[] down = new float[2];
        final int[] start = new int[4];
        handle.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX();
                    down[1] = ev.getRawY();
                    start[0] = winX;
                    start[1] = winY;
                    start[2] = winCard.getWidth() > 0 ? winCard.getWidth() : winW;
                    start[3] = winCard.getHeight() > 0 ? winCard.getHeight() : winH;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - down[0];
                    float dy = ev.getRawY() - down[1];
                    int vw = viewportWidth();
                    int vh = viewportHeight();
                    int usableH = (configStore.isImeAvoidEnabled() && lastImeBottomPx > 0)
                            ? Math.max(1, vh - lastImeBottomPx) : vh;
                    OpsWindowLayout.RectState st = OpsWindowLayout.clampWindow(
                            start[0], start[1],
                            Math.round(start[2] + dx),
                            Math.round(start[3] + dy),
                            vw, usableH,
                            UiKit.dp(getContext(), 320), Math.min(UiKit.dp(getContext(), 320), Math.max(1, usableH - UiKit.dp(getContext(), 8))),
                            (int) (vw * 0.94f), Math.min((int) (vh * 0.90f), Math.max(1, usableH - UiKit.dp(getContext(), 8))),
                            UiKit.dp(getContext(), 4));
                    winX = st.x;
                    winY = st.y;
                    winW = st.width;
                    winH = st.height;
                    savedWinX = winX;
                    savedWinY = winY;
                    savedWinW = winW;
                    savedWinH = winH;
                    applyWindowLayoutParams();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    configStore.saveWindowGeometry(savedWinX, savedWinY, savedWinW, savedWinH);
                    return true;
                default:
                    return false;
            }
        });
    }

    void destroy() {
        try {
            HomeGatewayManager.shared().removeListener(homeGwListener);
        } catch (Throwable ignored) { }
        if (bubbleSnapAnim != null) {
            bubbleSnapAnim.cancel();
            bubbleSnapAnim = null;
        }
        engine.cancel();
    }

    private void syncStatusIndicator() {
        boolean ready = configStore.isReady(config);
        int col = waitingApproval ? p.WARN : (engine.isRunning() ? p.INFO : (ready ? p.SUCCESS : p.WARN));
        fabDot.setBackground(UiKit.roundBg(col, UiKit.dp(getContext(), 4), 0, 0));
        fabTv.setText(waitingApproval ? "✦ 小 A · 待审批" : (engine.isRunning() ? "✦ 小 A · 巡检中…" : "✦ 小 A"));
    }

    private void onSendOrStop(String skillAddon) {
        if (slashPopupBox != null) slashPopupBox.setVisibility(View.GONE);
        if (engine.isRunning()) {
            engine.cancel();
            return;
        }
        String rawText = inputEt.getText().toString().trim();
        if (rawText.isEmpty()) return;
        OpsWindowLayout.SlashCommand matched = OpsWindowLayout.matchSlash(rawText);
        if (matched != null && matched.isNewThread) {
            inputEt.setText("");
            startNewThread();
            return;
        }
        if (!configStore.isProviderConfigured(config)) {
            switchPanel(Panel.CONFIG);
            toast("请先配置服务商 Base URL 与 API Key（局域网 Ollama 可留空）");
            return;
        }
        if (config.model.isEmpty()) {
            switchPanel(Panel.CONFIG);
            toast("请先点击「↻ 获取模型列表」或「+ 手动添加」选择模型");
            return;
        }
        final String text = matched != null ? matched.prompt : rawText;
        final String effectiveSkill = skillAddon != null ? skillAddon : (matched != null ? matched.skillAddon : null);
        inputEt.setText("");
        lastUserPrompt = text;

        final OpsPageContext ctxSnapshot = contextSupplier != null ? contextSupplier.get() : currentCtx;
        if (ctxSnapshot != null) refreshPageContext(ctxSnapshot);
        final OpsAgentConfigStore.Config cfgSnapshot = config;
        final String apiKey = configStore.loadApiKey();

        setRunningUi(true);
        bg.execute(() -> engine.runTurn(cfgSnapshot, apiKey, text, ctxSnapshot, effectiveSkill, new OpsAgentEngine.TurnListener() {
            @Override public void onTurnStart(String userText) {
                ui.post(() -> {
                    turnStartMs = System.currentTimeMillis();
                    streamFirstTokenMs = 0L;
                    streamCharCount = 0;
                    lastSpeedFlushMs = 0L;
                    if (streamSpeedTv != null) streamSpeedTv.setVisibility(View.GONE);
                    resetTurnToolGroup();
                    removeEmptyState();
                    appendUiEntry("USER", userText, "");
                    updateContextStrip();
                    addUserBubble(userText);
                    resetStreamingRefs();
                    scrollToBottom(true);
                });
            }

            @Override public void onReasoningDelta(String delta) {
                ui.post(() -> {
                    recordStreamProgress(delta);
                    if (activeThinkingWrap == null) {
                        createActiveThinkingPill();
                    }
                    reasoningBuf.append(delta);
                    activeThinkingHeadTv.setText("💭 思考中… (" + reasoningBuf.length() + " 字)");
                    String shown = reasoningBuf.toString();
                    if (shown.length() > 1000) shown = "…" + shown.substring(shown.length() - 1000);
                    activeThinkingBodyTv.setText(shown);
                });
            }

            @Override public void onAssistantDelta(String delta) {
                ui.post(() -> {
                    recordStreamProgress(delta);
                    finalizeThinkingPillIfActive();
                    finalizeTurnToolGroupIfNeeded();
                    if (streamingAssistantCard == null) {
                        streamingAssistantCard = createAssistantCard();
                        streamingMdHost = streamingAssistantCard.findViewWithTag("md");
                        streamingPlainTv = UiKit.text(getContext(), "", 12, p.FG, false);
                        streamingPlainTv.setLineSpacing(UiKit.dp(getContext(), 2), 1.0f);
                        streamingPlainTv.setTextIsSelectable(true);
                        streamingMdHost.addView(streamingPlainTv);
                    }
                    streamingBuf.append(delta);
                    long now = System.currentTimeMillis();
                    if (now - lastStreamFlushMs > 110L) {
                        lastStreamFlushMs = now;
                        streamingPlainTv.setText(streamingBuf.toString());
                        scrollToBottom(false);
                    }
                });
            }

            @Override public void onToolPlanned(String callId, String toolName, String argsSummary, OpsApprovalGate.Assessment assessment) {
                ui.post(() -> {
                    finalizeThinkingPillIfActive();
                    flushStreamingAssistantIfAny();
                    addToolStatusCard(callId, toolName, argsSummary, assessment);
                    scrollToBottom(false);
                });
            }

            @Override public void onApprovalNeeded(String callId,
                                                   String toolName,
                                                   String targetLabel,
                                                   String detail,
                                                   OpsApprovalGate.Assessment assessment,
                                                   Consumer<OpsApprovalGate.Decision> responder) {
                ui.post(() -> {
                    waitingApproval = true;
                    syncStatusIndicator();
                    addApprovalCard(toolName, targetLabel, detail, assessment, d -> {
                        waitingApproval = false;
                        syncStatusIndicator();
                        responder.accept(d);
                    });
                    scrollToBottom(true);
                });
            }

            @Override public void onToolFinished(String callId, String toolName, boolean ok, String outputPreview) {
                ui.post(() -> {
                    String meta = updateToolStatusCard(callId, toolName, ok, outputPreview);
                    appendUiEntry("TOOL", outputPreview, meta);
                    scrollToBottom(false);
                });
            }

            @Override public void onTurnComplete(String finalAssistantText, int stepsUsed) {
                ui.post(() -> {
                    finalizeThinkingPillIfActive();
                    finalizeTurnToolGroupIfNeeded();
                    waitingApproval = false;
                    setRunningUi(false);
                    if (streamSpeedTv != null) streamSpeedTv.setVisibility(View.GONE);
                    long elapsed = turnStartMs > 0L ? Math.max(0L, System.currentTimeMillis() - turnStartMs) : 0L;
                    if (streamingAssistantCard != null && streamingBuf.length() > 0) {
                        String full = streamingBuf.toString();
                        String turnMeta = OpsWindowLayout.formatTurnMetaWithSpeed(stepsUsed, elapsed, full.length());
                        renderFinalMarkdown(streamingAssistantCard, streamingMdHost, full, turnMeta);
                        appendUiEntry("ASSISTANT", full, turnMeta);
                    } else if (!finalAssistantText.isEmpty()) {
                        String turnMeta = OpsWindowLayout.formatTurnMetaWithSpeed(stepsUsed, elapsed, finalAssistantText.length());
                        LinearLayout card = createAssistantCard();
                        LinearLayout host = card.findViewWithTag("md");
                        renderFinalMarkdown(card, host, finalAssistantText, turnMeta);
                        appendUiEntry("ASSISTANT", finalAssistantText, turnMeta);
                    }
                    resetStreamingRefs();
                    resetTurnToolGroup();
                    updateContextStrip();
                    persistActiveThread();
                    scrollToBottom(false);
                });
            }

            @Override public void onTurnError(String errorMessage) {
                ui.post(() -> {
                    finalizeThinkingPillIfActive();
                    finalizeTurnToolGroupIfNeeded();
                    waitingApproval = false;
                    setRunningUi(false);
                    if (streamSpeedTv != null) streamSpeedTv.setVisibility(View.GONE);
                    flushStreamingAssistantIfAny();
                    appendUiEntry("ERROR", errorMessage, "");
                    addErrorBubble(errorMessage);
                    resetTurnToolGroup();
                    updateContextStrip();
                    persistActiveThread();
                    scrollToBottom(false);
                });
            }
        }));
    }

    private void recordStreamProgress(String delta) {
        if (delta == null || delta.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (streamFirstTokenMs == 0L) streamFirstTokenMs = now;
        streamCharCount += delta.length();
        if (streamSpeedTv != null && now - lastSpeedFlushMs >= 150L) {
            String spd = OpsWindowLayout.formatStreamSpeed(streamCharCount, now - streamFirstTokenMs);
            if (!spd.isEmpty()) {
                lastSpeedFlushMs = now;
                streamSpeedTv.setText("⚡ " + spd);
                streamSpeedTv.setVisibility(View.VISIBLE);
            }
        }
    }

    private void resetStreamingRefs() {
        streamingAssistantCard = null;
        streamingMdHost = null;
        streamingPlainTv = null;
        streamingBuf.setLength(0);
        activeThinkingWrap = null;
        activeThinkingHeadTv = null;
        activeThinkingBodyTv = null;
        reasoningBuf.setLength(0);
    }

    private void flushStreamingAssistantIfAny() {
        if (streamingAssistantCard != null && streamingBuf.length() > 0) {
            String partial = streamingBuf.toString();
            renderFinalMarkdown(streamingAssistantCard, streamingMdHost, partial, "");
            appendUiEntry("ASSISTANT", partial, "");
        }
        streamingAssistantCard = null;
        streamingMdHost = null;
        streamingPlainTv = null;
        streamingBuf.setLength(0);
    }

    private void resetTurnToolGroup() {
        turnToolGroupCard = null;
        turnToolGroupHead = null;
        turnToolGroupBody = null;
        turnToolCount = 0;
        turnToolFailCount = 0;
        turnLastToolLabel = "";
    }

    private void ensureTurnToolGroup() {
        if (turnToolGroupCard != null) return;
        Context ctx = getContext();
        turnToolGroupCard = new LinearLayout(ctx);
        turnToolGroupCard.setOrientation(LinearLayout.VERTICAL);
        turnToolGroupCard.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 60 : 35),
                UiKit.dp(ctx, 9), p.EDGE, UiKit.dp(ctx, 1)));
        turnToolGroupCard.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 6),
                UiKit.dp(ctx, 8), UiKit.dp(ctx, 6));

        turnToolGroupHead = UiKit.mono(ctx, "⏳ 正在执行工具…", 10, p.INFO);
        turnToolGroupHead.setSingleLine(true);
        turnToolGroupHead.setEllipsize(TextUtils.TruncateAt.END);
        turnToolGroupCard.addView(turnToolGroupHead);

        turnToolGroupBody = new LinearLayout(ctx);
        turnToolGroupBody.setOrientation(LinearLayout.VERTICAL);
        turnToolGroupBody.setVisibility(View.VISIBLE);
        turnToolGroupCard.addView(turnToolGroupBody, UiKit.gapTop(ctx, 5));

        final LinearLayout bodyRef = turnToolGroupBody;
        turnToolGroupHead.setOnClickListener(v -> {
            boolean show = bodyRef.getVisibility() != View.VISIBLE;
            bodyRef.setVisibility(show ? View.VISIBLE : View.GONE);
            refreshTurnToolGroupHeader(false);
        });
        chatList.addView(turnToolGroupCard, UiKit.gapBottom(ctx, 6));
    }

    private void refreshTurnToolGroupHeader(boolean stillRunning) {
        if (turnToolGroupHead == null || turnToolGroupBody == null) return;
        boolean expandedBody = turnToolGroupBody.getVisibility() == View.VISIBLE;
        if (stillRunning) {
            turnToolGroupHead.setText("⏳ 正在执行 (" + turnToolCount + " 项): " + turnLastToolLabel + " …");
            turnToolGroupHead.setTextColor(p.INFO);
        } else if (turnToolFailCount > 0) {
            turnToolGroupHead.setText("⚠ 本轮已执行 " + turnToolCount + " 项工具 · "
                    + turnToolFailCount + " 项失败" + (expandedBody ? "（点击收起）" : "（点击展开）"));
            turnToolGroupHead.setTextColor(p.WARN);
        } else {
            turnToolGroupHead.setText("⚙ 本轮已执行 " + turnToolCount + " 项工具 · 全部成功"
                    + (expandedBody ? "（点击收起）" : "（点击展开）"));
            turnToolGroupHead.setTextColor(p.SUCCESS);
        }
    }

    private void finalizeTurnToolGroupIfNeeded() {
        if (turnToolGroupCard == null || turnToolCount == 0) return;
        if (turnToolFailCount == 0 && turnToolGroupBody != null) {
            turnToolGroupBody.setVisibility(View.GONE);
        }
        refreshTurnToolGroupHeader(false);
    }

    private void createActiveThinkingPill() {
        activeThinkingWrap = new LinearLayout(getContext());
        activeThinkingWrap.setOrientation(LinearLayout.VERTICAL);
        activeThinkingWrap.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 70 : 40),
                UiKit.dp(getContext(), 8), 0, 0));
        activeThinkingWrap.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5));

        activeThinkingHeadTv = UiKit.mono(getContext(), "💭 思考中…", 10, p.MUTED);
        activeThinkingWrap.addView(activeThinkingHeadTv);

        activeThinkingBodyTv = UiKit.mono(getContext(), "", 10, p.MUTED);
        activeThinkingBodyTv.setVisibility(View.GONE);
        activeThinkingBodyTv.setTextIsSelectable(true);
        activeThinkingWrap.addView(activeThinkingBodyTv, UiKit.gapTop(getContext(), 4));

        final TextView bodyRef = activeThinkingBodyTv;
        activeThinkingWrap.setOnClickListener(v ->
                bodyRef.setVisibility(bodyRef.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        chatList.addView(activeThinkingWrap, UiKit.gapBottom(getContext(), 5));
    }

    private void finalizeThinkingPillIfActive() {
        if (activeThinkingWrap == null) return;
        String text = reasoningBuf.toString().trim();
        if (!text.isEmpty()) {
            activeThinkingHeadTv.setText("💭 思考过程 · " + text.length() + " 字（点击展开）");
            activeThinkingBodyTv.setText(text);
            activeThinkingBodyTv.setVisibility(View.GONE); // ALWAYS auto-collapse!
            appendUiEntry("REASONING", text, "");
        } else {
            chatList.removeView(activeThinkingWrap);
        }
        activeThinkingWrap = null;
        activeThinkingHeadTv = null;
        activeThinkingBodyTv = null;
        reasoningBuf.setLength(0);
    }

    private void addCollapsedThinkingPill(String text) {
        if (text == null || text.trim().isEmpty()) return;
        LinearLayout wrap = new LinearLayout(getContext());
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 70 : 40),
                UiKit.dp(getContext(), 8), 0, 0));
        wrap.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5));
        wrap.addView(UiKit.mono(getContext(), "💭 思考过程 · " + text.length() + " 字（点击展开）", 10, p.MUTED));
        TextView body = UiKit.mono(getContext(), text, 10, p.MUTED);
        body.setVisibility(View.GONE);
        body.setTextIsSelectable(true);
        wrap.addView(body, UiKit.gapTop(getContext(), 4));
        wrap.setOnClickListener(v ->
                body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        chatList.addView(wrap, UiKit.gapBottom(getContext(), 5));
    }

    private void setRunningUi(boolean running) {
        sendBtn.setText(running ? "停止" : "发送");
        sendBtn.setBackground(UiKit.roundBg(running ? p.ERROR : p.ACCENT, UiKit.dp(getContext(), 6), 0, 0));
        syncStatusIndicator();
    }

    private void addUserBubble(String text) {
        LinearLayout wrap = new LinearLayout(getContext());
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.END);
        TextView tv = UiKit.text(getContext(), text, 12, 0xFFFFFFFF, false);
        tv.setBackground(UiKit.roundBg(p.ACCENT, UiKit.dp(getContext(), 10), 0, 0));
        tv.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 7),
                UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 7));
        tv.setMaxWidth(UiKit.dp(getContext(), 340));
        tv.setTextIsSelectable(true);
        wrap.addView(tv);
        chatList.addView(wrap, UiKit.gapBottom(getContext(), 8));
    }

    private LinearLayout createAssistantCard() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(getContext(), 10), p.EDGE, UiKit.dp(getContext(), 1)));
        card.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8),
                UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8));
        LinearLayout mdHost = new LinearLayout(getContext());
        mdHost.setTag("md");
        mdHost.setOrientation(LinearLayout.VERTICAL);
        card.addView(mdHost);
        chatList.addView(card, UiKit.gapBottom(getContext(), 8));
        return card;
    }

    private void renderFinalMarkdown(LinearLayout card, LinearLayout mdHost, String fullText, String turnMeta) {
        OpsMarkdownRenderer.renderInto(getContext(), p, mdHost, fullText,
                code -> copyToClipboard("u39-code", code, "已复制代码"),
                onRunInTerminal != null ? cmd -> {
                    collapse();
                    onRunInTerminal.accept(cmd);
                } : null);
        // Subtle metrics & action bar
        View oldBar = card.findViewWithTag("acts");
        if (oldBar != null) card.removeView(oldBar);
        LinearLayout acts = new LinearLayout(getContext());
        acts.setTag("acts");
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        if (turnMeta != null && !turnMeta.trim().isEmpty()) {
            TextView metaTv = UiKit.mono(getContext(), turnMeta.trim(), 9, p.MUTED);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            acts.addView(metaTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            acts.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        Button copyAll = miniHeaderBtn(getContext(), "复制全文");
        copyAll.setOnClickListener(v -> copyToClipboard("u39-ops-reply", fullText, "已复制回答"));
        acts.addView(copyAll, UiKit.gapEnd(getContext(), 4));
        if (!lastUserPrompt.isEmpty()) {
            Button retryBtn = miniHeaderBtn(getContext(), "重试");
            final String retryPrompt = lastUserPrompt;
            retryBtn.setOnClickListener(v -> {
                if (engine.isRunning()) return;
                inputEt.setText(retryPrompt);
                onSendOrStop(null);
            });
            acts.addView(retryBtn);
        }
        card.addView(acts, UiKit.gapTop(getContext(), 6));
    }

    private void addErrorBubble(String errorMessage) {
        TextView errTv = UiKit.mono(getContext(), "⚠ " + errorMessage, 11, p.ERROR);
        errTv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(getContext(), 8),
                UiKit.withAlpha(p.ERROR, 110), UiKit.dp(getContext(), 1)));
        errTv.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 6),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 6));
        errTv.setTextIsSelectable(true);
        chatList.addView(errTv, UiKit.gapBottom(getContext(), 6));
    }

    private void addToolStatusCard(String callId, String toolName, String argsSummary, OpsApprovalGate.Assessment assess) {
        ensureTurnToolGroup();
        turnToolCount++;
        turnLastToolLabel = OpsToolRegistry.displayName(toolName);
        refreshTurnToolGroupHeader(true);

        LinearLayout card = new LinearLayout(getContext());
        card.setTag("tool:" + callId);
        card.setOrientation(LinearLayout.VERTICAL);
        int col = assess.level == OpsApprovalGate.RiskLevel.L2_HIGH ? p.ERROR
                : (assess.level == OpsApprovalGate.RiskLevel.L1_CHANGE ? p.WARN : p.INFO);
        card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(getContext(), 7),
                UiKit.withAlpha(col, 90), UiKit.dp(getContext(), 1)));
        card.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5));

        String riskTag = assess.level == OpsApprovalGate.RiskLevel.L2_HIGH ? "L2"
                : (assess.level == OpsApprovalGate.RiskLevel.L1_CHANGE ? "L1" : "L0");
        TextView head = UiKit.mono(getContext(),
                "[" + riskTag + "] " + OpsToolRegistry.displayName(toolName)
                        + (argsSummary.isEmpty() ? "" : (" · " + argsSummary)) + " …", 10, col);
        head.setTag("head");
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(head);

        TextView outTv = UiKit.mono(getContext(), "", 10, p.terminalText);
        outTv.setTag("out");
        outTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(getContext(), 6), 0, 0));
        outTv.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 6),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 6));
        outTv.setTextIsSelectable(true);
        outTv.setVisibility(View.GONE);
        card.addView(outTv, UiKit.gapTop(getContext(), 5));

        card.setOnClickListener(v -> {
            if (outTv.getText().length() == 0) return;
            outTv.setVisibility(outTv.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        turnToolGroupBody.addView(card, UiKit.gapBottom(getContext(), 4));
    }

    private String updateToolStatusCard(String callId, String toolName, boolean ok, String output) {
        if (!ok) turnToolFailCount++;
        View v = chatList.findViewWithTag("tool:" + callId);
        String label = OpsToolRegistry.displayName(toolName) + (ok ? " ✓" : " ✕");
        if (v instanceof LinearLayout) {
            TextView head = v.findViewWithTag("head");
            TextView outTv = v.findViewWithTag("out");
            if (head != null) {
                String cur = head.getText().toString().replace(" …", "");
                label = cur + (ok ? " ✓" : " ✕");
                head.setText(label);
                head.setTextColor(ok ? p.SUCCESS : p.ERROR);
            }
            if (outTv != null) {
                String preview = output == null ? "" : output.trim();
                if (preview.length() > 2400) preview = preview.substring(0, 2400) + "\n…(详情已截断)";
                outTv.setText(preview);
                if (!ok) outTv.setVisibility(View.VISIBLE);
            }
        }
        refreshTurnToolGroupHeader(false);
        return label;
    }

    private void addSavedToolGroup(List<OpsThreadStore.UiEntry> entries) {
        if (entries.isEmpty()) return;
        int fails = 0;
        for (OpsThreadStore.UiEntry e : entries) {
            if (e.meta != null && e.meta.endsWith("✕")) fails++;
        }
        Context ctx = getContext();
        LinearLayout group = new LinearLayout(ctx);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 60 : 35),
                UiKit.dp(ctx, 9), p.EDGE, UiKit.dp(ctx, 1)));
        group.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 6),
                UiKit.dp(ctx, 8), UiKit.dp(ctx, 6));

        final int total = entries.size();
        final int failCount = fails;
        TextView head = UiKit.mono(ctx, "", 10, failCount > 0 ? p.WARN : p.SUCCESS);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        group.addView(head);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(failCount > 0 ? View.VISIBLE : View.GONE);
        for (OpsThreadStore.UiEntry e : entries) {
            body.addView(buildSavedToolCard(e.meta, e.text), UiKit.gapBottom(ctx, 4));
        }
        group.addView(body, UiKit.gapTop(ctx, 5));

        Runnable syncLabel = () -> {
            boolean open = body.getVisibility() == View.VISIBLE;
            if (failCount > 0) {
                head.setText("⚠ 本轮已执行 " + total + " 项工具 · " + failCount + " 项失败"
                        + (open ? "（点击收起）" : "（点击展开）"));
            } else {
                head.setText("⚙ 本轮已执行 " + total + " 项工具 · 全部成功"
                        + (open ? "（点击收起）" : "（点击展开）"));
            }
        };
        syncLabel.run();
        head.setOnClickListener(v -> {
            body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            syncLabel.run();
        });
        chatList.addView(group, UiKit.gapBottom(ctx, 6));
    }

    private LinearLayout buildSavedToolCard(String metaHeader, String output) {
        boolean ok = metaHeader == null || !metaHeader.endsWith("✕");
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        int col = ok ? p.SUCCESS : p.ERROR;
        card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(getContext(), 7),
                UiKit.withAlpha(col, 80), UiKit.dp(getContext(), 1)));
        card.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 5));
        TextView head = UiKit.mono(getContext(), (metaHeader == null || metaHeader.isEmpty()) ? "⚙ 工具执行" : metaHeader, 10, col);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(head);
        TextView outTv = UiKit.mono(getContext(), output == null ? "" : output.trim(), 10, p.terminalText);
        outTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(getContext(), 6), 0, 0));
        outTv.setPadding(UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 6),
                UiKit.dp(getContext(), 8), UiKit.dp(getContext(), 6));
        outTv.setTextIsSelectable(true);
        outTv.setVisibility(ok ? View.GONE : View.VISIBLE);
        card.addView(outTv, UiKit.gapTop(getContext(), 5));
        card.setOnClickListener(v -> {
            if (outTv.getText().length() == 0) return;
            outTv.setVisibility(outTv.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        return card;
    }

    private void addApprovalCard(String toolName,
                                 String targetLabel,
                                 String detail,
                                 OpsApprovalGate.Assessment assess,
                                 Consumer<OpsApprovalGate.Decision> responder) {
        boolean isHigh = assess.level == OpsApprovalGate.RiskLevel.L2_HIGH;
        int col = isHigh ? p.ERROR : p.WARN;
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(UiKit.withAlpha(col, p.dark ? 28 : 16),
                UiKit.dp(getContext(), 10), col, UiKit.dp(getContext(), 1)));
        card.setPadding(UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8),
                UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 8));
        card.addView(UiKit.text(getContext(),
                (isHigh ? "⚠ 高危操作确认 (" : "⚡ 变更操作审批 (") + assess.level.label + ")", 11, col, true));
        TextView detailTv = UiKit.mono(getContext(),
                "操作: " + OpsToolRegistry.displayName(toolName) + " (" + toolName + ")\n目标: " + targetLabel
                        + "\n详情: " + detail + "\n说明: " + assess.reason, 10, p.FG);
        detailTv.setTextIsSelectable(true);
        card.addView(detailTv, UiKit.gapTop(getContext(), 4));

        LinearLayout btnRow = new LinearLayout(getContext());
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        final boolean[] answered = {false};
        Consumer<OpsApprovalGate.Decision> resolve = d -> {
            if (answered[0]) return;
            answered[0] = true;
            btnRow.removeAllViews();
            String lbl = d == OpsApprovalGate.Decision.DENY ? "已拒绝"
                    : (d == OpsApprovalGate.Decision.ALLOW_SESSION ? "已允许（本会话同类放行）" : "已允许执行一次");
            btnRow.addView(UiKit.text(getContext(), lbl, 10,
                    d == OpsApprovalGate.Decision.DENY ? p.ERROR : p.SUCCESS, true));
            responder.accept(d);
        };
        Button allowOnce = UiKit.button(getContext(), p, isHigh ? "确认执行" : "允许一次",
                isHigh ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.PRIMARY, true);
        allowOnce.setOnClickListener(v -> resolve.accept(OpsApprovalGate.Decision.ALLOW_ONCE));
        btnRow.addView(allowOnce, UiKit.gapEnd(getContext(), 6));
        if (assess.allowSessionGrant) {
            Button allowSess = UiKit.button(getContext(), p, "本会话同类放行", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            allowSess.setOnClickListener(v -> resolve.accept(OpsApprovalGate.Decision.ALLOW_SESSION));
            btnRow.addView(allowSess, UiKit.gapEnd(getContext(), 6));
        }
        Button denyBtn = UiKit.button(getContext(), p, "拒绝", UiKit.BtnStyle.SECONDARY, true);
        denyBtn.setOnClickListener(v -> resolve.accept(OpsApprovalGate.Decision.DENY));
        btnRow.addView(denyBtn);
        card.addView(UiKit.scrollableRow(getContext(), btnRow), UiKit.gapTop(getContext(), 8));
        chatList.addView(card, UiKit.gapBottom(getContext(), 8));
    }

    private void showAuditDialog() {
        List<String> lines = configStore.recentAudit(40);
        String body = lines.isEmpty() ? "暂无小 A 运维审计记录。" : String.join("\n", lines);
        TextView tv = UiKit.mono(getContext(), body, 10, p.FG);
        tv.setPadding(UiKit.dp(getContext(), 16), UiKit.dp(getContext(), 12),
                UiKit.dp(getContext(), 16), UiKit.dp(getContext(), 12));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(getContext());
        sv.addView(tv);
        new AlertDialog.Builder(getContext(), p.dialogTheme)
                .setTitle("小 A 运维操作审计（最近 40 条）")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void copyToClipboard(String label, String text, String okMsg) {
        ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && text != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            toast(okMsg);
        }
    }

    private Button miniHeaderBtn(Context ctx, String label) {
        Button b = UiKit.button(ctx, p, label, UiKit.BtnStyle.SECONDARY, true);
        b.setTextSize(10);
        b.setMinWidth(UiKit.dp(ctx, 26));
        b.setMinimumWidth(UiKit.dp(ctx, 26));
        b.setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 3), UiKit.dp(ctx, 6), UiKit.dp(ctx, 3));
        return b;
    }

    private boolean isNearBottom() {
        if (chatScroll.getChildCount() == 0) return true;
        View child = chatScroll.getChildAt(0);
        int diff = child.getBottom() - (chatScroll.getHeight() + chatScroll.getScrollY());
        return diff <= UiKit.dp(getContext(), 140);
    }

    private void updateScrollBottomPill() {
        if (scrollBottomBtn == null) return;
        scrollBottomBtn.setVisibility(isNearBottom() ? View.GONE : View.VISIBLE);
    }

    private void scrollToBottom(boolean force) {
        chatScroll.post(() -> {
            if (force || isNearBottom()) {
                chatScroll.fullScroll(View.FOCUS_DOWN);
                if (scrollBottomBtn != null) scrollBottomBtn.setVisibility(View.GONE);
            } else {
                updateScrollBottomPill();
            }
        });
    }

    private void toast(String msg) {
        Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show();
    }
}
