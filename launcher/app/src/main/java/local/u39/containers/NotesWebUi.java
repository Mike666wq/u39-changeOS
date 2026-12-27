package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * v11.6.0 / v11.8.1 Zero-Bloat Online OpenWebUI Notes Workspace + MCP Quick-View Drawer
 * + Immersive Single-Line Toolbar, Lazy WebView, File Chooser & Floating Restore Pill.
 * - Loads the user's self-hosted OpenWebUI (Mint :3000) online via Android native WebView
 *   without bundling any frontend assets into the APK.
 * - Automatically switches between LAN and Away (EasyTier) URLs via HomeGatewayManager.
 * - Provides an "MCP 速览" InspectorDrawer that queries configured OpenWebUI MCP tools
 *   (list_notes / get_note) and renders note Markdown natively with OpsMarkdownRenderer.
 * - v11.8.1: Lazy WebView instantiation, top-center floating restore pill, onShowFileChooser
 *   upload support, CookieManager flush, and non-reloading preference save.
 */
final class NotesWebUi {

    static final String PREF_NOTES_AUTO_IMMERSIVE = "notes_auto_immersive";
    static final String PREF_NOTES_AUTO_HIDE_TOPBAR = "notes_auto_hide_topbar";
    static final String PREF_NOTES_SCROLL_AUTO_HIDE = "notes_scroll_auto_hide";

    interface Host {
        OpsAgentConfigStore configStore();
        McpServerStore mcpServerStore();
        McpClient mcpClient();
        InspectorDrawer drawer();
        void onPageContextChanged();
        void onOpenInTerminal(String cmd);
        void toast(String msg);

        default SharedPreferences prefs() { return null; }
        default boolean isNotesImmersive() { return false; }
        default void onSetNotesImmersive(boolean immersive) {}
        default void onToggleNotesImmersive() {}
        default void onNotesChromeChanged() {}
        default void onLaunchNotesFileChooser(Intent intent) {}
    }

    private final Context ctx;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private FrameLayout rootPage;
    private LinearLayout topBar;
    private View topBarDivider;
    private LinearLayout floatingPill;
    private FrameLayout webViewHost;
    private TextView routeBadgeTv;
    private ProgressBar progressBar;
    private WebView webView;
    private ValueCallback<Uri[]> pendingFileChooserCallback;
    private final NotesLoopbackBridge loopbackBridge = new NotesLoopbackBridge();
    private volatile String activeBridgeUrl = "";

    private boolean initializedLoad = false;
    private boolean pageActive = false;
    private boolean topBarCollapsed = false;
    private volatile String currentUrl = "";
    private volatile String currentTitle = "";

    NotesWebUi(Context ctx, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.ctx = ctx;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
    }

