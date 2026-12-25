package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * v7.0-M3 Compute & Containers Hub + InspectorDrawer Business Drawers:
 * - Owns Containers, Compose, and Images/Apps pages (extracted from MainActivity).
 * - Implements 4 macOS InspectorDrawer flows with monotonic sessionToken anti-cross-talk
 *   and sticky bottom footers:
 *     1. Container Inspector (status, power, 3-hop ports, embedded QR, mounts, docker inspect)
 *     2. Container Live Logs (dark monospace stream, keyword filter, copy, terminal follow)
 *     3. Compose Unified [compose.yml | .env] Drawer (Segmented Control + validate & sync)
 *     4. Image / Template 9-Dim ARM64 Compatibility Preview Drawer + Run Container Drawer
 */
final class ComputeHubUi {

    interface Host {
        InstanceContext activeContext();
        GuestFiles activeFiles();
        InstalledAppStore activeAppStore();
        PortForwardStore activePortStore();
        SharedPreferences prefs();
        InspectorDrawer drawer();
        Arm64BuildWorkflow.BuildNode activeClusterNode();
        void onOpenClusterSwitcher();
        List<DockerClient.VolumeInfo> cachedVolumes();
        void onToggleEngine();
        void onPromptStartEngine(String msg);
        void onRunDockerQuick(String cmd, String okMsg);
        void onOpenInTerminal(String cmd);
        void onOpenSshSession(String title, String sshCmd);
        void onNavigateLegacy(int navIndex);
        void onPickFile(int reqCode);
        void onShowRemoteDirBrowser(String title, String dirPath);
        void onShowTextViewer(String title, String body);
        void onDataChanged();
        void onSyncGlobalButtons();
        void toast(String msg);
        String detectLanIp();
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;
    private final int reqYaml;
    private final int reqTar;

    // Cached compute lists
    private List<DockerClient.ContainerInfo> cachedContainers = Collections.emptyList();
    private List<DockerClient.ImageInfo> cachedImages = Collections.emptyList();

    // Containers page widgets
    private int containerFilter = 0; // 0=all, 1=running, 2=stopped
    private LinearLayout containersList;
    private TextView containersMeta;
    private final Button[] filterBtns = new Button[3];
    private EditText containersSearchEt;
    private Button containersRunBtn, containersPruneBtn, containersRefreshBtn;

    // Compose page widgets
    private LinearLayout composeSplit, composeStackList, composeRightPane;
    private ScrollView composeLeftScroll;
    private View composeSplitDiv;
    private TextView composeEditorTitle, composeStatusBadge;
    private Button composeValBtn, composeUpBtn, composeStopBtn, composeDownBtn, composeLogBtn;
    private EditText composeEditor;
    private String editingProjectId; // null = built-in
    private String editingProjectName = "持久 Nginx 示例";

    // Images page widgets
    private int imagesSubTab = 0; // 0=GitHub, 1=Local/Node Images, 2=Catalog, 3=Apps, 4=Registry(on-demand), 5=Builder(on-demand)
    private Button imgSubGitHubBtn, imgSubAppsBtn, imgSubLocalBtn, imgSubCatalogBtn;
    private Button imgTarBtn, imgPruneBtn, imgRefreshBtn, imgPullBtn, imgMoreToolsBtn;
    private View imgGitHubPane, imgAppsPane, imgLocalPane, imgCatalogPane, imgRegistryPane, imgBuilderPane;
    private TextView containersSubtitleTv, composeSubtitleTv, imagesSubtitleTv;
    private GitHubUi gitHubUi;
    private AppDeployWizard appDeployWizard;
    private BuildRegistryUi buildRegistryUi;
    private LinearLayout localImagesList, catalogList, hubResultsList;
    private EditText pullInput;

    ComputeHubUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui,
                 Host host, int reqYaml, int reqTar) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
        this.reqYaml = reqYaml;
        this.reqTar = reqTar;
    }

    // =========================================================================
    // PURE-JAVA UNIT-TESTABLE HELPERS (v7.0-M3)
    // =========================================================================

    /** Filters log output line-by-line (case-insensitive substring match). */
    static List<String> filterLogLines(String rawLogs, String keyword) {
        List<String> out = new ArrayList<>();
        if (rawLogs == null || rawLogs.isEmpty()) return out;
        String q = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String[] lines = rawLogs.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String ln : lines) {
            if (q.isEmpty() || ln.toLowerCase(Locale.ROOT).contains(q)) {
                out.add(ln);
            }
        }
        return out;
    }

    /** Picks the best URL for QR code rendering (prefers LAN-accessible IP when within 78-byte QR cap). */
    static String resolveQrTargetUrl(List<DockerClient.PortBinding> webBindings, String lanIp) {
        if (webBindings == null || webBindings.isEmpty()) return "";
        DockerClient.PortBinding best = null;
        for (DockerClient.PortBinding b : webBindings) {
            if (b != null && b.isBrowserAccessible()) {
                if (b.lanExposed) { best = b; break; }
                if (best == null) best = b;
            }
        }
        if (best == null) return "";
        String url = best.browserUrl();
        if (url == null || url.isEmpty()) return "";
        if (lanIp != null && !lanIp.trim().isEmpty() && !"127.0.0.1".equals(lanIp.trim())) {
            String lanUrl = url.replace("127.0.0.1", lanIp.trim());
            if (lanUrl.getBytes(StandardCharsets.UTF_8).length <= 78) {
                return lanUrl;
            }
        }
        return url.getBytes(StandardCharsets.UTF_8).length <= 78 ? url : "";
    }

    /** Unified Compose drawer Segmented Control labels. */
    static String[] composeDrawerTabLabels() {
        return new String[]{"compose.yml", ".env"};
    }

    /** Builds a clean preview YAML snippet for an image in the Preview Drawer. */
    static String buildImageQuickYaml(String imageRef, String suggestedPort, String suggestedMount) {
        String ref = (imageRef == null || imageRef.trim().isEmpty()) ? "nginx:alpine" : imageRef.trim();
        String svc = ref.toLowerCase(Locale.ROOT)
                .replaceAll(".*/", "")
                .replaceAll(":.*", "")
                .replaceAll("[^a-z0-9_-]", "");
        if (svc.isEmpty()) svc = "app";
        StringBuilder sb = new StringBuilder();
        sb.append("services:\n  ").append(svc).append(":\n");
        sb.append("    image: ").append(ref).append("\n");
        sb.append("    restart: unless-stopped\n");
        if (suggestedPort != null && !suggestedPort.trim().isEmpty()) {
            sb.append("    ports:\n      - \"").append(suggestedPort.trim()).append("\"\n");
        }
        if (suggestedMount != null && !suggestedMount.trim().isEmpty()) {
            sb.append("    volumes:\n      - ").append(suggestedMount.trim()).append("\n");
        }
        return sb.toString();
    }

    // =========================================================================
    // STATE ACCESSORS
    // =========================================================================

    List<DockerClient.ContainerInfo> cachedContainers() { return cachedContainers; }
    List<DockerClient.ImageInfo> cachedImages() { return cachedImages; }
    String activeComposeProjectName() { return editingProjectName == null ? "" : editingProjectName; }

    void clearCachesOnStop() {
        cachedContainers = Collections.emptyList();
        cachedImages = Collections.emptyList();
        renderContainers();
        renderImages();
    }

    void refreshInstalledApps() {
        if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
    }

    void applyResponsiveLayout() {
        boolean compact = UiKit.isCompact(activity);
        if (composeSplit != null && composeLeftScroll != null && composeRightPane != null) {
            composeSplit.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            if (compact) {
                composeLeftScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 136)));
                if (composeSplitDiv != null) {
                    composeSplitDiv.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1)));
                }
                composeRightPane.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            } else {
                composeLeftScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 0.30f));
                if (composeSplitDiv != null) {
                    composeSplitDiv.setLayoutParams(new LinearLayout.LayoutParams(
                            UiKit.dp(activity, 1), LinearLayout.LayoutParams.MATCH_PARENT));
                }
                composeRightPane.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 0.70f));
            }
        }
    }

    void syncActionButtons() {
        boolean vmReady = GuestService.canSend();
        int stoppedCnt = 0;
        for (DockerClient.ContainerInfo c : cachedContainers) if (!c.isRunning()) stoppedCnt++;
        UiKit.setBtnEnabled(containersRunBtn, vmReady);
        UiKit.setBtnEnabled(containersRefreshBtn, vmReady);
        UiKit.setBtnEnabled(containersPruneBtn, vmReady && stoppedCnt > 0);
        UiKit.setBtnEnabled(imgTarBtn, vmReady);
        UiKit.setBtnEnabled(imgPruneBtn, vmReady);
        UiKit.setBtnEnabled(imgRefreshBtn, vmReady);
        UiKit.setBtnEnabled(imgPullBtn, vmReady);
        if (buildRegistryUi != null) buildRegistryUi.syncEngineState();
        syncComposeButtons();
    }

    void importTemplateToCompose(String name, String yaml, String envContent) {
        if (envContent == null) {
            if (composeEditor != null) composeEditor.setText(yaml);
            if (composeEditorTitle != null) composeEditorTitle.setText("模板草稿：" + name + "（未保存）");
            host.toast("已将版本化模板「" + name + "」载入编排编辑器");
            return;
        }
        try {
            GuestFiles.ProjectEntry entry = host.activeFiles().importYaml(
                    new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), name);
            if (!envContent.trim().isEmpty()) {
                new ComposeEnvStore(host.activeContext().instanceDir).save(entry.id, envContent);
            }
            editingProjectId = entry.id;
            editingProjectName = entry.name;
            if (composeEditor != null) composeEditor.setText(yaml);
            if (composeEditorTitle != null) composeEditorTitle.setText("项目：" + entry.name + "（已绑定 .env）");
            loadComposeState();
            host.toast("已创建项目「" + entry.name + "」并同步绑定 .env");
        } catch (IOException ex) {
            if (composeEditor != null) composeEditor.setText(yaml);
            if (composeEditorTitle != null) composeEditorTitle.setText("模板草稿：" + name + "（保存失败）");
            host.toast("创建项目或保存 .env 失败：" + ex.getMessage());
        }
    }

    void onYamlImported(GuestFiles.ProjectEntry entry) {
        editingProjectId = entry.id;
        editingProjectName = entry.name;
        loadComposeState();
        host.toast("已导入 Compose: " + entry.name);
    }

    // =========================================================================
    // PAGE 1: CONTAINERS
    // =========================================================================

    View buildContainersPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        HeaderPack rh = buildPageHeader("容器", "管理全部 " + ContainerRuntime.active().displayName() + " 容器、端口与挂载卷");
        containersSubtitleTv = rh.subtitleTv;
        TextView subtitleTv = rh.subtitleTv;
        String[] fl = {"全部", "运行中", "已停止"};
        for (int i = 0; i < 3; i++) {
            final int f = i;
            Button b = UiKit.button(activity, p, fl[i], i == 0 ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.GHOST, true);
            b.setOnClickListener(v -> {
                containerFilter = f;
                updateFilterButtons();
                renderContainers();
            });
            filterBtns[i] = b;
            rh.actions.addView(b, UiKit.gapEnd(activity, 4));
        }
        containersPruneBtn = UiKit.button(activity, p, "清理已停止", UiKit.BtnStyle.SECONDARY, true);
        containersPruneBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("清理所有已停止容器？")
                .setMessage("将执行 docker container prune -f，仅移除已停止容器，/persist 目录与命名卷数据会保留。")
                .setPositiveButton("清理", (d, w) -> host.onRunDockerQuick("docker container prune -f", "已清理所有已停止容器"))
                .setNegativeButton("取消", null).show());
        rh.actions.addView(containersPruneBtn, UiKit.gapEnd(activity, 6));

        containersRunBtn = UiKit.button(activity, p, "+ 运行容器", UiKit.BtnStyle.PRIMARY, true);
        containersRunBtn.setOnClickListener(v -> showRunContainerDrawer("", "", null));
        rh.actions.addView(containersRunBtn, UiKit.gapEnd(activity, 6));

        Button runtimeBtn = UiKit.button(activity, p, "引擎: " + ContainerRuntime.active().displayName(), UiKit.BtnStyle.SECONDARY, true);
        runtimeBtn.setOnClickListener(v -> {
            ContainerRuntime.Engine next = ContainerRuntime.activeEngine() == ContainerRuntime.Engine.DOCKER
                    ? ContainerRuntime.Engine.PODMAN : ContainerRuntime.Engine.DOCKER;
            ContainerRuntime.setActiveEngine(next);
            host.prefs().edit().putString("container_runtime_engine", next.bin).apply();
            runtimeBtn.setText("引擎: " + next.label);
            if (subtitleTv != null) {
                subtitleTv.setText("管理全部 " + next.label + " 容器、端口与挂载卷");
            }
            host.toast("已切换容器引擎至 " + next.label);
            if (GuestService.canSend()) {
                refreshContainers();
                refreshImages();
            }
        });
        rh.actions.addView(runtimeBtn, UiKit.gapEnd(activity, 6));

        containersRefreshBtn = UiKit.button(activity, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        containersRefreshBtn.setOnClickListener(v -> refreshContainers());
        rh.actions.addView(containersRefreshBtn);

        page.addView(rh.root);
        page.addView(UiKit.divider(activity, p, false));

        LinearLayout metaBar = new LinearLayout(activity);
        metaBar.setOrientation(LinearLayout.HORIZONTAL);
        metaBar.setGravity(Gravity.CENTER_VERTICAL);
        metaBar.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 6), UiKit.dp(activity, 16), UiKit.dp(activity, 6));
        containersMeta = UiKit.text(activity, "", 12, p.MUTED, false);
        metaBar.addView(containersMeta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        containersSearchEt = UiKit.input(activity, p, "筛选容器名 / 镜像 / 端口…", false);
        containersSearchEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        containersSearchEt.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5), UiKit.dp(activity, 10), UiKit.dp(activity, 5));
        containersSearchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { renderContainers(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        metaBar.addView(containersSearchEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(metaBar);

        ScrollView scroll = new ScrollView(activity);
        containersList = new LinearLayout(activity);
        containersList.setOrientation(LinearLayout.VERTICAL);
        containersList.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 20));
        scroll.addView(containersList);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void updateFilterButtons() {
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == containerFilter);
            filterBtns[i].setTextColor(sel ? p.ACCENT : p.MUTED);
            filterBtns[i].setBackground(sel
                    ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, 26), UiKit.dp(activity, 6), p.ACCENT, UiKit.dp(activity, 1))
                    : null);
        }
    }

    void onClusterTargetChanged() {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        if (containersSubtitleTv != null) {
            containersSubtitleTv.setText(remote
                    ? ("远端节点 " + target.name + " (" + target.host + ") · 管理 Docker 容器与端口映射")
                    : ("管理全部 " + ContainerRuntime.active().displayName() + " 容器、端口与挂载卷"));
        }
        if (composeSubtitleTv != null) {
            composeSubtitleTv.setText(remote
                    ? ("远端节点 " + target.name + " (" + target.host + ") · 同步 YAML / .env 并远程部署 Compose")
                    : "切换项目后直接编辑 YAML 或打开联排抽屉同步 .env");
        }
        if (imagesSubtitleTv != null) {
            imagesSubtitleTv.setText(remote
                    ? ("远端节点 " + target.name + " (" + target.host + ") · 节点镜像与按需工具")
                    : "GitHub 开源发现、9 维兼容检测、图形化部署与本地镜像管理");
        }
        if (imgSubLocalBtn != null) {
            imgSubLocalBtn.setText(remote ? ("节点镜像 · " + (target.name.length() > 6 ? target.name.substring(0, 6) + "…" : target.name)) : "本地镜像");
        }
        cachedContainers = Collections.emptyList();
        cachedImages = Collections.emptyList();
        renderContainers();
        renderImages();
        if (ClusterExec.isTargetReady(host.activeClusterNode(), GuestService.canSend())) {
            refreshContainers();
            refreshImages();
        }
    }

    void refreshContainers() {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { renderContainers(); return; }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.ContainerInfo> list = DockerClient.listContainers(tok, target);
            ui.post(() -> {
                cachedContainers = list;
                host.onDataChanged();
                renderContainers();
            });
        });
    }

    void renderContainers() {
        if (containersList == null) return;
        containersList.removeAllViews();
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) {
            containersMeta.setText("客体端口 18080 自动转发至本机 127.0.0.1:" + host.activeContext().webPort);
            containersList.addView(UiKit.emptyState(activity, p, "调度引擎尚未启动",
                    "启动本机 Linux 虚拟机后即可管理本机容器；或切换右上角目标至远端局域网节点直连。", "启动引擎", v -> host.onToggleEngine()));
            return;
        }
        int running = 0;
        for (DockerClient.ContainerInfo c : cachedContainers) if (c.isRunning()) running++;
        String query = containersSearchEt == null ? "" : containersSearchEt.getText().toString();
        List<DockerClient.ContainerInfo> shown = DockerClient.filterContainers(cachedContainers, containerFilter, query);
        host.onSyncGlobalButtons();
        containersMeta.setText((remote ? ("节点 " + target.name + " (" + target.host + ") · ") : "")
                + "共 " + cachedContainers.size() + " 个容器（运行中 " + running + " · 匹配 " + shown.size() + "）"
                + (remote ? "" : (" · 主转发 :" + host.activeContext().webPort)));
        if (shown.isEmpty()) {
            containersList.addView(UiKit.emptyState(activity, p, "当前没有符合条件的容器",
                    "点击右上角「+ 运行容器」可直接指定镜像、端口和本地挂载卷，或清空右侧筛选词。", "+ 运行容器",
                    v -> showRunContainerDrawer("", "", null)));
            return;
        }
        PortForwardStore ps = host.activePortStore();
        List<PortForwardStore.Mapping> fwdList = ps != null ? ps.list() : Collections.emptyList();
        int defaultWebPort = host.activeContext().webPort;
        for (DockerClient.ContainerInfo c : shown) {
            boolean isRun = c.isRunning();
            int tint = isRun ? p.SUCCESS : p.MUTED;
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
            card.setBackground(UiKit.roundBg(
                    isRun ? UiKit.withAlpha(p.ACCENT, p.dark ? 14 : 7) : p.CARD,
                    UiKit.dp(activity, 12),
                    isRun ? UiKit.withAlpha(p.ACCENT, 80) : p.EDGE,
                    UiKit.dp(activity, 1)));

            // Row 1: status pill + name + image badge + uptime
            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.badge(activity, isRun ? "运行中" : "已停止", tint, UiKit.withAlpha(tint, 34)),
                    UiKit.gapEnd(activity, 8));
            TextView nameTv = UiKit.text(activity, c.name, 14, p.FG, true);
            nameTv.setSingleLine(true);
            top.addView(nameTv, UiKit.gapEnd(activity, 8));
            top.addView(UiKit.badge(activity, c.image, p.INFO, UiKit.withAlpha(p.INFO, 26)),
                    UiKit.gapEnd(activity, 8));
            TextView stTv = UiKit.mono(activity, c.status, 10, p.MUTED);
            stTv.setGravity(Gravity.END);
            stTv.setSingleLine(true);
            top.addView(stTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.setOnClickListener(v -> showContainerInspectorDrawer(c));
            card.addView(top);

            // Row 2: port mapping chips
            List<DockerClient.PortBinding> bindings = DockerClient.parsePortBindingsForNode(c.ports, fwdList, defaultWebPort, target);
            List<DockerClient.PortBinding> webBindings = new ArrayList<>();
            LinearLayout portRow = new LinearLayout(activity);
            portRow.setOrientation(LinearLayout.HORIZONTAL);
            portRow.setGravity(Gravity.CENTER_VERTICAL);
            if (bindings.isEmpty()) {
                portRow.addView(UiKit.badge(activity, "未映射端口", p.MUTED, UiKit.withAlpha(p.EDGE, 80)));
            } else {
                for (DockerClient.PortBinding b : bindings) {
                    if (b.isBrowserAccessible()) webBindings.add(b);
                    int pColor = b.isBrowserAccessible() ? p.INFO : p.MUTED;
                    portRow.addView(UiKit.badge(activity, b.humanLabel(), pColor, UiKit.withAlpha(pColor, 26)),
                            UiKit.gapEnd(activity, 6));
                }
            }
            card.addView(UiKit.scrollableRow(activity, portRow), UiKit.gapTop(activity, 8));

            // Row 3: high-frequency primary actions + overflow menu (⋮)
            LinearLayout acts = new LinearLayout(activity);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            acts.setGravity(Gravity.CENTER_VERTICAL);

            if (!webBindings.isEmpty() && isRun) {
                Button webBtn = UiKit.button(activity, p, "浏览器", UiKit.BtnStyle.PRIMARY, true);
                webBtn.setOnClickListener(v -> openContainerInBrowser(c.name, webBindings));
                acts.addView(webBtn, UiKit.gapEnd(activity, 6));
            } else if (!isRun) {
                Button startBtn = UiKit.button(activity, p, "启动", UiKit.BtnStyle.PRIMARY, true);
                startBtn.setOnClickListener(v -> {
                    UiKit.setBtnEnabled(startBtn, false, "启动中…");
                    host.onRunDockerQuick("docker start " + DockerClient.shQuote(c.id), "已启动 " + c.name);
                });
                acts.addView(startBtn, UiKit.gapEnd(activity, 6));
            }

            Button logBtn = UiKit.button(activity, p, "日志", UiKit.BtnStyle.SECONDARY, true);
            logBtn.setOnClickListener(v -> showContainerLogsDrawer(c));
            acts.addView(logBtn, UiKit.gapEnd(activity, 6));

            Button inspBtn = UiKit.button(activity, p, "详情", UiKit.BtnStyle.SECONDARY, true);
            inspBtn.setOnClickListener(v -> showContainerInspectorDrawer(c));
            acts.addView(inspBtn, UiKit.gapEnd(activity, 6));

            Button moreBtn = UiKit.button(activity, p, "⋮", UiKit.BtnStyle.SECONDARY, true);
            moreBtn.setContentDescription("更多操作 " + c.name);
            moreBtn.setMinWidth(UiKit.dp(activity, 36));
            moreBtn.setMinimumWidth(UiKit.dp(activity, 36));
            moreBtn.setOnClickListener(v -> showContainerOverflowMenu(c, isRun));
            acts.addView(moreBtn);

            card.addView(UiKit.scrollableRow(activity, acts), UiKit.gapTop(activity, 10));
            containersList.addView(card, UiKit.gapTop(activity, 10));
        }
    }

    private void showContainerOverflowMenu(DockerClient.ContainerInfo c, boolean isRun) {
        String[] items = isRun
                ? new String[]{"进入终端 (exec)", "重启容器", "停止容器", "删除容器"}
                : new String[]{"启动容器", "删除容器"};
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("容器操作 · " + c.name)
                .setItems(items, (d, which) -> {
                    if (isRun) {
                        if (which == 0) {
                            host.onOpenInTerminal("docker exec -it " + DockerClient.shQuote(c.name) + " sh");
                        } else if (which == 1) {
                            host.onRunDockerQuick("docker restart " + DockerClient.shQuote(c.id), "已重启 " + c.name);
                        } else if (which == 2) {
                            host.onRunDockerQuick("docker stop " + DockerClient.shQuote(c.id), "已停止 " + c.name);
                        } else if (which == 3) {
                            confirmDeleteContainer(c);
                        }
                    } else {
                        if (which == 0) {
                            host.onRunDockerQuick("docker start " + DockerClient.shQuote(c.id), "已启动 " + c.name);
                        } else if (which == 1) {
                            confirmDeleteContainer(c);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteContainer(DockerClient.ContainerInfo c) {
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("删除容器 " + c.name + "？")
                .setMessage("仅移除容器实例，/persist 目录与命名卷数据会保留。")
                .setPositiveButton("删除", (d, w) -> host.onRunDockerQuick("docker rm -f " + DockerClient.shQuote(c.id), "已删除 " + c.name))
                .setNegativeButton("取消", null).show();
    }

    // =========================================================================
    // DRAWER 1: CONTAINER INSPECTOR (Ports + Embedded QR + Mounts + Inspect)
    // =========================================================================

    void showContainerInspectorDrawer(DockerClient.ContainerInfo c) {
        if (c == null || !GuestService.canSend()) return;
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        boolean isRun = c.isRunning();
        String targetId = "container:" + c.id;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        // Status & Quick Power Card
        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        int tint = isRun ? p.SUCCESS : p.MUTED;
        statusRow.addView(UiKit.badge(activity, isRun ? "运行中" : "已停止", tint, UiKit.withAlpha(tint, 36)),
                UiKit.gapEnd(activity, 8));
        statusRow.addView(UiKit.mono(activity, c.status, 11, p.MUTED));
        box.addView(statusRow);

        LinearLayout quickRow = new LinearLayout(activity);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        Button pwrBtn = UiKit.button(activity, p, isRun ? "停止" : "启动",
                isRun ? UiKit.BtnStyle.SECONDARY : UiKit.BtnStyle.PRIMARY, true);
        pwrBtn.setOnClickListener(v -> {
            host.onRunDockerQuick((isRun ? "docker stop " : "docker start ") + DockerClient.shQuote(c.id),
                    isRun ? "已停止 " + c.name : "已启动 " + c.name);
            drawer.close();
        });
        quickRow.addView(pwrBtn, UiKit.gapEnd(activity, 6));

        Button rsBtn = UiKit.button(activity, p, "重启", UiKit.BtnStyle.SECONDARY, true);
        UiKit.setBtnEnabled(rsBtn, isRun);
        rsBtn.setOnClickListener(v -> {
            host.onRunDockerQuick("docker restart " + DockerClient.shQuote(c.id), "已重启 " + c.name);
            drawer.close();
        });
        quickRow.addView(rsBtn, UiKit.gapEnd(activity, 6));

        Button logBtn = UiKit.button(activity, p, "实时日志", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        logBtn.setOnClickListener(v -> showContainerLogsDrawer(c));
        quickRow.addView(logBtn);
        box.addView(UiKit.scrollableRow(activity, quickRow), UiKit.gapTop(activity, 10));

        // 3-Hop Port Chain + Embedded QR Code
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        PortForwardStore ps = host.activePortStore();
        List<PortForwardStore.Mapping> fwdList = ps != null ? ps.list() : Collections.emptyList();
        List<DockerClient.PortBinding> bindings = DockerClient.parsePortBindingsForNode(c.ports, fwdList, host.activeContext().webPort, target);
        List<DockerClient.PortBinding> webBindings = new ArrayList<>();

        UiKit.FormSection portSec = UiKit.formSection(activity, p, "三级端口链路与二维码");
        LinearLayout portBody = new LinearLayout(activity);
        portBody.setOrientation(LinearLayout.VERTICAL);
        if (bindings.isEmpty()) {
            portBody.addView(UiKit.text(activity, "该容器未声明端口映射。", 12, p.MUTED, false));
        } else {
            for (DockerClient.PortBinding b : bindings) {
                if (b.isBrowserAccessible()) webBindings.add(b);
                TextView ptv = UiKit.mono(activity, "• " + b.humanLabel()
                        + (b.isBrowserAccessible() ? "  →  " + b.browserUrl() : ""), 11,
                        b.isBrowserAccessible() ? p.INFO : p.MUTED);
                ptv.setTextIsSelectable(true);
                portBody.addView(ptv, UiKit.gapTop(activity, 4));
            }
            String qrUrl = resolveQrTargetUrl(webBindings, host.detectLanIp());
            if (!qrUrl.isEmpty()) {
                LinearLayout qrCard = new LinearLayout(activity);
                qrCard.setOrientation(LinearLayout.HORIZONTAL);
                qrCard.setGravity(Gravity.CENTER_VERTICAL);
                qrCard.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
                qrCard.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                Bitmap qrBmp = renderQrBitmap(qrUrl, UiKit.dp(activity, 96));
                if (qrBmp != null) {
                    ImageView iv = new ImageView(activity);
                    iv.setImageBitmap(qrBmp);
                    qrCard.addView(iv, new LinearLayout.LayoutParams(UiKit.dp(activity, 96), UiKit.dp(activity, 96)));
                }
                LinearLayout qrMeta = new LinearLayout(activity);
                qrMeta.setOrientation(LinearLayout.VERTICAL);
                qrMeta.setPadding(UiKit.dp(activity, 12), 0, 0, 0);
                qrMeta.addView(UiKit.text(activity, "手机扫码直达服务", 12, p.FG, true));
                TextView urlTv = UiKit.mono(activity, qrUrl, 11, p.ACCENT);
                urlTv.setTextIsSelectable(true);
                qrMeta.addView(urlTv, UiKit.gapTop(activity, 4));
                LinearLayout qrBtns = new LinearLayout(activity);
                qrBtns.setOrientation(LinearLayout.HORIZONTAL);
                Button openB = UiKit.button(activity, p, "浏览器打开", UiKit.BtnStyle.PRIMARY, true);
                openB.setOnClickListener(v -> launchBrowserUrl(qrUrl));
                qrBtns.addView(openB, UiKit.gapEnd(activity, 6));
                Button copyB = UiKit.button(activity, p, "复制", UiKit.BtnStyle.SECONDARY, true);
                copyB.setOnClickListener(v -> copyToClipboard("u39-url", qrUrl, "已复制访问地址：" + qrUrl));
                qrBtns.addView(copyB);
                qrMeta.addView(qrBtns, UiKit.gapTop(activity, 8));
                qrCard.addView(qrMeta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                portBody.addView(qrCard, UiKit.gapTop(activity, 10));
            }
        }
        portSec.addRow(portBody);
        box.addView(portSec.wrapper, UiKit.gapTop(activity, 12));

        // Async Mounts + Inspect placeholders
        LinearLayout mountBox = new LinearLayout(activity);
        mountBox.setOrientation(LinearLayout.VERTICAL);
        mountBox.addView(UiKit.text(activity, "挂载卷与绑定目录", 13, p.ACCENT, true));
        mountBox.addView(UiKit.text(activity, "正在读取容器挂载与 inspect 详情…", 11, p.MUTED, false), UiKit.gapTop(activity, 4));
        box.addView(mountBox, UiKit.gapTop(activity, 12));

        LinearLayout inspectBox = new LinearLayout(activity);
        inspectBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(inspectBox, UiKit.gapTop(activity, 12));

        // Sticky Footer
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button execBtn = UiKit.button(activity, p, "进入终端 (exec)", UiKit.BtnStyle.PRIMARY, true);
        UiKit.setBtnEnabled(execBtn, isRun);
        execBtn.setOnClickListener(v -> {
            drawer.close();
            host.onOpenInTerminal("docker exec -it " + DockerClient.shQuote(c.name) + " sh");
        });
        footer.addView(execBtn, UiKit.gapEnd(activity, 8));
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        final long token = drawer.open(targetId, "容器详情 · " + c.name, c.image + " · " + c.id, box, footer, true, null);

        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.MountInfo> mounts = DockerClient.inspectMounts(tok, target, c.id);
            String summary = DockerClient.inspectSummary(tok, target, c.id);
            ui.post(() -> {
                // v7.0-M3 Anti-cross-talk sessionToken guard
                if (!drawer.isSessionActive(token, targetId)) return;
                mountBox.removeAllViews();
                mountBox.addView(UiKit.text(activity, "挂载卷与绑定目录（" + mounts.size() + "）", 13, p.ACCENT, true));
                if (mounts.isEmpty()) {
                    mountBox.addView(UiKit.text(activity, "该容器未配置挂载卷。", 12, p.MUTED, false), UiKit.gapTop(activity, 4));
                } else {
                    for (DockerClient.MountInfo m : mounts) {
                        LinearLayout mrow = new LinearLayout(activity);
                        mrow.setOrientation(LinearLayout.HORIZONTAL);
                        mrow.setGravity(Gravity.CENTER_VERTICAL);
                        mrow.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        mrow.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                        TextView mtv = UiKit.mono(activity, "[" + m.type + "/" + m.mode + "] " + m.source + " → " + m.destination, 11, p.FG);
                        mrow.addView(mtv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        if (m.source.startsWith("/")) {
                            Button openDir = UiKit.button(activity, p, "浏览", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                            openDir.setOnClickListener(v -> host.onShowRemoteDirBrowser("挂载目录 " + m.destination, m.source));
                            mrow.addView(openDir);
                        }
                        mountBox.addView(mrow, UiKit.gapTop(activity, 6));
                    }
                }
                inspectBox.removeAllViews();
                inspectBox.addView(UiKit.text(activity, "容器配置（docker inspect）", 13, p.ACCENT, true));
                TextView sumTv = UiKit.mono(activity, summary == null ? "" : summary, 11, p.FG);
                sumTv.setTextIsSelectable(true);
                sumTv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                sumTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                inspectBox.addView(sumTv, UiKit.gapTop(activity, 6));
            });
        });
    }

    // =========================================================================
    // DRAWER 2: CONTAINER LIVE LOGS (Dark Monospace + Keyword Filter + Copy)
    // =========================================================================

    void showContainerLogsDrawer(DockerClient.ContainerInfo c) {
        if (c == null || !GuestService.canSend()) return;
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        String targetId = "logs:" + c.id;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // Fixed top keyword filter bar
        LinearLayout filterBar = new LinearLayout(activity);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterBar.setGravity(Gravity.CENTER_VERTICAL);
        filterBar.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 8));
        EditText filterEt = UiKit.input(activity, p, "关键字过滤日志（忽略大小写）…", false);
        filterEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        filterBar.addView(filterEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView matchCountTv = UiKit.mono(activity, "加载中", 10, p.MUTED);
        LinearLayout.LayoutParams mclp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mclp.setMarginStart(UiKit.dp(activity, 8));
        filterBar.addView(matchCountTv, mclp);
        root.addView(filterBar);

        // Middle scrollable dark monospace log body
        ScrollView logScroll = new ScrollView(activity);
        logScroll.setBackgroundColor(p.TERM);
        TextView logTv = UiKit.mono(activity, "正在拉取容器最近 150 行日志…", 11, p.terminalText);
        logTv.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 16));
        logTv.setTextIsSelectable(true);
        logScroll.addView(logTv);
        root.addView(logScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        final String[] rawLogHolder = {""};
        Runnable applyFilter = () -> {
            String raw = rawLogHolder[0];
            String kw = filterEt.getText().toString();
            List<String> lines = filterLogLines(raw, kw);
            if (raw.isEmpty()) {
                logTv.setText("(无日志输出)");
                matchCountTv.setText("0 行");
            } else if (lines.isEmpty()) {
                logTv.setText("未匹配到包含「" + kw.trim() + "」的日志行");
                matchCountTv.setText("0 行");
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < lines.size(); i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(lines.get(i));
                }
                logTv.setText(sb.toString());
                matchCountTv.setText(lines.size() + " 行");
            }
        };
        filterEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int cnt) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int cnt) { applyFilter.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        // Sticky footer
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshBtn = UiKit.button(activity, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        Button copyBtn = UiKit.button(activity, p, "一键复制", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button followBtn = UiKit.button(activity, p, "终端跟踪", UiKit.BtnStyle.PRIMARY, true);
        footer.addView(refreshBtn, UiKit.gapEnd(activity, 6));
        footer.addView(copyBtn, UiKit.gapEnd(activity, 6));
        footer.addView(followBtn);

        final long token = drawer.open(targetId, "实时日志 · " + c.name, "docker logs --tail 150 " + c.id, root, footer, false, null);

        Runnable fetchLogs = () -> {
            Arm64BuildWorkflow.BuildNode logTarget = host.activeClusterNode();
            if (!ClusterExec.isTargetReady(logTarget, GuestService.canSend())) return;
            String tok = GuestService.sessionToken;
            matchCountTv.setText("刷新中…");
            bg.execute(() -> {
                PtyClient.ExecResult r = ClusterExec.exec(tok, logTarget,
                        "docker logs --tail 150 " + DockerClient.shQuote(c.id),
                        ClusterContext.isRemote(logTarget) ? 14000 : 8000, null);
                ui.post(() -> {
                    if (!drawer.isSessionActive(token, targetId)) return;
                    rawLogHolder[0] = r.output == null ? "" : r.output;
                    applyFilter.run();
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                });
            });
        };
        refreshBtn.setOnClickListener(v -> fetchLogs.run());
        copyBtn.setOnClickListener(v -> copyToClipboard("u39-logs", logTv.getText().toString(), "已复制当前过滤日志"));
        followBtn.setOnClickListener(v -> {
            drawer.close();
            host.onOpenInTerminal("docker logs -f --tail 60 " + DockerClient.shQuote(c.name));
        });
        fetchLogs.run();
    }

    // =========================================================================
    // DRAWER: RUN NEW CONTAINER WIZARD (Sticky Footer)
    // =========================================================================

    void showRunContainerDrawer(String prefillImage, String prefillMount, String prefillPort) {
        if (!GuestService.canSend()) {
            host.onPromptStartEngine("运行新容器需要先启动 Docker 引擎。");
            return;
        }
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        final boolean hasPrefillMount = prefillMount != null && !prefillMount.trim().isEmpty();
        final boolean[] mountAutoManaged = { hasPrefillMount && (prefillImage == null || prefillImage.trim().isEmpty()) };
        final boolean[] programmaticMountEdit = { false };

        box.addView(UiKit.text(activity, "镜像名称（必填）", 12, p.FG, true));
        LinearLayout imgRow = new LinearLayout(activity);
        imgRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText imgEt = UiKit.input(activity, p, "例如 alpine:latest / nginx:alpine", true);
        if (prefillImage != null && !prefillImage.isEmpty()) imgEt.setText(prefillImage);
        imgRow.addView(imgEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button pickImgBtn = UiKit.button(activity, p, "选镜像", UiKit.BtnStyle.SECONDARY, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.setMarginStart(UiKit.dp(activity, 6));
        imgRow.addView(pickImgBtn, plp);
        box.addView(imgRow, UiKit.gapTop(activity, 4));

        HorizontalScrollView imgChipScroll = new HorizontalScrollView(activity);
        imgChipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout imgChips = new LinearLayout(activity);
        imgChips.setOrientation(LinearLayout.HORIZONTAL);
        imgChipScroll.addView(imgChips);
        if (!cachedImages.isEmpty()) box.addView(imgChipScroll, UiKit.gapTop(activity, 6));

        box.addView(UiKit.text(activity, "容器名称（可选）", 12, p.FG, true), UiKit.gapTop(activity, 10));
        EditText nameEt = UiKit.input(activity, p, "例如 my-container", true);
        box.addView(nameEt, UiKit.gapTop(activity, 4));

        box.addView(UiKit.text(activity, "端口映射（18080 → 39488，更多见网络中心）", 12, p.FG, true), UiKit.gapTop(activity, 10));
        EditText portEt = UiKit.input(activity, p, "可选，如 18080:80", true);
        if (prefillPort != null && !prefillPort.trim().isEmpty()) portEt.setText(prefillPort.trim());
        else {
            String suggestedPort = VolumeMountHelper.suggestDefaultPort(prefillImage);
            if (!suggestedPort.isEmpty()) portEt.setText(suggestedPort);
        }
        box.addView(portEt, UiKit.gapTop(activity, 4));

        box.addView(UiKit.text(activity, "挂载卷 / 目录（源路径或卷名:容器路径[:rw|:ro]）", 12, p.FG, true), UiKit.gapTop(activity, 10));
        EditText mountEt = UiKit.input(activity, p, "/persist/apps/my-app:/data:rw", true);
        mountEt.setSingleLine(false);
        mountEt.setMinLines(2);
        if (hasPrefillMount) mountEt.setText(prefillMount);
        box.addView(mountEt, UiKit.gapTop(activity, 4));

        java.util.function.Consumer<String> applySelectedImage = chosen -> {
            imgEt.setText(chosen);
            if (mountAutoManaged[0]) {
                String target = VolumeMountHelper.suggestMountTarget(chosen);
                programmaticMountEdit[0] = true;
                mountEt.setText(VolumeMountHelper.rewritePrimaryMountTarget(mountEt.getText().toString(), target));
                programmaticMountEdit[0] = false;
            }
            if (portEt.getText().toString().trim().isEmpty()) {
                String sp = VolumeMountHelper.suggestDefaultPort(chosen);
                if (!sp.isEmpty()) portEt.setText(sp);
            }
        };
        pickImgBtn.setOnClickListener(v -> {
            if (cachedImages.isEmpty()) { host.toast("暂无本地镜像，可先去「镜像与应用」拉取"); return; }
            String[] items = new String[cachedImages.size()];
            for (int i = 0; i < cachedImages.size(); i++) items[i] = cachedImages.get(i).ref();
            new AlertDialog.Builder(activity, p.dialogTheme).setTitle("选择本地镜像")
                    .setItems(items, (d, idx) -> applySelectedImage.accept(items[idx])).show();
        });
        int maxChips = Math.min(cachedImages.size(), 6);
        for (int i = 0; i < maxChips; i++) {
            String ref = cachedImages.get(i).ref();
            Button chip = UiKit.button(activity, p, ref, UiKit.BtnStyle.ACCENT_OUTLINE, true);
            chip.setOnClickListener(v -> applySelectedImage.accept(ref));
            imgChips.addView(chip, UiKit.gapEnd(activity, 6));
        }

        LinearLayout mountChips = new LinearLayout(activity);
        mountChips.setOrientation(LinearLayout.HORIZONTAL);
        Button chipIso = UiKit.button(activity, p, "+ 隔离目录(:rw)", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        chipIso.setOnClickListener(v -> appendLine(mountEt,
                VolumeMountHelper.suggestIsolatedHostDir(imgEt.getText().toString())
                        + ":" + VolumeMountHelper.suggestMountTarget(imgEt.getText().toString()) + ":rw"));
        mountChips.addView(chipIso, UiKit.gapEnd(activity, 6));
        Button chipRo = UiKit.button(activity, p, "+ 只读配置(:ro)", UiKit.BtnStyle.SECONDARY, true);
        chipRo.setOnClickListener(v -> appendLine(mountEt,
                VolumeMountHelper.suggestIsolatedHostDir(imgEt.getText().toString()) + "/config:/config:ro"));
        mountChips.addView(chipRo, UiKit.gapEnd(activity, 6));
        Button chipVol = UiKit.button(activity, p, "+ 命名卷", UiKit.BtnStyle.SECONDARY, true);
        chipVol.setOnClickListener(v -> {
            String target = VolumeMountHelper.suggestMountTarget(imgEt.getText().toString());
            List<DockerClient.VolumeInfo> vols = host.cachedVolumes();
            if (vols == null || vols.isEmpty()) {
                appendLine(mountEt, "my_data:" + target + ":rw");
                return;
            }
            String[] vNames = new String[vols.size()];
            for (int i = 0; i < vols.size(); i++) vNames[i] = vols.get(i).name;
            new AlertDialog.Builder(activity, p.dialogTheme).setTitle("选择命名卷")
                    .setItems(vNames, (d, idx) -> appendLine(mountEt, vNames[idx] + ":" + target + ":rw")).show();
        });
        mountChips.addView(chipVol);
        box.addView(UiKit.scrollableRow(activity, mountChips), UiKit.gapTop(activity, 6));

        TextView mountWarnTv = UiKit.text(activity, "", 11, p.WARN, false);
        mountWarnTv.setVisibility(View.GONE);
        box.addView(mountWarnTv, UiKit.gapTop(activity, 4));

        box.addView(UiKit.text(activity, "环境变量（可选，每行 KEY=VALUE）", 12, p.FG, true), UiKit.gapTop(activity, 10));
        EditText envEt = UiKit.input(activity, p, "TZ=Asia/Shanghai", true);
        envEt.setSingleLine(false);
        envEt.setMinLines(2);
        box.addView(envEt, UiKit.gapTop(activity, 4));

        box.addView(UiKit.text(activity, "附加启动命令（可选）", 12, p.FG, true), UiKit.gapTop(activity, 8));
        EditText cmdEt = UiKit.input(activity, p, "留空使用镜像默认命令", true);
        box.addView(cmdEt, UiKit.gapTop(activity, 4));

        box.addView(UiKit.text(activity, "资源硬限额（防单容器 OOM，留空不限）", 12, p.FG, true), UiKit.gapTop(activity, 8));
        LinearLayout resRow = new LinearLayout(activity);
        resRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText memLimEt = UiKit.input(activity, p, "内存如 256m", true);
        EditText cpuLimEt = UiKit.input(activity, p, "CPU 如 1.0", true);
        resRow.addView(memLimEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        resRow.addView(UiKit.text(activity, "  ", 12, p.MUTED, false));
        resRow.addView(cpuLimEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(resRow, UiKit.gapTop(activity, 4));

        LinearLayout presetRow = new LinearLayout(activity);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] presets = {{"128m/0.5核", "128m", "0.5"}, {"256m/1核", "256m", "1.0"}, {"512m/1.5核", "512m", "1.5"}, {"不限", "", ""}};
        for (String[] pr : presets) {
            Button b = UiKit.button(activity, p, pr[0], UiKit.BtnStyle.SECONDARY, true);
            b.setOnClickListener(v -> { memLimEt.setText(pr[1]); cpuLimEt.setText(pr[2]); });
            presetRow.addView(b, UiKit.gapEnd(activity, 6));
        }
        box.addView(UiKit.scrollableRow(activity, presetRow), UiKit.gapTop(activity, 4));

        final String[] restartSel = {"unless-stopped"};
        String[] policies = {"unless-stopped", "no", "always"};
        box.addView(UiKit.text(activity, "重启策略", 12, p.FG, true), UiKit.gapTop(activity, 10));
        box.addView(UiKit.text(activity, "将执行的底层命令预览", 11, p.MUTED, true), UiKit.gapTop(activity, 10));
        TextView previewTv = UiKit.mono(activity, "", 11, p.terminalText);
        previewTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        previewTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        box.addView(previewTv, UiKit.gapTop(activity, 4));

        Runnable updatePreview = () -> {
            VolumeMountHelper.ConflictReport rep = VolumeMountHelper.detectMountConflicts(mountEt.getText().toString());
            if (rep.hasErrors() || rep.hasWarnings()) {
                StringBuilder sb = new StringBuilder();
                for (String err : rep.errors) sb.append("错误：").append(err).append('\n');
                for (String w : rep.warnings) sb.append("提示：").append(w).append('\n');
                mountWarnTv.setText(sb.toString().trim());
                mountWarnTv.setTextColor(rep.hasErrors() ? p.ERROR : p.WARN);
                mountWarnTv.setVisibility(View.VISIBLE);
            } else {
                mountWarnTv.setVisibility(View.GONE);
            }
            previewTv.setText(DockerClient.buildRunCommand(
                    imgEt.getText().toString(), nameEt.getText().toString(), portEt.getText().toString(),
                    mountEt.getText().toString(), envEt.getText().toString(), cmdEt.getText().toString(),
                    restartSel[0], memLimEt.getText().toString(), cpuLimEt.getText().toString()));
        };

        View policySeg = UiKit.segmentedControl(activity, p, policies, 0, idx -> {
            restartSel[0] = policies[idx];
            updatePreview.run();
        });
        box.addView(policySeg, box.getChildCount() - 2, UiKit.gapTop(activity, 4));

        TextWatcher tw = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { updatePreview.run(); }
            @Override public void afterTextChanged(Editable s) {}
        };
        imgEt.addTextChangedListener(tw);
        nameEt.addTextChangedListener(tw);
        portEt.addTextChangedListener(tw);
        mountEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (!programmaticMountEdit[0]) mountAutoManaged[0] = false;
                updatePreview.run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        envEt.addTextChangedListener(tw);
        cmdEt.addTextChangedListener(tw);
        memLimEt.addTextChangedListener(tw);
        cpuLimEt.addTextChangedListener(tw);
        updatePreview.run();

        // Sticky Footer
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancelBtn = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        cancelBtn.setOnClickListener(v -> drawer.close());
        footer.addView(cancelBtn, UiKit.gapEnd(activity, 8));
        Button runBtn = UiKit.button(activity, p, "立即运行", UiKit.BtnStyle.PRIMARY, true);
        runBtn.setOnClickListener(v -> {
            String img = imgEt.getText().toString().trim();
            if (img.isEmpty()) { host.toast("请填写镜像名称"); return; }
            VolumeMountHelper.ConflictReport rep = VolumeMountHelper.detectMountConflicts(mountEt.getText().toString());
            if (rep.hasErrors()) { host.toast("挂载配置存在冲突：" + rep.errors.get(0)); return; }
            String cmd = DockerClient.buildRunCommand(img, nameEt.getText().toString(),
                    portEt.getText().toString(), mountEt.getText().toString(),
                    envEt.getText().toString(), cmdEt.getText().toString(),
                    restartSel[0], memLimEt.getText().toString(), cpuLimEt.getText().toString());
            drawer.close();
            host.onRunDockerQuick(cmd, "容器已创建并启动");
            host.onNavigateLegacy(1); // NAV_CONTAINERS
        });
        footer.addView(runBtn);

        String title = (hasPrefillMount && (prefillImage == null || prefillImage.trim().isEmpty()))
                ? "挂载到新容器" : "运行新容器";
        drawer.open("run_container", title, "docker run · ARM64", box, footer, true, null);
    }

    // =========================================================================
    // PAGE 2: COMPOSE + DRAWER 3 (Unified [compose.yml | .env] Editor)
    // =========================================================================

    View buildComposePage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        HeaderPack rh = buildPageHeader("编排（Compose）", "切换项目后直接编辑 YAML 或打开联排抽屉同步 .env");
        composeSubtitleTv = rh.subtitleTv;
        Button tplBtn = UiKit.button(activity, p, "+ 模板预览", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        tplBtn.setOnClickListener(v -> showComposeTemplatePreviewDrawer());
        rh.actions.addView(tplBtn, UiKit.gapEnd(activity, 6));

        Button impBtn = UiKit.button(activity, p, "导入 YAML", UiKit.BtnStyle.SECONDARY, true);
        impBtn.setOnClickListener(v -> host.onPickFile(reqYaml));
        rh.actions.addView(impBtn);
        page.addView(rh.root);
        page.addView(UiKit.divider(activity, p, false));

        composeSplit = new LinearLayout(activity);
        composeSplit.setOrientation(LinearLayout.HORIZONTAL);

        composeLeftScroll = new ScrollView(activity);
        composeLeftScroll.setBackgroundColor(UiKit.headerBg(p));
        composeStackList = new LinearLayout(activity);
        composeStackList.setOrientation(LinearLayout.VERTICAL);
        composeStackList.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        composeLeftScroll.addView(composeStackList);
        composeSplit.addView(composeLeftScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.30f));
        composeSplitDiv = UiKit.divider(activity, p, true);
        composeSplit.addView(composeSplitDiv);

        composeRightPane = new LinearLayout(activity);
        composeRightPane.setOrientation(LinearLayout.VERTICAL);
        composeRightPane.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 12));

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        composeEditorTitle = UiKit.text(activity, "持久 Nginx 示例", 15, p.FG, true);
        titleRow.addView(composeEditorTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        composeStatusBadge = UiKit.badge(activity, "未部署", p.MUTED, UiKit.withAlpha(p.MUTED, 28));
        titleRow.addView(composeStatusBadge);
        composeRightPane.addView(titleRow);

        LinearLayout actBar = new LinearLayout(activity);
        actBar.setOrientation(LinearLayout.HORIZONTAL);
        actBar.setGravity(Gravity.CENTER_VERTICAL);

        Button saveBtn = UiKit.button(activity, p, "保存", UiKit.BtnStyle.SECONDARY, true);
        saveBtn.setOnClickListener(v -> saveCurrentYaml(false));
        actBar.addView(saveBtn, UiKit.gapEnd(activity, 4));

        Button envBtn = UiKit.button(activity, p, "联排编辑 / .env", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        envBtn.setOnClickListener(v -> showComposeUnifiedDrawer(1));
        actBar.addView(envBtn, UiKit.gapEnd(activity, 4));

        composeValBtn = UiKit.button(activity, p, "校验", UiKit.BtnStyle.SECONDARY, true);
        composeValBtn.setOnClickListener(v -> runComposeAction("config -q", "Compose YAML 校验通过"));
        actBar.addView(composeValBtn, UiKit.gapEnd(activity, 4));

        composeUpBtn = UiKit.button(activity, p, "部署 up -d", UiKit.BtnStyle.PRIMARY, true);
        composeUpBtn.setOnClickListener(v -> saveCurrentYaml(true));
        actBar.addView(composeUpBtn, UiKit.gapEnd(activity, 4));

        composeStopBtn = UiKit.button(activity, p, "停止 stop", UiKit.BtnStyle.SECONDARY, true);
        composeStopBtn.setOnClickListener(v -> runComposeAction("stop", "Compose 容器已停止（保留容器与数据卷）"));
        actBar.addView(composeStopBtn, UiKit.gapEnd(activity, 4));

        composeDownBtn = UiKit.button(activity, p, "移除 down", UiKit.BtnStyle.DANGER, true);
        composeDownBtn.setOnClickListener(v -> runComposeAction("down", "Compose 容器已移除（保留命名卷数据）"));
        actBar.addView(composeDownBtn, UiKit.gapEnd(activity, 4));

        composeLogBtn = UiKit.button(activity, p, "日志", UiKit.BtnStyle.SECONDARY, true);
        composeLogBtn.setOnClickListener(v -> {
            String id = editingProjectId == null ? "builtin" : editingProjectId;
            String cname = "u39demo";
            try { if (editingProjectId != null) cname = host.activeFiles().composeProjectName(editingProjectId); } catch (IOException ignored) {}
            Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
            if (ClusterContext.isRemote(target)) {
                String cmd = LanClusterManager.buildRemoteComposeActionCommand(target, cname, "", "", "logs -f --tail 50");
                host.onOpenSshSession("Compose 日志: " + cname, cmd);
            } else {
                host.onOpenInTerminal(DockerClient.buildComposeCommand(cname, id, "logs -f --tail 50"));
            }
        });
        actBar.addView(composeLogBtn);
        composeRightPane.addView(UiKit.scrollableRow(activity, actBar), UiKit.gapTop(activity, 6));

        composeEditor = new EditText(activity);
        composeEditor.setTypeface(Typeface.MONOSPACE);
        composeEditor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        composeEditor.setTextColor(p.terminalText);
        composeEditor.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        composeEditor.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12));
        composeEditor.setGravity(Gravity.TOP | Gravity.START);
        composeEditor.setHorizontallyScrolling(true);
        composeEditor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        elp.topMargin = UiKit.dp(activity, 10);
        composeRightPane.addView(composeEditor, elp);

        composeSplit.addView(composeRightPane, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.70f));
        page.addView(composeSplit, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    void loadComposeState() {
        if (composeStackList == null) return;
        composeStackList.removeAllViews();
        GuestFiles files = host.activeFiles();
        try {
            String activeId = files.activeProjectId();
            List<GuestFiles.ProjectEntry> entries = files.listProjects();
            if (editingProjectId == null && activeId != null) {
                editingProjectId = activeId;
                editingProjectName = files.activeProjectName();
            }
            addStackRow(null, "持久 Nginx 示例（内置）", editingProjectId == null, activeId == null);
            for (GuestFiles.ProjectEntry e : entries) {
                addStackRow(e.id, e.name, e.id.equals(editingProjectId), e.id.equals(activeId));
            }
            composeEditorTitle.setText(editingProjectName + (editingProjectId == null ? "（只读模板，保存将另存为项目）" : ""));
            composeEditor.setText(files.readProjectYaml(editingProjectId));
        } catch (IOException e) {
            host.toast("读取 Compose 项目失败");
        }
        host.onDataChanged();
        syncComposeButtons();
    }

    private void addStackRow(String id, String name, boolean selected, boolean isActiveBoot) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        row.setBackground(UiKit.roundBg(selected ? UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 24) : p.CARD,
                UiKit.dp(activity, 10), selected ? p.ACCENT : p.EDGE, UiKit.dp(activity, 1)));

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.addView(UiKit.text(activity, name, 13, selected ? p.ACCENT : p.FG, selected));
        if (isActiveBoot) {
            LinearLayout tagRow = new LinearLayout(activity);
            tagRow.setOrientation(LinearLayout.HORIZONTAL);
            tagRow.addView(UiKit.badge(activity, "默认启动", p.ACCENT, UiKit.withAlpha(p.ACCENT, 34)));
            textCol.addView(tagRow, UiKit.gapTop(activity, 4));
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (id != null) {
            Button del = UiKit.button(activity, p, "删", UiKit.BtnStyle.DANGER, true);
            del.setOnClickListener(v -> new AlertDialog.Builder(activity, p.dialogTheme)
                    .setTitle("删除项目 " + name + "？")
                    .setPositiveButton("删除", (d, w) -> {
                        try {
                            host.activeFiles().deleteProject(id);
                            if (id.equals(editingProjectId)) { editingProjectId = null; editingProjectName = "持久 Nginx 示例"; }
                            loadComposeState();
                        } catch (IOException ex) { host.toast("删除失败"); }
                    }).setNegativeButton("取消", null).show());
            row.addView(del);
        }
        row.setOnClickListener(v -> {
            editingProjectId = id;
            editingProjectName = name;
            try { host.activeFiles().selectProject(id); } catch (IOException ignored) {}
            loadComposeState();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 6);
        composeStackList.addView(row, lp);
    }

    /** Drawer 3: Unified [ compose.yml | .env ] Drawer with Segmented Control + Validate & Sync. */
    void showComposeUnifiedDrawer(int initialTab) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        final String id = editingProjectId == null ? "builtin" : editingProjectId;
        final String pname = editingProjectName == null ? "内置项目" : editingProjectName;
        final ComposeEnvStore envStore = new ComposeEnvStore(host.activeContext().instanceDir);
        String existingEnv = "";
        try { existingEnv = envStore.read(id); } catch (IOException ignored) {}
        String curYaml = composeEditor == null ? "" : composeEditor.getText().toString();

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        final LinearLayout yamlPane = new LinearLayout(activity);
        yamlPane.setOrientation(LinearLayout.VERTICAL);
        yamlPane.addView(UiKit.text(activity, "编辑 compose.yml（保存后自动同步客体 /persist/projects/" + id + "/compose.yml）", 11, p.MUTED, false));
        EditText drawerYamlEt = new EditText(activity);
        drawerYamlEt.setTypeface(Typeface.MONOSPACE);
        drawerYamlEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        drawerYamlEt.setTextColor(p.terminalText);
        drawerYamlEt.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        drawerYamlEt.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        drawerYamlEt.setGravity(Gravity.TOP | Gravity.START);
        drawerYamlEt.setMinLines(12);
        drawerYamlEt.setHorizontallyScrolling(true);
        drawerYamlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        drawerYamlEt.setText(curYaml);
        yamlPane.addView(drawerYamlEt, UiKit.gapTop(activity, 8));

        final LinearLayout envPane = new LinearLayout(activity);
        envPane.setOrientation(LinearLayout.VERTICAL);
        envPane.addView(UiKit.text(activity, "与 compose.yml 同目录同步为 /persist/projects/" + id + "/.env（chmod 600）", 11, p.MUTED, false));
        TextView envGuideTv = UiKit.text(activity, "", 11, p.INFO, false);
        envPane.addView(envGuideTv, UiKit.gapTop(activity, 6));

        LinearLayout envTools = new LinearLayout(activity);
        envTools.setOrientation(LinearLayout.HORIZONTAL);
        Button fillMissingBtn = UiKit.button(activity, p, "一键补齐缺失变量", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button clearEnvBtn = UiKit.button(activity, p, "清空 .env", UiKit.BtnStyle.SECONDARY, true);
        envTools.addView(fillMissingBtn, UiKit.gapEnd(activity, 6));
        envTools.addView(clearEnvBtn);
        envPane.addView(envTools, UiKit.gapTop(activity, 6));

        EditText drawerEnvEt = UiKit.input(activity, p, "KEY=VALUE（每行一条，# 开头为注释）", false);
        drawerEnvEt.setTypeface(Typeface.MONOSPACE);
        drawerEnvEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        drawerEnvEt.setMinLines(9);
        drawerEnvEt.setGravity(Gravity.TOP | Gravity.START);

        List<TemplateCatalog.EnvVarSpec> initDetected = TemplateCatalog.extractYamlEnvSpecs(curYaml);
        if (existingEnv.trim().isEmpty() && !initDetected.isEmpty()) {
            drawerEnvEt.setText(TemplateCatalog.buildEnvContent(pname, initDetected, null));
        } else {
            drawerEnvEt.setText(existingEnv);
        }
        envPane.addView(drawerEnvEt, UiKit.gapTop(activity, 8));

        Runnable refreshEnvGuide = () -> {
            List<TemplateCatalog.EnvVarSpec> detected = TemplateCatalog.extractYamlEnvSpecs(drawerYamlEt.getText().toString());
            if (!detected.isEmpty()) {
                envGuideTv.setText(TemplateCatalog.buildEnvGuideText(detected));
                envGuideTv.setTextColor(p.INFO);
                fillMissingBtn.setVisibility(View.VISIBLE);
            } else {
                envGuideTv.setText("当前 compose.yml 未检测到 ${VAR} 占位符；也可按 KEY=VALUE 手动添加。");
                envGuideTv.setTextColor(p.MUTED);
                fillMissingBtn.setVisibility(View.GONE);
            }
        };
        refreshEnvGuide.run();

        fillMissingBtn.setOnClickListener(v -> {
            List<TemplateCatalog.EnvVarSpec> detected = TemplateCatalog.extractYamlEnvSpecs(drawerYamlEt.getText().toString());
            String before = drawerEnvEt.getText().toString();
            String merged = TemplateCatalog.mergeMissingEnvVars(before, pname, detected);
            if (merged.equals(before)) {
                host.toast("YAML 中的全部环境变量均已存在，无需补齐");
            } else {
                drawerEnvEt.setText(merged);
                drawerEnvEt.setSelection(merged.length());
                host.toast("已按 YAML 占位符补齐缺失变量");
            }
        });
        clearEnvBtn.setOnClickListener(v -> {
            drawerEnvEt.setText("");
            host.toast("已清空编辑区 .env（点击保存后生效）");
        });

        final int startTab = initialTab == 1 ? 1 : 0;
        yamlPane.setVisibility(startTab == 0 ? View.VISIBLE : View.GONE);
        envPane.setVisibility(startTab == 1 ? View.VISIBLE : View.GONE);

        View seg = UiKit.segmentedControl(activity, p, composeDrawerTabLabels(), startTab, idx -> {
            yamlPane.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
            envPane.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
            if (idx == 1) refreshEnvGuide.run();
        });
        box.addView(seg);
        box.addView(yamlPane, UiKit.gapTop(activity, 10));
        box.addView(envPane, UiKit.gapTop(activity, 10));

        // Sticky Footer: Validate & Save / Save & Up
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button saveOnlyBtn = UiKit.button(activity, p, "校验并保存", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button saveUpBtn = UiKit.button(activity, p, "保存并启动 up -d", UiKit.BtnStyle.PRIMARY, true);
        footer.addView(saveOnlyBtn, UiKit.gapEnd(activity, 8));
        footer.addView(saveUpBtn);

        java.util.function.Consumer<Boolean> commitBoth = deployAfter -> {
            String newYaml = drawerYamlEt.getText().toString();
            String newEnv = drawerEnvEt.getText().toString();
            if (newYaml.trim().isEmpty()) {
                host.toast("compose.yml 内容不能为空");
                return;
            }
            List<String> envErrs = ComposeEnvStore.validateEnvContent(newEnv);
            if (!envErrs.isEmpty()) {
                host.toast(".env 语法错误：" + envErrs.get(0));
                return;
            }
            if (composeEditor != null) composeEditor.setText(newYaml);
            try {
                String saveName = editingProjectId == null ? "自定义站点" : editingProjectName;
                GuestFiles.ProjectEntry entry = host.activeFiles().importYaml(
                        new ByteArrayInputStream(newYaml.getBytes(StandardCharsets.UTF_8)), saveName);
                editingProjectId = entry.id;
                editingProjectName = entry.name;
                if (newEnv.trim().isEmpty()) envStore.delete(entry.id);
                else envStore.save(entry.id, newEnv);
                String normEnv = ComposeEnvStore.normalizeContent(newEnv);
                loadComposeState();
                drawer.close();
                if (deployAfter) {
                    runComposeAction("up -d", "Compose 与 .env 已同步部署完成");
                } else if (GuestService.canSend()) {
                    String tok = GuestService.sessionToken;
                    byte[] yBytes = newYaml.getBytes(StandardCharsets.UTF_8);
                    byte[] eBytes = normEnv.isEmpty() ? null : normEnv.getBytes(StandardCharsets.UTF_8);
                    bg.execute(() -> {
                        boolean okY = PtyClient.syncProjectYaml(tok, entry.id, yBytes);
                        boolean okE = PtyClient.syncProjectEnv(tok, entry.id, eBytes);
                        ui.post(() -> host.toast((okY && okE) ? "compose.yml 与 .env 已校验并同步" : "已保存本地（客体同步部分失败）"));
                    });
                } else {
                    host.toast("compose.yml 与 .env 已保存（启动 Linux 后自动同步）");
                }
            } catch (IOException ex) {
                host.toast("保存失败：" + ex.getMessage());
            }
        };
        saveOnlyBtn.setOnClickListener(v -> commitBoth.accept(false));
        saveUpBtn.setOnClickListener(v -> commitBoth.accept(true));

        drawer.open("compose_unified:" + id, "联排编辑 · " + pname, "/persist/projects/" + id + "/", box, footer, true, null);
    }

    void syncComposeButtons() {
        boolean vmReady = GuestService.canSend();
        String cname = "u39demo";
        try { if (editingProjectId != null) cname = host.activeFiles().composeProjectName(editingProjectId); } catch (IOException ignored) {}
        DockerClient.ComposeStackStatus st = DockerClient.resolveComposeStackStatus(cname, cachedContainers);
        if (composeStatusBadge != null) {
            if (!vmReady) {
                composeStatusBadge.setText("虚拟机未启动");
                composeStatusBadge.setTextColor(p.MUTED);
                composeStatusBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(p.MUTED, 28), UiKit.dp(activity, 10), 0, 0));
            } else {
                int fg = st.running > 0 ? p.SUCCESS : (st.total > 0 ? p.WARN : p.MUTED);
                composeStatusBadge.setText(st.label);
                composeStatusBadge.setTextColor(fg);
                composeStatusBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(fg, 30), UiKit.dp(activity, 10), 0, 0));
            }
        }
        UiKit.setBtnEnabled(composeValBtn, vmReady);
        UiKit.setBtnEnabled(composeUpBtn, vmReady, (vmReady && st.running > 0) ? "更新 up -d" : "部署 up -d");
        UiKit.setBtnEnabled(composeStopBtn, vmReady && st.canStop());
        UiKit.setBtnEnabled(composeDownBtn, vmReady && st.canDown());
        UiKit.setBtnEnabled(composeLogBtn, vmReady && st.canLogs());
    }

    private void saveCurrentYaml(boolean deployAfter) {
        String yaml = composeEditor.getText().toString();
        if (yaml.trim().isEmpty()) { host.toast("YAML 内容不能为空"); return; }
        String saveName = editingProjectId == null ? "自定义站点" : editingProjectName;
        try {
            GuestFiles.ProjectEntry entry = host.activeFiles().importYaml(
                    new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), saveName);
            editingProjectId = entry.id;
            editingProjectName = entry.name;
            loadComposeState();
            if (!deployAfter) {
                if (GuestService.canSend()) {
                    String tok = GuestService.sessionToken;
                    byte[] bytes = yaml.getBytes(StandardCharsets.UTF_8);
                    bg.execute(() -> {
                        boolean ok = PtyClient.syncProjectYaml(tok, entry.id, bytes);
                        ui.post(() -> host.toast(ok ? "已保存并同步到客体" : "已保存本地（客体同步失败）"));
                    });
                } else {
                    host.toast("已保存到项目库");
                }
            } else {
                runComposeAction("up -d", "Compose 部署完成");
            }
        } catch (IOException e) {
            host.toast("保存 YAML 失败: " + e.getMessage());
        }
    }

    private void runComposeAction(String composeArgs, String okMsg) {
        final Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) {
            host.onPromptStartEngine("执行 docker compose 需要先启动 Linux 虚拟机。");
            return;
        }
        final String tok = GuestService.sessionToken;
        final long sid = GuestService.activeSessionId;
        final String id = editingProjectId == null ? "builtin" : editingProjectId;
        final String pname = editingProjectName == null ? "内置项目" : editingProjectName;
        final String yaml = composeEditor.getText().toString();
        String resolvedCname = "u39demo";
        try { if (editingProjectId != null) resolvedCname = host.activeFiles().composeProjectName(editingProjectId); } catch (IOException ignored) {}
        final String cname = resolvedCname;
        if (ClusterContext.isRemote(target)) {
            host.toast("[" + target.name + " / " + cname + "] 正在远程执行 docker compose " + composeArgs + " …");
            bg.execute(() -> {
                String envStr = "";
                try { envStr = new ComposeEnvStore(host.activeContext().instanceDir).read(id); } catch (IOException ignored) {}
                String rawScript = LanClusterManager.rawComposeActionScript(target, cname, yaml, envStr, composeArgs);
                PtyClient.ExecResult r = NativeSshManager.shared().exec(target, rawScript, 90000, null);
                ui.post(() -> {
                    if (r.exitCode == 0) {
                        host.toast("[" + target.name + " / " + cname + "] " + okMsg);
                        refreshContainers();
                    } else {
                        host.onShowTextViewer("[" + target.name + " / " + cname + "] 远程 Compose " + composeArgs + " 失败", r.output);
                    }
                });
            });
            return;
        }
        host.toast("[" + pname + " / " + cname + "] 正在执行 docker compose " + composeArgs + " …");
        bg.execute(() -> {
            byte[] yamlBytes = yaml.getBytes(StandardCharsets.UTF_8);
            boolean synced = PtyClient.syncProjectYaml(tok, id, yamlBytes);
            try {
                String envStr = new ComposeEnvStore(host.activeContext().instanceDir).read(id);
                if (!envStr.isEmpty()) PtyClient.syncProjectEnv(tok, id, envStr.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {}
            if (!synced) {
                GuestService.health.onProjectStatus(sid, HealthState.Level.ERROR, "同步失败", "YAML 同步到客体失败，已中止 " + composeArgs, "syncProjectYaml", System.currentTimeMillis());
                ui.post(() -> host.onShowTextViewer("同步 Compose 配置失败（已中止执行）",
                        "项目 " + pname + " (" + cname + ") 的 compose.yml 未能安全写入客体 /persist/projects/" + id + "，未执行 " + composeArgs + "。"));
                return;
            }
            String cmd = DockerClient.buildComposeCommand(cname, id, composeArgs);
            PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 60000, null);
            long now = System.currentTimeMillis();
            if (r.exitCode == 0) {
                HealthState.Level lv = "down".equals(composeArgs) || "stop".equals(composeArgs) ? HealthState.Level.STOPPED : HealthState.Level.OK;
                String lb = "down".equals(composeArgs) ? "已移除" : ("stop".equals(composeArgs) ? "已停止" : "运行中");
                GuestService.health.onProjectStatus(sid, lv, lb, pname + " (" + cname + ") " + composeArgs + " 成功", "compose " + composeArgs, now);
            } else {
                GuestService.health.onProjectStatus(sid, HealthState.Level.ERROR, "执行失败", pname + " (" + cname + ") 返回码 " + r.exitCode, "compose " + composeArgs, now);
            }
            ui.post(() -> {
                if (r.exitCode == 0) {
                    host.toast("[" + cname + "] " + okMsg);
                    refreshContainers();
                } else {
                    host.onShowTextViewer("[" + pname + " / " + cname + "] docker compose " + composeArgs + " 失败", r.output);
                }
            });
        });
    }

    // =========================================================================
    // DRAWER 4: IMAGE / TEMPLATE 9-DIM ARM64 COMPATIBILITY PREVIEW
    // =========================================================================

    private void showComposeTemplatePreviewDrawer() {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        String[] names = {
                "Nginx 静态站点（绑定目录 /persist/www）",
                "Nginx 静态站点（命名卷 site_html）",
                "BusyBox 轻量 HTTP 测试服务"
        };
        String[] shortNames = { "Nginx绑定目录", "Nginx命名卷", "BusyBox静态服" };
        String[] images = { "nginx:alpine", "nginx:alpine", "busybox:1.37.0" };
        String[] yamls = {
                "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports:\n      - \"18080:80\"\n    volumes:\n      - /persist/www:/usr/share/nginx/html\n",
                "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports:\n      - \"18080:80\"\n    volumes:\n      - site_html:/usr/share/nginx/html\nvolumes:\n  site_html:\n    name: site_html\n",
                "services:\n  httpd:\n    image: busybox:1.37.0\n    restart: unless-stopped\n    ports:\n      - \"18080:8080\"\n    volumes:\n      - /persist/www:/www\n    command: [\"httpd\", \"-f\", \"-p\", \"8080\", \"-h\", \"/www\"]\n"
        };

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        final int[] selIdx = {0};

        LinearLayout reportBox = new LinearLayout(activity);
        reportBox.setOrientation(LinearLayout.VERTICAL);
        TextView yamlPreview = UiKit.mono(activity, yamls[0], 11, p.terminalText);
        yamlPreview.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        yamlPreview.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        yamlPreview.setTextIsSelectable(true);

        Runnable renderSelected = () -> {
            int i = selIdx[0];
            yamlPreview.setText(yamls[i]);
            reportBox.removeAllViews();
            AppCompatibility.Report rep = AppCompatibility.analyzeDirectImage(
                    images[i], null, host.activeContext().memMb,
                    host.activeFiles().instanceDir.getUsableSpace(), host.prefs().getBoolean("online", false));
            renderCompatItems(reportBox, rep);
        };

        View seg = UiKit.segmentedControl(activity, p, shortNames, 0, idx -> {
            selIdx[0] = idx;
            renderSelected.run();
        });
        box.addView(seg);
        box.addView(UiKit.text(activity, "9 维 ARM64 兼容性评估", 13, p.ACCENT, true), UiKit.gapTop(activity, 12));
        box.addView(reportBox, UiKit.gapTop(activity, 6));
        box.addView(UiKit.text(activity, "Compose YAML 预览", 13, p.ACCENT, true), UiKit.gapTop(activity, 12));
        box.addView(yamlPreview, UiKit.gapTop(activity, 6));
        renderSelected.run();

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button closeB = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        closeB.setOnClickListener(v -> drawer.close());
        footer.addView(closeB, UiKit.gapEnd(activity, 8));
        Button loadB = UiKit.button(activity, p, "载入到编排", UiKit.BtnStyle.PRIMARY, true);
        loadB.setOnClickListener(v -> {
            int i = selIdx[0];
            try {
                GuestFiles.ProjectEntry e = host.activeFiles().importYaml(
                        new ByteArrayInputStream(yamls[i].getBytes(StandardCharsets.UTF_8)), shortNames[i]);
                editingProjectId = e.id;
                editingProjectName = e.name;
                loadComposeState();
                drawer.close();
                host.toast("已载入模板「" + names[i] + "」，点击「部署 up -d」立即生效");
            } catch (IOException ex) {
                host.toast("载入模板失败");
            }
        });
        footer.addView(loadB);
        drawer.open("compose_templates", "ARM64 Compose 模板预览", "9 维兼容报告 · YAML 预览", box, footer, true, null);
    }

    void showImagePreviewDrawer(String imageRef, String desc, boolean cached) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        String suggestedPort = VolumeMountHelper.suggestDefaultPort(imageRef);
        String suggestedMount = imageRef.contains("nginx")
                ? "/persist/www:/usr/share/nginx/html"
                : (VolumeMountHelper.suggestIsolatedHostDir(imageRef) + ":" + VolumeMountHelper.suggestMountTarget(imageRef) + ":rw");
        String yaml = buildImageQuickYaml(imageRef, suggestedPort, suggestedMount);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        if (desc != null && !desc.trim().isEmpty()) {
            box.addView(UiKit.text(activity, desc, 12, p.MUTED, false));
        }

        AppCompatibility.Report rep = AppCompatibility.analyzeDirectImage(
                imageRef, null, host.activeContext().memMb,
                host.activeFiles().instanceDir.getUsableSpace(), host.prefs().getBoolean("online", false));

        box.addView(UiKit.text(activity, "9 维 ARM64 兼容性报告（预估内存 " + rep.estimatedMemMb + " MB）", 13, p.ACCENT, true),
                UiKit.gapTop(activity, 10));
        LinearLayout compatBox = new LinearLayout(activity);
        compatBox.setOrientation(LinearLayout.VERTICAL);
        renderCompatItems(compatBox, rep);
        box.addView(compatBox, UiKit.gapTop(activity, 6));

        box.addView(UiKit.text(activity, "推荐 Compose YAML 预览", 13, p.ACCENT, true), UiKit.gapTop(activity, 12));
        TextView yamlTv = UiKit.mono(activity, yaml, 11, p.terminalText);
        yamlTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        yamlTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        yamlTv.setTextIsSelectable(true);
        box.addView(yamlTv, UiKit.gapTop(activity, 6));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button pullB = UiKit.button(activity, p, cached ? "更新镜像" : "拉取镜像", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        pullB.setOnClickListener(v -> {
            drawer.close();
            requestPullImage(imageRef);
        });
        footer.addView(pullB, UiKit.gapEnd(activity, 8));
        Button deployB = UiKit.button(activity, p, "配置并部署", UiKit.BtnStyle.PRIMARY, true);
        deployB.setOnClickListener(v -> showRunContainerDrawer(imageRef, suggestedMount, suggestedPort));
        footer.addView(deployB);

        drawer.open("image_preview:" + imageRef, "镜像预览 · " + imageRef,
                cached ? "本地已缓存 · ARM64" : "在线目录 · ARM64", box, footer, true, null);
    }

    private void renderCompatItems(LinearLayout target, AppCompatibility.Report rep) {
        if (rep == null || rep.items == null) return;
        for (AppCompatibility.CheckItem item : rep.items) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 10), UiKit.dp(activity, 7));
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
            int col = item.level == AppCompatibility.Level.OK ? p.SUCCESS
                    : (item.level == AppCompatibility.Level.BLOCK ? p.ERROR
                    : (item.level == AppCompatibility.Level.WARN ? p.WARN : p.MUTED));
            row.addView(UiKit.badge(activity, item.statusText, col, UiKit.withAlpha(col, 32)), UiKit.gapEnd(activity, 8));
            LinearLayout txt = new LinearLayout(activity);
            txt.setOrientation(LinearLayout.VERTICAL);
            txt.addView(UiKit.text(activity, item.label, 12, p.FG, true));
            if (!item.detail.isEmpty()) {
                txt.addView(UiKit.text(activity, item.detail, 11, p.MUTED, false));
            }
            row.addView(txt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            target.addView(row, UiKit.gapTop(activity, 5));
        }
    }

    // =========================================================================
    // PAGE 3: IMAGES & APP CENTER
    // =========================================================================

    View buildImagesPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        HeaderPack rh = buildPageHeader("镜像与应用中心", "GitHub 开源发现、9 维兼容检测、图形化部署与本地镜像管理");
        imagesSubtitleTv = rh.subtitleTv;
        Button tplJumpBtn = UiKit.button(activity, p, "模板目录 →", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        tplJumpBtn.setOnClickListener(v -> host.onNavigateLegacy(8));
        rh.actions.addView(tplJumpBtn, UiKit.gapEnd(activity, 6));

        imgMoreToolsBtn = UiKit.button(activity, p, "更多工具 ▾", UiKit.BtnStyle.SECONDARY, true);
        imgMoreToolsBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("按需工具（镜像与应用）")
                .setItems(new String[]{
                        "私有镜像仓库（按需管理 / 局域网推拉）",
                        "ARM64 源码构建（按需编译无 ARM64 镜像）"
                }, (d, which) -> switchImagesSubTab(which == 0 ? 4 : 5))
                .setNegativeButton("取消", null)
                .show());
        rh.actions.addView(imgMoreToolsBtn, UiKit.gapEnd(activity, 6));

        imgTarBtn = UiKit.button(activity, p, "导入 .tar", UiKit.BtnStyle.SECONDARY, true);
        imgTarBtn.setOnClickListener(v -> host.onPickFile(reqTar));
        rh.actions.addView(imgTarBtn, UiKit.gapEnd(activity, 6));

        imgPruneBtn = UiKit.button(activity, p, "清理悬空", UiKit.BtnStyle.SECONDARY, true);
        imgPruneBtn.setOnClickListener(v -> host.onRunDockerQuick("docker image prune -f", "已清理悬空镜像"));
        rh.actions.addView(imgPruneBtn, UiKit.gapEnd(activity, 6));

        imgRefreshBtn = UiKit.button(activity, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        imgRefreshBtn.setOnClickListener(v -> refreshImages());
        rh.actions.addView(imgRefreshBtn);

        page.addView(rh.root);

        HorizontalScrollView subScroll = new HorizontalScrollView(activity);
        subScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout subBar = new LinearLayout(activity);
        subBar.setOrientation(LinearLayout.HORIZONTAL);
        subBar.setGravity(Gravity.CENTER_VERTICAL);
        subBar.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 2), UiKit.dp(activity, 20), UiKit.dp(activity, 10));

        imgSubGitHubBtn = UiKit.button(activity, p, "GitHub 开源项目", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        imgSubGitHubBtn.setOnClickListener(v -> switchImagesSubTab(0));
        subBar.addView(imgSubGitHubBtn, UiKit.gapEnd(activity, 8));

        imgSubAppsBtn = UiKit.button(activity, p, "已安装应用", UiKit.BtnStyle.SECONDARY, true);
        imgSubAppsBtn.setOnClickListener(v -> switchImagesSubTab(3));
        subBar.addView(imgSubAppsBtn, UiKit.gapEnd(activity, 8));

        imgSubLocalBtn = UiKit.button(activity, p, "本地镜像", UiKit.BtnStyle.SECONDARY, true);
        imgSubLocalBtn.setOnClickListener(v -> switchImagesSubTab(1));
        subBar.addView(imgSubLocalBtn, UiKit.gapEnd(activity, 8));

        imgSubCatalogBtn = UiKit.button(activity, p, "官方目录 / Hub", UiKit.BtnStyle.SECONDARY, true);
        imgSubCatalogBtn.setOnClickListener(v -> switchImagesSubTab(2));
        subBar.addView(imgSubCatalogBtn);

        subScroll.addView(subBar);
        page.addView(subScroll);
        page.addView(UiKit.divider(activity, p, false));

        FrameLayout frameHost = new FrameLayout(activity);

        LinearLayout localPane = new LinearLayout(activity);
        localPane.setOrientation(LinearLayout.VERTICAL);
        ScrollView localScroll = new ScrollView(activity);
        localImagesList = new LinearLayout(activity);
        localImagesList.setOrientation(LinearLayout.VERTICAL);
        localImagesList.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 20));
        localScroll.addView(localImagesList);
        localPane.addView(localScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        imgLocalPane = localPane;
        frameHost.addView(localPane);

        ScrollView catScroll = new ScrollView(activity);
        LinearLayout catPane = new LinearLayout(activity);
        catPane.setOrientation(LinearLayout.VERTICAL);
        catPane.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 18));

        LinearLayout pullBar = new LinearLayout(activity);
        pullBar.setOrientation(LinearLayout.HORIZONTAL);
        pullInput = UiKit.input(activity, p, "输入镜像名，例如 alpine:latest / redis:7-alpine", true);
        pullBar.addView(pullInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        imgPullBtn = UiKit.button(activity, p, "拉取镜像", UiKit.BtnStyle.PRIMARY, false);
        imgPullBtn.setOnClickListener(v -> {
            String ref = pullInput.getText().toString().trim();
            if (ref.isEmpty()) { host.toast("请输入镜像名"); return; }
            requestPullImage(ref);
        });
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pblp.setMarginStart(UiKit.dp(activity, 8));
        pullBar.addView(imgPullBtn, pblp);

        Button hubBtn = UiKit.button(activity, p, "搜 Docker Hub", UiKit.BtnStyle.SECONDARY, false);
        hubBtn.setOnClickListener(v -> searchDockerHub());
        pullBar.addView(hubBtn, pblp);
        catPane.addView(pullBar);

        hubResultsList = new LinearLayout(activity);
        hubResultsList.setOrientation(LinearLayout.VERTICAL);
        catPane.addView(hubResultsList, UiKit.gapTop(activity, 10));

        catPane.addView(UiKit.text(activity, "官方常用镜像目录（ARM64 兼容 · 点击预览 9 维报告）", 14, p.FG, true), UiKit.gapTop(activity, 12));
        catalogList = new LinearLayout(activity);
        catalogList.setOrientation(LinearLayout.VERTICAL);
        catPane.addView(catalogList, UiKit.gapTop(activity, 8));

        catScroll.addView(catPane);
        imgCatalogPane = catScroll;
        imgCatalogPane.setVisibility(View.GONE);
        frameHost.addView(catScroll);

        appDeployWizard = new AppDeployWizard(activity, p, bg, ui, new AppDeployWizard.Callbacks() {
            @Override public boolean isLinuxRunning() { return GuestService.canSend(); }
            @Override public int activeInstanceMemMb() { return host.activeContext().memMb; }
            @Override public long activeInstanceFreeDiskBytes() { return host.activeFiles().instanceDir.getUsableSpace(); }
            @Override public boolean isOnlineEnabled() { return host.prefs().getBoolean("online", false); }
            @Override public InstalledAppStore appStore() { return host.activeAppStore(); }
            @Override public PortForwardStore portStore() { return host.activePortStore(); }
            @Override public void onDeployComposeApp(InstalledAppStore.AppRecord record, String composeYaml, boolean startNow) {
                deployInstalledApp(record, composeYaml, startNow);
            }
            @Override public void onAppAction(InstalledAppStore.AppRecord record, String action, String extraYaml) {
                handleInstalledAppAction(record, action, extraYaml);
            }
            @Override public void onOpenAppTerminal(InstalledAppStore.AppRecord record) {
                if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
                String safeProj = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
                String shellCmd = "CID=$(docker compose -p " + DockerClient.shQuote(safeProj)
                        + " -f /persist/projects/" + safeProj + "/compose.yml ps --status running -q 2>/dev/null | head -n 1); "
                        + "[ -n \"$CID\" ] && docker exec -it \"$CID\" sh || echo '未找到运行中的容器'";
                host.onOpenInTerminal(shellCmd);
            }
            @Override public void onOpenAppLogs(InstalledAppStore.AppRecord record) {
                if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
                runInstalledAppCommand(record, "logs --tail 80", "应用日志 · " + record.displayName);
            }
        });
        imgAppsPane = appDeployWizard.buildInstalledAppsPane();
        imgAppsPane.setVisibility(View.GONE);
        frameHost.addView(imgAppsPane);

        gitHubUi = new GitHubUi(activity, p, new GitHubCatalog.HistoryStore(host.activeFiles().home), host.activePortStore(), bg, ui, new GitHubUi.Callbacks() {
            @Override public boolean isOnlineEnabled() { return host.prefs().getBoolean("online", false); }
            @Override public Proxy resolveHttpProxy() { return resolveAppHttpProxy(); }
            @Override public int activeInstanceMemMb() { return host.activeContext().memMb; }
            @Override public long activeInstanceFreeDiskBytes() { return host.activeFiles().instanceDir.getUsableSpace(); }
            @Override public void onPullImage(String imageRef) { requestPullImage(imageRef); }
            @Override public void onConfigureSingleContainer(String imageRef, String prefillMount, String prefillPort) {
                showRunContainerDrawer(imageRef, prefillMount, prefillPort);
            }
            @Override public void onOpenDeployWizard(AppDeployWizard.WizardInput input) {
                if (appDeployWizard != null) appDeployWizard.showWizard(input);
            }
            @Override public void onImportCompose(String suggestedName, String rawComposeYaml) {
                try {
                    GuestFiles.ProjectEntry e = host.activeFiles().importYaml(
                            new ByteArrayInputStream(rawComposeYaml.getBytes(StandardCharsets.UTF_8)), suggestedName);
                    editingProjectId = e.id;
                    editingProjectName = e.name;
                    loadComposeState();
                    host.onNavigateLegacy(2); // NAV_COMPOSE
                    host.toast("已导入 GitHub Compose 项目：" + e.name + "（请核对端口与配置后部署）");
                } catch (IOException ex) {
                    host.toast("导入 Compose 失败：" + ex.getMessage());
                }
            }
            @Override public void onBuildArm64FromSource(String owner, String repo, String dockerfilePath) {
                switchImagesSubTab(5);
                if (buildRegistryUi != null) {
                    buildRegistryUi.prefillBuildFromGitHub(owner, repo, dockerfilePath);
                }
            }
            @Override public void onOpenNetworkSettings() { host.onNavigateLegacy(9); }
        });
        imgGitHubPane = gitHubUi.buildPane();
        frameHost.addView(imgGitHubPane);

        buildRegistryUi = new BuildRegistryUi(activity, p, bg, ui, new BuildRegistryUi.Host() {
            @Override public InstanceContext activeContext() { return host.activeContext(); }
            @Override public GuestFiles activeFiles() { return host.activeFiles(); }
            @Override public PortForwardStore activePortStore() { return host.activePortStore(); }
            @Override public InspectorDrawer drawer() { return host.drawer(); }
            @Override public String detectLanIp() { return host.detectLanIp(); }
            @Override public void onToggleEngine() { host.onToggleEngine(); }
            @Override public void onImportTemplateToCompose(String name, String yaml, String envContent) {
                host.onNavigateLegacy(2);
                importTemplateToCompose(name, yaml, envContent);
            }
            @Override public void onRunContainer(String imageRef, String mount, String port) {
                showRunContainerDrawer(imageRef, mount, port);
            }
            @Override public void onPullImage(String imageRef) { requestPullImage(imageRef); }
            @Override public void onOpenInTerminal(String cmd) { host.onOpenInTerminal(cmd); }
            @Override public void onOpenSshSession(String title, String sshCmd) { host.onOpenSshSession(title, sshCmd); }
            @Override public void onRefreshImages() { refreshImages(); }
            @Override public void toast(String msg) { host.toast(msg); }
        });
        imgRegistryPane = wrapOnDemandToolPane("按需工具 · 私有镜像仓库", buildRegistryUi.buildRegistryPane());
        imgRegistryPane.setVisibility(View.GONE);
        frameHost.addView(imgRegistryPane);
        imgBuilderPane = wrapOnDemandToolPane("按需工具 · ARM64 源码构建", buildRegistryUi.buildStudioPane());
        imgBuilderPane.setVisibility(View.GONE);
        frameHost.addView(imgBuilderPane);

        page.addView(frameHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        renderCatalog();
        switchImagesSubTab(0);
        return page;
    }

    private View wrapOnDemandToolPane(String label, View inner) {
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(UiKit.headerBg(p));
        bar.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 6), UiKit.dp(activity, 14), UiKit.dp(activity, 6));
        Button backBtn = UiKit.button(activity, p, "← 返回镜像中心", UiKit.BtnStyle.SECONDARY, true);
        backBtn.setOnClickListener(v -> switchImagesSubTab(0));
        bar.addView(backBtn, UiKit.gapEnd(activity, 10));
        bar.addView(UiKit.badge(activity, label, p.MUTED, UiKit.withAlpha(p.EDGE, 100)));
        wrap.addView(bar);
        wrap.addView(UiKit.divider(activity, p, false));
        wrap.addView(inner, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return wrap;
    }

    void openBuilderWithNode(String nodeId) {
        switchImagesSubTab(5);
        if (buildRegistryUi != null) {
            buildRegistryUi.selectNodeById(nodeId);
        }
    }

    void openRegistrySubTab() {
        switchImagesSubTab(4);
    }

    private void switchImagesSubTab(int sub) {
        imagesSubTab = sub;
        imgGitHubPane.setVisibility(sub == 0 ? View.VISIBLE : View.GONE);
        imgLocalPane.setVisibility(sub == 1 ? View.VISIBLE : View.GONE);
        imgCatalogPane.setVisibility(sub == 2 ? View.VISIBLE : View.GONE);
        if (imgAppsPane != null) imgAppsPane.setVisibility(sub == 3 ? View.VISIBLE : View.GONE);
        if (imgRegistryPane != null) imgRegistryPane.setVisibility(sub == 4 ? View.VISIBLE : View.GONE);
        if (imgBuilderPane != null) imgBuilderPane.setVisibility(sub == 5 ? View.VISIBLE : View.GONE);
        styleSegButton(imgSubGitHubBtn, sub == 0);
        styleSegButton(imgSubLocalBtn, sub == 1);
        styleSegButton(imgSubCatalogBtn, sub == 2);
        if (imgSubAppsBtn != null) styleSegButton(imgSubAppsBtn, sub == 3);
        if (sub == 3 && appDeployWizard != null) appDeployWizard.refreshInstalledApps();
        if (sub == 4 && buildRegistryUi != null) buildRegistryUi.refreshRegistry();
        if (sub == 5 && buildRegistryUi != null) buildRegistryUi.syncEngineState();
    }

    void refreshImages() {
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) { renderImages(); return; }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.ImageInfo> list = DockerClient.listImages(tok, target);
            ui.post(() -> {
                cachedImages = list;
                host.onDataChanged();
                renderImages();
                renderCatalog();
            });
        });
    }

    void renderImages() {
        if (localImagesList == null) return;
        localImagesList.removeAllViews();
        if (!ClusterExec.isTargetReady(host.activeClusterNode(), GuestService.canSend())) {
            localImagesList.addView(UiKit.emptyState(activity, p, "Docker 引擎未启动",
                    "启动引擎后可查看本地镜像、一键运行容器或拉取新镜像；或切换至远端节点直连。", "启动引擎", v -> host.onToggleEngine()));
            return;
        }
        if (cachedImages.isEmpty()) {
            localImagesList.addView(UiKit.emptyState(activity, p, "本地暂无镜像",
                    "切换到「官方目录 / Hub」拉取镜像或导入离线 .tar 包。", "去镜像商店", v -> switchImagesSubTab(2)));
            return;
        }
        for (DockerClient.ImageInfo img : cachedImages) {
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 12), p.EDGE, UiKit.dp(activity, 1)));

            LinearLayout info = new LinearLayout(activity);
            info.setOrientation(LinearLayout.VERTICAL);
            info.addView(UiKit.mono(activity, img.ref(), 13, p.FG));
            LinearLayout meta = new LinearLayout(activity);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setGravity(Gravity.CENTER_VERTICAL);
            meta.addView(UiKit.badge(activity, img.size, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(activity, 6));
            meta.addView(UiKit.badge(activity, img.id, p.MUTED, UiKit.withAlpha(p.EDGE, 85)), UiKit.gapEnd(activity, 8));
            meta.addView(UiKit.text(activity, img.created, 11, p.MUTED, false));
            info.addView(meta, UiKit.gapTop(activity, 6));
            info.setOnClickListener(v -> showImagePreviewDrawer(img.ref(), "本地已缓存镜像 · " + img.size, true));
            card.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout acts = new LinearLayout(activity);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            Button prevBtn = UiKit.button(activity, p, "预览", UiKit.BtnStyle.SECONDARY, true);
            prevBtn.setOnClickListener(v -> showImagePreviewDrawer(img.ref(), "本地已缓存镜像 · " + img.size, true));
            acts.addView(prevBtn, UiKit.gapEnd(activity, 6));

            Button runBtn = UiKit.button(activity, p, "▶ 运行", UiKit.BtnStyle.PRIMARY, true);
            runBtn.setOnClickListener(v -> showRunContainerDrawer(img.ref(),
                    img.ref().contains("nginx") ? "/persist/www:/usr/share/nginx/html" : "", null));
            acts.addView(runBtn, UiKit.gapEnd(activity, 6));

            Button delBtn = UiKit.button(activity, p, "删除", UiKit.BtnStyle.DANGER, true);
            delBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, p.dialogTheme)
                    .setTitle("删除镜像 " + img.ref() + "？")
                    .setPositiveButton("删除", (d, w) -> host.onRunDockerQuick("docker rmi " + DockerClient.shQuote(img.id), "已删除镜像"))
                    .setNegativeButton("取消", null).show());
            acts.addView(delBtn);

            card.addView(acts);
            localImagesList.addView(card, UiKit.gapTop(activity, 8));
        }
    }

    private void renderCatalog() {
        if (catalogList == null) return;
        catalogList.removeAllViews();
        Set<String> localRefs = new HashSet<>();
        for (DockerClient.ImageInfo i : cachedImages) localRefs.add(i.ref());
        String lastCat = "";
        for (OfficialCatalog.Item item : OfficialCatalog.ITEMS) {
            if (!item.category.equals(lastCat)) {
                lastCat = item.category;
                catalogList.addView(UiKit.text(activity, lastCat, 12, p.ACCENT, true), UiKit.gapTop(activity, 10));
            }
            catalogList.addView(buildCatalogRow(item, localRefs.contains(item.ref)), UiKit.gapTop(activity, 6));
        }
    }

    private View buildCatalogRow(OfficialCatalog.Item item, boolean cached) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
        row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(UiKit.mono(activity, item.ref, 13, p.FG), UiKit.gapEnd(activity, 8));
        if (cached) titleRow.addView(UiKit.badge(activity, "已下载", p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 34)));
        info.addView(titleRow);
        info.addView(UiKit.text(activity, item.desc, 12, p.MUTED, false), UiKit.gapTop(activity, 2));
        info.setOnClickListener(v -> showImagePreviewDrawer(item.ref, item.desc, cached));
        row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button prevBtn = UiKit.button(activity, p, "预览", UiKit.BtnStyle.SECONDARY, true);
        prevBtn.setOnClickListener(v -> showImagePreviewDrawer(item.ref, item.desc, cached));
        row.addView(prevBtn, UiKit.gapEnd(activity, 6));

        if (cached) {
            Button runBtn = UiKit.button(activity, p, "▶ 运行", UiKit.BtnStyle.PRIMARY, true);
            runBtn.setOnClickListener(v -> showRunContainerDrawer(item.ref,
                    item.ref.contains("nginx") ? "/persist/www:/usr/share/nginx/html" : "", null));
            row.addView(runBtn, UiKit.gapEnd(activity, 6));
        }
        Button pullBtn = UiKit.button(activity, p, cached ? "更新" : "拉取", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        pullBtn.setOnClickListener(v -> requestPullImage(item.ref));
        row.addView(pullBtn);
        return row;
    }

    private void searchDockerHub() {
        String q = pullInput.getText().toString().trim();
        if (q.isEmpty()) { host.toast("请输入要搜索的关键词"); return; }
        hubResultsList.removeAllViews();
        hubResultsList.addView(UiKit.text(activity, "正在搜索 Docker Hub: " + q + " …", 12, p.MUTED, false));
        bg.execute(() -> {
            try {
                List<OfficialCatalog.Item> items = OfficialCatalog.searchDockerHub(q);
                ui.post(() -> {
                    hubResultsList.removeAllViews();
                    if (items.isEmpty()) {
                        hubResultsList.addView(UiKit.text(activity, "未找到匹配镜像", 12, p.MUTED, false));
                        return;
                    }
                    hubResultsList.addView(UiKit.text(activity, "Docker Hub 搜索结果（" + items.size() + "）", 12, p.INFO, true));
                    for (OfficialCatalog.Item it : items) {
                        hubResultsList.addView(buildCatalogRow(it, false), UiKit.gapTop(activity, 6));
                    }
                });
            } catch (IOException e) {
                ui.post(() -> {
                    hubResultsList.removeAllViews();
                    hubResultsList.addView(UiKit.text(activity, "搜索失败（请检查平板网络/代理）：" + e.getMessage(), 12, p.ERROR, false));
                });
            }
        });
    }

    private void requestPullImage(String ref) {
        if (!GuestService.canSend()) {
            host.onPromptStartEngine("拉取镜像 " + ref + " 需要先启动 Linux 虚拟机（用于本机或 SSH 调度远端节点）。");
            return;
        }
        Arm64BuildWorkflow.BuildNode target = host.activeClusterNode();
        if (!ClusterContext.isRemote(target) && !GuestService.sessionOnline) {
            host.toast("UML 当前为离线模式，请在「系统设置 → 外观与诊断 / 网络」开启联网后重启");
            host.onNavigateLegacy(9);
            return;
        }
        String bin = ClusterContext.isRemote(target) ? "docker" : ContainerRuntime.active().binary();
        host.onOpenInTerminal(bin + " pull " + DockerClient.shQuote(ref));
    }

    // =========================================================================
    // INSTALLED APP DEPLOY TRANSACTION & COMMANDS (Output via InspectorDrawer)
    // =========================================================================

    private void deployInstalledApp(InstalledAppStore.AppRecord record, String composeYaml, boolean startNow) {
        if (!startNow || !GuestService.canSend()) {
            host.toast("Linux 未运行或已阻止直接启动，已保留「" + record.displayName + "」可编辑草稿（未标记为已安装）");
            return;
        }
        InstalledAppStore appStore = host.activeAppStore();
        PortForwardStore portStore = host.activePortStore();
        InstalledAppStore.AppRecord existing = appStore.find(record.appId);
        String prevYaml = existing != null ? appStore.readRevisionYaml(existing.appId, existing.configVersion) : "";
        DeployTransaction.DeployRequest req = new DeployTransaction.DeployRequest(
                record.appId, record.displayName, record.sourceRepo, record.imageRef, record.imageDigest,
                record.deployMode, record.projectName, record.hostPort, record.guestPort, record.containerPort,
                record.dataDir, record.hasDatabase, composeYaml, existing != null, existing, prevYaml);
        DeployTransaction tx = new DeployTransaction(req);
        switchImagesSubTab(3);
        host.toast("正在事务化部署「" + record.displayName + "」（保留草稿直至健康检查通过）…");
        String tok = GuestService.sessionToken;
        String safeName = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
        String b64 = android.util.Base64.encodeToString(composeYaml.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        final StringBuilder logOut = new StringBuilder();
        bg.execute(() -> {
            DeployTransaction.DeployOps ops = new DeployTransaction.DeployOps() {
                @Override public DeployTransaction.StepResult validate(DeployTransaction.DeployRequest r) {
                    String err = AppDeployWizard.detectPortConflict(portStore.list(), r.hostPort, r.guestPort, r.appId);
                    return err == null ? DeployTransaction.StepResult.pass("校验通过") : DeployTransaction.StepResult.fail("端口冲突：" + err);
                }
                @Override public DeployTransaction.StepResult precheckAndReservePort(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    if (r.hostPort > 0 && r.guestPort > 0) {
                        boolean alreadyMapped = false;
                        for (PortForwardStore.Mapping m : portStore.list()) {
                            if (m.hostPort == r.hostPort && r.appId.equals(m.projectId)) { alreadyMapped = true; break; }
                        }
                        if (!alreadyMapped) {
                            try {
                                String err = portStore.addOrUpdate(r.hostPort, r.guestPort, "app-" + r.appId, r.appId, "/", false);
                                if (err != null) return DeployTransaction.StepResult.fail(err);
                                t.allocatedNewPort = true;
                            } catch (IOException ex) { return DeployTransaction.StepResult.fail("端口登记失败：" + ex.getMessage()); }
                        }
                    }
                    return DeployTransaction.StepResult.pass("端口与资源预检通过");
                }
                @Override public DeployTransaction.StepResult stageCompose(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    String cmd = "mkdir -p /persist/apps/" + safeName + " /persist/projects/" + safeName
                            + " && echo " + b64 + " | base64 -d > /persist/projects/" + safeName + "/compose.yml.u39tmp 2>&1";
                    PtyClient.ExecResult er = PtyClient.exec(tok, cmd, 20000, null);
                    return er.exitCode == 0 ? DeployTransaction.StepResult.pass("已暂存配置") : DeployTransaction.StepResult.fail("暂存 Compose 失败：" + er.output);
                }
                @Override public DeployTransaction.StepResult pullImages(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    PtyClient.ExecResult er = PtyClient.exec(tok, "docker compose -p " + safeName + " -f /persist/projects/" + safeName + "/compose.yml.u39tmp pull 2>&1", 180000, null);
                    if (er.output != null) logOut.append(er.output).append("\n");
                    return er.exitCode == 0 ? DeployTransaction.StepResult.pass("镜像就绪") : DeployTransaction.StepResult.fail("镜像拉取失败：" + er.output);
                }
                @Override public DeployTransaction.StepResult createAndStart(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    String cmd = "mv -f /persist/projects/" + safeName + "/compose.yml.u39tmp /persist/projects/" + safeName + "/compose.yml"
                            + " && docker compose -p " + safeName + " -f /persist/projects/" + safeName + "/compose.yml up -d 2>&1";
                    PtyClient.ExecResult er = PtyClient.exec(tok, cmd, 120000, null);
                    if (er.output != null) logOut.append(er.output).append("\n");
                    return er.exitCode == 0 ? DeployTransaction.StepResult.pass("容器已启动") : DeployTransaction.StepResult.fail("创建或启动容器失败：" + er.output);
                }
                @Override public DeployTransaction.StepResult checkHealth(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    PtyClient.ExecResult er = PtyClient.exec(tok, "docker compose -p " + safeName + " -f /persist/projects/" + safeName + "/compose.yml ps --status running -q 2>&1", 15000, null);
                    return (er.exitCode == 0 && er.output != null && !er.output.trim().isEmpty())
                            ? DeployTransaction.StepResult.pass("容器运行状态正常") : DeployTransaction.StepResult.fail("健康检查未通过：未检测到运行中的容器实例");
                }
                @Override public DeployTransaction.StepResult commitInstalled(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    try {
                        GuestFiles.ProjectEntry e = host.activeFiles().importYaml(new ByteArrayInputStream(r.composeYaml.getBytes(StandardCharsets.UTF_8)), r.projectName);
                        editingProjectId = e.id; editingProjectName = e.name;
                        appStore.recordInstallOrUpdate(r.appId, r.displayName, r.sourceRepo, r.imageRef, r.imageDigest,
                                r.deployType, r.projectName, r.hostPort, r.guestPort, r.containerPort, r.dataDir, r.hasDatabase, r.composeYaml);
                        appStore.deleteDraft(r.appId);
                        return DeployTransaction.StepResult.pass("正式记录已提交");
                    } catch (IOException ex) { return DeployTransaction.StepResult.fail("提交安装记录失败：" + ex.getMessage()); }
                }
                @Override public void cleanupFailedDeploy(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    PtyClient.exec(tok, "docker compose -p " + safeName + " down 2>/dev/null; rm -f /persist/projects/" + safeName + "/compose.yml.u39tmp", 30000, null);
                }
                @Override public void releaseAllocatedPort(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    if (r.hostPort > 0) { try { portStore.removeByHostPort(r.hostPort); } catch (IOException ignored) {} }
                }
                @Override public DeployTransaction.StepResult restorePreviousVersion(DeployTransaction.DeployRequest r, DeployTransaction t) {
                    String prevB64 = android.util.Base64.encodeToString(r.previousComposeYaml.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                    String cmd = "rm -f /persist/projects/" + safeName + "/compose.yml.u39tmp && echo " + prevB64
                            + " | base64 -d > /persist/projects/" + safeName + "/compose.yml && docker compose -p " + safeName
                            + " -f /persist/projects/" + safeName + "/compose.yml up -d 2>&1";
                    PtyClient.ExecResult er = PtyClient.exec(tok, cmd, 90000, null);
                    return er.exitCode == 0 ? DeployTransaction.StepResult.pass("旧版本已恢复") : DeployTransaction.StepResult.fail(er.output);
                }
            };
            tx.run(req, ops);
            ui.post(() -> {
                loadComposeState(); refreshContainers(); refreshImages();
                if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
                boolean ok = tx.phase == DeployTransaction.Phase.INSTALLED;
                StringBuilder msg = new StringBuilder("事务状态：").append(tx.phase.label).append("\n");
                if (!ok) { msg.append("失败原因：").append(tx.error).append("\n回滚结果：").append(tx.rollbackSummary).append("\n"); }
                String out = logOut.toString().trim();
                if (!out.isEmpty()) msg.append("\n").append(out.length() > 1500 ? out.substring(out.length() - 1500) : out);
                if (ok && record.hostPort > 0) msg.append("\n\n本机访问：127.0.0.1:").append(record.hostPort);
                host.onShowTextViewer(ok ? ("部署完成 · " + record.displayName) : ("部署失败并已回滚 · " + record.displayName), msg.toString());
            });
        });
    }

    private void handleInstalledAppAction(InstalledAppStore.AppRecord record, String action, String extraYaml) {
        if ("rollback".equals(action) && extraYaml != null) {
            deployInstalledApp(record, extraYaml, GuestService.canSend());
            return;
        }
        if ("uninstall_keep_data".equals(action) || "uninstall_purge".equals(action)) {
            boolean purge = "uninstall_purge".equals(action);
            if (GuestService.canSend()) {
                runInstalledAppCommand(record, purge ? "down -v" : "down", "卸载 · " + record.displayName);
            }
            try { host.activeAppStore().remove(record.appId); } catch (IOException ignored) {}
            if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
            host.toast(purge ? ("已彻底卸载「" + record.displayName + "」") : ("已卸载「" + record.displayName + "」（保留数据目录 " + record.dataDir + "）"));
            return;
        }
        if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
        if ("start".equals(action)) runInstalledAppCommand(record, "up -d", "启动 · " + record.displayName);
        else if ("stop".equals(action)) runInstalledAppCommand(record, "stop", "停止 · " + record.displayName);
        else if ("restart".equals(action)) runInstalledAppCommand(record, "restart", "重启 · " + record.displayName);
        else if ("update".equals(action)) updateInstalledApp(record);
    }

    private void updateInstalledApp(InstalledAppStore.AppRecord record) {
        String tok = GuestService.sessionToken;
        String safeName = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
        String title = "更新 · " + record.displayName;
        host.toast("正在更新「" + record.displayName + "」…");
        bg.execute(() -> {
            String composePath = "/persist/projects/" + safeName + "/compose.yml";
            String cmd = "docker compose -p " + safeName + " -f " + composePath + " pull 2>&1"
                    + " && docker compose -p " + safeName + " -f " + composePath + " up -d 2>&1";
            PtyClient.ExecResult er = PtyClient.exec(tok, cmd, 180000, null);
            String newDigest = record.imageDigest;
            if (er.exitCode == 0 && record.imageRef != null && !record.imageRef.isEmpty()) {
                PtyClient.ExecResult digRes = PtyClient.exec(tok,
                        "docker image inspect --format '{{index .RepoDigests 0}}' " + DockerClient.shQuote(record.imageRef) + " 2>/dev/null",
                        10000, null);
                if (digRes.exitCode == 0 && digRes.output != null) {
                    String raw = digRes.output.trim();
                    int at = raw.indexOf('@');
                    if (at >= 0 && at + 1 < raw.length()) newDigest = raw.substring(at + 1).trim();
                }
                InstalledAppStore appStore = host.activeAppStore();
                String curYaml = appStore.readRevisionYaml(record.appId, record.configVersion);
                if (curYaml == null) curYaml = "";
                try {
                    appStore.recordInstallOrUpdate(
                            record.appId, record.displayName, record.sourceRepo, record.imageRef, newDigest,
                            record.deployMode, record.projectName, record.hostPort, record.guestPort,
                            record.containerPort, record.dataDir, record.hasDatabase, curYaml);
                } catch (IOException ignored) {}
            }
            final String finalDig = newDigest;
            ui.post(() -> {
                refreshContainers();
                refreshImages();
                if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
                String body = (er.output == null || er.output.trim().isEmpty()) ? (er.exitCode == 0 ? "更新完成" : "更新失败") : er.output;
                if (er.exitCode == 0 && finalDig != null && !finalDig.isEmpty()) {
                    body = body + "\n\n已记录最新摘要：" + finalDig;
                }
                host.onShowTextViewer(title, body);
            });
        });
    }

    private void runInstalledAppCommand(InstalledAppStore.AppRecord record, String subCmd, String title) {
        String tok = GuestService.sessionToken;
        String safeName = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
        host.toast("正在执行：" + title + " …");
        bg.execute(() -> {
            String cmd = "docker compose -p " + safeName + " -f /persist/projects/" + safeName + "/compose.yml " + subCmd + " 2>&1";
            PtyClient.ExecResult er = PtyClient.exec(tok, cmd, 120000, null);
            ui.post(() -> {
                refreshContainers();
                if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
                String body = (er.output == null || er.output.trim().isEmpty()) ? (er.exitCode == 0 ? "操作完成" : "执行失败") : er.output;
                host.onShowTextViewer(title, body);
            });
        });
    }

    // =========================================================================
    // INTERNAL UI HELPERS
    // =========================================================================

    private Proxy resolveAppHttpProxy() {
        String mode = host.prefs().getString("proxy_mode", "auto");
        if ("manual".equals(mode)) {
            String h = host.prefs().getString("proxy_host", "").trim();
            int port = host.prefs().getInt("proxy_port", 0);
            if (!h.isEmpty() && port > 0 && port <= 65535) {
                return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(h, port));
            }
        }
        return null;
    }

    private void openContainerInBrowser(String containerName, List<DockerClient.PortBinding> webBindings) {
        if (webBindings == null || webBindings.isEmpty()) return;
        if (webBindings.size() == 1) {
            launchBrowserUrl(webBindings.get(0).browserUrl());
            return;
        }
        String[] labels = new String[webBindings.size()];
        for (int i = 0; i < webBindings.size(); i++) {
            DockerClient.PortBinding b = webBindings.get(i);
            labels[i] = b.browserUrl() + "  （" + b.humanLabel() + "）";
        }
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("在浏览器打开「" + containerName + "」")
                .setItems(labels, (d, which) -> launchBrowserUrl(webBindings.get(which).browserUrl()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void launchBrowserUrl(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            activity.startActivity(intent);
        } catch (Exception e) {
            copyToClipboard("u39-url", url, "无法直接拉起浏览器，已复制地址：" + url);
        }
    }

    private void copyToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        host.toast(toastMsg);
    }

    private Bitmap renderQrBitmap(String text, int sizePx) {
        try {
            boolean[][] m = QrCodeEncoder.encode(text);
            int n = m.length;
            int quiet = 2;
            int total = n + quiet * 2;
            int scale = Math.max(2, sizePx / total);
            int dim = total * scale;
            int[] px = new int[dim * dim];
            java.util.Arrays.fill(px, 0xffffffff);
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) {
                    if (m[r][c]) {
                        int y0 = (r + quiet) * scale;
                        int x0 = (c + quiet) * scale;
                        for (int dy = 0; dy < scale; dy++) {
                            int rowOff = (y0 + dy) * dim + x0;
                            for (int dx = 0; dx < scale; dx++) {
                                px[rowOff + dx] = 0xff11161e;
                            }
                        }
                    }
                }
            }
            return Bitmap.createBitmap(px, dim, dim, Bitmap.Config.ARGB_8888);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void styleSegButton(Button b, boolean selected) {
        if (b == null) return;
        b.setTextColor(selected ? p.ACCENT : p.MUTED);
        b.setBackground(selected
                ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, 26), UiKit.dp(activity, 8), p.ACCENT, UiKit.dp(activity, 1))
                : UiKit.roundBg(p.CARD, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
    }

    private static void appendLine(EditText et, String line) {
        String cur = et.getText().toString().trim();
        if (cur.contains(line)) return;
        et.setText(cur.isEmpty() ? line : (cur + "\n" + line));
    }

    private static final class HeaderPack {
        final LinearLayout root;
        final TextView subtitleTv;
        final LinearLayout actions;
        HeaderPack(LinearLayout root, TextView subtitleTv, LinearLayout actions) {
            this.root = root;
            this.subtitleTv = subtitleTv;
            this.actions = actions;
        }
    }

    private HeaderPack buildPageHeader(String title, String subtitle) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.headerBg(p));
        root.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 10));
        root.addView(UiKit.text(activity, title, 18, p.FG, true));
        TextView subTv = UiKit.text(activity, subtitle, 12, p.MUTED, false);
        root.addView(subTv, UiKit.gapTop(activity, 2));
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(UiKit.scrollableRow(activity, actions), UiKit.gapTop(activity, 8));
        return new HeaderPack(root, subTv, actions);
    }
}
