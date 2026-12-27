package local.u39.containers;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.os.Handler;
import android.text.InputType;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * v3.3 Multi-Session Terminal UI:
 * - 7 terminal types: UML Guest, Docker Exec, Podman Exec, SSH, Android Shell, Android Host Root, Debian Chroot
 * - Real PTY (UML) + LocalShellSession (Android/Root/Debian) with strict host/guest root isolation
 * - Session rename, disconnect/reconnect, foreground/background preservation, bounded redacted logs
 * - Full shortcut bar (ESC, TAB, sticky CTRL/ALT/SHIFT, arrows, HOME/END/PGUP/PGDN, Ctrl+C/D/Z/L)
 * - Hardware Bluetooth/USB keyboard forwarding, font size, 4 color schemes, line-range copy & multi-line paste
 */
final class TerminalTabsUi {
    private final Activity activity;
    private final ThemePalette p;
    private final android.content.SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final RootManager.StateController rootController;
    private final TerminalSessionManager mgr = new TerminalSessionManager();
    private final Map<Integer, TerminalView> views = new HashMap<>();
    private final Map<Integer, PtyClient.PtySession> ptys = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Integer, LocalShellSession> localShells = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Integer, NativeSshManager.NativeSshShellSession> nativeSshSessions = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Integer, Arm64BuildWorkflow.BuildNode> nativeSshNodes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Integer, TerminalWriteQueue> writeQueues = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Integer, Long> sessionGenerations = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong genCounter = new java.util.concurrent.atomic.AtomicLong(1L);
    private final java.util.List<TerminalPasteController.PasteJob> activePasteJobs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> cmdHistory = new ArrayList<>();

    private float currentFontSp = 13f;
    private TerminalSessionManager.ColorScheme currentScheme = TerminalSessionManager.ColorScheme.DARK_GITHUB;
    private boolean stickyCtrl = false;
    private boolean stickyAlt = false;
    private boolean stickyShift = false;
    private int historyCursor = -1;

    private LinearLayout tabBar;
    private FrameLayout termHost;
    private FrameLayout secondaryHost;
    static final int OPS_DRAWER_WIDTH_DP = 260;
    static final int ENV_DOT_UML = 0xff30d158;
    static final int ENV_DOT_DOCKER = 0xff0a84ff;
    static final int ENV_DOT_DEBIAN = 0xffbf5af2;
    static final int ENV_DOT_ROOT = 0xffff9f0a;
    static final int ENV_DOT_SSH = 0xff8b949e;

    /** v7.0-M4 5-color terminal environment dot palette (green=UML, blue=Docker, purple=Debian, amber=Root, gray=SSH). */
    static int envDotColor(TerminalSessionManager.Kind kind) {
        if (kind == null) return ENV_DOT_SSH;
        switch (kind) {
            case HOST: return ENV_DOT_UML;
            case EXEC:
            case PODMAN_EXEC: return ENV_DOT_DOCKER;
            case DEBIAN_CHROOT: return ENV_DOT_DEBIAN;
            case ANDROID_ROOT: return ENV_DOT_ROOT;
            case SSH:
            case ANDROID_SHELL:
            default: return ENV_DOT_SSH;
        }
    }

    static boolean shouldUseBottomSheetOpsDrawer(int screenWidthDp) {
        return screenWidthDp < 720;
    }

    static String[] opsDrawerTabs() {
        return new String[]{"保存会话", "快捷命令", "搜索高亮"};
    }

    static boolean shouldShowTabCloseButton(int tabCount) {
        return tabCount > 1;
    }

    private InspectorDrawer inspectorDrawer;
    private java.io.File nodeHomeDir;
    private Runnable onOpenRemoteCluster;
    private java.util.function.Supplier<Arm64BuildWorkflow.BuildNode> activeNodeSupplier;
    private java.util.function.BiConsumer<Arm64BuildWorkflow.BuildNode, Runnable> nodeAuthRequester;

    void setClusterCallbacks(java.io.File homeDir, Runnable onOpenRemoteCluster) {
        this.nodeHomeDir = homeDir;
        this.onOpenRemoteCluster = onOpenRemoteCluster;
    }

    void setActiveNodeSupplier(java.util.function.Supplier<Arm64BuildWorkflow.BuildNode> supplier) {
        this.activeNodeSupplier = supplier;
    }

    void setNodeAuthRequester(java.util.function.BiConsumer<Arm64BuildWorkflow.BuildNode, Runnable> requester) {
        this.nodeAuthRequester = requester;
    }

    void syncActiveNode() {
        refreshTabStripAndStatus();
        if (opsActiveTab == 0) refreshSessionDrawer();
    }
    private View splitDivider;
    private View opsDrawerDivider;
    private LinearLayout sessionDrawer;
    private LinearLayout opsDrawerHost;
    private Button opsToggleBtn;
    private int opsActiveTab = 0; // 0=保存会话, 1=快捷命令, 2=搜索高亮
    private LinearLayout searchBar;
    private EditText searchInput;
    private TextView searchCountTv;
    private HorizontalScrollView extraKeysScroll;
    private HorizontalScrollView quickCmdScroll;
    private LinearLayout quickCmdBar;
    private Button modeSwitchBtn;
    private Button splitBtn;
    private Button broadcastBtn;
    private TextView statusBadge;
    private Button ctrlModBtn, altModBtn, shiftModBtn;
    private LinearLayout inputRow;
    private EditText cmdInput;

    void setInspectorDrawer(InspectorDrawer drawer) {
        this.inspectorDrawer = drawer;
    }

    void onConfigurationChanged() {
        if (sessionDrawer != null && UiKit.isCompact(activity) && sessionDrawer.getVisibility() == View.VISIBLE) {
            sessionDrawer.setVisibility(View.GONE);
            if (opsDrawerDivider != null) opsDrawerDivider.setVisibility(View.GONE);
            updateOpsToggleStyle(false);
        }
    }

    private final List<XshellStore.SavedSession> savedSessions = new ArrayList<>();
    private final List<XshellStore.QuickCommand> quickCommands = new ArrayList<>();
    private final List<Integer> searchHits = new ArrayList<>();
    private int searchHitIdx = -1;
    private boolean splitMode = false;
    private int primarySessionId = -1;
    private int secondarySessionId = -1;
    private boolean broadcastMode = false;
    private boolean showQuickBar = false;
    private boolean highlightEnabled = true;

    TerminalTabsUi(Activity activity, ThemePalette p, android.content.SharedPreferences prefs,
                   ExecutorService bg, Handler ui, RootManager.StateController rootController) {
        this.activity = activity;
        this.p = p;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.rootController = rootController != null ? rootController : new RootManager.StateController();
        loadXshellPrefs();
    }

    private void loadXshellPrefs() {
        String rawS = prefs != null ? prefs.getString(XshellStore.PREF_SAVED_SESSIONS, "") : "";
        String rawQ = prefs != null ? prefs.getString(XshellStore.PREF_QUICK_COMMANDS, "") : "";
        highlightEnabled = prefs == null || prefs.getBoolean(XshellStore.PREF_HIGHLIGHT_ENABLED, true);
        savedSessions.clear();
        savedSessions.addAll(XshellStore.decodeSessions(rawS));
        quickCommands.clear();
        quickCommands.addAll(XshellStore.decodeQuickCommands(rawQ));
    }

    private void saveXshellSessions() {
        if (prefs != null) {
            prefs.edit().putString(XshellStore.PREF_SAVED_SESSIONS, XshellStore.encodeSessions(savedSessions)).apply();
        }
    }

    private void saveXshellQuickCommands() {
        if (prefs != null) {
            prefs.edit().putString(XshellStore.PREF_QUICK_COMMANDS, XshellStore.encodeQuickCommands(quickCommands)).apply();
        }
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff0d1117);