    View buildPage() {
        rootPage = new FrameLayout(ctx);
        rootPage.setBackgroundColor(p.BG);

        LinearLayout contentCol = new LinearLayout(ctx);
        contentCol.setOrientation(LinearLayout.VERTICAL);
        contentCol.setBackgroundColor(p.BG);

        // v11.8.0 Single-line minimalist top toolbar (~42dp)
        topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(p.CARD_ELEVATED);
        topBar.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 5), UiKit.dp(ctx, 8), UiKit.dp(ctx, 5));

        Button sidebarToggleBtn = UiKit.button(ctx, p, "☰", UiKit.BtnStyle.GHOST, true);
        sidebarToggleBtn.setContentDescription("展开或收起侧边栏");
        sidebarToggleBtn.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 4), UiKit.dp(ctx, 8), UiKit.dp(ctx, 4));
        sidebarToggleBtn.setMinWidth(UiKit.dp(ctx, 32));
        sidebarToggleBtn.setMinimumWidth(UiKit.dp(ctx, 32));
        sidebarToggleBtn.setOnClickListener(v -> host.onToggleNotesImmersive());
        topBar.addView(sidebarToggleBtn, UiKit.gapEnd(ctx, 6));

        routeBadgeTv = UiKit.badge(ctx, "LAN", p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22));
        routeBadgeTv.setOnClickListener(v -> {
            String base = resolveEffectiveBaseUrl();
            String msg = "当前目标：" + sanitizeUrlForDisplay(base);
            String br = activeBridgeUrl;
            if (br != null && !br.isEmpty()) {
                msg += "\n本地回环隧道：" + br;
            }
            host.toast(msg);
        });
        topBar.addView(routeBadgeTv, UiKit.gapEnd(ctx, 6));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        Button notesBtn = UiKit.button(ctx, p, "笔记", UiKit.BtnStyle.PRIMARY, true);
        notesBtn.setOnClickListener(v -> navigatePath("/notes"));
        btnRow.addView(notesBtn, UiKit.gapEnd(ctx, 5));

        Button kbBtn = UiKit.button(ctx, p, "知识库", UiKit.BtnStyle.SECONDARY, true);
        kbBtn.setOnClickListener(v -> navigatePath("/workspace/knowledge"));
        btnRow.addView(kbBtn, UiKit.gapEnd(ctx, 5));

        Button homeBtn = UiKit.button(ctx, p, "首页", UiKit.BtnStyle.GHOST, true);
        homeBtn.setOnClickListener(v -> navigatePath("/"));
        btnRow.addView(homeBtn, UiKit.gapEnd(ctx, 5));

        Button backBtn = UiKit.button(ctx, p, "后退", UiKit.BtnStyle.GHOST, true);
        backBtn.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
            } else {
                host.toast("已在最前页");
            }
        });
        btnRow.addView(backBtn, UiKit.gapEnd(ctx, 5));

        Button reloadBtn = UiKit.button(ctx, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        reloadBtn.setOnClickListener(v -> {
            updateRouteBadge();
            if (webView == null || webView.getUrl() == null || webView.getUrl().isEmpty()) {
                navigatePath("/notes");
            } else {
                webView.reload();
            }
        });
        btnRow.addView(reloadBtn, UiKit.gapEnd(ctx, 5));

        Button mcpQuickBtn = UiKit.button(ctx, p, "MCP 速览", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        mcpQuickBtn.setOnClickListener(v -> openMcpQuickNotesDrawer());
        btnRow.addView(mcpQuickBtn, UiKit.gapEnd(ctx, 5));

        Button cfgBtn = UiKit.button(ctx, p, "设置", UiKit.BtnStyle.GHOST, true);
        cfgBtn.setOnClickListener(v -> showUrlSettingsDialog());
        btnRow.addView(cfgBtn, UiKit.gapEnd(ctx, 5));

        Button collapseTopBtn = UiKit.button(ctx, p, "▲ 收起", UiKit.BtnStyle.GHOST, true);
        collapseTopBtn.setContentDescription("收起笔记工具栏");
        collapseTopBtn.setOnClickListener(v -> {
            topBarCollapsed = true;
            host.onNotesChromeChanged();
        });
        btnRow.addView(collapseTopBtn);

        topBar.addView(UiKit.scrollableRow(ctx, btnRow),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        contentCol.addView(topBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        contentCol.addView(progressBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 2)));

        topBarDivider = UiKit.divider(ctx, p, false);
        contentCol.addView(topBarDivider);

        // v11.8.1 Lightweight lazy WebView host (WebView instantiated on first activation/navigation)
        webViewHost = new FrameLayout(ctx);
        webViewHost.setBackgroundColor(p.BG);
        contentCol.addView(webViewHost, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        rootPage.addView(contentCol, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // v11.8.1 Floating restore pill at TOP|CENTER_HORIZONTAL (avoids OpenWebUI top-left/right menus & Xiao A bubble)
        floatingPill = new LinearLayout(ctx);
        floatingPill.setOrientation(LinearLayout.HORIZONTAL);
        floatingPill.setGravity(Gravity.CENTER_VERTICAL);
        floatingPill.setPadding(UiKit.dp(ctx, 4), UiKit.dp(ctx, 3), UiKit.dp(ctx, 4), UiKit.dp(ctx, 3));
        floatingPill.setBackground(UiKit.roundBg(
                UiKit.withAlpha(p.CARD_ELEVATED, 232),
                UiKit.dp(ctx, 18),
                p.EDGE,
                UiKit.dp(ctx, 1)));
        floatingPill.setElevation(UiKit.dp(ctx, 4));
        floatingPill.setVisibility(View.GONE);

        Button pillSidebarBtn = UiKit.button(ctx, p, "☰", UiKit.BtnStyle.GHOST, true);
        pillSidebarBtn.setContentDescription("切换侧边栏");
        pillSidebarBtn.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 3), UiKit.dp(ctx, 8), UiKit.dp(ctx, 3));
        pillSidebarBtn.setMinWidth(UiKit.dp(ctx, 30));
        pillSidebarBtn.setMinimumWidth(UiKit.dp(ctx, 30));
        pillSidebarBtn.setOnClickListener(v -> host.onToggleNotesImmersive());
        floatingPill.addView(pillSidebarBtn, UiKit.gapEnd(ctx, 2));

        Button pillExpandBtn = UiKit.button(ctx, p, "▾ 工具栏", UiKit.BtnStyle.GHOST, true);
        pillExpandBtn.setContentDescription("展开笔记工具栏");
        pillExpandBtn.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 3), UiKit.dp(ctx, 8), UiKit.dp(ctx, 3));
        pillExpandBtn.setOnClickListener(v -> {
            topBarCollapsed = false;
            host.onNotesChromeChanged();
        });
        floatingPill.addView(pillExpandBtn);

        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pillLp.setMargins(UiKit.dp(ctx, 10), UiKit.dp(ctx, 6), UiKit.dp(ctx, 10), UiKit.dp(ctx, 6));
        rootPage.addView(floatingPill, pillLp);

        updateRouteBadge();
        return rootPage;
    }

    boolean isTopBarCollapsed() {
        return topBarCollapsed;
    }

    void onEnteredWorkspace() {
        SharedPreferences sp = host.prefs();
        topBarCollapsed = sp != null && sp.getBoolean(PREF_NOTES_AUTO_HIDE_TOPBAR, false);
    }

    void applyChromeState(ShellChromePolicy.ChromeState st) {
        if (st == null) return;
        if (topBar != null) topBar.setVisibility(st.showNotesTopBar ? View.VISIBLE : View.GONE);
        if (topBarDivider != null) topBarDivider.setVisibility(st.showNotesTopBar ? View.VISIBLE : View.GONE);
        if (floatingPill != null) floatingPill.setVisibility(st.showNotesFloatingPill ? View.VISIBLE : View.GONE);
    }

    boolean handleBackPress() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        if (topBarCollapsed) {
            topBarCollapsed = false;
            host.onNotesChromeChanged();
            return true;
        }
        if (host.isNotesImmersive()) {
            host.onSetNotesImmersive(false);
            return true;
        }
        return false;
    }

    private boolean isScrollAutoHideEnabled() {
        SharedPreferences sp = host.prefs();
        return sp == null || sp.getBoolean(PREF_NOTES_SCROLL_AUTO_HIDE, true);
    }

    private WebView ensureWebView() {
        if (webView != null) return webView;
        // Android native WebView (standard security defaults preserved, zero JS bridge)
        WebView wv = new WebView(ctx);
        wv.setBackgroundColor(p.BG);
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        try {
            CookieManager.getInstance().setAcceptCookie(true);
        } catch (Throwable ignored) { }

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                String scheme = request.getUrl().getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    return false; // stay inside WebView
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                currentUrl = url == null ? "" : url;
                String t = view.getTitle();
                if (t != null && !t.trim().isEmpty()) currentTitle = t.trim();
                try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }
                host.onPageContextChanged();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request == null || !request.isForMainFrame()) return;
                String desc = (error != null && error.getDescription() != null)
                        ? String.valueOf(error.getDescription()) : "网络不可达";
                host.toast("笔记页面加载失败（" + desc + "）。如在外网，请确认回家网关已连接并点击刷新。");
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progressBar == null) return;
                if (newProgress >= 100) {
                    progressBar.setVisibility(View.GONE);
                } else {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) {
                    currentTitle = title.trim();
                    host.onPageContextChanged();
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback, FileChooserParams params) {
                cancelPendingFileChooser();
                pendingFileChooserCallback = filePathCallback;
                Intent intent = null;
                try {
                    if (params != null) intent = params.createIntent();
                } catch (Throwable ignored) { }
                if (intent == null) {
                    intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                }
                host.onLaunchNotesFileChooser(intent);
                return true;
            }
        });

        wv.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            String safeUrl = sanitizeUrlForDisplay(url);
            host.toast("检测到文件下载请求，请在浏览器或桌面端保存：" + safeUrl);
        });

        // Native scroll listener for auto-collapsing/expanding top toolbar (zero JS injection)
        wv.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (!isScrollAutoHideEnabled()) return;
            int action = ShellChromePolicy.evaluateScrollCollapseDelta(
                    scrollY - oldScrollY, UiKit.dp(ctx, 36), UiKit.dp(ctx, 28));
            if (action > 0 && !topBarCollapsed) {
                topBarCollapsed = true;
                host.onNotesChromeChanged();
            } else if (action < 0 && topBarCollapsed) {
                topBarCollapsed = false;
                host.onNotesChromeChanged();
            }
        });

        webView = wv;
        if (webViewHost != null) {
            webViewHost.removeAllViews();
            webViewHost.addView(wv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        return wv;
    }

    private void cancelPendingFileChooser() {
        ValueCallback<Uri[]> cb = pendingFileChooserCallback;
        pendingFileChooserCallback = null;
        if (cb != null) {
            try { cb.onReceiveValue(null); } catch (Throwable ignored) { }
        }
    }

    void onFileChooserResult(int resultCode, Intent data) {
        ValueCallback<Uri[]> cb = pendingFileChooserCallback;
        pendingFileChooserCallback = null;
        if (cb == null) return;
        Uri[] uris = null;
        try {
            uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
        } catch (Throwable ignored) { }
        if (uris == null && resultCode == Activity.RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                List<Uri> list = new ArrayList<>();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) list.add(u);
                }
                if (!list.isEmpty()) uris = list.toArray(new Uri[0]);
            } else if (data.getData() != null) {
                uris = new Uri[]{ data.getData() };
            }
        }
        try { cb.onReceiveValue(uris); } catch (Throwable ignored) { }
    }

    void setActive(boolean active) {
        this.pageActive = active;
        if (active) {
            WebView wv = ensureWebView();
            wv.onResume();
            updateRouteBadge();
            if (!initializedLoad) {
                initializedLoad = true;
                navigatePath("/notes");
            }
        } else {
            if (webView != null) webView.onPause();
            try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }
        }
    }

    void destroy() {
        cancelPendingFileChooser();
        activeBridgeUrl = "";
        try {
            loopbackBridge.stop();
        } catch (Throwable ignored) { }
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.destroy();
            } catch (Throwable ignored) { }
            webView = null;
        }
        if (webViewHost != null) {
            webViewHost.removeAllViews();
        }
    }

    /** Captures sanitized current OpenWebUI page title and path for Xiao A context awareness. */
    String captureContextSummary() {
        String base = resolveEffectiveBaseUrl();
        StringBuilder sb = new StringBuilder();
        sb.append("OpenWebUI 生效地址: ").append(sanitizeUrlForDisplay(base)).append('\n');
        if (!currentTitle.isEmpty()) {
            sb.append("当前页面标题: ").append(OpsPageContext.redactSecrets(currentTitle)).append('\n');
        }
        if (!currentUrl.isEmpty()) {
            sb.append("当前路径: ").append(extractSafePath(currentUrl)).append('\n');
        }
        McpServerStore store = host.mcpServerStore();
        McpServerStore.McpServerProfile owMcp = findOpenWebUiMcp(store);
        if (owMcp != null) {
            sb.append("已配置 OpenWebUI MCP: ").append(owMcp.name)
                    .append(owMcp.enabled ? " (已启用)" : " (未启用)").append('\n');
        } else {
            sb.append("提示: 尚未在小 A 设置中启用 OpenWebUI MCP（可在小 A 设置中一键添加 Mint :18766）。");
        }
        return sb.toString().trim();
    }

    private void navigatePath(String path) {
        String base = resolveEffectiveBaseUrl();
        if (base.isEmpty()) {
            host.toast("请先点击「设置」配置 OpenWebUI 地址");
            return;
        }
        String cleanBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        String cleanPath = (path == null || path.isEmpty()) ? "/notes" : (path.startsWith("/") ? path : ("/" + path));
        final String target = cleanBase + cleanPath;
        currentUrl = target;

        boolean isAway = false;
        boolean gwActive = false;
        int socks5Port = -1;
        int httpPort = -1;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
            gwActive = hgm.isRunning();
            socks5Port = hgm.activeSocks5Port();
            httpPort = hgm.activeHttpProxyPort();
        } catch (Throwable ignored) { }

        updateRouteBadge();
        final WebView wv = ensureWebView();

        if (isAway && NotesLoopbackBridge.shouldBridge(cleanBase)) {
            if (!gwActive || (socks5Port <= 0 && httpPort <= 0)) {
                activeBridgeUrl = "";
                updateRouteBadge();
                host.toast("当前在外网且回家网关未启动，请先在「设置 → 回家网关」启动后再刷新");
                return;
            }
            final int s5 = socks5Port;
            final int hp = httpPort;
            bg.execute(() -> {
                try {
                    String bridgeBase = loopbackBridge.ensureBridgeBaseUrl(cleanBase, s5, hp);
                    String bridgeTarget = NotesLoopbackBridge.rewritePathUrl(bridgeBase, cleanPath);
                    activeBridgeUrl = bridgeBase;
                    ui.post(() -> {
                        updateRouteBadge();
                        if (webView != null) webView.loadUrl(bridgeTarget);
                    });
                } catch (Exception ex) {
                    activeBridgeUrl = "";
                    ui.post(() -> {
                        updateRouteBadge();
                        host.toast("笔记隧道启动失败：" + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                    });
                }
            });
            return;
        }

        if (!activeBridgeUrl.isEmpty()) {
            activeBridgeUrl = "";
            bg.execute(loopbackBridge::stop);
        }
        wv.loadUrl(target);
    }

    private String resolveEffectiveBaseUrl() {
        OpsAgentConfigStore cfg = host.configStore();
        String lan = cfg != null ? cfg.getOpenWebUiLanUrl() : OpsAgentConfigStore.DEFAULT_OPENWEBUI_LAN_URL;
        String remote = cfg != null ? cfg.getOpenWebUiRemoteUrl() : OpsAgentConfigStore.DEFAULT_OPENWEBUI_REMOTE_URL;
        boolean isAway = false;
        boolean gwActive = false;
        String gwLanIp = "";
        int httpPort = 0;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
            gwActive = hgm.isRunning();
            gwLanIp = hgm.config().gatewayLanIp;
            httpPort = hgm.activeHttpProxyPort();
        } catch (Throwable ignored) { }
        OpsAgentConfigStore.ResolvedEndpoint ep = OpsAgentConfigStore.resolveEndpoint(
                lan, remote, isAway, gwActive, gwLanIp, httpPort);
        return ep.url == null ? "" : ep.url.trim();
    }

    private void updateRouteBadge() {
        if (routeBadgeTv == null) return;
        boolean isAway = false;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
        } catch (Throwable ignored) { }
        String label = isAway
                ? (!activeBridgeUrl.isEmpty() ? "EasyTier · 隧道" : "EasyTier")
                : "LAN";
        int col = isAway ? p.SUCCESS : p.ACCENT;
        routeBadgeTv.setText(label);
        routeBadgeTv.setTextColor(col);
        routeBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(col, p.dark ? 36 : 22),
                UiKit.dp(ctx, 999), 0, 0));
    }

    private void showUrlSettingsDialog() {
        OpsAgentConfigStore cfg = host.configStore();
        if (cfg == null) return;
        SharedPreferences sp = host.prefs();

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 8));

        form.addView(UiKit.text(ctx, "在家局域网 OpenWebUI 地址", 12, p.MUTED, true), UiKit.gapBottom(ctx, 4));
        EditText lanEt = UiKit.input(ctx, p, OpsAgentConfigStore.DEFAULT_OPENWEBUI_LAN_URL, true);
        lanEt.setText(cfg.getOpenWebUiLanUrl());
        form.addView(lanEt, UiKit.gapBottom(ctx, 10));

        form.addView(UiKit.text(ctx, "在外 EasyTier OpenWebUI 地址", 12, p.MUTED, true), UiKit.gapBottom(ctx, 4));
        EditText remoteEt = UiKit.input(ctx, p, OpsAgentConfigStore.DEFAULT_OPENWEBUI_REMOTE_URL, true);
        remoteEt.setText(cfg.getOpenWebUiRemoteUrl());
        form.addView(remoteEt, UiKit.gapBottom(ctx, 10));

        form.addView(UiKit.text(ctx, "沉浸阅读与工具栏偏好", 12, p.MUTED, true), UiKit.gapBottom(ctx, 4));

        CheckBox autoImmersiveCb = new CheckBox(ctx);
        autoImmersiveCb.setText("进入笔记自动隐藏侧边栏与底栏（全宽沉浸）");
        autoImmersiveCb.setTextColor(p.FG);
        autoImmersiveCb.setTextSize(12);
        autoImmersiveCb.setChecked(sp == null || sp.getBoolean(PREF_NOTES_AUTO_IMMERSIVE, true));
        form.addView(autoImmersiveCb, UiKit.gapBottom(ctx, 4));

        CheckBox autoHideTopBarCb = new CheckBox(ctx);
        autoHideTopBarCb.setText("进入笔记自动收起顶部工具栏（纯净全屏）");
        autoHideTopBarCb.setTextColor(p.FG);
        autoHideTopBarCb.setTextSize(12);
        autoHideTopBarCb.setChecked(sp != null && sp.getBoolean(PREF_NOTES_AUTO_HIDE_TOPBAR, false));
        form.addView(autoHideTopBarCb, UiKit.gapBottom(ctx, 4));

        CheckBox scrollAutoHideCb = new CheckBox(ctx);
        scrollAutoHideCb.setText("下滑阅读自动收起顶部工具栏");
        scrollAutoHideCb.setTextColor(p.FG);
        scrollAutoHideCb.setTextSize(12);
        scrollAutoHideCb.setChecked(sp == null || sp.getBoolean(PREF_NOTES_SCROLL_AUTO_HIDE, true));
        form.addView(scrollAutoHideCb, UiKit.gapBottom(ctx, 8));

        form.addView(UiKit.text(ctx, "提示：本页采用在线 WebView 加载，不向 APK 打包前端资源。切回在家/在外网络后点击刷新即可自动切换。", 11, p.MUTED, false));
        scroll.addView(form);

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("OpenWebUI 在线地址与沉浸设置")
                .setView(scroll)
                .setPositiveButton("保存", (d, w) -> {
                    String oldBase = resolveEffectiveBaseUrl();
                    cfg.setOpenWebUiLanUrl(lanEt.getText().toString().trim());
                    cfg.setOpenWebUiRemoteUrl(remoteEt.getText().toString().trim());
                    if (sp != null) {
                        sp.edit()
                                .putBoolean(PREF_NOTES_AUTO_IMMERSIVE, autoImmersiveCb.isChecked())
                                .putBoolean(PREF_NOTES_AUTO_HIDE_TOPBAR, autoHideTopBarCb.isChecked())
                                .putBoolean(PREF_NOTES_SCROLL_AUTO_HIDE, scrollAutoHideCb.isChecked())
                                .apply();
                    }
                    topBarCollapsed = autoHideTopBarCb.isChecked();
                    host.onSetNotesImmersive(autoImmersiveCb.isChecked());
                    host.onNotesChromeChanged();
                    updateRouteBadge();
                    String newBase = resolveEffectiveBaseUrl();
                    if (!oldBase.equals(newBase) || webView == null || currentUrl.isEmpty()) {
                        navigatePath("/notes");
                    }
                    host.toast("OpenWebUI 设置已保存");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // MCP 速览 InspectorDrawer (list_notes + get_note + OpsMarkdownRenderer)
    // =========================================================================

    private void openMcpQuickNotesDrawer() {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        McpServerStore store = host.mcpServerStore();
        McpServerStore.McpServerProfile srv = findOpenWebUiMcp(store);
        if (srv == null) {
            host.toast("请先在小 A 设置的「MCP 工具」中添加并启用 OpenWebUI MCP");
            return;
        }

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);

        TextView statusTv = UiKit.mono(ctx, "正在通过 MCP (" + srv.name + ") 拉取最近笔记…", 11, p.MUTED);
        content.addView(statusTv, UiKit.gapBottom(ctx, 8));

        LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button closeBtn = UiKit.button(ctx, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        final String targetId = "mcp_notes_quick";
        final long token = drawer.open(targetId, "OpenWebUI 笔记速览 (MCP)", srv.name, content, footer, true, null);

        bg.execute(() -> {
            String endpoint = resolveMcpEndpoint(srv);
            String bearer = host.configStore() != null ? host.configStore().getMcpToken(srv.id) : "";
            String listTool = resolveToolName(srv, "list_notes");
            try {
                McpClient client = host.mcpClient() != null ? host.mcpClient() : new McpClient();
                McpClient.CallResult res = client.callTool(endpoint, bearer, listTool, Collections.emptyMap(), srv.timeoutSec);
                ui.post(() -> {
                    if (!drawer.isSessionActive(token, targetId)) return;
                    if (!res.ok) {
                        statusTv.setText("拉取失败: " + res.text);
                        statusTv.setTextColor(p.ERROR);
                        return;
                    }
                    List<NoteItem> items = parseNoteItems(res.text);
                    if (items.isEmpty()) {
                        statusTv.setText("已返回原始结果（未解析出结构化笔记列表）：");
                        LinearLayout mdBox = new LinearLayout(ctx);
                        mdBox.setOrientation(LinearLayout.VERTICAL);
                        OpsMarkdownRenderer.renderInto(ctx, p, mdBox, res.text,
                                this::copyText, host::onOpenInTerminal);
                        listBox.addView(mdBox);
                        return;
                    }
                    statusTv.setText("共找到 " + items.size() + " 篇笔记（点击即可原生 Markdown 预览）");
                    statusTv.setTextColor(p.SUCCESS);
                    for (NoteItem item : items) {
                        LinearLayout card = new LinearLayout(ctx);
                        card.setOrientation(LinearLayout.VERTICAL);
                        card.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                        card.setBackground(UiKit.rippleBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1), p.ripple));
                        card.addView(UiKit.text(ctx, item.title.isEmpty() ? "(无标题笔记)" : item.title, 13, p.FG, true));
                        if (!item.id.isEmpty()) {
                            card.addView(UiKit.mono(ctx, "ID: " + item.id, 10, p.MUTED), UiKit.gapTop(ctx, 3));
                        }
                        card.setOnClickListener(v -> openSingleNotePreview(srv, item));
                        listBox.addView(card, UiKit.gapBottom(ctx, 6));
                    }
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                ui.post(() -> {
                    if (!drawer.isSessionActive(token, targetId)) return;
                    statusTv.setText("连接 MCP 失败: " + OpsPageContext.redactSecrets(msg));
                    statusTv.setTextColor(p.ERROR);
                });
            }
        });
    }

    private void openSingleNotePreview(McpServerStore.McpServerProfile srv, NoteItem item) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        TextView loadingTv = UiKit.mono(ctx, "正在读取笔记内容…", 11, p.MUTED);
        content.addView(loadingTv);

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        Button backListBtn = UiKit.button(ctx, p, "返回列表", UiKit.BtnStyle.SECONDARY, true);
        backListBtn.setOnClickListener(v -> openMcpQuickNotesDrawer());
        footer.addView(backListBtn, UiKit.gapEnd(ctx, 8));
        Button webBtn = UiKit.button(ctx, p, "在 WebView 中打开", UiKit.BtnStyle.PRIMARY, true);
        webBtn.setOnClickListener(v -> {
            drawer.close();
            if (!item.id.isEmpty()) navigatePath("/notes/" + item.id);
            else navigatePath("/notes");
        });
        footer.addView(webBtn);

        final String targetId = "mcp_note_detail:" + item.id;
        final long token = drawer.open(targetId, item.title.isEmpty() ? "笔记预览" : item.title,
                "MCP 原生 Markdown 预览", content, footer, true, null);

        bg.execute(() -> {
            String endpoint = resolveMcpEndpoint(srv);
            String bearer = host.configStore() != null ? host.configStore().getMcpToken(srv.id) : "";
            String getTool = resolveToolName(srv, "get_note");
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("note_id", item.id);
            args.put("id", item.id);
            try {
                McpClient client = host.mcpClient() != null ? host.mcpClient() : new McpClient();
                McpClient.CallResult res = client.callTool(endpoint, bearer, getTool, args, srv.timeoutSec);
                String md = extractNoteMarkdown(res.text);
                ui.post(() -> {
                    if (!drawer.isSessionActive(token, targetId)) return;
                    content.removeAllViews();
                    if (!res.ok) {
                        content.addView(UiKit.mono(ctx, "读取失败: " + res.text, 11, p.ERROR));
                        return;
                    }
                    OpsMarkdownRenderer.renderInto(ctx, p, content, md, this::copyText, host::onOpenInTerminal);
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                ui.post(() -> {
                    if (!drawer.isSessionActive(token, targetId)) return;
                    loadingTv.setText("读取失败: " + OpsPageContext.redactSecrets(msg));
                    loadingTv.setTextColor(p.ERROR);
                });
            }
        });
    }

    private static final class NoteItem {
        final String id;
        final String title;
        NoteItem(String id, String title) {
            this.id = id == null ? "" : id.trim();
            this.title = title == null ? "" : title.trim();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<NoteItem> parseNoteItems(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        List<NoteItem> out = new ArrayList<>();
        try {
            Object parsed = MiniJson.parse(raw.trim());
            List<Object> arr = null;
            if (parsed instanceof List) {
                arr = (List<Object>) parsed;
            } else if (parsed instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) parsed;
                if (m.get("notes") instanceof List) arr = (List<Object>) m.get("notes");
                else if (m.get("items") instanceof List) arr = (List<Object>) m.get("items");
                else if (m.get("data") instanceof List) arr = (List<Object>) m.get("data");
            }
            if (arr != null) {
                for (Object o : arr) {
                    if (!(o instanceof Map)) continue;
                    Map<String, Object> nm = (Map<String, Object>) o;
                    String id = MiniJson.optString(nm, "id", MiniJson.optString(nm, "note_id", ""));
                    String title = MiniJson.optString(nm, "title", MiniJson.optString(nm, "name", ""));
                    if (!id.isEmpty() || !title.isEmpty()) {
                        out.add(new NoteItem(id, title));
                    }
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static String extractNoteMarkdown(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        try {
            Object parsed = MiniJson.parse(t);
            if (parsed instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) parsed;
                String md = MiniJson.optString(m, "markdown", "");
                if (!md.isEmpty()) return md;
                String content = MiniJson.optString(m, "content", "");
                if (!content.isEmpty()) return content;
                if (m.get("data") instanceof Map) {
                    Map<String, Object> d = (Map<String, Object>) m.get("data");
                    if (d.get("content") instanceof Map) {
                        Map<String, Object> c = (Map<String, Object>) d.get("content");
                        String nestedMd = MiniJson.optString(c, "md", MiniJson.optString(c, "markdown", ""));
                        if (!nestedMd.isEmpty()) return nestedMd;
                    }
                }
            }
        } catch (Exception ignored) { }
        return t;
    }

    private static McpServerStore.McpServerProfile findOpenWebUiMcp(McpServerStore store) {
        if (store == null) return null;
        McpServerStore.McpServerProfile fallback = null;
        for (McpServerStore.McpServerProfile s : store.list()) {
            if (s == null) continue;
            String n = (s.id + " " + s.name + " " + s.url).toLowerCase(Locale.ROOT);
            if (n.contains("openwebui") || n.contains("18766") || n.contains("notes")) {
                if (s.enabled) return s;
                if (fallback == null) fallback = s;
            }
        }
        for (McpServerStore.McpServerProfile s : store.list()) {
            if (s != null && s.enabled) return s;
        }
        return fallback;
    }

    private static String resolveToolName(McpServerStore.McpServerProfile srv, String bareName) {
        if (srv != null && srv.cachedTools != null) {
            for (McpServerStore.McpToolDef td : srv.cachedTools) {
                if (td == null || td.name == null) continue;
                if (bareName.equals(td.name) || td.name.endsWith("__" + bareName)) {
                    return td.name;
                }
            }
        }
        return bareName;
    }

    private static String resolveMcpEndpoint(McpServerStore.McpServerProfile srv) {
        boolean isAway = false;
        boolean gwActive = false;
        String gwLanIp = "";
        int httpPort = 0;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
            gwActive = hgm.isRunning();
            gwLanIp = hgm.config().gatewayLanIp;
            httpPort = hgm.activeHttpProxyPort();
        } catch (Throwable ignored) { }
        return McpServerStore.resolveEffectiveUrl(srv, isAway, gwActive, gwLanIp, httpPort);
    }

    private void copyText(String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39_note", text == null ? "" : text));
        host.toast("已复制到剪贴板");
    }

    private static String sanitizeUrlForDisplay(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        try {
            Uri u = Uri.parse(url.trim());
            String scheme = u.getScheme() == null ? "http" : u.getScheme();
            String host = u.getHost() == null ? "" : u.getHost();
            int port = u.getPort();
            String path = u.getPath() == null ? "" : u.getPath();
            return scheme + "://" + host + (port > 0 ? (":" + port) : "") + path;
        } catch (Exception ignored) {
            return OpsPageContext.redactSecrets(url.trim());
        }
    }

    private static String extractSafePath(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        try {
            Uri u = Uri.parse(url.trim());
            String path = u.getPath();
            return path == null ? "/" : path;
        } catch (Exception ignored) {
            return "";
        }
    }
}
