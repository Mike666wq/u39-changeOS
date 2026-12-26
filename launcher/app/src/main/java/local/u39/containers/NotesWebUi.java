package local.u39.containers;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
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
 * v11.6.0 Zero-Bloat Online OpenWebUI Notes Workspace + MCP Quick-View Drawer.
 * - Loads the user's self-hosted OpenWebUI (Mint :3000) online via Android native WebView
 *   without bundling any frontend assets into the APK.
 * - Automatically switches between LAN and Away (EasyTier) URLs via HomeGatewayManager.
 * - Provides an "MCP 速览" InspectorDrawer that queries configured OpenWebUI MCP tools
 *   (list_notes / get_note) and renders note Markdown natively with OpsMarkdownRenderer.
 */
final class NotesWebUi {

    interface Host {
        OpsAgentConfigStore configStore();
        McpServerStore mcpServerStore();
        McpClient mcpClient();
        InspectorDrawer drawer();
        void onPageContextChanged();
        void onOpenInTerminal(String cmd);
        void toast(String msg);
    }

    private final Context ctx;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private LinearLayout rootPage;
    private TextView routeBadgeTv;
    private TextView pageTitleTv;
    private ProgressBar progressBar;
    private WebView webView;

    private boolean initializedLoad = false;
    private boolean pageActive = false;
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
        rootPage = new LinearLayout(ctx);
        rootPage.setOrientation(LinearLayout.VERTICAL);
        rootPage.setBackgroundColor(p.BG);