        // v7.0-M4 Unified Top Bar: [5-Color Env Tabs +] [Status] [广播] [分屏] [查找] [键盘] [运维] [⋮]
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xff0d1117);
        topBar.setPadding(UiKit.dp(activity, 6), UiKit.dp(activity, 4), UiKit.dp(activity, 6), UiKit.dp(activity, 4));

        HorizontalScrollView tabScroll = new HorizontalScrollView(activity);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabBar = new LinearLayout(activity);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabScroll.addView(tabBar);
        topBar.addView(tabScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = UiKit.badge(activity, "未连接", 0xff8b949e, 0xff161b22);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        statusBadge.setOnClickListener(v -> {
            TerminalSessionManager.SessionMeta active = mgr.activeSession();
            if (active != null && active.state != TerminalSessionManager.ConnState.CONNECTED) {
                reconnectActive();
            }
        });
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = UiKit.dp(activity, 4);
        stLp.rightMargin = UiKit.dp(activity, 4);
        topBar.addView(statusBadge, stLp);

        broadcastBtn = createFlatTermKey("广播", false);
        broadcastBtn.setVisibility(View.GONE);
        broadcastBtn.setOnClickListener(v -> toggleBroadcastMode());
        topBar.addView(broadcastBtn, UiKit.gapEnd(activity, 4));

        splitBtn = createFlatTermKey("分屏", false);
        splitBtn.setOnClickListener(v -> toggleSplitView());
        topBar.addView(splitBtn, UiKit.gapEnd(activity, 4));

        Button findBtn = createFlatTermKey("查找", false);
        findBtn.setOnClickListener(v -> toggleSearchBar());
        topBar.addView(findBtn, UiKit.gapEnd(activity, 4));

        Button kbBtn = createFlatTermKey("键盘", false);
        kbBtn.setOnClickListener(v -> {
            TerminalView tv = activeTerminalView();
            if (tv != null) tv.showSoftKeyboard();
        });
        topBar.addView(kbBtn, UiKit.gapEnd(activity, 4));

        opsToggleBtn = createFlatTermKey("运维", false);
        opsToggleBtn.setContentDescription("终端运维抽屉");
        opsToggleBtn.setOnClickListener(v -> toggleSessionDrawer());
        topBar.addView(opsToggleBtn, UiKit.gapEnd(activity, 4));

        Button moreBtn = createFlatTermKey("⋮", false);
        moreBtn.setContentDescription("更多终端操作");
        moreBtn.setOnClickListener(v -> showTerminalOverflowMenu());
        topBar.addView(moreBtn);

        page.addView(topBar);

        View topLine = new View(activity);
        topLine.setBackgroundColor(0xff21262d);
        page.addView(topLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1)));

        // v4.6 Inline Scrollback Search Bar (collapsed by default)
        searchBar = new LinearLayout(activity);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setBackgroundColor(0xff101820);
        searchBar.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 8), UiKit.dp(activity, 4));
        searchBar.setVisibility(View.GONE);

        searchInput = new EditText(activity);
        searchInput.setHint("在当前终端回滚历史中搜索关键词…");
        searchInput.setTextColor(0xfff0f6fc);
        searchInput.setHintTextColor(0xff6e7681);
        searchInput.setTypeface(Typeface.MONOSPACE);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        searchInput.setSingleLine(true);
        searchInput.setBackground(UiKit.roundBg(0xff161b22, UiKit.dp(activity, 4), 0xff30363d, UiKit.dp(activity, 1)));
        searchInput.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 8), UiKit.dp(activity, 4));
        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { runTerminalSearch(s.toString()); }
        });
        searchBar.addView(searchInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        searchCountTv = UiKit.text(activity, "0/0", 11, 0xff8b949e, false);
        searchCountTv.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scLp.leftMargin = UiKit.dp(activity, 6);
        scLp.rightMargin = UiKit.dp(activity, 6);
        searchBar.addView(searchCountTv, scLp);

        Button prevMatchBtn = createFlatTermKey("▲", false);
        prevMatchBtn.setOnClickListener(v -> stepSearchHit(-1));
        searchBar.addView(prevMatchBtn, UiKit.gapEnd(activity, 4));

        Button nextMatchBtn = createFlatTermKey("▼", false);
        nextMatchBtn.setOnClickListener(v -> stepSearchHit(1));
        searchBar.addView(nextMatchBtn, UiKit.gapEnd(activity, 4));

        Button closeSearchBtn = createFlatTermKey("×", false);
        closeSearchBtn.setOnClickListener(v -> toggleSearchBar());
        searchBar.addView(closeSearchBtn);
        page.addView(searchBar);

        // v7.0-M4 Workspace Row: [Primary Pane | Split Divider | Secondary Pane | Right 260dp Ops Drawer]
        LinearLayout workspaceRow = new LinearLayout(activity);
        workspaceRow.setOrientation(LinearLayout.HORIZONTAL);
        workspaceRow.setBackgroundColor(0xff0d1117);

        // Primary terminal canvas
        termHost = new FrameLayout(activity);
        termHost.setBackgroundColor(0xff0d1117);
        workspaceRow.addView(termHost, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        // Split divider + Secondary terminal canvas (hidden unless Split View is active)
        splitDivider = new View(activity);
        splitDivider.setBackgroundColor(0xff30363d);
        splitDivider.setVisibility(View.GONE);
        workspaceRow.addView(splitDivider, new LinearLayout.LayoutParams(UiKit.dp(activity, 2), LinearLayout.LayoutParams.MATCH_PARENT));

        secondaryHost = new FrameLayout(activity);
        secondaryHost.setBackgroundColor(0xff0d1117);
        secondaryHost.setVisibility(View.GONE);
        workspaceRow.addView(secondaryHost, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        // v7.0-M4 Right-side collapsible 260dp Ops Drawer (Landscape inline; Portrait uses InspectorDrawer BottomSheet)
        opsDrawerDivider = new View(activity);
        opsDrawerDivider.setBackgroundColor(0xff30363d);
        opsDrawerDivider.setVisibility(View.GONE);
        workspaceRow.addView(opsDrawerDivider, new LinearLayout.LayoutParams(UiKit.dp(activity, 1), LinearLayout.LayoutParams.MATCH_PARENT));

        sessionDrawer = new LinearLayout(activity);
        sessionDrawer.setOrientation(LinearLayout.VERTICAL);
        sessionDrawer.setBackgroundColor(0xff11161e);
        sessionDrawer.setVisibility(View.GONE);

        LinearLayout drawerHeader = new LinearLayout(activity);
        drawerHeader.setOrientation(LinearLayout.HORIZONTAL);
        drawerHeader.setGravity(Gravity.CENTER_VERTICAL);
        drawerHeader.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 8), UiKit.dp(activity, 7));
        TextView dhTitle = UiKit.text(activity, "终端运维抽屉", 12, 0xfff0f6fc, true);
        drawerHeader.addView(dhTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button closeDrawerBtn = createFlatTermKey("×", false);
        closeDrawerBtn.setOnClickListener(v -> toggleSessionDrawer());
        drawerHeader.addView(closeDrawerBtn);
        sessionDrawer.addView(drawerHeader);

        View dhLine = new View(activity);
        dhLine.setBackgroundColor(0xff21262d);
        sessionDrawer.addView(dhLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1)));

        opsDrawerHost = new LinearLayout(activity);
        opsDrawerHost.setOrientation(LinearLayout.VERTICAL);
        sessionDrawer.addView(opsDrawerHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        refreshSessionDrawer();

        LinearLayout.LayoutParams drawerLp = new LinearLayout.LayoutParams(UiKit.dp(activity, OPS_DRAWER_WIDTH_DP), LinearLayout.LayoutParams.MATCH_PARENT);
        workspaceRow.addView(sessionDrawer, drawerLp);

        page.addView(workspaceRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        View botLine = new View(activity);
        botLine.setBackgroundColor(0xff21262d);
        page.addView(botLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1)));

        // v4.6 Switchable Bottom Strip: [快捷命令/按键栏] + (Linux Extra-Keys Bar OR Xshell Quick Command Bar)
        LinearLayout bottomStrip = new LinearLayout(activity);
        bottomStrip.setOrientation(LinearLayout.HORIZONTAL);
        bottomStrip.setGravity(Gravity.CENTER_VERTICAL);
        bottomStrip.setBackgroundColor(0xff0b1016);
        bottomStrip.setPadding(UiKit.dp(activity, 6), UiKit.dp(activity, 4), UiKit.dp(activity, 6), UiKit.dp(activity, 4));

        modeSwitchBtn = createFlatTermKey("快捷命令", false);
        modeSwitchBtn.setOnClickListener(v -> toggleQuickCommandBar());
        bottomStrip.addView(modeSwitchBtn, UiKit.gapEnd(activity, 5));

        extraKeysScroll = new HorizontalScrollView(activity);
        extraKeysScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        addSpecialKeyBtn(bar, "ESC", "ESC", false);
        addSpecialKeyBtn(bar, "TAB", "TAB", true);

        ctrlModBtn = createFlatTermKey("CTRL", false);
        ctrlModBtn.setOnClickListener(v -> { stickyCtrl = !stickyCtrl; refreshModifierButtons(); });
        bar.addView(ctrlModBtn, UiKit.gapEnd(activity, 4));

        altModBtn = createFlatTermKey("ALT", false);
        altModBtn.setOnClickListener(v -> { stickyAlt = !stickyAlt; refreshModifierButtons(); });
        bar.addView(altModBtn, UiKit.gapEnd(activity, 4));

        shiftModBtn = createFlatTermKey("SHIFT", false);
        shiftModBtn.setOnClickListener(v -> { stickyShift = !stickyShift; refreshModifierButtons(); });
        bar.addView(shiftModBtn, UiKit.gapEnd(activity, 4));

        addSpecialKeyBtn(bar, "↑", "UP", false);
        addSpecialKeyBtn(bar, "↓", "DOWN", false);
        addSpecialKeyBtn(bar, "←", "LEFT", false);
        addSpecialKeyBtn(bar, "→", "RIGHT", false);
        addLiteralKeyBtn(bar, "/");
        addLiteralKeyBtn(bar, "-");
        addLiteralKeyBtn(bar, "|");
        addLiteralKeyBtn(bar, "~");
        addSpecialKeyBtn(bar, "HOME", "HOME", false);
        addSpecialKeyBtn(bar, "END", "END", false);
        addSpecialKeyBtn(bar, "PGUP", "PGUP", false);
        addSpecialKeyBtn(bar, "PGDN", "PGDN", false);
        addSpecialKeyBtn(bar, "^C", "CTRL_C", false);
        addSpecialKeyBtn(bar, "^D", "CTRL_D", false);
        addSpecialKeyBtn(bar, "^Z", "CTRL_Z", false);
        addSpecialKeyBtn(bar, "^L", "CTRL_L", false);

        extraKeysScroll.addView(bar);
        bottomStrip.addView(extraKeysScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        quickCmdScroll = new HorizontalScrollView(activity);
        quickCmdScroll.setHorizontalScrollBarEnabled(false);
        quickCmdScroll.setVisibility(View.GONE);
        quickCmdBar = new LinearLayout(activity);
        quickCmdBar.setOrientation(LinearLayout.HORIZONTAL);
        quickCmdBar.setGravity(Gravity.CENTER_VERTICAL);
        quickCmdScroll.addView(quickCmdBar);
        bottomStrip.addView(quickCmdScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        refreshQuickCommandBar();

        page.addView(bottomStrip);

        // Optional command input bar (collapsed by default; tap terminal canvas directly to type)
        inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(0xff101820);
        inputRow.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 5), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
        inputRow.setVisibility(View.GONE);

        Button prevHistBtn = createFlatTermKey("▲", false);
        prevHistBtn.setOnClickListener(v -> stepHistory(1));
        inputRow.addView(prevHistBtn, UiKit.gapEnd(activity, 4));

        Button nextHistBtn = createFlatTermKey("▼", false);
        nextHistBtn.setOnClickListener(v -> stepHistory(-1));
        inputRow.addView(nextHistBtn, UiKit.gapEnd(activity, 6));

        cmdInput = new EditText(activity);
        cmdInput.setHint("$ 输入整行命令回车执行…");
        cmdInput.setTextColor(0xffc9d1d9);
        cmdInput.setHintTextColor(0xff6e7681);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        cmdInput.setBackground(UiKit.roundBg(0xff161b22, UiKit.dp(activity, 5), 0xff30363d, UiKit.dp(activity, 1)));
        cmdInput.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 6), UiKit.dp(activity, 10), UiKit.dp(activity, 6));

        Runnable sendInput = () -> {
            String cmd = cmdInput.getText().toString();
            cmdInput.setText("");
            historyCursor = -1;
            if ((stickyCtrl || stickyAlt || stickyShift) && cmd.length() == 1) {
                String seq = TerminalSessionManager.encodeModifierChar(cmd.charAt(0), stickyCtrl, stickyAlt, stickyShift);
                clearStickyModifiers();
                sendRawToActive(seq);
                return;
            }
            if (!cmd.trim().isEmpty()) recordHistory(cmd.trim());
            sendRawToActive(cmd + "\r");
        };
        cmdInput.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                sendInput.run();
                return true;
            }
            return false;
        });
        inputRow.addView(cmdInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button sendBtn = createFlatTermKey("发送", true);
        sendBtn.setOnClickListener(v -> sendInput.run());
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sendLp.leftMargin = UiKit.dp(activity, 6);
        inputRow.addView(sendBtn, sendLp);

        page.addView(inputRow);
        return page;
    }

    private Button createFlatTermKey(String label, boolean accent) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setTypeface(Typeface.MONOSPACE, accent ? Typeface.BOLD : Typeface.NORMAL);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTextColor(accent ? 0xff7ee787 : 0xffc9d1d9);
        b.setBackground(UiKit.roundBg(accent ? 0xff132a1e : 0xff161b22, UiKit.dp(activity, 4),
                accent ? 0xff238636 : 0xff30363d, UiKit.dp(activity, 1)));
        b.setMinWidth(UiKit.dp(activity, 40));
        b.setMinimumWidth(UiKit.dp(activity, 40));
        b.setMinHeight(UiKit.dp(activity, 34));
        b.setMinimumHeight(UiKit.dp(activity, 34));
        b.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5), UiKit.dp(activity, 10), UiKit.dp(activity, 5));
        return b;
    }

    private void addLiteralKeyBtn(LinearLayout bar, String literal) {
        Button kb = createFlatTermKey(literal, false);
        kb.setOnClickListener(v -> sendRawToActive(literal));
        bar.addView(kb, UiKit.gapEnd(activity, 4));
    }

    private void addSpecialKeyBtn(LinearLayout bar, String label, String keyName, boolean accent) {
        Button kb = createFlatTermKey(label, accent);
        kb.setOnClickListener(v -> {
            boolean c = stickyCtrl, a = stickyAlt, s = stickyShift;
            if ("CTRL_C".equals(keyName) || "CTRL_D".equals(keyName)
                    || "CTRL_Z".equals(keyName) || "CTRL_L".equals(keyName)) {
                c = false; a = false; s = false;
            }
            TerminalSessionManager.SessionMeta activeMeta = mgr.activeSession();
            TerminalView activeTv = activeMeta != null ? views.get(activeMeta.id) : null;
            boolean decckm = activeTv != null && activeTv.isAppCursorKeys();
            String seq = TerminalSessionManager.encodeSpecialKey(keyName, c, a, s, decckm);
            clearStickyModifiers();
            sendRawToActive(seq);
        });
        bar.addView(kb, UiKit.gapEnd(activity, 4));
    }

    private void refreshModifierButtons() {
        applyModStyle(ctrlModBtn, stickyCtrl);
        applyModStyle(altModBtn, stickyAlt);
        applyModStyle(shiftModBtn, stickyShift);
    }

    private void applyModStyle(Button btn, boolean active) {
        if (btn == null) return;
        btn.setTextColor(active ? 0xffffffff : 0xffc9d1d9);
        btn.setBackground(UiKit.roundBg(active ? 0xff1f6feb : 0xff161b22, UiKit.dp(activity, 4),
                active ? 0xff388bfd : 0xff30363d, UiKit.dp(activity, 1)));
    }

    private void clearStickyModifiers() {
        if (stickyCtrl || stickyAlt || stickyShift) {
            stickyCtrl = false;
            stickyAlt = false;
            stickyShift = false;
            refreshModifierButtons();
        }
    }

    private void stepHistory(int delta) {
        if (cmdHistory.isEmpty() || cmdInput == null) return;
        if (delta > 0) {
            historyCursor = Math.min(cmdHistory.size() - 1, historyCursor + 1);
        } else {
            historyCursor = Math.max(-1, historyCursor - 1);
        }
        if (historyCursor < 0) {
            cmdInput.setText("");
        } else {
            String h = cmdHistory.get(historyCursor);
            cmdInput.setText(h);
            cmdInput.setSelection(h.length());
        }
    }

    void onTerminalTabShown() {
        if (mgr.count() == 0) {
            if (GuestService.canSend()) {
                openSession(TerminalSessionManager.Kind.HOST, null, "", true);
            } else {
                openSession(TerminalSessionManager.Kind.ANDROID_SHELL, null, "", true);
            }
            return;
        }
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active != null && TerminalSessionManager.requiresUml(active.kind)
                && active.state == TerminalSessionManager.ConnState.DISCONNECTED
                && GuestService.canSend()) {
            connectSession(active.id, active.initCommand.isEmpty() ? null : active.initCommand);
        } else {
            refreshTabStripAndStatus();
        }
    }

    void openNativeSshSession(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd) {
        if (node == null || node.isLocal()) {
            promptSshSession();
            return;
        }
        String label = (title == null || title.trim().isEmpty()) ? ("SSH: " + node.name) : title.trim();
        TerminalSessionManager.SessionMeta meta = mgr.createSession(
                TerminalSessionManager.Kind.SSH, label, initialCmd == null ? "" : initialCmd);
        if (meta == null) {
            Toast.makeText(activity, "已达终端会话上限（" + TerminalSessionManager.MAX_SESSIONS + "），请先关闭不用的标签", Toast.LENGTH_SHORT).show();
            return;
        }
        nativeSshNodes.put(meta.id, node);
        ensureViewFor(meta);
        showSession(meta.id);
        connectNativeSsh(meta.id, node, initialCmd);
    }

    private void connectNativeSsh(int id, Arm64BuildWorkflow.BuildNode node, String initialCmd) {
        TerminalWriteQueue oldW = writeQueues.remove(id);
        if (oldW != null) oldW.close();
        NativeSshManager.NativeSshShellSession oldN = nativeSshSessions.remove(id);
        if (oldN != null) bg.execute(oldN::close);
        PtyClient.PtySession oldP = ptys.remove(id);
        if (oldP != null) bg.execute(oldP::close);
        LocalShellSession oldL = localShells.remove(id);
        if (oldL != null) bg.execute(oldL::close);

        TerminalView tv = views.get(id);
        int cols = tv == null ? 96 : Math.max(40, tv.getCols());
        int rows = tv == null ? 26 : Math.max(12, tv.getRows());
        final long gen = genCounter.incrementAndGet();
        sessionGenerations.put(id, gen);
        mgr.setState(id, TerminalSessionManager.ConnState.CONNECTING);
        refreshTabStripAndStatus();

        bg.execute(() -> {
            try {
                NativeSshManager.NativeSshShellSession shell = NativeSshManager.shared().openShell(
                        node, cols, rows, initialCmd,
                        new NativeSshManager.ShellListener() {
                            @Override public void onData(byte[] data, int length) {
                                Long curGen = sessionGenerations.get(id);
                                if (curGen == null || curGen != gen) return;
                                byte[] copy = Arrays.copyOf(data, length);
                                ui.post(() -> {
                                    TerminalView v = views.get(id);
                                    if (v != null) v.feed(copy, copy.length);
                                });
                            }
                            @Override public void onClose() {
                                Long curGen = sessionGenerations.get(id);
                                if (curGen == null || curGen != gen) return;
                                ui.post(() -> {
                                    nativeSshSessions.remove(id);
                                    TerminalWriteQueue wq = writeQueues.remove(id);
                                    if (wq != null) wq.close();
                                    mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
                                    refreshTabStripAndStatus();
                                });
                            }
                        });
                Long curGen = sessionGenerations.get(id);
                if (curGen == null || curGen != gen) {
                    shell.close();
                    return;
                }
                nativeSshSessions.put(id, shell);
                TerminalSessionManager.SessionMeta curMeta = mgr.findById(id);
                String idLabel = curMeta != null ? curMeta.identityLabel() : ("SSH:" + node.name);
                writeQueues.put(id, new TerminalWriteQueue(id, gen, idLabel, false, shell));
                ui.post(() -> {
                    mgr.setState(id, TerminalSessionManager.ConnState.CONNECTED);
                    refreshTabStripAndStatus();
                    TerminalView v = views.get(id);
                    if (v != null) v.requestFocus();
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                ui.post(() -> {
                    mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
                    refreshTabStripAndStatus();
                    TerminalView v = views.get(id);
                    if (v != null) {
                        byte[] errBytes = ("\u001b[31m[SSH 直连失败] " + msg + "\u001b[0m\r\n").getBytes(StandardCharsets.UTF_8);
                        v.feed(errBytes, errBytes.length);
                    }
                });
            }
        });
    }

    void openSshSession(String title, String sshCommand) {
        if (sshCommand == null || sshCommand.trim().isEmpty()) {
            promptSshSession();
            return;
        }
        String label = (title == null || title.trim().isEmpty()) ? "SSH 远程会话" : title.trim();
        openSession(TerminalSessionManager.Kind.SSH, label, sshCommand, true);
    }

    void openCommand(String command) {
        if (command == null || command.trim().isEmpty()) {
            onTerminalTabShown();
            return;
        }
        TerminalSessionManager.Kind kind = TerminalSessionManager.detectKindForCommand(command);
        String target = TerminalSessionManager.extractExecTarget(command);
        if (kind == TerminalSessionManager.Kind.EXEC && target != null) {
            openSession(TerminalSessionManager.Kind.EXEC, "Docker: " + target, command, true);
            return;
        }
        if (kind == TerminalSessionManager.Kind.PODMAN_EXEC && target != null) {
            openSession(TerminalSessionManager.Kind.PODMAN_EXEC, "Podman: " + target, command, true);
            return;
        }
        if (kind == TerminalSessionManager.Kind.SSH) {
            openSession(TerminalSessionManager.Kind.SSH, null, command, true);
            return;
        }
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null || !TerminalSessionManager.requiresUml(active.kind)) {
            openSession(TerminalSessionManager.Kind.HOST, null, command, true);
            return;
        }
        PtyClient.PtySession s = ptys.get(active.id);
        if (s != null && !s.isClosed()) {
            bg.execute(() -> s.write(command + "\n"));
        } else {
            connectSession(active.id, command);
        }
    }

    /** Close only UML-dependent PTY sessions (called when UML stops/restarts so Android Shell stays alive). */
    void closeUmlSessions() {
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            if (!TerminalSessionManager.requiresUml(m.kind)) continue;
            PtyClient.PtySession s = ptys.remove(m.id);
            if (s != null) bg.execute(s::close);
            mgr.setState(m.id, TerminalSessionManager.ConnState.DISCONNECTED);
        }
        refreshTabStripAndStatus();
    }

    void closeAllSessions() {
        final List<PtyClient.PtySession> ptySnap = new ArrayList<>(ptys.values());
        ptys.clear();
        final List<LocalShellSession> localSnap = new ArrayList<>(localShells.values());
        localShells.clear();
        final List<NativeSshManager.NativeSshShellSession> sshSnap = new ArrayList<>(nativeSshSessions.values());
        nativeSshSessions.clear();
        if (!ptySnap.isEmpty() || !localSnap.isEmpty() || !sshSnap.isEmpty()) {
            Thread cleanup = new Thread(() -> {
                for (PtyClient.PtySession s : ptySnap) {
                    try { s.close(); } catch (Throwable ignored) {}
                }
                for (LocalShellSession ls : localSnap) {
                    try { ls.close(); } catch (Throwable ignored) {}
                }
                for (NativeSshManager.NativeSshShellSession nss : sshSnap) {
                    try { nss.close(); } catch (Throwable ignored) {}
                }
            }, "u39-tty-cleanup");
            cleanup.setDaemon(true);
            cleanup.start();
        }
        for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
            mgr.setState(m.id, TerminalSessionManager.ConnState.DISCONNECTED);
        }
        refreshTabStripAndStatus();
    }

    private void showNewTerminalDialog() {
        if (mgr.count() >= TerminalSessionManager.MAX_SESSIONS) {
            Toast.makeText(activity, "最多同时打开 " + TerminalSessionManager.MAX_SESSIONS + " 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean vmRunning = GuestService.canSend();
        final RootManager.RootSnapshot rootSnap = rootController.getCurrent();
        final boolean hasSu = rootSnap != null && rootSnap.primaryBackend != RootManager.Backend.NONE;

        ScrollView sv = new ScrollView(activity);
        sv.setBackgroundColor(p.BG);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        // Top live status strip
        LinearLayout strip = new LinearLayout(activity);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.addView(UiKit.badge(activity, "会话 " + mgr.count() + "/" + TerminalSessionManager.MAX_SESSIONS,
                p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(activity, 6));
        int vmCol = vmRunning ? p.SUCCESS : p.WARN;
        strip.addView(UiKit.badge(activity, vmRunning ? "UML 运行中" : "UML 已关机",
                vmCol, UiKit.withAlpha(vmCol, 28)), UiKit.gapEnd(activity, 6));
        int rCol = hasSu ? p.WARN : p.MUTED;
        strip.addView(UiKit.badge(activity, hasSu ? "Root 已检测" : "纯沙箱模式",
                rCol, UiKit.withAlpha(rCol, 28)));
        body.addView(UiKit.scrollableRow(activity, strip), UiKit.gapBottom(activity, 12));

        final android.app.AlertDialog[] dlgRef = new android.app.AlertDialog[1];

        // Group 1: Local UML & Containers
        body.addView(UiKit.text(activity, "本机 Linux 与容器环境", 11, p.MUTED, true), UiKit.gapBottom(activity, 6));
        body.addView(buildPickerCard(ENV_DOT_UML, "UML Linux 客体终端",
                "Alpine 客体内部 Root · 真正 PTY",
                vmRunning ? "运行中" : "需启动 UML", vmRunning ? p.SUCCESS : p.WARN, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openSession(TerminalSessionManager.Kind.HOST, null, "", true);
                }), UiKit.gapBottom(activity, 6));
        body.addView(buildPickerCard(ENV_DOT_DOCKER, "Docker 容器交互",
                "docker exec -it · 进入运行中的容器终端",
                vmRunning ? "就绪" : "需启动 UML", vmRunning ? p.INFO : p.MUTED, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    promptContainerExec(TerminalSessionManager.Kind.EXEC, "docker");
                }), UiKit.gapBottom(activity, 6));
        body.addView(buildPickerCard(ENV_DOT_DOCKER, "Podman 容器交互",
                "podman exec -it · 进入 Podman 容器终端",
                vmRunning ? "就绪" : "需启动 UML", vmRunning ? p.INFO : p.MUTED, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    promptContainerExec(TerminalSessionManager.Kind.PODMAN_EXEC, "podman");
                }), UiKit.gapBottom(activity, 12));

        // Group 2: Android Host & Debian Chroot
        body.addView(UiKit.text(activity, "Android 宿主与 Chroot（无需启动 UML）", 11, p.MUTED, true), UiKit.gapBottom(activity, 6));
        body.addView(buildPickerCard(ENV_DOT_SSH, "Android 普通终端",
                "当前应用 UID · 随时可用",
                "免 Root", p.SUCCESS, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openSession(TerminalSessionManager.Kind.ANDROID_SHELL, null, "", true);
                }), UiKit.gapBottom(activity, 6));
        body.addView(buildPickerCard(ENV_DOT_ROOT, "Android 宿主 Root 终端",
                "经 RootManager 授权 · 宿主机身份（与 UML 隔离）",
                hasSu ? "需授权" : "未检测 su", hasSu ? p.WARN : p.MUTED, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    confirmAndOpenHostRoot(TerminalSessionManager.Kind.ANDROID_ROOT);
                }), UiKit.gapBottom(activity, 6));
        body.addView(buildPickerCard(ENV_DOT_DEBIAN, "Debian 13 Chroot 终端",
                EnvironmentHub.DEBIAN_ROOT_PATH + " · 独立 Debian 用户空间",
                hasSu ? "需授权" : "未检测 su", hasSu ? p.WARN : p.MUTED, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    confirmAndOpenHostRoot(TerminalSessionManager.Kind.DEBIAN_CHROOT);
                }), UiKit.gapBottom(activity, 12));

        // Group 3: Cluster SSH Nodes (Native JSch direct)
        body.addView(UiKit.text(activity, "远端 SSH 集群节点（原生 JSch 直连 · 免启动 UML）", 11, p.MUTED, true),
                UiKit.gapBottom(activity, 6));
        List<Arm64BuildWorkflow.BuildNode> remotes = new ArrayList<>();
        if (nodeHomeDir != null) {
            try {
                for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(nodeHomeDir).listNodes()) {
                    if (ClusterContext.isRemote(n)) remotes.add(n);
                }
            } catch (Exception ignored) { }
        }
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            boolean pub = ClusterStateStore.classifyHost(n.host) == ClusterStateStore.NetworkScope.PUBLIC;
            body.addView(buildPickerCard(pub ? p.INFO : p.SUCCESS, n.name,
                    n.sshUser + "@" + n.host + ":" + n.sshPort,
                    pub ? "公网" : "内网", pub ? p.INFO : p.SUCCESS, () -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        Runnable launch = () -> openNativeSshSession(n, "SSH: " + n.name, "");
                        if (nodeAuthRequester != null) nodeAuthRequester.accept(n, launch);
                        else launch.run();
                    }), UiKit.gapBottom(activity, 6));
        }
        body.addView(buildPickerCard(ENV_DOT_SSH, "+ 自定义 SSH 连接",
                "经 UML PTY 手动输入 user@host 或 -p 端口",
                "SSH", p.MUTED, () -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    promptSshSession();
                }));

        sv.addView(body);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("新建终端会话")
                .setView(sv)
                .setNegativeButton("取消", null)
                .create();
        dlgRef[0] = dlg;
        dlg.show();
    }

    private View buildPickerCard(int dotColor, String title, String subtitle,
                                 String badgeText, int badgeColor, Runnable onClick) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        card.addView(UiKit.dot(activity, dotColor, 9, 10));

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = UiKit.text(activity, title, 12, p.FG, true);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleRow.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(UiKit.badge(activity, badgeText, badgeColor, UiKit.withAlpha(badgeColor, 28)));
        col.addView(titleRow);

        TextView sub = UiKit.text(activity, subtitle, 10, p.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(sub, UiKit.gapTop(activity, 2));

        card.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    void openDebianChrootTab() {
        confirmAndOpenHostRoot(TerminalSessionManager.Kind.DEBIAN_CHROOT);
    }

    private void confirmAndOpenHostRoot(TerminalSessionManager.Kind kind) {
        boolean isDebian = kind == TerminalSessionManager.Kind.DEBIAN_CHROOT;
        String title = isDebian ? "进入 Debian Chroot 终端" : "打开 Android 宿主 Root 终端";
        String msg = isDebian
                ? "将通过 RootManager 检测到的当前 SU 后端进入 " + EnvironmentHub.DEBIAN_ROOT_PATH + "。\n"
                + "注意：此操作使用 Android 宿主 Root 权限（与 UML 客体 Root 严格隔离），首次可能触发 Root 管理器授权弹窗。"
                : "将通过 RootManager 检测到的当前 SU 后端打开 Android 宿主 Root 终端。\n"
                + "注意：此终端操作宿主机 Android（并非 UML 客体内部 Root），首次可能触发 Root 管理器授权弹窗。";
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("确认打开", (d, w) -> openSession(kind, null, "", true))
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptContainerExec(TerminalSessionManager.Kind kind, String runtime) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 10));
        body.addView(UiKit.text(activity, "将在 UML PTY 中执行：" + runtime + " exec -it <容器> sh（优先 bash）",
                11, p.MUTED, false), UiKit.gapBottom(activity, 8));

        EditText et = UiKit.input(activity, p, "输入容器名称或 ID（例如 nginx / alpine）", true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        body.addView(et);

        LinearLayout chipsBox = new LinearLayout(activity);
        chipsBox.setOrientation(LinearLayout.VERTICAL);
        chipsBox.setVisibility(View.GONE);
        TextView chipsTitle = UiKit.text(activity, "运行中的容器（点击填入）", 10, p.MUTED, true);
        LinearLayout chipsRow = new LinearLayout(activity);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsBox.addView(chipsTitle, UiKit.gapBottom(activity, 4));
        chipsBox.addView(UiKit.scrollableRow(activity, chipsRow));
        body.addView(chipsBox, UiKit.gapTop(activity, 10));

        if (GuestService.canSend()) {
            String tok = GuestService.sessionToken;
            bg.execute(() -> {
                PtyClient.ExecResult r = PtyClient.exec(tok,
                        runtime + " ps --format '{{.Names}}' 2>/dev/null", 4000, null);
                if (r.output == null || r.output.trim().isEmpty()) return;
                List<String> names = new ArrayList<>();
                for (String ln : r.output.split("\\r?\\n")) {
                    String t = ln.trim().replaceAll("[^A-Za-z0-9_.-]", "");
                    if (!t.isEmpty()) names.add(t);
                }
                if (names.isEmpty()) return;
                ui.post(() -> {
                    chipsRow.removeAllViews();
                    for (String nm : names) {
                        Button cb = UiKit.button(activity, p, nm, UiKit.BtnStyle.ACCENT_OUTLINE, true);
                        cb.setOnClickListener(v -> {
                            et.setText(nm);
                            et.setSelection(nm.length());
                        });
                        chipsRow.addView(cb, UiKit.gapEnd(activity, 6));
                    }
                    chipsBox.setVisibility(View.VISIBLE);
                });
            });
        }

        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("打开 " + runtime + " 容器交互终端")
                .setView(body)
                .setPositiveButton("连接", (d, w) -> {
                    String name = et.getText().toString().trim().replaceAll("[^A-Za-z0-9_.-]", "");
                    if (name.isEmpty()) {
                        Toast.makeText(activity, "请输入有效的容器名或 ID", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String cmd = runtime + " exec -it " + name + " sh -c 'command -v bash >/dev/null && exec bash || exec sh'";
                    String label = (kind == TerminalSessionManager.Kind.PODMAN_EXEC ? "Podman: " : "Docker: ") + name;
                    openSession(kind, label, cmd, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptSshSession() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 10));
        body.addView(UiKit.text(activity, "将在 UML PTY 中执行 ssh 连接（建议常用主机直接添加到「集群」使用原生 JSch）",
                11, p.MUTED, false), UiKit.gapBottom(activity, 8));

        EditText et = UiKit.input(activity, p, "例如 root@192.168.1.10 或 -p 2222 user@host", true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        body.addView(et);

        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("新建 SSH 远程主机终端")
                .setView(body)
                .setPositiveButton("连接", (d, w) -> {
                    String target = et.getText().toString().trim();
                    String safeCmd = TerminalSessionManager.buildSafeSshCommand(target);
                    if (safeCmd == null) {
                        Toast.makeText(activity, "请输入合法的 SSH 目标参数（禁止含 Shell 注入符号）", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String label = "SSH: " + (target.length() > 14 ? target.substring(0, 14) + "…" : target);
                    String wrappedCmd = LanClusterManager.buildEnsureSshClientSnippet()
                            + safeCmd.replaceFirst("^ssh ", "u39_ssh_tty ");
                    openSession(TerminalSessionManager.Kind.SSH, label, wrappedCmd, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openSession(TerminalSessionManager.Kind kind, String customTitle, String initCmd, boolean autoConnect) {
        TerminalSessionManager.SessionMeta m = mgr.createSession(kind, customTitle, initCmd);
        if (m == null) {
            Toast.makeText(activity, "最多同时打开 " + TerminalSessionManager.MAX_SESSIONS + " 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        ensureViewFor(m);
        showSession(m.id);
        if (autoConnect) {
            connectSession(m.id, initCmd == null || initCmd.isEmpty() ? null : initCmd);
        }
    }

    private void ensureViewFor(TerminalSessionManager.SessionMeta m) {
        if (views.containsKey(m.id)) return;
        TerminalView tv = new TerminalView(activity);
        tv.setFontSizeSp(currentFontSp);
        tv.setColorScheme(currentScheme);
        tv.setHighlightEnabled(highlightEnabled);
        tv.setAutoCrOnLf(false);
        tv.setSizeListener((c, r) -> {
            NativeSshManager.NativeSshShellSession nss = nativeSshSessions.get(m.id);
            if (nss != null && !nss.isClosed()) bg.execute(() -> nss.resize(c, r));
            PtyClient.PtySession s = ptys.get(m.id);
            if (s != null && !s.isClosed()) bg.execute(() -> s.resize(c, r));
            LocalShellSession ls = localShells.get(m.id);
            if (ls != null && !ls.isClosed()) bg.execute(() -> ls.resize(c, r));
        });
        tv.setFocusListener(() -> {
            if (mgr.activeSession() == null || mgr.activeSession().id != m.id) {
                mgr.selectSession(m.id);
                updatePaneLayouts();
                refreshTabStripAndStatus();
            }
        });
        tv.setTitleListener(oscTitle -> {
            if (oscTitle != null && !oscTitle.isEmpty()) {
                mgr.renameSession(m.id, oscTitle);
                refreshTabStripAndStatus();
            }
        });
        tv.setInputListener(data -> {
            String payload = data;
            if ((stickyCtrl || stickyAlt || stickyShift) && data.length() == 1) {
                payload = TerminalSessionManager.encodeModifierChar(data.charAt(0), stickyCtrl, stickyAlt, stickyShift);
                clearStickyModifiers();
            }
            if (splitMode && broadcastMode) {
                sendRawToActive(payload);
            } else {
                sendRawToSession(m.id, payload);
            }
        });
        tv.setReplyListener(reply -> sendRawToSession(m.id, reply));
        tv.setPasteListener(new TerminalView.PasteListener() {
            @Override public void onPasteText(String text, String source) {
                submitUnifiedPaste(text, source, m.id, splitMode && broadcastMode);
            }
            @Override public void onClipboardPasteRequest(String source) {
                pasteClipboardToActive(source);
            }
        });
        views.put(m.id, tv);
        termHost.addView(tv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void showSession(int id) {
        mgr.selectSession(id);
        if (!splitMode) {
            primarySessionId = id;
        } else if (id != primarySessionId && id != secondarySessionId) {
            primarySessionId = id;
        }
        updatePaneLayouts();
        refreshTabStripAndStatus();
    }

    private void detachFromParent(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    private void updatePaneLayouts() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        int activeId = active != null ? active.id : -1;
        if (!splitMode) {
            if (splitDivider != null) splitDivider.setVisibility(View.GONE);
            if (secondaryHost != null) secondaryHost.setVisibility(View.GONE);
            for (Map.Entry<Integer, TerminalView> e : views.entrySet()) {
                TerminalView tv = e.getValue();
                if (tv.getParent() != termHost) {
                    detachFromParent(tv);
                    termHost.addView(tv, new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                }
                tv.setPaneBorderState(false, false);
                tv.setVisibility(e.getKey() == activeId ? View.VISIBLE : View.GONE);
            }
            return;
        }
        if (!views.containsKey(primarySessionId)) primarySessionId = activeId;
        if (!views.containsKey(secondarySessionId) || secondarySessionId == primarySessionId) {
            secondarySessionId = -1;
            for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
                if (m.id != primarySessionId && views.containsKey(m.id)) {
                    secondarySessionId = m.id;
                    break;
                }
            }
        }
        if (secondarySessionId < 0) {
            splitMode = false;
            broadcastMode = false;
            updateSplitButtons();
            updatePaneLayouts();
            return;
        }
        if (splitDivider != null) splitDivider.setVisibility(View.VISIBLE);
        if (secondaryHost != null) secondaryHost.setVisibility(View.VISIBLE);
        for (Map.Entry<Integer, TerminalView> e : views.entrySet()) {
            int sid = e.getKey();
            TerminalView tv = e.getValue();
            if (sid == primarySessionId) {
                if (tv.getParent() != termHost) {
                    detachFromParent(tv);
                    termHost.addView(tv, new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                }
                tv.setVisibility(View.VISIBLE);
                tv.setPaneBorderState(true, sid == activeId);
            } else if (sid == secondarySessionId) {
                if (tv.getParent() != secondaryHost) {
                    detachFromParent(tv);
                    secondaryHost.addView(tv, new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                }
                tv.setVisibility(View.VISIBLE);
                tv.setPaneBorderState(true, sid == activeId);
            } else {
                tv.setVisibility(View.GONE);
                tv.setPaneBorderState(false, false);
            }
        }
    }

    private void showRenameActiveDialog() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        showRenameDialog(active);
    }

    private void showRenameDialog(TerminalSessionManager.SessionMeta meta) {
        EditText et = new EditText(activity);
        et.setText(meta.title);
        et.setSelection(meta.title.length());
        et.setSingleLine(true);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("重命名终端标签")
                .setMessage("类型：" + TerminalSessionManager.kindLabel(meta.kind) + "（最多 " + TerminalSessionManager.MAX_TITLE_LEN + " 字符）")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    if (mgr.renameSession(meta.id, et.getText().toString())) {
                        refreshTabStripAndStatus();
                    } else {
                        Toast.makeText(activity, "名称不能为空", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void disconnectSessionById(int id) {
        TerminalWriteQueue wq = writeQueues.remove(id);
        if (wq != null) wq.close();
        NativeSshManager.NativeSshShellSession nss = nativeSshSessions.remove(id);
        if (nss != null) bg.execute(nss::close);
        PtyClient.PtySession ps = ptys.remove(id);
        if (ps != null) bg.execute(ps::close);
        LocalShellSession ls = localShells.remove(id);
        if (ls != null) bg.execute(ls::close);
        rootController.unregisterActiveSession(id);
        ui.post(() -> {
            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
            refreshTabStripAndStatus();
        });
    }

    private void disconnectActive() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        disconnectSessionById(active.id);
        Toast.makeText(activity, "已断开当前终端会话，可随时点击「重连」恢复", Toast.LENGTH_SHORT).show();
    }

    private void closeActiveTab() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) return;
        closeTabById(active.id);
    }

    private void closeTabById(int id) {
        TerminalSessionManager.SessionMeta target = mgr.findById(id);
        if (target == null) return;
        if (mgr.count() <= 1) {
            Toast.makeText(activity, "至少保留 1 个终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        TerminalWriteQueue wq = writeQueues.remove(id);
        if (wq != null) wq.close();
        NativeSshManager.NativeSshShellSession nss = nativeSshSessions.remove(id);
        if (nss != null) bg.execute(nss::close);
        PtyClient.PtySession ps = ptys.remove(id);
        if (ps != null) bg.execute(ps::close);
        LocalShellSession ls = localShells.remove(id);
        if (ls != null) bg.execute(ls::close);
        rootController.unregisterActiveSession(id);
        TerminalView tv = views.remove(id);
        detachFromParent(tv);
        if (id == primarySessionId) primarySessionId = -1;
        if (id == secondarySessionId) secondarySessionId = -1;
        mgr.closeSession(id);
        TerminalSessionManager.SessionMeta next = mgr.activeSession();
        if (next != null) showSession(next.id);
        else {
            updatePaneLayouts();
            refreshTabStripAndStatus();
        }
    }

    private void reconnectActive() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) {
            onTerminalTabShown();
            return;
        }
        connectSession(active.id, active.initCommand.isEmpty() ? null : active.initCommand);
    }

    private void connectSession(int id, String initialCmd) {
        TerminalSessionManager.SessionMeta meta = mgr.findById(id);
        if (meta == null) return;
        Arm64BuildWorkflow.BuildNode nativeNode = nativeSshNodes.get(id);
        if (nativeNode != null) {
            connectNativeSsh(id, nativeNode, initialCmd);
            return;
        }

        // Close any existing transport for this tab
        TerminalWriteQueue oldW = writeQueues.remove(id);
        if (oldW != null) oldW.close();
        PtyClient.PtySession oldP = ptys.remove(id);
        if (oldP != null) bg.execute(oldP::close);
        LocalShellSession oldL = localShells.remove(id);
        if (oldL != null) bg.execute(oldL::close);
        rootController.unregisterActiveSession(id);

        TerminalView tv = views.get(id);
        int cols = tv == null ? 96 : Math.max(40, tv.getCols());
        int rows = tv == null ? 26 : Math.max(12, tv.getRows());

        if (!TerminalSessionManager.requiresUml(meta.kind)) {
            connectLocalShell(meta, cols, rows, initialCmd);
            return;
        }

        if (!GuestService.canSend()) {
            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
            if (tv != null) {
                byte[] msg = "\u001b[33m[提示] UML Linux 虚拟机尚未启动，请先在左下角启动后再点击「重连」，或点击「+ 新建终端」打开 Android 本地终端。\u001b[0m\r\n"
                        .getBytes(StandardCharsets.UTF_8);
                tv.feed(msg, msg.length);
            }
            refreshTabStripAndStatus();
            return;
        }

        String tok = GuestService.sessionToken;
        mgr.setState(id, TerminalSessionManager.ConnState.CONNECTING);
        refreshTabStripAndStatus();

        bg.execute(() -> {
            try {
                PtyClient.PtySession s = PtyClient.PtySession.open(tok, cols, rows, new PtyClient.PtySession.Listener() {
                    @Override public void onData(byte[] data, int length) {
                        byte[] copy = Arrays.copyOf(data, length);
                        meta.appendLogBytes(copy, copy.length);
                        ui.post(() -> {
                            TerminalView target = views.get(id);
                            if (target != null) target.feed(copy, copy.length);
                        });
                    }
                    @Override public void onClose() {
                        ui.post(() -> {
                            mgr.setState(id, TerminalSessionManager.ConnState.DISCONNECTED);
                            refreshTabStripAndStatus();
                        });
                    }
                });
                ptys.put(id, s);
                long gen = genCounter.getAndIncrement();
                sessionGenerations.put(id, gen);
                boolean isRoot = meta.kind == TerminalSessionManager.Kind.ANDROID_ROOT
                        || (meta.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT && !meta.nonRootDebian);
                writeQueues.put(id, new TerminalWriteQueue(id, gen, meta.identityLabel(), isRoot, s));
                if (initialCmd != null && !initialCmd.isEmpty()) {
                    s.write(initialCmd + "\n");
                }
                ui.post(() -> {
                    mgr.setState(id, TerminalSessionManager.ConnState.CONNECTED);
                    refreshTabStripAndStatus();
                });
            } catch (IOException e) {
                ui.post(() -> {
                    mgr.setState(id, TerminalSessionManager.ConnState.FAILED);
                    refreshTabStripAndStatus();
                });
            }
        });
    }

    private void connectLocalShell(TerminalSessionManager.SessionMeta meta, int cols, int rows, String initialCmd) {
        mgr.setState(meta.id, TerminalSessionManager.ConnState.CONNECTING);
        refreshTabStripAndStatus();
        bg.execute(() -> {
            RootManager.Backend selectedBackend = RootManager.Backend.NONE;
            String suPath = null;
            String backendLabel = null;
            boolean needsRoot = TerminalSessionManager.requiresAndroidHostRoot(meta.kind);
            try {
                if (needsRoot) {
                    long now = System.currentTimeMillis();
                    RootManager.ManagerChecker mgrChecker = RootManagerUi.createManagerChecker(activity);
                    RootManager.Backend preferred = rootController.getPreferredBackend();
                    RootManager.RootSnapshot det = RootManager.inspectReadOnly(
                            RootManager.DEFAULT_CANDIDATES, RootManager.DEFAULT_PATH_CHECKER,
                            EnvironmentHub.DEFAULT_RUNNER, preferred, mgrChecker, now);
                    rootController.applyReadOnly(rootController.nextRequestSeq(), det, now);
                    RootManager.RootSnapshot cur = rootController.getCurrent();
                    if (cur == null) cur = det;

                    if (cur.primaryBackend == RootManager.Backend.NONE || cur.suBinary == null || cur.suBinary.isEmpty()) {
                        throw new IOException("当前设备未检测到可用 Android Root 后端（" + cur.primaryBackend.label + "）");
                    }
                    if (cur.lifecycleState.isDaemonDown()) {
                        throw new IOException("Root 守护进程未运行（" + cur.daemonState + "），拒绝建立假连接");
                    }
                    if (cur.lifecycleState == RootManager.AuthLifecycleState.MANAGER_MISSING) {
                        throw new IOException("缺少配套授权管理器（" + cur.primaryBackend.managerPackage
                                + " 未安装），无法发起 Root 授权弹窗");
                    }
                    selectedBackend = cur.primaryBackend;
                    suPath = cur.suBinary;
                    backendLabel = cur.primaryBackend.label + " (" + cur.suBinary + ")";

                    byte[] waitMsg = ("\u001b[90m[Root 握手] 正在通过 " + backendLabel
                            + " 进行会话内 uid=0/euid=0 真实身份核验（最长等待 45s）…\u001b[0m\r\n")
                            .getBytes(StandardCharsets.UTF_8);
                    ui.post(() -> {
                        TerminalView target = views.get(meta.id);
                        if (target != null) target.feed(waitMsg, waitMsg.length);
                    });
                }

                String ptyHelper = new java.io.File(activity.getApplicationInfo().nativeLibraryDir, "libu39pty.so").getAbsolutePath();
                LocalShellSession ls = LocalShellSession.open(
                        meta.kind, cols, rows, suPath, backendLabel, EnvironmentHub.DEBIAN_ROOT_PATH,
                        RootManager.INTERACTIVE_AUTH_TIMEOUT_MS, ptyHelper,
                        (stage, detail) -> ui.post(() -> {
                            meta.stage = stage;
                            meta.stageDetail = detail;
                            refreshTabStripAndStatus();
                        }),
                        new LocalShellSession.Listener() {
                            @Override public void onData(byte[] data, int length) {
                                byte[] copy = Arrays.copyOf(data, length);
                                meta.appendLogBytes(copy, copy.length);
                                ui.post(() -> {
                                    TerminalView target = views.get(meta.id);
                                    if (target != null) target.feed(copy, copy.length);
                                });
                            }
                            @Override public void onClose() {
                                rootController.unregisterActiveSession(meta.id);
                                ui.post(() -> {
                                    meta.stage = LocalShellSession.HandshakeStage.DISCONNECTED;
                                    mgr.setState(meta.id, TerminalSessionManager.ConnState.DISCONNECTED);
                                    refreshTabStripAndStatus();
                                });
                            }
                        });
                localShells.put(meta.id, ls);
                long gen = genCounter.getAndIncrement();
                sessionGenerations.put(meta.id, gen);
                boolean isRoot = meta.kind == TerminalSessionManager.Kind.ANDROID_ROOT
                        || (meta.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT && !meta.nonRootDebian);
                writeQueues.put(meta.id, new TerminalWriteQueue(meta.id, gen, meta.identityLabel(), isRoot, ls));
                if (ls.getVerifiedDebian() != null) {
                    meta.nonRootDebian = ls.getVerifiedDebian().nonRootUser;
                }
                if (needsRoot) {
                    long now = System.currentTimeMillis();
                    RootManager.RootSnapshot updated = rootController.recordVerifiedSession(
                            selectedBackend, suPath, ls.getVerifiedIdentity(), now);
                    if (updated != null && prefs != null && updated.lastVerifiedAtMs > 0) {
                        prefs.edit().putLong(RootManagerUi.PREF_LAST_VERIFIED_MS, updated.lastVerifiedAtMs).apply();
                    }
                    rootController.registerActiveSession(
                            meta.id, meta.title,
                            meta.identityLabel(),
                            suPath, now,
                            () -> disconnectSessionById(meta.id));
                }
                if (initialCmd != null && !initialCmd.isEmpty()) {
                    ls.write(initialCmd + (ls.isPty() ? "\r" : "\n"));
                }
                final boolean isRealPty = ls.isPty();
                ui.post(() -> {
                    TerminalView target = views.get(meta.id);
                    if (target != null) target.setAutoCrOnLf(!isRealPty);
                    meta.stage = LocalShellSession.HandshakeStage.CONNECTED;
                    mgr.setState(meta.id, TerminalSessionManager.ConnState.CONNECTED);
                    refreshTabStripAndStatus();
                });
            } catch (LocalShellSession.HandshakeException he) {
                if (needsRoot && he.failedStage == LocalShellSession.HandshakeStage.VERIFYING_ANDROID_ROOT) {
                    rootController.recordOperationOutcome(
                            selectedBackend, suPath, he.exitCode, he.timedOut,
                            he.permissionDenied, he.rawOutput, "Root终端握手", System.currentTimeMillis());
                }
                String err = "\u001b[31m[" + he.failedStage.label + "失败] " + he.getMessage() + "\u001b[0m\r\n";
                byte[] eb = err.getBytes(StandardCharsets.UTF_8);
                meta.appendLog(err);
                ui.post(() -> {
                    TerminalView target = views.get(meta.id);
                    if (target != null) target.feed(eb, eb.length);
                    meta.stage = LocalShellSession.HandshakeStage.FAILED;
                    mgr.setState(meta.id, TerminalSessionManager.ConnState.FAILED);
                    refreshTabStripAndStatus();
                });
            } catch (IOException e) {
                String err = "\u001b[31m[打开失败] " + e.getMessage() + "\u001b[0m\r\n";
                byte[] eb = err.getBytes(StandardCharsets.UTF_8);
                meta.appendLog(err);
                ui.post(() -> {
                    TerminalView target = views.get(meta.id);
                    if (target != null) target.feed(eb, eb.length);
                    mgr.setState(meta.id, TerminalSessionManager.ConnState.FAILED);
                    refreshTabStripAndStatus();
                });
            }
        });
    }

    private void sendRawToActive(String raw) {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        if (active == null) {
            Toast.makeText(activity, "当前无活动终端标签", Toast.LENGTH_SHORT).show();
            return;
        }
        if (splitMode && broadcastMode && primarySessionId > 0 && secondarySessionId > 0) {
            sendRawToSession(primarySessionId, raw);
            if (secondarySessionId != primarySessionId) {
                sendRawToSession(secondarySessionId, raw);
            }
            return;
        }
        sendRawToSession(active.id, raw);
    }

    private void sendRawToSession(int id, String raw) {
        if (raw == null || raw.isEmpty()) return;
        TerminalWriteQueue wq = writeQueues.get(id);
        if (wq != null && !wq.isClosed()) {
            LocalShellSession ls = localShells.get(id);
            if (ls != null && !ls.isPty()) {
                String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
                if (!"\u007f".equals(normalized) && !"\u0003".equals(normalized)) {
                    String echo = normalized.replace("\n", "\r\n");
                    byte[] eb = echo.getBytes(StandardCharsets.UTF_8);
                    ui.post(() -> {
                        TerminalView tv = views.get(id);
                        if (tv != null) tv.feed(eb, eb.length);
                    });
                }
                wq.enqueueAsync(normalized);
            } else {
                wq.enqueueAsync(raw);
            }
            return;
        }
        ui.post(() -> Toast.makeText(activity, "当前终端标签未连接，请点击「重连」", Toast.LENGTH_SHORT).show());
    }

    private void toggleCommandInputRow() {
        if (inputRow == null) return;
        boolean show = inputRow.getVisibility() != View.VISIBLE;
        inputRow.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && cmdInput != null) {
            cmdInput.requestFocus();
        }
    }

    private void updateOpsToggleStyle(boolean open) {
        if (opsToggleBtn == null) return;
        opsToggleBtn.setTextColor(open ? 0xffffffff : 0xffc9d1d9);
        opsToggleBtn.setBackground(UiKit.roundBg(open ? 0xff0a84ff : 0xff161b22, UiKit.dp(activity, 4),
                open ? 0xff388bfd : 0xff30363d, UiKit.dp(activity, 1)));
    }

    private void toggleSessionDrawer() {
        if (UiKit.isCompact(activity) && inspectorDrawer != null) {
            if (sessionDrawer != null) sessionDrawer.setVisibility(View.GONE);
            if (opsDrawerDivider != null) opsDrawerDivider.setVisibility(View.GONE);
            updateOpsToggleStyle(false);
            openPortraitOpsBottomSheet();
            return;
        }
        if (sessionDrawer == null) return;
        boolean show = sessionDrawer.getVisibility() != View.VISIBLE;
        sessionDrawer.setVisibility(show ? View.VISIBLE : View.GONE);
        if (opsDrawerDivider != null) opsDrawerDivider.setVisibility(show ? View.VISIBLE : View.GONE);
        updateOpsToggleStyle(show);
        if (show) refreshSessionDrawer();
    }

    private void openPortraitOpsBottomSheet() {
        if (inspectorDrawer == null) return;
        LinearLayout body = buildOpsDrawerBody(true);
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> inspectorDrawer.close());
        footer.addView(closeBtn);
        inspectorDrawer.open("term:ops", "终端运维抽屉", "保存会话 · 快捷命令 · 日志搜索与高亮", body, footer, true, null);
    }

    private void refreshSessionDrawer() {
        if (opsDrawerHost == null) return;
        opsDrawerHost.removeAllViews();
        opsDrawerHost.addView(buildOpsDrawerBody(false), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
    }

    private LinearLayout buildOpsDrawerBody(boolean inBottomSheet) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        if (!inBottomSheet) {
            root.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 8), UiKit.dp(activity, 8), UiKit.dp(activity, 8));
        }

        // 3-tab strip: 保存会话 | 快捷命令 | 搜索高亮
        LinearLayout segRow = new LinearLayout(activity);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setGravity(Gravity.CENTER_VERTICAL);
        String[] labels = opsDrawerTabs();
        for (int i = 0; i < labels.length; i++) {
            final int tabIdx = i;
            boolean active = (opsActiveTab == i);
            Button tb = createFlatTermKey(labels[i], false);
            tb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tb.setPadding(UiKit.dp(activity, 6), UiKit.dp(activity, 4), UiKit.dp(activity, 6), UiKit.dp(activity, 4));
            tb.setTextColor(active ? 0xffffffff : 0xff8b949e);
            tb.setBackground(UiKit.roundBg(active ? 0xff0a84ff : 0xff161b22, UiKit.dp(activity, 5),
                    active ? 0xff388bfd : 0xff30363d, UiKit.dp(activity, 1)));
            tb.setOnClickListener(v -> {
                opsActiveTab = tabIdx;
                if (inBottomSheet) openPortraitOpsBottomSheet();
                else refreshSessionDrawer();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < labels.length - 1) tlp.setMarginEnd(UiKit.dp(activity, 4));
            segRow.addView(tb, tlp);
        }
        root.addView(segRow, UiKit.gapBottom(activity, 8));

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        if (opsActiveTab == 0) {
            populateSavedSessionsOps(content, inBottomSheet);
        } else if (opsActiveTab == 1) {
            populateQuickCommandsOps(content, inBottomSheet);
        } else {
            populateSearchHighlightOps(content, inBottomSheet);
        }

        if (inBottomSheet) {
            root.addView(content);
        } else {
            ScrollView sv = new ScrollView(activity);
            sv.addView(content);
            root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        return root;
    }

    private void populateSavedSessionsOps(LinearLayout box, boolean inBottomSheet) {
        // v7.2.0 Live LAN Linux Cluster Nodes section synced with RemoteClusterUi
        if (nodeHomeDir != null) {
            List<Arm64BuildWorkflow.BuildNode> remotes = new ArrayList<>();
            for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(nodeHomeDir).listNodes()) {
                if (!n.isLocal()) remotes.add(n);
            }
            LinearLayout rHead = new LinearLayout(activity);
            rHead.setOrientation(LinearLayout.HORIZONTAL);
            rHead.setGravity(Gravity.CENTER_VERTICAL);
            rHead.addView(UiKit.text(activity, "▾ 远程 Linux 节点 (" + remotes.size() + ")", 11, 0xff58a6ff, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (onOpenRemoteCluster != null) {
                Button clusterBtn = createFlatTermKey("集群 →", false);
                clusterBtn.setOnClickListener(v -> {
                    if (inBottomSheet && inspectorDrawer != null) inspectorDrawer.close();
                    onOpenRemoteCluster.run();
                });
                rHead.addView(clusterBtn);
            }
            box.addView(rHead, UiKit.gapBottom(activity, 4));
            if (remotes.isEmpty()) {
                TextView emptyTv = UiKit.text(activity, "暂未纳管节点，点「集群 →」扫描局域网", 10, 0xff8b949e, false);
                box.addView(emptyTv, UiKit.gapBottom(activity, 8));
            } else {
                Arm64BuildWorkflow.BuildNode activeNode = activeNodeSupplier != null ? activeNodeSupplier.get() : null;
                for (Arm64BuildWorkflow.BuildNode n : remotes) {
                    boolean isCur = activeNode != null && n.id.equals(activeNode.id);
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(UiKit.roundBg(isCur ? 0xff132338 : 0xff161b22, UiKit.dp(activity, 6),
                            isCur ? 0xff388bfd : 0xff30363d, UiKit.dp(activity, 1)));
                    row.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
                    row.addView(UiKit.dot(activity, isCur ? ENV_DOT_DOCKER : ENV_DOT_SSH, 8, 8));
                    LinearLayout textCol = new LinearLayout(activity);
                    textCol.setOrientation(LinearLayout.VERTICAL);
                    TextView nt = UiKit.text(activity, n.name + (isCur ? " · 当前" : ""), 12, isCur ? 0xff58a6ff : 0xfff0f6fc, true);
                    nt.setSingleLine(true);
                    textCol.addView(nt);
                    TextView st = UiKit.mono(activity, n.sshUser + "@" + n.host + ":" + n.sshPort, 10, 0xff8b949e);
                    st.setSingleLine(true);
                    st.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    textCol.addView(st);
                    row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    boolean keyMode = SshKeyVault.resolveAuthMode(n) == SshKeyVault.AuthMode.KEYPAIR;
                    row.addView(UiKit.badge(activity, keyMode ? "密钥" : "密码",
                            keyMode ? 0xff7ee787 : 0xff8b949e,
                            keyMode ? 0x262ea043 : 0x268b949e), UiKit.gapEnd(activity, 4));
                    Button tmuxBtn = createFlatTermKey("tmux", false);
                    tmuxBtn.setOnClickListener(v -> {
                        if (inBottomSheet && inspectorDrawer != null) inspectorDrawer.close();
                        String tmuxCmd = ServerOpsToolbox.rawTmuxAttachOrCreateScript(ServerOpsToolbox.DEFAULT_TMUX_SESSION);
                        Runnable launchTmux = () -> openNativeSshSession(n, "TMUX: " + n.name, tmuxCmd);
                        if (nodeAuthRequester != null) nodeAuthRequester.accept(n, launchTmux);
                        else launchTmux.run();
                    });
                    row.addView(tmuxBtn);
                    row.setOnClickListener(v -> {
                        if (inBottomSheet && inspectorDrawer != null) inspectorDrawer.close();
                        Runnable launch = () -> openNativeSshSession(n, "SSH: " + n.name, "");
                        if (nodeAuthRequester != null) nodeAuthRequester.accept(n, launch);
                        else launch.run();
                    });
                    box.addView(row, UiKit.gapBottom(activity, 5));
                }
            }
        }

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(activity, "已保存会话 (" + savedSessions.size() + ")", 11, 0xff8b949e, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button addBtn = createFlatTermKey("+ 添加", true);
        addBtn.setOnClickListener(v -> showAddSavedSessionDialog());
        head.addView(addBtn);
        box.addView(head, UiKit.gapBottom(activity, 6));

        Map<String, List<XshellStore.SavedSession>> grouped = XshellStore.groupSessions(savedSessions);
        for (Map.Entry<String, List<XshellStore.SavedSession>> entry : grouped.entrySet()) {
            TextView grpTv = UiKit.text(activity, "▾ " + entry.getKey(), 11, 0xff58a6ff, true);
            grpTv.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 4), UiKit.dp(activity, 2), UiKit.dp(activity, 4));
            box.addView(grpTv);
            for (XshellStore.SavedSession s : entry.getValue()) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(UiKit.roundBg(0xff161b22, UiKit.dp(activity, 6), 0xff21262d, UiKit.dp(activity, 1)));
                row.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));

                row.addView(UiKit.dot(activity, envDotColor(s.kind), 8, 8));

                LinearLayout textCol = new LinearLayout(activity);
                textCol.setOrientation(LinearLayout.VERTICAL);
                TextView nameTv = UiKit.text(activity, s.name, 12, 0xfff0f6fc, false);
                nameTv.setSingleLine(true);
                textCol.addView(nameTv);
                String sub = TerminalSessionManager.kindLabel(s.kind) + (s.command.isEmpty() ? "" : " · " + s.command);
                TextView subTv = UiKit.text(activity, sub, 10, 0xff8b949e, false);
                subTv.setSingleLine(true);
                subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                textCol.addView(subTv);
                row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                row.setOnClickListener(v -> {
                    if (inBottomSheet && inspectorDrawer != null) inspectorDrawer.close();
                    openSavedSession(s);
                });
                row.setOnLongClickListener(v -> {
                    new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("删除保存的会话")
                            .setMessage("确定从会话管理器移除「" + s.name + "」？")
                            .setPositiveButton("删除", (d, w) -> {
                                savedSessions.remove(s);
                                saveXshellSessions();
                                if (inBottomSheet) openPortraitOpsBottomSheet();
                                else refreshSessionDrawer();
                            })
                            .setNegativeButton("取消", null)
                            .show();
                    return true;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = UiKit.dp(activity, 5);
                box.addView(row, lp);
            }
        }
    }

    private void populateQuickCommandsOps(LinearLayout box, boolean inBottomSheet) {
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(activity, "快捷命令 (" + quickCommands.size() + ")", 11, 0xff8b949e, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button addBtn = createFlatTermKey("+ 添加", true);
        addBtn.setOnClickListener(v -> showAddQuickCommandDialog());
        head.addView(addBtn);
        box.addView(head, UiKit.gapBottom(activity, 6));

        for (XshellStore.QuickCommand qc : quickCommands) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(UiKit.roundBg(0xff161b22, UiKit.dp(activity, 6), 0xff21262d, UiKit.dp(activity, 1)));
            row.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
            TextView lblTv = UiKit.text(activity, qc.label, 12, 0xfff0f6fc, true);
            lblTv.setSingleLine(true);
            row.addView(lblTv);
            TextView cmdTv = UiKit.mono(activity, qc.command, 11, 0xff7ee787);
            cmdTv.setSingleLine(true);
            cmdTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(cmdTv, UiKit.gapTop(activity, 2));
            row.setOnClickListener(v -> {
                if (inBottomSheet && inspectorDrawer != null) inspectorDrawer.close();
                sendRawToActive(qc.command + (qc.appendEnter ? "\r" : ""));
            });
            row.setOnLongClickListener(v -> {
                new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle("删除快捷命令")
                        .setMessage("确定移除快捷命令「" + qc.label + "」？")
                        .setPositiveButton("删除", (d, w) -> {
                            quickCommands.remove(qc);
                            saveXshellQuickCommands();
                            refreshQuickCommandBar();
                            if (inBottomSheet) openPortraitOpsBottomSheet();
                            else refreshSessionDrawer();
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return true;
            });
            box.addView(row, UiKit.gapBottom(activity, 5));
        }
    }

    private void populateSearchHighlightOps(LinearLayout box, boolean inBottomSheet) {
        box.addView(UiKit.text(activity, "回滚日志关键词检索", 11, 0xff8b949e, true), UiKit.gapBottom(activity, 6));
        EditText kwEt = new EditText(activity);
        kwEt.setHint("输入 ERROR / WARN / 端口号…");
        kwEt.setTextColor(0xfff0f6fc);
        kwEt.setHintTextColor(0xff6e7681);
        kwEt.setTypeface(Typeface.MONOSPACE);
        kwEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        kwEt.setSingleLine(true);
        kwEt.setBackground(UiKit.roundBg(0xff161b22, UiKit.dp(activity, 6), 0xff30363d, UiKit.dp(activity, 1)));
        kwEt.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
        if (searchInput != null) kwEt.setText(searchInput.getText().toString());
        box.addView(kwEt, UiKit.gapBottom(activity, 6));

        TextView hitTv = UiKit.mono(activity, searchHits.isEmpty() ? "匹配 0/0" : ("匹配 " + (searchHitIdx + 1) + "/" + searchHits.size()), 11, 0xff8b949e);
        box.addView(hitTv, UiKit.gapBottom(activity, 6));

        LinearLayout navRow = new LinearLayout(activity);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        Button searchBtn = createFlatTermKey("检索", true);
        searchBtn.setOnClickListener(v -> {
            String q = kwEt.getText().toString();
            if (searchInput != null) searchInput.setText(q);
            runTerminalSearch(q);
            hitTv.setText(searchHits.isEmpty() ? "匹配 0/0" : ("匹配 " + (searchHitIdx + 1) + "/" + searchHits.size()));
        });
        navRow.addView(searchBtn, UiKit.gapEnd(activity, 4));
        Button prevBtn = createFlatTermKey("▲ 上一条", false);
        prevBtn.setOnClickListener(v -> {
            stepSearchHit(-1);
            hitTv.setText(searchHits.isEmpty() ? "匹配 0/0" : ("匹配 " + (searchHitIdx + 1) + "/" + searchHits.size()));
        });
        navRow.addView(prevBtn, UiKit.gapEnd(activity, 4));
        Button nextBtn = createFlatTermKey("▼ 下一条", false);
        nextBtn.setOnClickListener(v -> {
            stepSearchHit(1);
            hitTv.setText(searchHits.isEmpty() ? "匹配 0/0" : ("匹配 " + (searchHitIdx + 1) + "/" + searchHits.size()));
        });
        navRow.addView(nextBtn);
        box.addView(navRow, UiKit.gapBottom(activity, 12));

        box.addView(UiKit.text(activity, "日志高亮与导出", 11, 0xff8b949e, true), UiKit.gapBottom(activity, 6));
        Button hlBtn = createFlatTermKey(highlightEnabled ? "日志关键字高亮：已开启" : "日志关键字高亮：已关闭", highlightEnabled);
        hlBtn.setOnClickListener(v -> {
            toggleKeywordHighlight();
            if (inBottomSheet) openPortraitOpsBottomSheet();
            else refreshSessionDrawer();
        });
        box.addView(hlBtn, UiKit.gapBottom(activity, 6));

        Button logBtn = createFlatTermKey("查看 / 复制脱敏会话日志", false);
        logBtn.setOnClickListener(v -> {
            TerminalSessionManager.SessionMeta act = mgr.activeSession();
            if (act != null) showSessionLogDialog(act);
        });
        box.addView(logBtn);
    }

    private void openSavedSession(XshellStore.SavedSession s) {
        if (s == null) return;
        if (s.kind == TerminalSessionManager.Kind.ANDROID_ROOT || s.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            confirmAndOpenHostRoot(s.kind);
            return;
        }
        openSession(s.kind, s.name, s.command, true);
    }

    private void showAddSavedSessionDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 14);
        box.setPadding(pad, UiKit.dp(activity, 8), pad, UiKit.dp(activity, 4));

        EditText nameEt = new EditText(activity);
        nameEt.setHint("会话名称（如 生产服务器 / Nginx 容器）");
        nameEt.setSingleLine(true);
        box.addView(nameEt);

        EditText groupEt = new EditText(activity);
        groupEt.setHint("分组（默认：SSH 主机）");
        groupEt.setText("SSH 主机");
        groupEt.setSingleLine(true);
        box.addView(groupEt);

        Spinner kindSp = new Spinner(activity);
        String[] kindLabels = {"SSH 远程主机", "UML Alpine 主机", "Docker 容器", "Android 本地 PTY"};
        TerminalSessionManager.Kind[] kinds = {
                TerminalSessionManager.Kind.SSH,
                TerminalSessionManager.Kind.HOST,
                TerminalSessionManager.Kind.EXEC,
                TerminalSessionManager.Kind.ANDROID_SHELL
        };
        ArrayAdapter<String> ad = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, kindLabels);
        kindSp.setAdapter(ad);
        box.addView(kindSp);

        EditText cmdEt = new EditText(activity);
        cmdEt.setHint("启动命令（如 ssh root@192.168.1.10 或 docker exec -it nginx sh）");
        cmdEt.setSingleLine(true);
        box.addView(cmdEt);

        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("添加到会话管理器")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String name = nameEt.getText().toString().trim();
                    String grp = groupEt.getText().toString().trim();
                    String cmd = cmdEt.getText().toString().trim();
                    if (name.isEmpty()) {
                        Toast.makeText(activity, "请输入会话名称", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int idx = Math.max(0, Math.min(kinds.length - 1, kindSp.getSelectedItemPosition()));
                    savedSessions.add(new XshellStore.SavedSession(
                            "user-" + System.currentTimeMillis(), grp, name, kinds[idx], cmd));
                    saveXshellSessions();
                    refreshSessionDrawer();
                    Toast.makeText(activity, "已保存会话：" + name, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleSplitView() {
        if (!splitMode) {
            if (mgr.count() < 2) {
                TerminalSessionManager.Kind secondKind = GuestService.canSend()
                        ? TerminalSessionManager.Kind.HOST : TerminalSessionManager.Kind.ANDROID_SHELL;
                TerminalSessionManager.SessionMeta cur = mgr.activeSession();
                if (cur != null) primarySessionId = cur.id;
                openSession(secondKind, null, "", true);
                TerminalSessionManager.SessionMeta created = mgr.activeSession();
                if (created != null) secondarySessionId = created.id;
            } else {
                TerminalSessionManager.SessionMeta cur = mgr.activeSession();
                primarySessionId = cur != null ? cur.id : mgr.allSessions().get(0).id;
                for (TerminalSessionManager.SessionMeta m : mgr.allSessions()) {
                    if (m.id != primarySessionId) {
                        secondarySessionId = m.id;
                        break;
                    }
                }
            }
            splitMode = true;
        } else {
            splitMode = false;
            broadcastMode = false;
        }
        updateSplitButtons();
        updatePaneLayouts();
        refreshTabStripAndStatus();
    }

    private void toggleBroadcastMode() {
        if (!splitMode) return;
        broadcastMode = !broadcastMode;
        updateSplitButtons();
        Toast.makeText(activity, broadcastMode ? "已开启广播输入（同步发送到左右双屏）" : "已关闭广播输入", Toast.LENGTH_SHORT).show();
    }

    private void updateSplitButtons() {
        if (splitBtn != null) {
            splitBtn.setTextColor(splitMode ? 0xffffffff : 0xffc9d1d9);
            splitBtn.setBackground(UiKit.roundBg(splitMode ? 0xff1f6feb : 0xff161b22, UiKit.dp(activity, 4),
                    splitMode ? 0xff388bfd : 0xff30363d, UiKit.dp(activity, 1)));
        }
        if (broadcastBtn != null) {
            broadcastBtn.setVisibility(splitMode ? View.VISIBLE : View.GONE);
            broadcastBtn.setTextColor(broadcastMode ? 0xffffffff : 0xffc9d1d9);
            broadcastBtn.setBackground(UiKit.roundBg(broadcastMode ? 0xff9e6a03 : 0xff161b22, UiKit.dp(activity, 4),
                    broadcastMode ? 0xffd29922 : 0xff30363d, UiKit.dp(activity, 1)));
        }
    }

    private void toggleSearchBar() {
        if (searchBar == null) return;
        boolean show = searchBar.getVisibility() != View.VISIBLE;
        searchBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            searchInput.requestFocus();
            runTerminalSearch(searchInput.getText().toString());
        } else {
            searchHits.clear();
            searchHitIdx = -1;
            if (searchCountTv != null) searchCountTv.setText("0/0");
            TerminalView tv = activeTerminalView();
            if (tv != null) tv.clearSearch();
        }
    }

    private void runTerminalSearch(String query) {
        TerminalView tv = activeTerminalView();
        searchHits.clear();
        searchHitIdx = -1;
        if (tv == null || query == null || query.trim().isEmpty()) {
            if (tv != null) tv.clearSearch();
            if (searchCountTv != null) searchCountTv.setText("0/0");
            return;
        }
        searchHits.addAll(tv.searchLines(query));
        if (searchHits.isEmpty()) {
            if (searchCountTv != null) searchCountTv.setText("0/0");
        } else {
            searchHitIdx = searchHits.size() - 1;
            tv.jumpToLogicalLine(searchHits.get(searchHitIdx));
            if (searchCountTv != null) searchCountTv.setText((searchHitIdx + 1) + "/" + searchHits.size());
        }
    }

    private void stepSearchHit(int delta) {
        if (searchHits.isEmpty()) return;
        searchHitIdx = (searchHitIdx + delta + searchHits.size()) % searchHits.size();
        TerminalView tv = activeTerminalView();
        if (tv != null) tv.jumpToLogicalLine(searchHits.get(searchHitIdx));
        if (searchCountTv != null) searchCountTv.setText((searchHitIdx + 1) + "/" + searchHits.size());
    }

    private void toggleQuickCommandBar() {
        showQuickBar = !showQuickBar;
        if (extraKeysScroll != null) extraKeysScroll.setVisibility(showQuickBar ? View.GONE : View.VISIBLE);
        if (quickCmdScroll != null) quickCmdScroll.setVisibility(showQuickBar ? View.VISIBLE : View.GONE);
        if (modeSwitchBtn != null) {
            modeSwitchBtn.setText(showQuickBar ? "按键栏" : "快捷命令");
            modeSwitchBtn.setTextColor(showQuickBar ? 0xff7ee787 : 0xffc9d1d9);
        }
    }

    private void refreshQuickCommandBar() {
        if (quickCmdBar == null) return;
        quickCmdBar.removeAllViews();
        for (XshellStore.QuickCommand qc : quickCommands) {
            Button b = createFlatTermKey(qc.label, false);
            b.setOnClickListener(v -> sendRawToActive(qc.command + (qc.appendEnter ? "\r" : "")));
            b.setOnLongClickListener(v -> {
                new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle("删除快捷命令")
                        .setMessage("确定移除快捷命令「" + qc.label + "」？")
                        .setPositiveButton("删除", (d, w) -> {
                            quickCommands.remove(qc);
                            saveXshellQuickCommands();
                            refreshQuickCommandBar();
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return true;
            });
            quickCmdBar.addView(b, UiKit.gapEnd(activity, 4));
        }
        Button addQc = createFlatTermKey("+ 添加", true);
        addQc.setOnClickListener(v -> showAddQuickCommandDialog());
        quickCmdBar.addView(addQc);
    }

    private void showAddQuickCommandDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 14);
        box.setPadding(pad, UiKit.dp(activity, 8), pad, UiKit.dp(activity, 4));
        EditText labelEt = new EditText(activity);
        labelEt.setHint("按钮名称（如 重启 Nginx）");
        labelEt.setSingleLine(true);
        box.addView(labelEt);
        EditText cmdEt = new EditText(activity);
        cmdEt.setHint("执行命令（如 docker restart nginx）");
        cmdEt.setSingleLine(true);
        box.addView(cmdEt);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("添加 Xshell 快捷命令")
                .setView(box)
                .setPositiveButton("添加", (d, w) -> {
                    String lb = labelEt.getText().toString().trim();
                    String cm = cmdEt.getText().toString().trim();
                    if (lb.isEmpty() || cm.isEmpty()) {
                        Toast.makeText(activity, "名称和命令均不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    quickCommands.add(new XshellStore.QuickCommand("qc-" + System.currentTimeMillis(), "自定义", lb, cm, true));
                    saveXshellQuickCommands();
                    refreshQuickCommandBar();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleKeywordHighlight() {
        highlightEnabled = !highlightEnabled;
        if (prefs != null) prefs.edit().putBoolean(XshellStore.PREF_HIGHLIGHT_ENABLED, highlightEnabled).apply();
        for (TerminalView tv : views.values()) {
            tv.setHighlightEnabled(highlightEnabled);
        }
        Toast.makeText(activity, highlightEnabled ? "已开启日志关键字高亮" : "已关闭日志关键字高亮", Toast.LENGTH_SHORT).show();
    }

    private void showTerminalOverflowMenu() {
        boolean inputVisible = inputRow != null && inputRow.getVisibility() == View.VISIBLE;
        String[] items = {
                "关键字高亮：" + (highlightEnabled ? "已开启（点击关闭）" : "已关闭（点击开启）"),
                "添加快捷命令按钮",
                "添加到会话管理器",
                "重命名当前标签",
                "重连当前会话",
                "断开当前会话",
                "关闭当前标签",
                "清屏",
                "复制屏幕 / 会话日志",
                "粘贴剪贴板",
                "终端配色方案",
                "字号放大 (A+)",
                "字号缩小 (A-)",
                "Termux 联动",
                inputVisible ? "隐藏底部命令输入条" : "展开底部命令输入条",
                "命令历史与常用命令"
        };
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("终端操作")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: toggleKeywordHighlight(); break;
                        case 1: showAddQuickCommandDialog(); break;
                        case 2: showAddSavedSessionDialog(); break;
                        case 3: showRenameActiveDialog(); break;
                        case 4: reconnectActive(); break;
                        case 5: disconnectActive(); break;
                        case 6: closeActiveTab(); break;
                        case 7:
                            TerminalView tv = activeTerminalView();
                            if (tv != null) tv.clearAll();
                            break;
                        case 8: showCopyAndLogMenu(); break;
                        case 9: pasteClipboardToActive(); break;
                        case 10: showColorSchemeDialog(); break;
                        case 11: adjustFontSize(1.5f); break;
                        case 12: adjustFontSize(-1.5f); break;
                        case 13: showTermuxLinkDialog(); break;
                        case 14: toggleCommandInputRow(); break;
                        case 15: showCommandHistoryDialog(); break;
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showTermuxLinkDialog() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        RootManager.RootSnapshot cur = rootController.getCurrent();
        String suBin = (cur != null && cur.suBinary != null && !cur.suBinary.isEmpty())
                ? cur.suBinary : "/system/bin/phh-su";
        String targetLabel;
        String cmd;
        if (active != null && active.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT) {
            targetLabel = "Debian 13 Chroot";
            cmd = suBin + " -c '/system/bin/sh " + EnvironmentHub.DEBIAN_CTL_PATH + " run deb13'";
        } else if (active != null && active.kind == TerminalSessionManager.Kind.ANDROID_ROOT) {
            targetLabel = "Android 宿主 Root";
            cmd = suBin;
        } else if (active != null && active.kind == TerminalSessionManager.Kind.ANDROID_SHELL) {
            targetLabel = "Android 普通 Shell";
            cmd = "/system/bin/sh";
        } else {
            targetLabel = "UML Alpine（可经 Termux 操作宿主或 Debian）";
            cmd = suBin + " -c '/system/bin/sh " + EnvironmentHub.DEBIAN_CTL_PATH + " status deb13'";
        }

        android.content.Intent launchIntent = activity.getPackageManager()
                .getLaunchIntentForPackage(EnvironmentHub.PKG_TERMUX);
        boolean termuxInstalled = launchIntent != null;
        String msg = "当前会话对应命令（" + targetLabel + "）：\n\n" + cmd + "\n\n"
                + (termuxInstalled
                ? "已检测到 Termux（com.termux）。点击「复制并打开 Termux」将自动复制命令并拉起 Termux，粘贴回车即可直接获得完整真 PTY 终端体验。"
                : "当前平板未检测到 Termux（com.termux）。你也可以复制命令，或直接点击本页终端区使用已升级的软键盘直接输入。");

        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("Termux 终端联动")
                .setMessage(msg)
                .setNeutralButton("仅复制命令", (d, w) -> {
                    copyToClipboard("u39-termux-cmd", cmd);
                    Toast.makeText(activity, "已复制命令到剪贴板", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null);
        if (termuxInstalled) {
            b.setPositiveButton("复制并打开 Termux", (d, w) -> {
                copyToClipboard("u39-termux-cmd", cmd);
                try {
                    activity.startActivity(launchIntent);
                    Toast.makeText(activity, "已复制命令并拉起 Termux，长按粘贴执行", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(activity, "无法打开 Termux：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }
        b.show();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }

    private TerminalView activeTerminalView() {
        TerminalSessionManager.SessionMeta m = mgr.activeSession();
        return m == null ? null : views.get(m.id);
    }

    private void refreshTabStripAndStatus() {
        if (tabBar == null) return;
        tabBar.removeAllViews();
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        List<TerminalSessionManager.SessionMeta> sessions = mgr.allSessions();
        boolean showClose = shouldShowTabCloseButton(sessions.size());
        for (TerminalSessionManager.SessionMeta m : sessions) {
            boolean isAct = active != null && active.id == m.id;
            String dot = m.state == TerminalSessionManager.ConnState.CONNECTED ? "● "
                    : (m.state == TerminalSessionManager.ConnState.CONNECTING ? "◐ " : "○ ");
            android.text.SpannableString label = new android.text.SpannableString(dot + m.title);
            label.setSpan(new android.text.style.ForegroundColorSpan(envDotColor(m.kind)),
                    0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

            LinearLayout tabPill = new LinearLayout(activity);
            tabPill.setOrientation(LinearLayout.HORIZONTAL);
            tabPill.setGravity(Gravity.CENTER_VERTICAL);
            tabPill.setBackground(UiKit.roundBg(isAct ? 0xff1c2128 : 0xff0d1117, UiKit.dp(activity, 5),
                    isAct ? envDotColor(m.kind) : 0xff21262d, UiKit.dp(activity, 1)));
            tabPill.setOnClickListener(v -> showSession(m.id));
            tabPill.setOnLongClickListener(v -> { showRenameDialog(m); return true; });

            TextView titleTv = new TextView(activity);
            titleTv.setText(label);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            titleTv.setTextColor(isAct ? 0xfff0f6fc : 0xff8b949e);
            titleTv.setTypeface(Typeface.MONOSPACE, isAct ? Typeface.BOLD : Typeface.NORMAL);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleTv.setMaxWidth(UiKit.dp(activity, 160));
            titleTv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4),
                    UiKit.dp(activity, showClose ? 3 : 8), UiKit.dp(activity, 4));
            tabPill.addView(titleTv);

            if (showClose) {
                TextView closeBtn = new TextView(activity);
                closeBtn.setText("×");
                closeBtn.setContentDescription("关闭标签 " + m.title);
                closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                closeBtn.setTextColor(isAct ? 0xfff0f6fc : 0xff8b949e);
                closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
                closeBtn.setGravity(Gravity.CENTER);
                closeBtn.setMinWidth(UiKit.dp(activity, 36));
                closeBtn.setMinimumWidth(UiKit.dp(activity, 36));
                closeBtn.setMinHeight(UiKit.dp(activity, 34));
                closeBtn.setMinimumHeight(UiKit.dp(activity, 34));
                closeBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4),
                        UiKit.dp(activity, 8), UiKit.dp(activity, 4));
                closeBtn.setOnClickListener(v -> closeTabById(m.id));
                tabPill.addView(closeBtn);
            }

            tabBar.addView(tabPill, UiKit.gapEnd(activity, 4));
        }
        Button addTabBtn = createFlatTermKey("+", true);
        addTabBtn.setContentDescription("新建终端");
        addTabBtn.setOnClickListener(v -> {
            Arm64BuildWorkflow.BuildNode activeNode = activeNodeSupplier != null ? activeNodeSupplier.get() : null;
            if (ClusterContext.isRemote(activeNode)) {
                Runnable launch = () -> openNativeSshSession(activeNode, "SSH: " + activeNode.name, "");
                if (nodeAuthRequester != null) nodeAuthRequester.accept(activeNode, launch);
                else launch.run();
            } else {
                showNewTerminalDialog();
            }
        });
        addTabBtn.setOnLongClickListener(v -> {
            showNewTerminalDialog();
            return true;
        });
        tabBar.addView(addTabBtn);

        if (statusBadge != null) {
            if (active == null) {
                statusBadge.setText("无会话");
                statusBadge.setTextColor(0xff8b949e);
            } else {
                LocalShellSession ls = localShells.get(active.id);
                boolean ptyActive = TerminalSessionManager.requiresUml(active.kind) || (ls != null && ls.isPty());
                String stateText = (active.state == TerminalSessionManager.ConnState.CONNECTING && active.stage != null
                        && active.stage != LocalShellSession.HandshakeStage.IDLE)
                        ? active.stage.label : TerminalSessionManager.stateLabel(active.state);
                String tag = active.identityLabel() + " · " + stateText
                        + (active.state == TerminalSessionManager.ConnState.CONNECTED && ptyActive ? " · PTY" : "");
                statusBadge.setText(tag);
                statusBadge.setTextColor(active.state == TerminalSessionManager.ConnState.CONNECTED ? 0xff7ee787
                        : (active.state == TerminalSessionManager.ConnState.FAILED ? 0xfff85149 : 0xffd29922));
            }
        }
    }

    String captureActiveTerminalContext() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        TerminalView tv = activeTerminalView();
        StringBuilder sb = new StringBuilder();
        if (active != null) {
            sb.append("当前标签: ").append(active.title)
                    .append(" (").append(TerminalSessionManager.kindLabel(active.kind)).append(")\n");
        }
        if (tv != null) {
            String vis = tv.getVisibleText();
            if (vis != null && !vis.trim().isEmpty()) {
                String[] lines = vis.split("\\r?\\n");
                List<String> nonEmpty = new ArrayList<>();
                for (String l : lines) {
                    String t = l.trim();
                    if (!t.isEmpty()) nonEmpty.add(t);
                }
                int start = Math.max(0, nonEmpty.size() - 35);
                if (start < nonEmpty.size()) {
                    sb.append("最近屏幕输出:\n");
                    for (int i = start; i < nonEmpty.size(); i++) {
                        sb.append(nonEmpty.get(i)).append('\n');
                    }
                }
            }
        }
        return sb.toString().trim();
    }

    private void showCopyAndLogMenu() {
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        TerminalView tv = activeTerminalView();
        if (active == null || tv == null) return;
        String[] opts = {
                "复制当前屏幕全部内容",
                "按行选中并复制文本",
                "查看/复制有界会话日志（上限 64 KiB，已脱敏）",
                "清空当前会话日志缓冲"
        };
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("文本复制与会话日志 · " + active.title)
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        copyToClipboard("u39-term", tv.getVisibleText(), "已复制当前屏幕内容");
                    } else if (which == 1) {
                        showLineSelectCopyDialog(tv);
                    } else if (which == 2) {
                        showSessionLogDialog(active);
                    } else if (which == 3) {
                        active.clearLog();
                        Toast.makeText(activity, "已清空当前标签的会话日志缓冲", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showLineSelectCopyDialog(TerminalView tv) {
        List<String> lines = tv.getVisibleLines();
        List<String> nonEmpty = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (!l.isEmpty()) nonEmpty.add((i + 1) + ": " + l);
        }
        if (nonEmpty.isEmpty()) {
            Toast.makeText(activity, "当前屏幕无可选文本", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = nonEmpty.toArray(new String[0]);
        boolean[] checked = new boolean[items.length];
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("勾选要复制的终端行")
                .setMultiChoiceItems(items, checked, (d, idx, isChecked) -> checked[idx] = isChecked)
                .setPositiveButton("复制所选行", (d, w) -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < items.length; i++) {
                        if (!checked[i]) continue;
                        int colon = items[i].indexOf(": ");
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(colon >= 0 ? items[i].substring(colon + 2) : items[i]);
                    }
                    if (sb.length() == 0) {
                        Toast.makeText(activity, "未勾选任何行", Toast.LENGTH_SHORT).show();
                    } else {
                        copyToClipboard("u39-term-lines", sb.toString(), "已复制所选终端文本");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSessionLogDialog(TerminalSessionManager.SessionMeta meta) {
        String log = meta.getBoundedLog();
        if (log.isEmpty()) log = "（当前会话尚无输出日志）";
        ScrollView sv = new ScrollView(activity);
        TextView tv = new TextView(activity);
        tv.setText(log);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTextIsSelectable(true);
        int pad = UiKit.dp(activity, 14);
        tv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        final String toCopy = log;
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("会话日志 · " + meta.title + " (" + meta.getLogLength() + " / " + TerminalSessionManager.MAX_LOG_CHARS + " 字符)")
                .setView(sv)
                .setPositiveButton("复制日志", (d, w) -> copyToClipboard("u39-term-log", toCopy, "已复制脱敏会话日志"))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void copyToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(activity, toastMsg, Toast.LENGTH_SHORT).show();
        }
    }

    private void pasteClipboardToActive() { pasteClipboardToActive("工具栏剪贴板"); }

    private void pasteClipboardToActive(String source) {
        ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
        if (cm == null || !cm.hasPrimaryClip()) {
            ui.post(() -> Toast.makeText(activity, "剪贴板为空", Toast.LENGTH_SHORT).show());
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence cs = clip.getItemAt(0).coerceToText(activity);
        if (cs == null || cs.length() == 0) return;
        TerminalSessionManager.SessionMeta active = mgr.activeSession();
        int targetId = active != null ? active.id : -1;
        submitUnifiedPaste(cs.toString(), source, targetId, splitMode && broadcastMode);
    }

    private List<TerminalPasteController.TargetBinding> snapshotLockedTargets(int preferredSessionId, boolean allowBroadcast) {
        List<Integer> ids = new ArrayList<>();
        if (allowBroadcast && splitMode && broadcastMode && primarySessionId > 0 && secondarySessionId > 0) {
            ids.add(primarySessionId);
            if (secondarySessionId != primarySessionId) ids.add(secondarySessionId);
        } else if (preferredSessionId > 0) {
            ids.add(preferredSessionId);
        } else {
            TerminalSessionManager.SessionMeta active = mgr.activeSession();
            if (active != null) ids.add(active.id);
        }
        List<TerminalPasteController.TargetBinding> out = new ArrayList<>();
        for (int sid : ids) {
            TerminalSessionManager.SessionMeta meta = mgr.findById(sid);
            TerminalWriteQueue wq = writeQueues.get(sid);
            Long gen = sessionGenerations.get(sid);
            if (meta == null || wq == null || wq.isClosed() || gen == null) continue;
            TerminalView tv = views.get(sid);
            boolean bracketed = tv != null && tv.isBracketedPasteMode();
            boolean isRoot = meta.kind == TerminalSessionManager.Kind.ANDROID_ROOT
                    || (meta.kind == TerminalSessionManager.Kind.DEBIAN_CHROOT && !meta.nonRootDebian);
            out.add(new TerminalPasteController.TargetBinding(sid, gen, meta.title, meta.identityLabel(), isRoot, bracketed, wq));
        }
        return out;
    }

    private void submitUnifiedPaste(String text, String source, int preferredSessionId, boolean allowBroadcast) {
        if (text == null || text.isEmpty()) return;
        List<TerminalPasteController.TargetBinding> locked = snapshotLockedTargets(preferredSessionId, allowBroadcast);
        if (locked.isEmpty()) {
            ui.post(() -> Toast.makeText(activity, "当前目标终端未连接，请先点击「重连」", Toast.LENGTH_SHORT).show());
            return;
        }
        TerminalPasteController.PasteRiskInfo risk = TerminalPasteController.inspectText(text);
        TerminalPasteController.PasteJob job = TerminalPasteController.createJob(text, locked, TerminalSessionManager.PASTE_CHUNK_BYTES);
        if (job == null) return;
        if (risk.needsConfirmation || (locked.size() > 1 && job.includesPrivilegedRoot())) {
            String previewText = text.length() > 260 ? text.substring(0, 260) + "\n…" : text;
            StringBuilder msg = new StringBuilder();
            msg.append("来源：").append(source).append("\n");
            msg.append("锁定目标：").append(job.targetSummary()).append("\n");
            if (locked.size() > 1 && job.includesPrivilegedRoot()) {
                msg.append("⚠ 广播目标包含高权限 Root 会话，请确认内容无误！\n");
            }
            msg.append("规模：").append(risk.lineCount).append(" 行 · ").append(risk.utf8Bytes)
                    .append(" 字节（分 ").append(job.totalChunks).append(" 块有序写入，不自动追加回车）\n");
            msg.append("风险特征：").append(risk.riskSummary()).append("\n\n");
            msg.append(previewText);
            ui.post(() -> new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                    .setTitle("确认粘贴到锁定终端")
                    .setMessage(msg.toString())
                    .setPositiveButton("确认写入 PTY", (d, w) -> runLockedPasteJob(job))
                    .setNegativeButton("取消", null)
                    .show());
            return;
        }
        runLockedPasteJob(job);
    }

    private void runLockedPasteJob(TerminalPasteController.PasteJob job) {
        activePasteJobs.add(job);
        final android.app.AlertDialog[] progressDlg = new android.app.AlertDialog[1];
        if (job.totalChunks > 2) {
            ui.post(() -> {
                if (activity.isFinishing()) return;
                progressDlg[0] = new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle("正在有序写入 PTY")
                        .setMessage("目标：" + job.targetSummary() + "\n进度：0 / " + job.totalBytes + " 字节")
                        .setNegativeButton("取消粘贴", (d, w) -> job.cancel("用户主动取消"))
                        .setCancelable(false)
                        .show();
            });
        }
        bg.execute(() -> {
            try {
                TerminalPasteController.executeJobSync(job, 15_000L, j -> {
                    if (progressDlg[0] != null) {
                        ui.post(() -> {
                            if (progressDlg[0].isShowing()) {
                                progressDlg[0].setMessage("目标：" + j.targetSummary()
                                        + "\n状态：" + j.status.label
                                        + "\n进度：" + j.sentBytes + " / " + j.totalBytes + " 字节（"
                                        + j.completedChunks + "/" + j.totalChunks + " 块）");
                            }
                        });
                    }
                });
            } finally {
                activePasteJobs.remove(job);
                ui.post(() -> {
                    if (progressDlg[0] != null && progressDlg[0].isShowing()) progressDlg[0].dismiss();
                    String toastMsg;
                    if (job.status == TerminalPasteController.PasteStatus.WRITTEN) {
                        toastMsg = "已写入 PTY（" + job.sentBytes + " 字节 · " + job.totalChunks + " 块）→ " + job.targetSummary();
                    } else if (job.status == TerminalPasteController.PasteStatus.CANCELLED) {
                        toastMsg = "粘贴已取消（未发送任何字节）";
                    } else if (job.status == TerminalPasteController.PasteStatus.PARTIAL) {
                        toastMsg = "部分写入 PTY（" + job.sentBytes + "/" + job.totalBytes + " 字节）：" + (job.error.isEmpty() ? job.cancelReason : job.error);
                    } else {
                        toastMsg = "粘贴失败：" + job.error;
                    }
                    Toast.makeText(activity, toastMsg, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showColorSchemeDialog() {
        TerminalSessionManager.ColorScheme[] schemes = TerminalSessionManager.ColorScheme.values();
        String[] labels = new String[schemes.length];
        int checked = 0;
        for (int i = 0; i < schemes.length; i++) {
            labels[i] = schemes[i].label;
            if (schemes[i] == currentScheme) checked = i;
        }
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("选择终端配色方案")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    currentScheme = schemes[which];
                    for (TerminalView tv : views.values()) {
                        tv.setColorScheme(currentScheme);
                    }
                    Toast.makeText(activity, "已切换配色：" + currentScheme.label, Toast.LENGTH_SHORT).show();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void adjustFontSize(float deltaSp) {
        currentFontSp = Math.max(9f, Math.min(22f, currentFontSp + deltaSp));
        for (TerminalView tv : views.values()) {
            tv.setFontSizeSp(currentFontSp);
        }
        Toast.makeText(activity, "终端字号：" + String.format(Locale.US, "%.1f sp", currentFontSp), Toast.LENGTH_SHORT).show();
    }

    private void recordHistory(String cmd) {
        if (cmd == null) return;
        String t = cmd.trim();
        if (t.isEmpty()) return;
        cmdHistory.remove(t);
        cmdHistory.add(0, t);
        while (cmdHistory.size() > 30) cmdHistory.remove(cmdHistory.size() - 1);
    }

    private void showCommandHistoryDialog() {
        List<String> items = new ArrayList<>();
        for (String h : cmdHistory) items.add("[历史] " + h);
        String[] presets = {
                "source /persist/dev/profile.sh && env | grep persist",
                "docker ps -a --format 'table {{.Names}}\\t{{.Status}}\\t{{.Ports}}'",
                "podman ps -a",
                "docker stats --no-stream",
                "df -h /persist && free -m",
                "uname -a && cat /etc/os-release",
                "top",
                "ls -la /persist/apps /persist/workspaces"
        };
        for (String pr : presets) items.add("[常用] " + pr);
        new android.app.AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("终端命令历史与快捷命令")
                .setItems(items.toArray(new String[0]), (d, idx) -> {
                    String raw = items.get(idx);
                    int sp = raw.indexOf("] ");
                    String cmd = sp >= 0 ? raw.substring(sp + 2) : raw;
                    recordHistory(cmd);
                    sendRawToActive(cmd + "\n");
                })
                .setNegativeButton("关闭", null).show();
    }
}