        // Top lightweight toolbar
        LinearLayout topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setBackgroundColor(p.CARD_ELEVATED);
        topBar.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 8), UiKit.dp(ctx, 14), UiKit.dp(ctx, 8));

        LinearLayout infoRow = new LinearLayout(ctx);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);

        routeBadgeTv = UiKit.badge(ctx, "LAN", p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22));
        infoRow.addView(routeBadgeTv, UiKit.gapEnd(ctx, 8));

        pageTitleTv = UiKit.mono(ctx, "OpenWebUI 知识笔记", 11, p.MUTED);
        pageTitleTv.setSingleLine(true);
        pageTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        infoRow.addView(pageTitleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(infoRow, UiKit.gapBottom(ctx, 6));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        Button notesBtn = UiKit.button(ctx, p, "笔记", UiKit.BtnStyle.PRIMARY, true);
        notesBtn.setOnClickListener(v -> navigatePath("/notes"));
        btnRow.addView(notesBtn, UiKit.gapEnd(ctx, 6));

        Button kbBtn = UiKit.button(ctx, p, "知识库", UiKit.BtnStyle.SECONDARY, true);
        kbBtn.setOnClickListener(v -> navigatePath("/workspace/knowledge"));
        btnRow.addView(kbBtn, UiKit.gapEnd(ctx, 6));

        Button homeBtn = UiKit.button(ctx, p, "首页", UiKit.BtnStyle.GHOST, true);
        homeBtn.setOnClickListener(v -> navigatePath("/"));
        btnRow.addView(homeBtn, UiKit.gapEnd(ctx, 6));

        Button backBtn = UiKit.button(ctx, p, "后退", UiKit.BtnStyle.GHOST, true);
        backBtn.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
            } else {
                host.toast("已在最前页");
            }
        });
        btnRow.addView(backBtn, UiKit.gapEnd(ctx, 6));

        Button reloadBtn = UiKit.button(ctx, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        reloadBtn.setOnClickListener(v -> {
            updateRouteBadge();
            if (webView != null) {
                if (webView.getUrl() == null || webView.getUrl().isEmpty()) {
                    navigatePath("/notes");
                } else {
                    webView.reload();
                }
            }
        });
        btnRow.addView(reloadBtn, UiKit.gapEnd(ctx, 6));

        Button mcpQuickBtn = UiKit.button(ctx, p, "MCP 速览", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        mcpQuickBtn.setOnClickListener(v -> openMcpQuickNotesDrawer());
        btnRow.addView(mcpQuickBtn, UiKit.gapEnd(ctx, 6));

        Button cfgBtn = UiKit.button(ctx, p, "地址设置", UiKit.BtnStyle.GHOST, true);
        cfgBtn.setOnClickListener(v -> showUrlSettingsDialog());
        btnRow.addView(cfgBtn);

        topBar.addView(UiKit.scrollableRow(ctx, btnRow));
        rootPage.addView(topBar);

        progressBar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        rootPage.addView(progressBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 2)));
        rootPage.addView(UiKit.divider(ctx, p, false));

        // Android native WebView (standard security defaults preserved)
        webView = new WebView(ctx);
        webView.setBackgroundColor(p.BG);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);

        webView.setWebViewClient(new WebViewClient() {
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
                updateHeaderTitle();
                host.onPageContextChanged();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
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
                    updateHeaderTitle();
                    host.onPageContextChanged();
                }
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            String safeUrl = sanitizeUrlForDisplay(url);
            host.toast("检测到文件下载请求，请在浏览器或桌面端保存：" + safeUrl);
        });

        rootPage.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        updateRouteBadge();
        return rootPage;
    }

    void setActive(boolean active) {
        this.pageActive = active;
        if (webView == null) return;
        if (active) {
            webView.onResume();
            updateRouteBadge();
            if (!initializedLoad) {
                initializedLoad = true;
                navigatePath("/notes");
            }
        } else {
            webView.onPause();
        }
    }

    void destroy() {
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.destroy();
            } catch (Throwable ignored) { }
            webView = null;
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
            host.toast("请先点击「地址设置」配置 OpenWebUI 地址");
            return;
        }
        String cleanBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        String cleanPath = (path == null || path.isEmpty()) ? "/notes" : (path.startsWith("/") ? path : ("/" + path));
        String target = cleanBase + cleanPath;
        currentUrl = target;
        updateRouteBadge();
        updateHeaderTitle();
        if (webView != null) webView.loadUrl(target);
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
        boolean gwActive = false;
        try {
            HomeGatewayManager hgm = HomeGatewayManager.shared();
            isAway = hgm.presence() == HomeGatewayManager.Presence.AWAY;
            gwActive = hgm.isRunning();
        } catch (Throwable ignored) { }
        String base = resolveEffectiveBaseUrl();
        String label = isAway
                ? (gwActive ? "EasyTier · 网关" : "EasyTier")
                : "LAN 直连";
        int col = isAway ? p.SUCCESS : p.ACCENT;
        routeBadgeTv.setText(label + " · " + sanitizeHostPort(base));
        routeBadgeTv.setTextColor(col);
        routeBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(col, p.dark ? 36 : 22),
                UiKit.dp(ctx, 999), 0, 0));
    }

    private void updateHeaderTitle() {
        if (pageTitleTv == null) return;
        String path = extractSafePath(currentUrl);
        if (!currentTitle.isEmpty()) {
            pageTitleTv.setText(currentTitle + (path.isEmpty() ? "" : (" · " + path)));
        } else if (!path.isEmpty()) {
            pageTitleTv.setText("OpenWebUI " + path);
        } else {
            pageTitleTv.setText("OpenWebUI 知识笔记");
        }
    }

    private void showUrlSettingsDialog() {
        OpsAgentConfigStore cfg = host.configStore();
        if (cfg == null) return;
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
        form.addView(remoteEt, UiKit.gapBottom(ctx, 6));

        form.addView(UiKit.text(ctx, "提示：本页采用在线 WebView 加载，不向 APK 打包前端资源。切回在家/在外网络后点击刷新即可自动切换。", 11, p.MUTED, false));

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("OpenWebUI 在线地址设置")
                .setView(form)
                .setPositiveButton("保存并加载", (d, w) -> {
                    cfg.setOpenWebUiLanUrl(lanEt.getText().toString().trim());
                    cfg.setOpenWebUiRemoteUrl(remoteEt.getText().toString().trim());
                    updateRouteBadge();
                    navigatePath("/notes");
                    host.toast("OpenWebUI 地址已保存");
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

    private static String sanitizeHostPort(String url) {
        if (url == null || url.trim().isEmpty()) return "未配置";
        try {
            Uri u = Uri.parse(url.trim());
            String h = u.getHost();
            int port = u.getPort();
            if (h != null && !h.isEmpty()) {
                return port > 0 ? (h + ":" + port) : h;
            }
        } catch (Exception ignored) { }
        return url.trim();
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
