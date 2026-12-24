package local.u39.containers;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** U39 Linux 1.2 — Desktop-grade tablet UI with P0 isolation, file safety, backup & 6-dim health. */
public final class MainActivity extends Activity {
    private static final int REQ_YAML = 101;
    private static final int REQ_TAR = 102;
    private static final int REQ_EXPORT_BACKUP = 103;
    private static final int REQ_IMPORT_BACKUP = 104;
    private static final int REQ_IMPORT_DISTRO = 105;
    private static final int NAV_OVERVIEW = 0;
    private static final int NAV_CONTAINERS = 1;
    private static final int NAV_COMPOSE = 2;
    private static final int NAV_IMAGES = 3;
    private static final int NAV_VOLUMES = 4;
    private static final int NAV_NETWORK = 5;
    private static final int NAV_TERMINAL = 6;
    private static final int NAV_MONITOR = 7;
    private static final int NAV_ENV = 8;
    private static final int NAV_SETTINGS = 9;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newCachedThreadPool();

    private ThemePalette p;
    private GuestFiles files;
    private SharedPreferences prefs;
    private RootManager.StateController rootController;

    private int activeNav = NAV_OVERVIEW;
    private WorkspaceNav.Workspace activeWorkspace = WorkspaceNav.Workspace.DASHBOARD;
    private final int[] wsSubTabMemory = new int[WorkspaceNav.Workspace.values().length];
    private int volumesSubTab = 0;   // 0=persist dir, 1=docker volumes

    // v7.0-M1 macOS Cloud-Ops 5-Workspace Shell + Bottom Ops Bar + InspectorDrawer
    private FrameLayout activityRoot;
    private LinearLayout rootLayout, rightColumn, workspaceToolbar, opsStatusBar, bottomTabBar;
    private View sidebarView, sidebarDivider, topCompactBar, workspaceToolbarDivider;
    private FrameLayout contentHost, workspaceSegmentHost;
    private TextView workspaceTitleTv, opsStatusTv, opsStatusRightTv;
    private View opsStatusDot;
    private InspectorDrawer inspectorDrawer;
    private final LinearLayout[] wsNavItems = new LinearLayout[5];
    private final ImageView[] wsNavIcons = new ImageView[5];
    private final TextView[] wsNavLabels = new TextView[5];
    private final TextView[] wsNavBadges = new TextView[5];
    private final LinearLayout[] wsBottomTabs = new LinearLayout[5];
    private final ImageView[] wsBottomIcons = new ImageView[5];
    private final TextView[] wsBottomLabels = new TextView[5];
    private View engineDot, topEngineDot;
    private TextView brandSpecTv, engineStatusTv, engineSubTv, topEngineStatusTv;
    private Button engineToggleBtn, topEngineToggleBtn;

    // Pages
    private final View[] pages = new View[10];

    // v7.0-M3 Compute & Containers Hub (Containers + Compose + Images/Apps + InspectorDrawer)
    private ComputeHubUi computeHubUi;
    private InstalledAppStore installedAppStore;
    private PortForwardStore portStore;

    // Volumes page
    private Button volSubDirBtn, volSubNamedBtn;
    private View volDirPane, volNamedPane;
    private TextView dirPathTv;
    private Button dirUpBtn, fileSearchBtn, fileMkdirBtn, fileNewFileBtn, fileMountRunBtn;
    private LinearLayout dirList, namedVolumesList;
    private String currentDir = "/persist";
    private List<DockerClient.VolumeInfo> cachedVolumes = Collections.emptyList();
    private VolumeRepository.Snapshot cachedVolumeSnapshot = null;

    // Overview, Network, Terminal, Monitor & Instances/Cross-Env pages (1.6 / 1.7 / 2.0 / 2.6 / 2.9)
    private OverviewUi overviewUi;
    private NetworkCenterUi networkCenterUi;
    private TerminalTabsUi terminalTabsUi;
    private MonitorUi monitorUi;
    private InstanceHubUi instanceHubUi;

    // Settings page (v7.0-M2 macOS dual-pane SettingsHubUi)
    private SettingsHubUi settingsHubUi;
    private boolean tempScreenVisible;

    private boolean lastReadyState;
    private BackupUiController backupUiController;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        ContainerRuntime.setActiveEngine(ContainerRuntime.Engine.fromId(
                prefs.getString("container_runtime_engine", "docker")));
        p = new ThemePalette(prefs.getString("theme", "dark"), getResources().getConfiguration());
        files = GuestFiles.forActiveInstance(getFilesDir(), new File(getApplicationInfo().nativeLibraryDir),
                prefs.getInt("vm_cpus", 2), prefs.getInt("vm_mem_mb", 512));
        installedAppStore = new InstalledAppStore(files.instanceDir);
        portStore = new PortForwardStore(files.instanceDir);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(p.SIDEBAR_BG);
        getWindow().setNavigationBarColor(p.STATUS_BAR_BG);

        activityRoot = new FrameLayout(this);
        activityRoot.setBackgroundColor(p.BG);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.HORIZONTAL);
        rootLayout.setBackgroundColor(p.BG);

        sidebarView = buildSidebar();
        sidebarDivider = UiKit.divider(this, p, true);
        topCompactBar = buildTopCompactBar();
        rootLayout.addView(sidebarView, new LinearLayout.LayoutParams(UiKit.dp(this, 212), LinearLayout.LayoutParams.MATCH_PARENT));
        rootLayout.addView(sidebarDivider);
        rootLayout.addView(topCompactBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        rightColumn = new LinearLayout(this);
        rightColumn.setOrientation(LinearLayout.VERTICAL);
        rightColumn.setBackgroundColor(p.BG);

        workspaceToolbar = buildWorkspaceToolbar();
        workspaceToolbarDivider = UiKit.divider(this, p, false);
        rightColumn.addView(workspaceToolbar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        rightColumn.addView(workspaceToolbarDivider);

        contentHost = new FrameLayout(this);
        contentHost.setBackgroundColor(p.BG);
        overviewUi = new OverviewUi(this, p, bg, ui, new OverviewUi.Host() {
            @Override public InstanceContext activeContext() { return activeInstanceContext(); }
            @Override public GuestFiles activeFiles() { return files; }
            @Override public InstalledAppStore activeAppStore() { return installedAppStore; }
            @Override public PortForwardStore activePortStore() { return portStore; }
            @Override public SharedPreferences prefs() { return prefs; }
            @Override public List<DockerClient.ContainerInfo> cachedContainers() { return computeHubUi != null ? computeHubUi.cachedContainers() : Collections.emptyList(); }
            @Override public List<DockerClient.ImageInfo> cachedImages() { return computeHubUi != null ? computeHubUi.cachedImages() : Collections.emptyList(); }
            @Override public List<DockerClient.VolumeInfo> cachedVolumes() { return cachedVolumes; }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onNavigate(String targetTab) {
                WorkspaceNav.Route r = WorkspaceNav.resolveLegacy(targetTab);
                selectWorkspace(r.workspace, r.subTab, r.openMonitorDetail);
            }
            @Override public void onContainerLogs(String containerName) {
                if (computeHubUi != null) {
                    for (DockerClient.ContainerInfo c : computeHubUi.cachedContainers()) {
                        if (containerName.equals(c.name)) { computeHubUi.showContainerLogsDrawer(c); return; }
                    }
                }
                if (!GuestService.canSend()) return;
                String tok = GuestService.sessionToken;
                bg.execute(() -> {
                    PtyClient.ExecResult r = PtyClient.exec(tok, "docker logs --tail 120 " + DockerClient.shQuote(containerName) + " 2>&1", 10_000, null);
                    ui.post(() -> showTextDialog("容器日志：" + containerName, r.output.isEmpty() ? "(无日志输出)" : r.output));
                });
            }
            @Override public void onContainerRestart(String containerName) {
                if (!GuestService.canSend()) return;
                runDockerQuick("docker restart " + DockerClient.shQuote(containerName), "已重启容器 " + containerName);
            }
        });
        computeHubUi = new ComputeHubUi(this, p, bg, ui, new ComputeHubUi.Host() {
            @Override public InstanceContext activeContext() { return activeInstanceContext(); }
            @Override public GuestFiles activeFiles() { return files; }
            @Override public InstalledAppStore activeAppStore() { return installedAppStore; }
            @Override public PortForwardStore activePortStore() { return portStore; }
            @Override public SharedPreferences prefs() { return prefs; }
            @Override public InspectorDrawer drawer() { return inspectorDrawer; }
            @Override public List<DockerClient.VolumeInfo> cachedVolumes() { return cachedVolumes; }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onPromptStartEngine(String msg) { promptStartEngine(msg); }
            @Override public void onRunDockerQuick(String cmd, String okMsg) { runDockerQuick(cmd, okMsg); }
            @Override public void onOpenInTerminal(String cmd) { openInTerminal(cmd); }
            @Override public void onNavigateLegacy(int navIndex) { selectNav(navIndex); }
            @Override public void onPickFile(int reqCode) { pickFile(reqCode); }
            @Override public void onShowRemoteDirBrowser(String title, String dirPath) { showRemoteDirBrowser(title, dirPath); }
            @Override public void onShowTextViewer(String title, String body) { showTextDialog(title, body); }
            @Override public void onDataChanged() { updateNavBadges(); if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.refresh(); }
            @Override public void onSyncGlobalButtons() { syncGlobalActionButtons(); }
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }
            @Override public String detectLanIp() { return MainActivity.this.detectLanIp(); }
        }, REQ_YAML, REQ_TAR);
        pages[NAV_OVERVIEW] = overviewUi.buildPage();
        pages[NAV_CONTAINERS] = computeHubUi.buildContainersPage();
        pages[NAV_COMPOSE] = computeHubUi.buildComposePage();
        pages[NAV_IMAGES] = computeHubUi.buildImagesPage();
        pages[NAV_VOLUMES] = buildVolumesPage();
        networkCenterUi = new NetworkCenterUi(this, p, bg, ui, new NetworkCenterUi.Host() {
            @Override public PortForwardStore activePortStore() { return portStore; }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onOpenNetworkSettings() { selectNav(NAV_SETTINGS); }
        });
        pages[NAV_NETWORK] = networkCenterUi.buildPage();
        rootController = new RootManager.StateController();
        terminalTabsUi = new TerminalTabsUi(this, p, prefs, bg, ui, rootController);
        pages[NAV_TERMINAL] = terminalTabsUi.buildPage();
        monitorUi = new MonitorUi(this, p, files, portStore, bg, ui, new MonitorUi.ServiceCallbacks() {
            @Override public void startUml() { if (GuestService.idle()) toggleEngine(); }
            @Override public void stopUml() { if (GuestService.running && !GuestService.stopping) toggleEngine(); }
            @Override public void restartUml() {
                if (GuestService.running && !GuestService.stopping) {
                    toggleEngine();
                    toast("正在等待 Linux 虚拟机优雅停机后自动重启…");
                    final int[] attempts = {0};
                    Runnable poll = new Runnable() {
                        @Override public void run() {
                            if (GuestService.idle()) {
                                toggleEngine();
                                return;
                            }
                            if (++attempts[0] < 60) {
                                ui.postDelayed(this, 500);
                            } else {
                                toast("停机等待超时（30s），请确认状态后手动启动");
                            }
                        }
                    };
                    ui.postDelayed(poll, 800);
                }
            }
            @Override public int getAllocatedMemMb() { return activeInstanceContext().memMb; }
            @Override public int getAllocatedCpus() { return activeInstanceContext().cpus; }
            @Override public void openContainersTab() { selectNav(NAV_CONTAINERS); }
        });
        overviewUi.attachDetailMonitor(monitorUi, monitorUi.buildPage());
        pages[NAV_MONITOR] = new View(this);
        instanceHubUi = new InstanceHubUi(this, p, files, prefs, bg, ui, rootController, new InstanceHubUi.Callbacks() {
            @Override public void onInstanceChanged() { rebindActiveInstance(); }
            @Override public void onRequestImportDistro() { pickFile(REQ_IMPORT_DISTRO); }
            @Override public void onImportTemplateToCompose(String name, String yaml) {
                selectNav(NAV_COMPOSE);
                if (computeHubUi != null) computeHubUi.importTemplateToCompose(name, yaml, null);
            }
            @Override public void onImportTemplateToComposeWithEnv(String name, String yaml, String envContent) {
                selectNav(NAV_COMPOSE);
                if (computeHubUi != null) computeHubUi.importTemplateToCompose(name, yaml, envContent);
            }
            @Override public void onOpenUmlTerminal() { selectNav(NAV_TERMINAL); }
            @Override public void onOpenDebianTerminal() {
                selectNav(NAV_TERMINAL);
                if (terminalTabsUi != null) terminalTabsUi.openDebianChrootTab();
            }
            @Override public void onToggleUmlEngine() { toggleEngine(); }
        });
        pages[NAV_ENV] = instanceHubUi.buildPage();
        pages[NAV_SETTINGS] = buildSettingsPage();
        for (View v : pages) {
            v.setVisibility(View.GONE);
            contentHost.addView(v, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        rightColumn.addView(contentHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        opsStatusBar = buildOpsStatusBar();
        rightColumn.addView(opsStatusBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        rootLayout.addView(rightColumn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        bottomTabBar = buildBottomTabBar();
        rootLayout.addView(bottomTabBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        activityRoot.addView(rootLayout, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        inspectorDrawer = new InspectorDrawer(this, p);
        activityRoot.addView(inspectorDrawer, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(activityRoot);

        applyResponsiveLayout();
        selectNav(NAV_OVERVIEW);
        handleNavIntent(getIntent());
        if (computeHubUi != null) computeHubUi.loadComposeState();
        loadSettingsState();
        syncEngineUi();
    }

    @Override
    public void onBackPressed() {
        if (inspectorDrawer != null && inspectorDrawer.isOpen()) {
            inspectorDrawer.close();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyResponsiveLayout();
        if (inspectorDrawer != null) inspectorDrawer.applyLayoutForConfig();
        if (settingsHubUi != null) settingsHubUi.applyResponsiveLayout();
        if (overviewUi != null) overviewUi.onConfigurationChanged();
    }

    private void applyResponsiveLayout() {
        if (rootLayout == null || rightColumn == null) return;
        boolean compact = UiKit.isCompact(this);
        rootLayout.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (sidebarView != null) sidebarView.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (sidebarDivider != null) sidebarDivider.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (topCompactBar != null) topCompactBar.setVisibility(compact ? View.VISIBLE : View.GONE);
        if (bottomTabBar != null) bottomTabBar.setVisibility(compact ? View.VISIBLE : View.GONE);
        if (workspaceTitleTv != null) workspaceTitleTv.setVisibility(compact ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams rlp = compact
                ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rightColumn.setLayoutParams(rlp);
        if (computeHubUi != null) computeHubUi.applyResponsiveLayout();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleNavIntent(intent);
    }

    private void handleNavIntent(Intent intent) {
        if (intent == null) return;
        String tab = intent.getStringExtra("nav_tab");
        if (tab != null && !tab.trim().isEmpty()) {
            WorkspaceNav.Route r = WorkspaceNav.resolveLegacy(tab);
            selectWorkspace(r.workspace, r.subTab, r.openMonitorDetail);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        GuestService.refresh = () -> ui.post(this::syncEngineUi);
        syncEngineUi();
        if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.setActive(true);
        if (GuestService.canSend()) refreshAllDockerData();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (monitorUi != null) monitorUi.setActive(false);
        if (overviewUi != null) overviewUi.setActive(false);
        if (tempScreenVisible) {
            tempScreenVisible = false;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        GuestService.refresh = null;
        if (monitorUi != null) monitorUi.setActive(false);
        if (overviewUi != null) overviewUi.setActive(false);
        if (terminalTabsUi != null) terminalTabsUi.closeAllSessions();
        bg.shutdownNow();
    }

    // =========================================================================
    // v7.0-M1 macOS CLOUD-OPS 5-WORKSPACE SHELL (Sidebar + Bottom Tabs + Ops Bar)
    // =========================================================================

    private VectorIcon.Kind iconForWorkspace(WorkspaceNav.Workspace ws) {
        switch (ws) {
            case DASHBOARD: return VectorIcon.Kind.DASHBOARD;
            case COMPUTE: return VectorIcon.Kind.COMPUTE;
            case TERMINAL: return VectorIcon.Kind.TERMINAL;
            case INFRA: return VectorIcon.Kind.NETWORK;
            case SETTINGS: return VectorIcon.Kind.SETTINGS;
            default: return VectorIcon.Kind.DASHBOARD;
        }
    }

    private View buildSidebar() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(p.SIDEBAR_BG);

        // macOS Brand Header
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 14), UiKit.dp(this, 16), UiKit.dp(this, 12));
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.addView(UiKit.text(this, "U39 Linux", 16, p.FG, true), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        brandRow.addView(UiKit.badge(this, "v7.0", p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22)));
        brand.addView(brandRow);
        brandSpecTv = UiKit.mono(this, "ARM64 UML · 2 核 / 512 MiB", 11, p.MUTED);
        brand.addView(brandSpecTv, UiKit.gapTop(this, 3));
        rail.addView(brand);
        rail.addView(UiKit.divider(this, p, false));

        // Grouped 5-Workspace Navigation (CONSOLE / COMPUTE / SYSTEM)
        ScrollView navScroll = new ScrollView(this);
        navScroll.setVerticalScrollBarEnabled(false);
        LinearLayout navBox = new LinearLayout(this);
        navBox.setOrientation(LinearLayout.VERTICAL);
        navBox.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 8), UiKit.dp(this, 10), UiKit.dp(this, 10));

        WorkspaceNav.Group lastGroup = null;
        WorkspaceNav.Workspace[] allWs = WorkspaceNav.Workspace.values();
        for (int i = 0; i < allWs.length; i++) {
            final WorkspaceNav.Workspace ws = allWs[i];
            if (ws.group != lastGroup) {
                lastGroup = ws.group;
                TextView grpTv = UiKit.text(this, ws.group.header, 10, p.MUTED, true);
                grpTv.setLetterSpacing(0.08f);
                grpTv.setPadding(UiKit.dp(this, 8), UiKit.dp(this, i == 0 ? 4 : 14), UiKit.dp(this, 8), UiKit.dp(this, 5));
                navBox.addView(grpTv);
            }

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 8), UiKit.dp(this, 10), UiKit.dp(this, 8));

            ImageView icon = VectorIcon.view(this, iconForWorkspace(ws), p.MUTED, 18);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(UiKit.dp(this, 18), UiKit.dp(this, 18));
            icLp.setMarginEnd(UiKit.dp(this, 10));
            item.addView(icon, icLp);

            TextView lbl = UiKit.text(this, ws.label, 13, p.FG, false);
            lbl.setSingleLine(true);
            item.addView(lbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            String initBdg = (ws == WorkspaceNav.Workspace.TERMINAL) ? "TTY" : "";
            TextView bdg = UiKit.badge(this, initBdg, p.MUTED, UiKit.withAlpha(p.EDGE, 140));
            bdg.setVisibility(initBdg.isEmpty() ? View.GONE : View.VISIBLE);
            item.addView(bdg);

            item.setOnClickListener(v -> selectWorkspace(ws, wsSubTabMemory[ws.ordinal()], false));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ilp.bottomMargin = UiKit.dp(this, 3);
            navBox.addView(item, ilp);

            wsNavItems[i] = item;
            wsNavIcons[i] = icon;
            wsNavLabels[i] = lbl;
            wsNavBadges[i] = bdg;
        }
        navScroll.addView(navBox);
        rail.addView(navScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Linux VM Power Pill Dock
        rail.addView(UiKit.divider(this, p, false));
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 14));

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        engineDot = UiKit.dot(this, p.MUTED, 9, 8);
        statusRow.addView(engineDot);
        engineStatusTv = UiKit.text(this, "Linux 虚拟机已关机", 13, p.FG, true);
        statusRow.addView(engineStatusTv);
        dock.addView(statusRow);

        engineSubTv = UiKit.mono(this, "UML 离线 · :39488", 11, p.MUTED);
        dock.addView(engineSubTv, UiKit.gapTop(this, 4));

        engineToggleBtn = UiKit.button(this, p, "启动 Linux 虚拟机", UiKit.BtnStyle.PRIMARY, false);
        engineToggleBtn.setOnClickListener(v -> toggleEngine());
        dock.addView(engineToggleBtn, UiKit.gapTop(this, 10));

        rail.addView(dock);
        return rail;
    }

    /** v7.0-M1 Portrait Top Compact Bar: Brand + Engine Status + Power Pill. */
    private View buildTopCompactBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(p.SIDEBAR_BG);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 10));

        topRow.addView(UiKit.text(this, "U39 Linux", 15, p.FG, true), UiKit.gapEnd(this, 10));
        topEngineDot = UiKit.dot(this, p.MUTED, 8, 6);
        topRow.addView(topEngineDot);
        topEngineStatusTv = UiKit.mono(this, "已关机", 11, p.MUTED);
        topEngineStatusTv.setSingleLine(true);
        topEngineStatusTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topRow.addView(topEngineStatusTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        topEngineToggleBtn = UiKit.button(this, p, "启动 Linux", UiKit.BtnStyle.PRIMARY, true);
        topEngineToggleBtn.setOnClickListener(v -> toggleEngine());
        topRow.addView(topEngineToggleBtn);
        wrap.addView(topRow);
        wrap.addView(UiKit.divider(this, p, false));
        return wrap;
    }

    /** v7.0-M1 Unified Top Workspace Toolbar with macOS Segmented Control for sub-tabs. */
    private LinearLayout buildWorkspaceToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(p.CARD_ELEVATED);
        bar.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 8), UiKit.dp(this, 16), UiKit.dp(this, 8));

        workspaceTitleTv = UiKit.text(this, "", 14, p.FG, true);
        workspaceTitleTv.setSingleLine(true);
        bar.addView(workspaceTitleTv, UiKit.gapEnd(this, 14));

        workspaceSegmentHost = new FrameLayout(this);
        bar.addView(workspaceSegmentHost, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
    }

    /** v7.0-M1 Persistent 24dp Bottom Ops Status Bar. */
    private LinearLayout buildOpsStatusBar() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(p.STATUS_BAR_BG);
        outer.addView(UiKit.divider(this, p, false));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(UiKit.dp(this, 24));
        row.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 3), UiKit.dp(this, 14), UiKit.dp(this, 3));

        opsStatusDot = UiKit.dot(this, p.MUTED, 7, 6);
        row.addView(opsStatusDot);

        opsStatusTv = UiKit.mono(this, "UML 已关机 · 容器 0/0", 10, p.MUTED);
        opsStatusTv.setSingleLine(true);
        opsStatusTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(opsStatusTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        opsStatusRightTv = UiKit.mono(this, "127.0.0.1:39488 · v7.0-M3", 10, p.MUTED);
        opsStatusRightTv.setSingleLine(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(UiKit.dp(this, 8));
        row.addView(opsStatusRightTv, rlp);

        outer.addView(row);
        return outer;
    }

    /** v7.0-M1 Portrait Bottom 5-Tab Icon Bar. */
    private LinearLayout buildBottomTabBar() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(p.SIDEBAR_BG);
        outer.addView(UiKit.divider(this, p, false));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 6), UiKit.dp(this, 4), UiKit.dp(this, 6));

        WorkspaceNav.Workspace[] allWs = WorkspaceNav.Workspace.values();
        for (int i = 0; i < allWs.length; i++) {
            final WorkspaceNav.Workspace ws = allWs[i];
            LinearLayout tab = new LinearLayout(this);
            tab.setOrientation(LinearLayout.VERTICAL);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 4), UiKit.dp(this, 4), UiKit.dp(this, 4));

            ImageView iv = VectorIcon.view(this, iconForWorkspace(ws), p.MUTED, 19);
            tab.addView(iv, new LinearLayout.LayoutParams(UiKit.dp(this, 19), UiKit.dp(this, 19)));

            TextView lbl = UiKit.text(this, ws.shortLabel, 10, p.MUTED, false);
            lbl.setSingleLine(true);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            llp.topMargin = UiKit.dp(this, 3);
            tab.addView(lbl, llp);

            tab.setOnClickListener(v -> selectWorkspace(ws, wsSubTabMemory[ws.ordinal()], false));
            row.addView(tab, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            wsBottomTabs[i] = tab;
            wsBottomIcons[i] = iv;
            wsBottomLabels[i] = lbl;
        }
        outer.addView(row);
        return outer;
    }

    private void applyUiModeToNav() {
        refreshWorkspaceToolbar();
    }

    private void refreshWorkspaceToolbar() {
        if (workspaceToolbar == null || workspaceSegmentHost == null) return;
        WorkspaceNav.Workspace ws = activeWorkspace;
        ProductExperience.UiMode mode = ProductExperience.UiMode.fromId(prefs.getString("ui_mode", "pro"));
        List<String> visLabels = new ArrayList<>();
        final List<Integer> visSubIndices = new ArrayList<>();
        for (int i = 0; i < ws.subTabLabels.length; i++) {
            if (WorkspaceNav.isSubTabVisible(ws, i, mode)) {
                visLabels.add(ws.subTabLabels[i]);
                visSubIndices.add(i);
            }
        }
        boolean showBar = visLabels.size() > 1;
        workspaceToolbar.setVisibility(showBar ? View.VISIBLE : View.GONE);
        if (workspaceToolbarDivider != null) workspaceToolbarDivider.setVisibility(showBar ? View.VISIBLE : View.GONE);
        if (!showBar) return;

        if (workspaceTitleTv != null) workspaceTitleTv.setText(ws.label);
        int activeSub = wsSubTabMemory[ws.ordinal()];
        int segIdx = visSubIndices.indexOf(activeSub);
        if (segIdx < 0) segIdx = 0;

        workspaceSegmentHost.removeAllViews();
        UiKit.SegmentedBar seg = UiKit.segmentedControl(this, p,
                visLabels.toArray(new String[0]), segIdx,
                picked -> {
                    if (picked >= 0 && picked < visSubIndices.size()) {
                        selectWorkspace(ws, visSubIndices.get(picked), false);
                    }
                });
        workspaceSegmentHost.addView(UiKit.scrollableRow(this, seg),
                new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
    }

    private void showOnboardingGuideDialog() {
        RootManager.RootSnapshot rs = rootController != null ? rootController.getCurrent() : null;
        boolean rootOk = rs != null && rs.verifiedInCurrentSession;
        boolean debOk = rootOk;
        boolean umlUp = GuestService.running;
        boolean dockerUp = GuestService.canSend();
        boolean online = prefs.getBoolean("online", false);
        ProductExperience.UiMode mode = ProductExperience.UiMode.fromId(prefs.getString("ui_mode", "pro"));
        ProductExperience.DegradationReport rep = ProductExperience.evaluateDegradation(rootOk, debOk, umlUp, dockerUp, online);
        showTextDialog("使用向导与设备能力状态（v7.0）", ProductExperience.buildOnboardingGuide(rep, mode));
    }

    private void selectNav(int idx) {
        WorkspaceNav.Route r = WorkspaceNav.resolveLegacyIndex(idx);
        selectWorkspace(r.workspace, r.subTab, r.openMonitorDetail);
    }

    private void selectWorkspace(WorkspaceNav.Workspace ws, int subTab, boolean openMonitorDetail) {
        if (ws == null) ws = WorkspaceNav.Workspace.DASHBOARD;
        int clampedSub = ws.clampSubTab(subTab);
        if (ws == WorkspaceNav.Workspace.DASHBOARD && openMonitorDetail) clampedSub = 1;
        activeWorkspace = ws;
        wsSubTabMemory[ws.ordinal()] = clampedSub;
        int idx = (ws == WorkspaceNav.Workspace.DASHBOARD) ? NAV_OVERVIEW : ws.legacyIndexFor(clampedSub);
        activeNav = idx;

        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }

        WorkspaceNav.Workspace[] allWs = WorkspaceNav.Workspace.values();
        for (int i = 0; i < allWs.length; i++) {
            boolean sel = (allWs[i] == ws);
            if (wsNavItems[i] != null) {
                wsNavItems[i].setBackground(sel
                        ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 26), UiKit.dp(this, 8), 0, 0)
                        : null);
            }
            if (wsNavIcons[i] != null) {
                wsNavIcons[i].setImageDrawable(VectorIcon.drawable(this, iconForWorkspace(allWs[i]), sel ? p.ACCENT : p.MUTED, 18));
            }
            if (wsNavLabels[i] != null) {
                wsNavLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                wsNavLabels[i].setTextColor(sel ? p.ACCENT : p.FG);
            }
            if (wsBottomTabs[i] != null) {
                wsBottomTabs[i].setBackground(sel
                        ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 20), UiKit.dp(this, 8), 0, 0)
                        : null);
            }
            if (wsBottomIcons[i] != null) {
                wsBottomIcons[i].setImageDrawable(VectorIcon.drawable(this, iconForWorkspace(allWs[i]), sel ? p.ACCENT : p.MUTED, 19));
            }
            if (wsBottomLabels[i] != null) {
                wsBottomLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                wsBottomLabels[i].setTextColor(sel ? p.ACCENT : p.MUTED);
            }
        }
        refreshWorkspaceToolbar();

        if (overviewUi != null) {
            overviewUi.setActive(ws == WorkspaceNav.Workspace.DASHBOARD);
            if (ws == WorkspaceNav.Workspace.DASHBOARD) overviewUi.showSubTab(clampedSub);
        }
        if (idx == NAV_CONTAINERS && GuestService.canSend() && computeHubUi != null) computeHubUi.refreshContainers();
        else if (idx == NAV_COMPOSE && computeHubUi != null) computeHubUi.loadComposeState();
        else if (idx == NAV_IMAGES && GuestService.canSend() && computeHubUi != null) computeHubUi.refreshImages();
        else if (idx == NAV_VOLUMES && GuestService.canSend()) {
            if (volumesSubTab == 0) refreshDir(); else refreshVolumes();
        } else if (idx == NAV_NETWORK) {
            if (networkCenterUi != null) networkCenterUi.refreshCurrentSubTab();
        } else if (idx == NAV_TERMINAL) {
            if (terminalTabsUi != null) terminalTabsUi.onTerminalTabShown();
        } else if (idx == NAV_ENV) {
            if (instanceHubUi != null) instanceHubUi.refreshCurrentSubTab();
        } else if (idx == NAV_SETTINGS) {
            refreshDiagnostics();
        }
    }

    private void toggleEngine() {
        if (GuestService.running) {
            if (GuestService.stopping) return;
            if (monitorUi != null) monitorUi.setActive(false);
            if (terminalTabsUi != null) terminalTabsUi.closeUmlSessions();
            Intent i = new Intent(this, GuestService.class);
            i.setAction("local.u39.containers.STOP");
            startService(i);
            toast("正在安全关闭 Linux 虚拟机…");
        } else if (GuestService.idle()) {
            if (terminalTabsUi != null) terminalTabsUi.closeUmlSessions();
            startForegroundService(new Intent(this, GuestService.class));
            toast("正在启动 ARM64 Linux 虚拟机…");
        }
        syncEngineUi();
    }

    private void syncEngineUi() {
        boolean onlinePref = prefs.getBoolean("online", false);
        InstanceContext actCtx = activeInstanceContext();
        if (brandSpecTv != null) brandSpecTv.setText("ARM64 UML · " + actCtx.cpus + " 核 / " + actCtx.memMb + " MiB");
        if (GuestService.ready && GuestService.running && !GuestService.stopping) {
            engineDot.setBackground(UiKit.roundBg(p.SUCCESS, UiKit.dp(this, 9), 0, 0));
            engineStatusTv.setText("Linux 虚拟机运行中");
            engineSubTv.setText("UML " + (GuestService.sessionOnline ? "统一联网" : "离线") + " · 127.0.0.1:" + actCtx.webPort);
            UiKit.setBtnEnabled(engineToggleBtn, true, "关闭 Linux 虚拟机");
            engineToggleBtn.setBackground(UiKit.rippleBg(UiKit.withAlpha(p.ERROR, p.dark ? 42 : 24),
                    UiKit.dp(this, 8), UiKit.withAlpha(p.ERROR, 130), UiKit.dp(this, 1), p.ripple));
            engineToggleBtn.setTextColor(p.ERROR);
            if (topEngineDot != null) topEngineDot.setBackground(UiKit.roundBg(p.SUCCESS, UiKit.dp(this, 8), 0, 0));
            if (topEngineStatusTv != null) topEngineStatusTv.setText("运行中 · :" + actCtx.webPort);
            if (topEngineToggleBtn != null) {
                UiKit.setBtnEnabled(topEngineToggleBtn, true, "关闭 Linux");
                topEngineToggleBtn.setBackground(UiKit.rippleBg(UiKit.withAlpha(p.ERROR, p.dark ? 42 : 24),
                        UiKit.dp(this, 8), UiKit.withAlpha(p.ERROR, 130), UiKit.dp(this, 1), p.ripple));
                topEngineToggleBtn.setTextColor(p.ERROR);
            }
            if (!lastReadyState) {
                lastReadyState = true;
                refreshAllDockerData();
                ui.postDelayed(() -> { if (computeHubUi != null) computeHubUi.refreshContainers(); }, 1500);
                if (activeNav == NAV_TERMINAL && terminalTabsUi != null) terminalTabsUi.onTerminalTabShown();
                if (activeNav == NAV_MONITOR && monitorUi != null) monitorUi.refreshNow(false);
            }
        } else if (GuestService.starting || GuestService.busy || GuestService.stopping || GuestService.running) {
            engineDot.setBackground(UiKit.roundBg(p.WARN, UiKit.dp(this, 9), 0, 0));
            engineStatusTv.setText(GuestService.stopping ? "UML 关机中…" : "UML 启动中…");
            engineSubTv.setText(GuestService.status);
            UiKit.setBtnEnabled(engineToggleBtn, false, GuestService.stopping ? "关机中…" : "启动中…");
            if (topEngineDot != null) topEngineDot.setBackground(UiKit.roundBg(p.WARN, UiKit.dp(this, 8), 0, 0));
            if (topEngineStatusTv != null) topEngineStatusTv.setText(GuestService.stopping ? "关机中…" : "启动中…");
            if (topEngineToggleBtn != null) UiKit.setBtnEnabled(topEngineToggleBtn, false, GuestService.stopping ? "关机中…" : "启动中…");
        } else {
            lastReadyState = false;
            engineDot.setBackground(UiKit.roundBg(p.MUTED, UiKit.dp(this, 9), 0, 0));
            engineStatusTv.setText("Linux 虚拟机已关机");
            engineSubTv.setText("UML " + (onlinePref ? "下次联网" : "离线") + " · :" + actCtx.webPort);
            UiKit.setBtnEnabled(engineToggleBtn, true, "启动 Linux 虚拟机");
            engineToggleBtn.setBackground(UiKit.rippleBg(p.ACCENT, UiKit.dp(this, 6), 0, 0, p.ripple));
            engineToggleBtn.setTextColor(p.onAccent);
            if (topEngineDot != null) topEngineDot.setBackground(UiKit.roundBg(p.MUTED, UiKit.dp(this, 8), 0, 0));
            if (topEngineStatusTv != null) topEngineStatusTv.setText("已关机 · :" + actCtx.webPort);
            if (topEngineToggleBtn != null) {
                UiKit.setBtnEnabled(topEngineToggleBtn, true, "启动 Linux");
                topEngineToggleBtn.setBackground(UiKit.rippleBg(p.ACCENT, UiKit.dp(this, 6), 0, 0, p.ripple));
                topEngineToggleBtn.setTextColor(p.onAccent);
            }
            cachedVolumes = Collections.emptyList();
            cachedVolumeSnapshot = null;
            if (computeHubUi != null) computeHubUi.clearCachesOnStop();
            updateNavBadges();
            renderVolumes();
            renderDir(Collections.emptyList());
        }
        updateOpsStatusBar();
        syncGlobalActionButtons();
        if (settingsHubUi != null) settingsHubUi.refreshSummary();
        if (networkCenterUi != null) networkCenterUi.syncEngineState();
        if (instanceHubUi != null) instanceHubUi.onEngineStateChanged();
        if (computeHubUi != null) computeHubUi.refreshInstalledApps();
        if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.refresh();
    }

    private void syncGlobalActionButtons() {
        boolean vmReady = GuestService.canSend();
        if (computeHubUi != null) computeHubUi.syncActionButtons();
        UiKit.setBtnEnabled(fileSearchBtn, vmReady);
        UiKit.setBtnEnabled(fileMkdirBtn, vmReady);
        UiKit.setBtnEnabled(fileNewFileBtn, vmReady);
        UiKit.setBtnEnabled(fileMountRunBtn, vmReady);
        if (settingsHubUi != null) settingsHubUi.syncActionButtons();
    }

    private void updateNavBadges() {
        List<DockerClient.ContainerInfo> cc = computeHubUi != null ? computeHubUi.cachedContainers() : Collections.emptyList();
        int runningCnt = 0;
        for (DockerClient.ContainerInfo c : cc) if (c.isRunning()) runningCnt++;
        GuestService.updateActiveContainers(runningCnt);
        setWorkspaceBadge(WorkspaceNav.Workspace.COMPUTE,
                cc.isEmpty() ? "" : (runningCnt + "/" + cc.size()),
                runningCnt > 0);
        setWorkspaceBadge(WorkspaceNav.Workspace.INFRA,
                cachedVolumes.isEmpty() ? "" : String.valueOf(cachedVolumes.size()),
                false);
        updateOpsStatusBar();
    }

    private void setWorkspaceBadge(WorkspaceNav.Workspace ws, String text, boolean ok) {
        TextView tv = wsNavBadges[ws.ordinal()];
        if (tv == null) return;
        if (text == null || text.isEmpty()) {
            tv.setVisibility(View.GONE);
        } else {
            tv.setVisibility(View.VISIBLE);
            tv.setText(text);
            int col = ok ? p.SUCCESS : p.MUTED;
            tv.setTextColor(col);
            tv.setBackground(UiKit.roundBg(ok ? UiKit.withAlpha(p.SUCCESS, 36) : UiKit.withAlpha(p.EDGE, 140),
                    UiKit.dp(this, 999), 0, 0));
        }
    }

    private void updateOpsStatusBar() {
        if (opsStatusTv == null) return;
        List<DockerClient.ContainerInfo> cc = computeHubUi != null ? computeHubUi.cachedContainers() : Collections.emptyList();
        List<DockerClient.ImageInfo> ci = computeHubUi != null ? computeHubUi.cachedImages() : Collections.emptyList();
        int runningCnt = 0;
        for (DockerClient.ContainerInfo c : cc) if (c.isRunning()) runningCnt++;
        InstanceContext actCtx = activeInstanceContext();
        int dotColor;
        String stateTxt;
        if (GuestService.ready && GuestService.running && !GuestService.stopping) {
            dotColor = p.SUCCESS;
            stateTxt = "UML 运行中";
        } else if (GuestService.starting || GuestService.busy || GuestService.stopping || GuestService.running) {
            dotColor = p.WARN;
            stateTxt = GuestService.stopping ? "UML 关机中" : "UML 启动中";
        } else {
            dotColor = p.MUTED;
            stateTxt = "UML 已关机";
        }
        if (opsStatusDot != null) opsStatusDot.setBackground(UiKit.roundBg(dotColor, UiKit.dp(this, 7), 0, 0));
        opsStatusTv.setText(stateTxt + " · 容器 " + runningCnt + "/" + cc.size() + " · 镜像 " + ci.size());
        if (opsStatusRightTv != null) {
            opsStatusRightTv.setText("127.0.0.1:" + actCtx.webPort + " · v7.0-M3");
        }
    }

    private void refreshAllDockerData() {
        if (computeHubUi != null) {
            computeHubUi.refreshContainers();
            computeHubUi.refreshImages();
        }
        refreshVolumes();
        refreshDir();
    }

    // =========================================================================
    // PAGE 3: VOLUMES & /persist HOST FILE EXPLORER
    // =========================================================================

    private View buildVolumesPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        ResponsiveHeader rh = buildResponsivePageHeader("文件管理与数据卷", "分类存储浏览、压缩解压、属性权限、Docker 命名卷与多目录挂载");
        volSubDirBtn = UiKit.button(this, p, "文件管理器", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        volSubDirBtn.setOnClickListener(v -> switchVolumesSubTab(0));
        rh.actions.addView(volSubDirBtn, UiKit.gapEnd(this, 6));

        volSubNamedBtn = UiKit.button(this, p, "Docker 命名卷", UiKit.BtnStyle.SECONDARY, true);
        volSubNamedBtn.setOnClickListener(v -> switchVolumesSubTab(1));
        rh.actions.addView(volSubNamedBtn, UiKit.gapEnd(this, 8));

        Button refBtn = UiKit.button(this, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        refBtn.setOnClickListener(v -> { if (volumesSubTab == 0) refreshDir(); else refreshVolumes(); });
        rh.actions.addView(refBtn);
        page.addView(rh.root);
        page.addView(UiKit.divider(this, p, false));

        FrameLayout host = new FrameLayout(this);

        // Sub-tab 0: 2.6 Lightweight File Manager with 6 storage categories
        LinearLayout dirPane = new LinearLayout(this);
        dirPane.setOrientation(LinearLayout.VERTICAL);

        android.widget.HorizontalScrollView locScroll = new android.widget.HorizontalScrollView(this);
        locScroll.setHorizontalScrollBarEnabled(false);
        locScroll.setBackgroundColor(UiKit.headerBg(p));
        LinearLayout locBar = new LinearLayout(this);
        locBar.setOrientation(LinearLayout.HORIZONTAL);
        locBar.setGravity(Gravity.CENTER_VERTICAL);
        locBar.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 6), UiKit.dp(this, 14), UiKit.dp(this, 6));
        for (FileManagerOps.StorageLocation loc : FileManagerOps.storageLocations()) {
            Button lb = UiKit.button(this, p, loc.label, UiKit.BtnStyle.SECONDARY, true);
            lb.setOnClickListener(v -> {
                currentDir = loc.path;
                if (loc.autoCreate && GuestService.canSend()) {
                    String tok = GuestService.sessionToken;
                    bg.execute(() -> {
                        PtyClient.exec(tok, "mkdir -p " + DockerClient.shQuote(loc.path), 4000, null);
                        ui.post(this::refreshDir);
                    });
                } else {
                    refreshDir();
                }
            });
            locBar.addView(lb, UiKit.gapEnd(this, 6));
        }
        locScroll.addView(locBar);
        dirPane.addView(locScroll);
        dirPane.addView(UiKit.divider(this, p, false));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(UiKit.headerBg(p));
        bar.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 8), UiKit.dp(this, 14), UiKit.dp(this, 8));

        dirUpBtn = UiKit.button(this, p, "↑ 上级", UiKit.BtnStyle.SECONDARY, true);
        dirUpBtn.setOnClickListener(v -> {
            if (!"/persist".equals(currentDir) && !"/tmp".equals(currentDir)) {
                String parent = FileManagerOps.parentDir(currentDir);
                if (!parent.startsWith("/persist") && !parent.startsWith("/tmp")) parent = "/persist";
                currentDir = parent;
                refreshDir();
            }
        });
        bar.addView(dirUpBtn, UiKit.gapEnd(this, 8));

        dirPathTv = UiKit.mono(this, "/persist", 13, p.FG);
        bar.addView(dirPathTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        fileSearchBtn = UiKit.button(this, p, "搜索", UiKit.BtnStyle.SECONDARY, true);
        fileSearchBtn.setOnClickListener(v -> showFileSearchDialog());
        bar.addView(fileSearchBtn, UiKit.gapEnd(this, 6));

        fileMkdirBtn = UiKit.button(this, p, "+ 目录", UiKit.BtnStyle.SECONDARY, true);
        fileMkdirBtn.setOnClickListener(v -> promptNewDir(currentDir, this::refreshDir));
        bar.addView(fileMkdirBtn, UiKit.gapEnd(this, 6));

        fileNewFileBtn = UiKit.button(this, p, "+ 文件", UiKit.BtnStyle.SECONDARY, true);
        fileNewFileBtn.setOnClickListener(v -> promptNewFile(currentDir, this::refreshDir));
        bar.addView(fileNewFileBtn, UiKit.gapEnd(this, 6));

        fileMountRunBtn = UiKit.button(this, p, "▶ 挂载到容器…", UiKit.BtnStyle.PRIMARY, true);
        fileMountRunBtn.setOnClickListener(v -> {
            String mountSrc = "/persist".equals(FileManagerOps.normalizePath(currentDir))
                    ? "/persist/apps/my-app" : currentDir;
            if (!mountSrc.equals(currentDir)) {
                toast("已自动切换为独立业务目录 " + mountSrc + "（不默认暴露整个 /persist）");
            }
            if (computeHubUi != null) computeHubUi.showRunContainerDrawer("", mountSrc + ":/data:rw", null);
        });
        bar.addView(fileMountRunBtn);
        dirPane.addView(bar);
        dirPane.addView(UiKit.divider(this, p, false));

        ScrollView dirScroll = new ScrollView(this);
        dirList = new LinearLayout(this);
        dirList.setOrientation(LinearLayout.VERTICAL);
        dirList.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 14));
        dirScroll.addView(dirList);
        dirPane.addView(dirScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        volDirPane = dirPane;
        host.addView(dirPane);

        // Sub-tab 1: Named Docker Volumes
        LinearLayout namedPane = new LinearLayout(this);
        namedPane.setOrientation(LinearLayout.VERTICAL);

        LinearLayout vbar = new LinearLayout(this);
        vbar.setOrientation(LinearLayout.HORIZONTAL);
        vbar.setGravity(Gravity.CENTER_VERTICAL);
        vbar.setBackgroundColor(UiKit.headerBg(p));
        vbar.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 8), UiKit.dp(this, 14), UiKit.dp(this, 8));
        vbar.addView(UiKit.text(this, "Docker 命名卷与容器占用关系（docker volume ls）", 12, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button createVolBtn = UiKit.button(this, p, "+ 新建卷", UiKit.BtnStyle.PRIMARY, true);
        createVolBtn.setOnClickListener(v -> promptCreateVolume());
        vbar.addView(createVolBtn, UiKit.gapEnd(this, 6));

        Button pruneVolBtn = UiKit.button(this, p, "清理未使用", UiKit.BtnStyle.SECONDARY, true);
        pruneVolBtn.setOnClickListener(v -> promptPruneUnusedVolumes());
        vbar.addView(pruneVolBtn);
        namedPane.addView(vbar);
        namedPane.addView(UiKit.divider(this, p, false));

        ScrollView volScroll = new ScrollView(this);
        namedVolumesList = new LinearLayout(this);
        namedVolumesList.setOrientation(LinearLayout.VERTICAL);
        namedVolumesList.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 14));
        volScroll.addView(namedVolumesList);
        namedPane.addView(volScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        volNamedPane = namedPane;
        volNamedPane.setVisibility(View.GONE);
        host.addView(namedPane);

        page.addView(host, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void switchVolumesSubTab(int sub) {
        volumesSubTab = sub;
        volDirPane.setVisibility(sub == 0 ? View.VISIBLE : View.GONE);
        volNamedPane.setVisibility(sub == 1 ? View.VISIBLE : View.GONE);
        styleSegButton(volSubDirBtn, sub == 0);
        styleSegButton(volSubNamedBtn, sub == 1);
        if (GuestService.canSend()) {
            if (sub == 0) refreshDir(); else refreshVolumes();
        }
    }

    private void refreshDir() {
        dirPathTv.setText(currentDir);
        dirUpBtn.setEnabled(!"/persist".equals(currentDir) && !"/tmp".equals(currentDir));
        if (!GuestService.canSend()) { renderDir(Collections.emptyList()); return; }
        String tok = GuestService.sessionToken;
        String path = currentDir;
        bg.execute(() -> {
            List<DockerClient.FileEntry> list = DockerClient.listDir(tok, path);
            ui.post(() -> renderDir(list));
        });
    }

    private void renderDir(List<DockerClient.FileEntry> entries) {
        dirList.removeAllViews();
        if (!GuestService.canSend()) {
            dirList.addView(UiKit.emptyState(this, p, "Docker 引擎未启动",
                    "启动引擎后可直接浏览、搜索、压缩/解压与管理 /persist 下的应用与开发文件。", "启动引擎", v -> toggleEngine()));
            return;
        }
        if (entries.isEmpty()) {
            dirList.addView(UiKit.emptyState(this, p, "空目录：" + currentDir,
                    "点击「+ 文件」创建文件，或切换上方存储分类快捷目录。", "+ 新建 index.html",
                    v -> openFileEditor(currentDir + "/index.html", this::refreshDir)));
            return;
        }
        for (DockerClient.FileEntry e : entries) {
            String fullPath = ("/".equals(currentDir) ? "" : currentDir) + "/" + e.name;
            boolean protectedPath = FileManagerOps.isProtectedPath(fullPath);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 10));
            row.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(this, 10),
                    protectedPath ? UiKit.withAlpha(p.WARN, 110) : p.EDGE, UiKit.dp(this, 1)));

            TextView icon = UiKit.badge(this, protectedPath ? "SYS" : (e.isDir ? "DIR" : "FILE"),
                    protectedPath ? p.WARN : (e.isDir ? p.INFO : p.MUTED),
                    UiKit.withAlpha(protectedPath ? p.WARN : (e.isDir ? p.INFO : p.EDGE), 40));
            row.addView(icon, UiKit.gapEnd(this, 10));

            TextView nameTv = UiKit.mono(this, e.name, 13, p.FG);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (!e.isDir) {
                row.addView(UiKit.badge(this, formatFileBytes(e.size), p.MUTED, UiKit.withAlpha(p.MUTED, 28)),
                        UiKit.gapEnd(this, 10));
            }

            Button openBtn = UiKit.button(this, p, e.isDir ? "打开" : "编辑", UiKit.BtnStyle.SECONDARY, true);
            openBtn.setOnClickListener(v -> {
                if (e.isDir) { currentDir = fullPath; refreshDir(); }
                else openFileEditor(fullPath, this::refreshDir);
            });
            row.addView(openBtn, UiKit.gapEnd(this, 6));

            if (e.isDir && !protectedPath) {
                Button mountBtn = UiKit.button(this, p, "挂载到容器", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                mountBtn.setOnClickListener(v -> { if (computeHubUi != null) computeHubUi.showRunContainerDrawer("", fullPath + ":/data:rw", null); });
                row.addView(mountBtn, UiKit.gapEnd(this, 6));
            }

            Button moreBtn = UiKit.button(this, p, "更多", UiKit.BtnStyle.SECONDARY, true);
            moreBtn.setOnClickListener(v -> showFileMoreActions(fullPath, e));
            row.addView(moreBtn, UiKit.gapEnd(this, 6));

            Button delBtn = UiKit.button(this, p, "删除", UiKit.BtnStyle.DANGER, true);
            delBtn.setOnClickListener(v -> {
                if (FileManagerOps.isProtectedPath(fullPath)) {
                    toast("受保护的系统或 Docker 内部元数据路径，禁止直接删除：" + fullPath);
                    return;
                }
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle("删除 " + fullPath + "？")
                        .setPositiveButton("删除", (d, w) -> {
                            String tok = GuestService.sessionToken;
                            bg.execute(() -> {
                                PtyClient.ExecResult r = DockerClient.deletePath(tok, fullPath);
                                ui.post(() -> { toast(r.exitCode == 0 ? "已删除" : r.output); refreshDir(); });
                            });
                        }).setNegativeButton("取消", null).show();
            });
            row.addView(delBtn);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = UiKit.dp(this, 8);
            dirList.addView(row, rlp);
        }
    }

    private static String formatFileBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private void showFileSearchDialog() {
        if (!GuestService.canSend()) { toast("请先启动 Linux 虚拟机"); return; }
        EditText et = UiKit.input(this, p, "输入文件名关键词（在 " + currentDir + " 下搜索）", true);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 10), UiKit.dp(this, 18), UiKit.dp(this, 6));
        wrap.addView(et, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("搜索文件")
                .setView(wrap)
                .setPositiveButton("搜索", (d, w) -> {
                    String kw = et.getText().toString().trim();
                    if (kw.isEmpty()) { toast("请输入搜索关键词"); return; }
                    String tok = GuestService.sessionToken;
                    String cmd = FileManagerOps.buildSearchCommand(currentDir, kw);
                    bg.execute(() -> {
                        PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 10000, null);
                        List<String> matches = new ArrayList<>();
                        if (r.output != null) {
                            for (String line : r.output.split("\n")) {
                                String t = line.trim();
                                if (!t.isEmpty()) matches.add(t);
                            }
                        }
                        ui.post(() -> {
                            if (matches.isEmpty()) {
                                toast("未在 " + currentDir + " 下找到匹配「" + kw + "」的文件");
                                return;
                            }
                            new AlertDialog.Builder(this, p.dialogTheme)
                                    .setTitle("搜索结果（" + matches.size() + " 项）")
                                    .setItems(matches.toArray(new String[0]), (dd, idx) -> {
                                        String hit = matches.get(idx);
                                        currentDir = FileManagerOps.parentDir(hit);
                                        if (!currentDir.startsWith("/persist") && !currentDir.startsWith("/tmp")) currentDir = "/persist";
                                        refreshDir();
                                    })
                                    .setPositiveButton("关闭", null).show();
                        });
                    });
                })
                .setNegativeButton("取消", null).show();
    }

    private void showFileMoreActions(String fullPath, DockerClient.FileEntry e) {
        boolean isArch = !e.isDir && FileManagerOps.isArchiveFile(e.name);
        List<String> actions = new ArrayList<>();
        actions.add("属性、权限与属主");
        actions.add("重命名");
        actions.add("复制到…");
        actions.add("移动到…");
        actions.add("压缩为 .tar.gz");
        if (isArch) actions.add("解压到当前目录");

        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle(e.name)
                .setItems(actions.toArray(new String[0]), (d, idx) -> {
                    String act = actions.get(idx);
                    if (act.startsWith("属性")) {
                        showFileProperties(fullPath);
                    } else if ("重命名".equals(act)) {
                        if (FileManagerOps.isProtectedPath(fullPath)) { toast("受保护路径禁止重命名"); return; }
                        promptFileRename(fullPath, e.name);
                    } else if ("复制到…".equals(act)) {
                        promptFileCopyOrMove(fullPath, false);
                    } else if ("移动到…".equals(act)) {
                        if (FileManagerOps.isProtectedPath(fullPath)) { toast("受保护路径禁止移动"); return; }
                        promptFileCopyOrMove(fullPath, true);
                    } else if ("压缩为 .tar.gz".equals(act)) {
                        runFileOp(FileManagerOps.buildCompressTarGzCommand(fullPath), "已压缩为 " + e.name + ".tar.gz");
                    } else if ("解压到当前目录".equals(act)) {
                        runFileOp(FileManagerOps.buildExtractCommand(fullPath, currentDir), "已解压到 " + currentDir);
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    private void showFileProperties(String fullPath) {
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, FileManagerOps.buildPropertiesCommand(fullPath), 6000, null);
            ui.post(() -> {
                TextView tv = UiKit.mono(this, r.output == null ? "(无输出)" : r.output.trim(), 12, p.FG);
                tv.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 12), UiKit.dp(this, 18), UiKit.dp(this, 12));
                tv.setTextIsSelectable(true);
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle("文件属性：" + fullPath)
                        .setView(tv)
                        .setPositiveButton("关闭", null).show();
            });
        });
    }

    private void promptFileRename(String fullPath, String oldName) {
        EditText et = UiKit.input(this, p, "新名称", true);
        et.setText(oldName);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 10), UiKit.dp(this, 18), UiKit.dp(this, 6));
        wrap.addView(et, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("重命名 " + oldName)
                .setView(wrap)
                .setPositiveButton("确定", (d, w) -> {
                    String nn = et.getText().toString().trim();
                    String err = FileManagerOps.validateName(nn);
                    if (err != null) { toast(err); return; }
                    runFileOp(FileManagerOps.buildRenameCommand(fullPath, nn), "已重命名为 " + nn);
                })
                .setNegativeButton("取消", null).show();
    }

    private void promptFileCopyOrMove(String fullPath, boolean isMove) {
        EditText et = UiKit.input(this, p, "目标路径（如 /persist/shared/）", true);
        et.setText(fullPath + (isMove ? "" : ".bak"));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 10), UiKit.dp(this, 18), UiKit.dp(this, 6));
        wrap.addView(et, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle((isMove ? "移动 " : "复制 ") + FileManagerOps.baseName(fullPath))
                .setView(wrap)
                .setPositiveButton("确定", (d, w) -> {
                    String dst = et.getText().toString().trim();
                    if (dst.isEmpty() || !dst.startsWith("/")) { toast("请输入以 / 开头的绝对路径"); return; }
                    if (FileManagerOps.isProtectedPath(dst)) { toast("目标路径属于受保护的系统或 Docker 内部目录"); return; }
                    String cmd = isMove ? FileManagerOps.buildMoveCommand(fullPath, dst) : FileManagerOps.buildCopyCommand(fullPath, dst);
                    runFileOp(cmd, (isMove ? "已移动到 " : "已复制到 ") + dst);
                })
                .setNegativeButton("取消", null).show();
    }

    private void runFileOp(String cmd, String okMsg) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 15000, null);
            ui.post(() -> {
                toast(r.exitCode == 0 ? okMsg : ("操作失败：" + r.output));
                refreshDir();
            });
        });
    }

    private void refreshVolumes() {
        if (!GuestService.canSend()) { renderVolumes(); return; }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            VolumeRepository.Snapshot snap = VolumeRepository.inspectAll(tok);
            List<DockerClient.VolumeInfo> compatList = new ArrayList<>();
            for (VolumeRepository.VolumeRecord r : snap.volumes) {
                compatList.add(new DockerClient.VolumeInfo(r.name, r.driver, r.mountpoint));
            }
            ui.post(() -> {
                cachedVolumeSnapshot = snap;
                cachedVolumes = compatList;
                updateNavBadges();
                renderVolumes();
            });
        });
    }

    private void renderVolumes() {
        namedVolumesList.removeAllViews();
        if (!GuestService.canSend()) {
            namedVolumesList.addView(UiKit.emptyState(this, p, "Docker 引擎未启动",
                    "启动引擎后可管理 Docker 命名卷并查看精确容器引用状态。", "启动引擎", v -> toggleEngine()));
            return;
        }
        VolumeRepository.Snapshot snap = cachedVolumeSnapshot;
        if (snap == null) {
            namedVolumesList.addView(UiKit.pageStateBanner(this, p, UiKit.PageState.LOADING,
                    "正在通过 docker inspect 核验命名卷与容器引用关系…", null, null));
            return;
        }
        if (!snap.complete) {
            namedVolumesList.addView(UiKit.pageStateBanner(this, p, UiKit.PageState.PARTIAL,
                    "引用状态核验未完整完成（" + (snap.errorReason.isEmpty() ? "查询失败或超时" : snap.errorReason)
                            + "），以下卷均标记为「状态未知」，禁止按空闲卷处理。",
                    "重新检查", v -> refreshVolumes()), UiKit.gapBottom(this, 8));
        }
        if (snap.volumes.isEmpty()) {
            namedVolumesList.addView(UiKit.emptyState(this, p, "暂无 Docker 命名卷",
                    "可点击「+ 新建卷」创建持久化数据卷。", "+ 新建卷", v -> promptCreateVolume()));
            return;
        }
        for (VolumeRepository.VolumeRecord v : snap.volumes) {
            int stColor;
            switch (v.usageState) {
                case RUNNING_REFERENCE: stColor = p.ACCENT; break;
                case STOPPED_REFERENCE: stColor = p.WARN; break;
                case UNKNOWN: stColor = p.ERROR; break;
                default: stColor = p.MUTED; break;
            }

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
            row.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(this, 10),
                    v.usageState == VolumeRepository.UsageState.UNUSED ? p.EDGE : UiKit.withAlpha(stColor, 110),
                    UiKit.dp(this, 1)));

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = UiKit.mono(this, v.name, 13, p.FG);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            info.addView(nameTv);

            LinearLayout badgeRow = new LinearLayout(this);
            badgeRow.setOrientation(LinearLayout.HORIZONTAL);
            badgeRow.setGravity(Gravity.CENTER_VERTICAL);
            badgeRow.addView(UiKit.badge(this, v.usageState.label, stColor, UiKit.withAlpha(stColor, 32)), UiKit.gapEnd(this, 6));
            badgeRow.addView(UiKit.badge(this, v.driver, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(this, 6));
            if (!v.composeProject.isEmpty()) {
                badgeRow.addView(UiKit.badge(this, "Compose: " + v.composeProject, p.MUTED, UiKit.withAlpha(p.MUTED, 28)));
            }
            info.addView(badgeRow, UiKit.gapTop(this, 5));
            info.addView(UiKit.text(this, v.statusDetail, 11, stColor, false), UiKit.gapTop(this, 4));
            row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button detailBtn = UiKit.button(this, p, "详情", UiKit.BtnStyle.SECONDARY, true);
            detailBtn.setOnClickListener(view -> showVolumeDetailsDialog(v));
            row.addView(detailBtn, UiKit.gapEnd(this, 6));

            Button mountVolBtn = UiKit.button(this, p, "挂载", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            mountVolBtn.setOnClickListener(view -> { if (computeHubUi != null) computeHubUi.showRunContainerDrawer("", v.name + ":/data:rw", null); });
            row.addView(mountVolBtn, UiKit.gapEnd(this, 6));

            Button delBtn = UiKit.button(this, p, "删除", UiKit.BtnStyle.DANGER, true);
            delBtn.setOnClickListener(view -> confirmDeleteVolumeWithLiveRecheck(v.name));
            row.addView(delBtn);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = UiKit.dp(this, 8);
            namedVolumesList.addView(row, rlp);
        }
    }

    private void showVolumeDetailsDialog(VolumeRepository.VolumeRecord v) {
        if (!GuestService.canSend()) return;
        toast("正在读取卷实际占用空间…");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            String sizeStr = VolumeRepository.measureSize(tok, v.mountpoint);
            ui.post(() -> {
                StringBuilder sb = new StringBuilder();
                sb.append("完整名称：\n").append(v.name).append("\n\n");
                sb.append("使用状态：").append(v.usageState.label).append("\n");
                sb.append("状态说明：").append(v.statusDetail).append("\n");
                sb.append("驱动类型：").append(v.driver).append("\n");
                sb.append("创建时间：").append(v.createdAt.isEmpty() ? "不可用" : v.createdAt).append("\n");
                sb.append("所属 Compose：").append(v.composeProject.isEmpty() ? "无" : v.composeProject).append("\n");
                sb.append("实际占用：").append(sizeStr).append("\n");
                sb.append("挂载点：\n").append(v.mountpoint.isEmpty() ? "不可用" : v.mountpoint).append("\n");
                if (!v.runningContainers.isEmpty()) {
                    sb.append("\n运行中引用容器：").append(String.join(", ", v.runningContainers));
                }
                if (!v.stoppedContainers.isEmpty()) {
                    sb.append("\n已停止引用容器：").append(String.join(", ", v.stoppedContainers));
                }
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle("命名卷详情")
                        .setMessage(sb.toString())
                        .setPositiveButton("浏览文件", (d, w) -> {
                            if (v.mountpoint.isEmpty()) toast("无法获取卷挂载点");
                            else showRemoteDirBrowser("卷 " + v.name, v.mountpoint);
                        })
                        .setNeutralButton("备份归档", (d, w) -> {
                            if (v.mountpoint.isEmpty()) { toast("无法获取卷挂载点"); return; }
                            String outTar = "/persist/backups/vol-" + v.name.replaceAll("[^a-zA-Z0-9._-]", "_") + ".tar.gz";
                            runDockerQuick("mkdir -p /persist/backups && tar -czf " + DockerClient.shQuote(outTar)
                                    + " -C " + DockerClient.shQuote(v.mountpoint) + " .",
                                    "已归档命名卷至 " + outTar);
                        })
                        .setNegativeButton("关闭", null)
                        .show();
            });
        });
    }

    private void confirmDeleteVolumeWithLiveRecheck(String volumeName) {
        if (!GuestService.canSend()) return;
        toast("正在实时复核命名卷引用状态…");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            VolumeRepository.VolumeRecord live = VolumeRepository.inspectSingle(tok, volumeName);
            ui.post(() -> {
                if (live == null) {
                    toast("命名卷已不存在，已刷新列表");
                    refreshVolumes();
                    return;
                }
                String title;
                String msg;
                String posLabel;
                if (live.usageState == VolumeRepository.UsageState.RUNNING_REFERENCE) {
                    title = "阻止删除：卷正在被运行中容器使用";
                    msg = "命名卷：" + live.name + "\n\n运行中容器：" + String.join(", ", live.runningContainers)
                            + "\n\n请先停止并移除关联容器后再删除。强行执行 docker volume rm 将被引擎拒绝。";
                    new AlertDialog.Builder(this, p.dialogTheme)
                            .setTitle(title).setMessage(msg).setPositiveButton("知道了", null).show();
                    return;
                } else if (live.usageState == VolumeRepository.UsageState.STOPPED_REFERENCE) {
                    title = "高风险警告：卷仍被已停止容器引用";
                    msg = "命名卷：" + live.name + "\n\n已停止引用容器：" + String.join(", ", live.stoppedContainers)
                            + "\n\n该卷并非空闲卷！请先确认不再需要相关容器数据并移除容器，再删除此卷。";
                    posLabel = "仍尝试删除";
                } else if (live.usageState == VolumeRepository.UsageState.UNKNOWN) {
                    title = "高风险警告：实时引用状态未知";
                    msg = "命名卷：" + live.name + "\n\n复核失败原因：" + live.statusDetail
                            + "\n\n未能确认该卷是否正在被容器引用，严禁按空闲卷处理！建议先取消并重新检查。";
                    posLabel = "风险自担，尝试删除";
                } else {
                    title = "确认删除空闲命名卷";
                    msg = "命名卷：" + live.name + "\n挂载点：" + live.mountpoint
                            + "\n\n已通过实时 docker inspect 复核当前无任何容器引用。删除后卷内数据不可恢复。";
                    posLabel = "确认删除";
                }
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle(title)
                        .setMessage(msg)
                        .setPositiveButton(posLabel, (d, w) -> runDockerQuick(
                                "docker volume rm " + DockerClient.shQuote(live.name), "已删除卷 " + live.name))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void promptPruneUnusedVolumes() {
        if (!GuestService.canSend()) return;
        toast("正在预览可清理的未使用命名卷…");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            VolumeRepository.Snapshot snap = VolumeRepository.inspectAll(tok);
            ui.post(() -> {
                cachedVolumeSnapshot = snap;
                renderVolumes();
                if (!snap.complete) {
                    new AlertDialog.Builder(this, p.dialogTheme)
                            .setTitle("已阻止批量清理")
                            .setMessage("容器引用关系复核未完成（" + snap.errorReason + "），无法安全区分空闲卷与在用卷，已中止清理。")
                            .setPositiveButton("知道了", null).show();
                    return;
                }
                List<VolumeRepository.VolumeRecord> candidates = snap.pruneCandidates();
                if (candidates.isEmpty()) {
                    toast("当前没有可清理的完全空闲命名卷（已停止容器引用的卷已自动保留）");
                    return;
                }
                StringBuilder sb = new StringBuilder();
                sb.append("以下 ").append(candidates.size()).append(" 个命名卷经全量 inspect 核验为「空闲」，将被永久删除：\n\n");
                StringBuilder rmCmd = new StringBuilder("docker volume rm");
                for (VolumeRepository.VolumeRecord c : candidates) {
                    sb.append("• ").append(c.name).append("\n");
                    rmCmd.append(" ").append(DockerClient.shQuote(c.name));
                }
                sb.append("\n风险提示：删除后卷内数据不可恢复；正在运行或已停止容器引用的卷均不会被清理。");
                final String finalCmd = rmCmd.toString();
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle("清理未使用命名卷预览（" + candidates.size() + " 项）")
                        .setMessage(sb.toString())
                        .setPositiveButton("确认清理", (d, w) -> runDockerQuick(finalCmd, "已清理 " + candidates.size() + " 个空闲命名卷"))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void showRemoteDirBrowser(String title, String dirPath) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.FileEntry> list = DockerClient.listDir(tok, dirPath);
            ui.post(() -> {
                List<String> labels = new ArrayList<>();
                labels.add("＋ 新建 / 编辑 index.html");
                labels.add("＋ 新建其他文本文件");
                for (DockerClient.FileEntry f : list) {
                    labels.add((f.isDir ? "[目录] " : "[文件] ") + f.name + (f.isDir ? "" : " (" + f.size + " B)"));
                }
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle(title + "\n" + dirPath)
                        .setItems(labels.toArray(new String[0]), (d, idx) -> {
                            if (idx == 0) openFileEditor(dirPath + "/index.html", () -> showRemoteDirBrowser(title, dirPath));
                            else if (idx == 1) promptNewFile(dirPath, () -> showRemoteDirBrowser(title, dirPath));
                            else {
                                DockerClient.FileEntry fe = list.get(idx - 2);
                                String next = dirPath + "/" + fe.name;
                                if (fe.isDir) showRemoteDirBrowser(title, next);
                                else openFileEditor(next, () -> showRemoteDirBrowser(title, dirPath));
                            }
                        })
                        .setNegativeButton("关闭", null).show();
            });
        });
    }

    private void openFileEditor(String filePath, Runnable onSaved) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            FileGuard.FileReadResult r = DockerClient.readFileSafe(tok, filePath);
            ui.post(() -> {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 8), UiKit.dp(this, 12), UiKit.dp(this, 8));
                if (!r.errorMessage.isEmpty()) {
                    int col = r.isEditable() ? p.ACCENT : p.ERROR;
                    box.addView(UiKit.text(this, r.errorMessage, 12, col, true));
                } else {
                    box.addView(UiKit.text(this, "大小: " + r.actualSize + " 字节（UTF-8 校验通过，上限 64 KiB）", 11, p.MUTED, false));
                }
                EditText ed = new EditText(this);
                ed.setTypeface(Typeface.MONOSPACE);
                ed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                ed.setTextColor(p.terminalText);
                ed.setBackgroundColor(p.TERM);
                ed.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12));
                ed.setMinLines(12);
                ed.setGravity(Gravity.TOP | Gravity.START);
                ed.setText(r.content == null ? "" : r.content);
                if (!r.isEditable()) {
                    ed.setKeyListener(null);
                    ed.setTextIsSelectable(true);
                }
                box.addView(ed, UiKit.gapTop(this, 8));
                AlertDialog.Builder b = new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle((r.isEditable() ? "编辑文件 · " : "只读查看 · ") + filePath)
                        .setView(box)
                        .setNegativeButton("关闭", null);
                if (r.isEditable()) {
                    long expSz = r.status == FileGuard.ReadStatus.NOT_FOUND ? -1 : r.actualSize;
                    long expMt = r.status == FileGuard.ReadStatus.NOT_FOUND ? -1 : r.mtimeSec;
                    b.setPositiveButton("安全保存", (d, w) -> saveEditorContent(tok, filePath, ed.getText().toString(), expSz, expMt, false, onSaved));
                }
                b.show();
            });
        });
    }

    private void saveEditorContent(String tok, String filePath, String txt, long expSz, long expMt, boolean force, Runnable onSaved) {
        bg.execute(() -> {
            FileGuard.FileWriteResult wr = DockerClient.writeFileSafe(tok, filePath, txt, expSz, expMt, force);
            ui.post(() -> {
                if (wr.status == FileGuard.WriteStatus.OK) {
                    toast("已安全保存并校验摘要: " + filePath);
                    if (onSaved != null) onSaved.run();
                } else if (wr.status == FileGuard.WriteStatus.CONFLICT) {
                    new AlertDialog.Builder(this, p.dialogTheme)
                            .setTitle("检测到并发修改冲突")
                            .setMessage("目标文件在编辑期间已被其他进程修改（当前大小 " + wr.currentSize + " 字节）。确认要强制覆盖吗？")
                            .setPositiveButton("强制覆盖", (d, w) -> saveEditorContent(tok, filePath, txt, wr.currentSize, wr.currentMtimeSec, true, onSaved))
                            .setNegativeButton("取消保留原文件", null).show();
                } else {
                    showTextDialog("保存失败（原文件未修改）", wr.message);
                }
            });
        });
    }

    private void promptNewDir(String parent, Runnable onDone) {
        EditText et = UiKit.input(this, p, "例如 www 或 app-data", true);
        new AlertDialog.Builder(this, p.dialogTheme).setTitle("在 " + parent + " 下新建目录").setView(et)
                .setPositiveButton("创建", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (!n.matches("[A-Za-z0-9._-]{1,48}")) { toast("目录名仅允许字母数字和 ._-"); return; }
                    String tok = GuestService.sessionToken;
                    bg.execute(() -> {
                        PtyClient.ExecResult r = DockerClient.mkdir(tok, parent + "/" + n);
                        ui.post(() -> { toast(r.exitCode == 0 ? "已创建目录" : r.output); if (onDone != null) onDone.run(); });
                    });
                }).setNegativeButton("取消", null).show();
    }

    private void promptNewFile(String parent, Runnable onDone) {
        EditText et = UiKit.input(this, p, "例如 index.html 或 nginx.conf", true);
        new AlertDialog.Builder(this, p.dialogTheme).setTitle("在 " + parent + " 下新建文件").setView(et)
                .setPositiveButton("下一步编辑", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (!n.matches("[A-Za-z0-9._-]{1,64}")) { toast("文件名仅允许字母数字和 ._-"); return; }
                    openFileEditor(parent + "/" + n, onDone);
                }).setNegativeButton("取消", null).show();
    }

    private void promptCreateVolume() {
        EditText et = UiKit.input(this, p, "例如 site_html", true);
        new AlertDialog.Builder(this, p.dialogTheme).setTitle("新建 Docker 命名卷").setView(et)
                .setPositiveButton("创建", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (!n.matches("[A-Za-z0-9._-]{1,48}")) { toast("卷名不合法"); return; }
                    runDockerQuick("docker volume create " + DockerClient.shQuote(n), "已创建卷 " + n);
                }).setNegativeButton("取消", null).show();
    }

    private void openInTerminal(String cmd) {
        selectNav(NAV_TERMINAL);
        if (terminalTabsUi != null) terminalTabsUi.openCommand(cmd);
    }

    // =========================================================================
    // PAGE 5: SETTINGS (Network & Proxy, Snapshot, Theme & Diagnostics)
    // =========================================================================

    private View buildSettingsPage() {
        settingsHubUi = new SettingsHubUi(this, p, bg, ui, new SettingsHubUi.Host() {
            @Override public GuestFiles activeFiles() { return files; }
            @Override public PortForwardStore activePortStore() { return portStore; }
            @Override public InstanceContext activeContext() { return activeInstanceContext(); }
            @Override public SharedPreferences prefs() { return prefs; }
            @Override public RootManager.StateController rootController() { return rootController; }
            @Override public void onSaveVmResources(int cpus, int memMb, boolean autoCompose) {
                prefs.edit()
                        .putInt("vm_cpus", cpus)
                        .putInt("vm_mem_mb", memMb)
                        .putBoolean("auto_compose", autoCompose)
                        .apply();
                updateSettingsSummary();
                syncEngineUi();
                toast("Linux 资源配置已保存（重启 Linux 后生效）");
            }
            @Override public void onSaveNetwork(boolean online, String proxyMode, String proxyHost, int proxyPort, String mirror) {
                if (!mirror.isEmpty() && !mirror.matches("https?://[A-Za-z0-9.:-]+/?")) {
                    toast("镜像加速源格式无效，需以 http:// 或 https:// 开头");
                    return;
                }
                prefs.edit()
                        .putBoolean("online", online)
                        .putString("proxy_mode", proxyMode)
                        .putString("proxy_host", proxyHost)
                        .putInt("proxy_port", proxyPort)
                        .putString("registry_mirror", mirror)
                        .apply();
                updateSettingsSummary();
                syncEngineUi();
                toast("网络配置已保存（重启 Linux 后生效）");
            }
            @Override public void onTestProxy(String host, String portStr) { SettingsActionsHelper.testProxyConnectivity(bg, ui, host, portStr, MainActivity.this::toast); }
            @Override public void onTestMirror(String mirror) { SettingsActionsHelper.testMirrorConnectivity(bg, ui, mirror, MainActivity.this::toast); }
            @Override public void onRunSnapshot(boolean restore) { SettingsActionsHelper.runSnapshot(files, bg, ui, restore, MainActivity.this::toast, MainActivity.this::updateSettingsSummary); }
            @Override public void onStartFullBackupExport() { startFullBackupExport(); }
            @Override public void onStartFullBackupImport() { startFullBackupImport(); }
            @Override public void onRollbackGlobalUndo() { confirmRollbackGlobalUndo(); }
            @Override public void onClearGlobalUndo() { confirmClearGlobalUndo(); }
            @Override public View buildWebhookAlertPanel() { return SettingsActionsHelper.buildWebhookAlertPanel(MainActivity.this, p, prefs, bg, ui, appVersionName(), MainActivity.this::toast); }
            @Override public void onShowOnboardingGuide() { showOnboardingGuideDialog(); }
            @Override public void onShowRedactedDiagnostics(boolean copy) { showRedactedDiagnostics(copy); }
            @Override public void onShowVmEventLogs() {
                StringBuilder sb = new StringBuilder();
                for (String ev : GuestService.events) sb.append(ev).append('\n');
                showTextDialog("Linux 虚拟机事件日志", sb.length() == 0 ? "(暂无事件)" : sb.toString());
            }
            @Override public void onOpenEnvSubTab() { selectNav(NAV_ENV); }
            @Override public boolean isTempScreenVisible() { return tempScreenVisible; }
            @Override public boolean onToggleTempScreenVisible() {
                if (tempScreenVisible) {
                    tempScreenVisible = false;
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    toast("已恢复防截图保护");
                } else {
                    tempScreenVisible = true;
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    toast("已临时允许截图（离开应用自动恢复）");
                }
                return tempScreenVisible;
            }
            @Override public void onApplyUiMode(ProductExperience.UiMode mode) {
                prefs.edit().putString("ui_mode", mode.id).apply();
                applyUiModeToNav();
                toast("已切换为" + mode.label + "（" + mode.summary + "）");
                recreate();
            }
            @Override public void onApplyTheme(String themeId) {
                prefs.edit().putString("theme", themeId).apply();
                recreate();
            }
            @Override public void onRefreshDiagnostics() { refreshDiagnostics(); }
        });
        return settingsHubUi.buildPage();
    }

    private void loadSettingsState() {
        if (settingsHubUi != null) settingsHubUi.loadState();
    }

    private void updateSettingsSummary() {
        InstanceContext actCtx = activeInstanceContext();
        if (brandSpecTv != null) brandSpecTv.setText("ARM64 UML · " + actCtx.cpus + " 核 / " + actCtx.memMb + " MiB");
        if (settingsHubUi != null) settingsHubUi.refreshSummary();
        syncGlobalActionButtons();
    }

    private void refreshDiagnostics() {
        SettingsActionsHelper.refreshDiagnostics(this, files, bg, ui, settingsHubUi);
    }

    // =========================================================================
    // SHARED HELPERS
    // =========================================================================

    private static final class ResponsiveHeader {
        final LinearLayout root;
        final TextView subtitleTv;
        final LinearLayout actions;
        ResponsiveHeader(LinearLayout root, TextView subtitleTv, LinearLayout actions) {
            this.root = root;
            this.subtitleTv = subtitleTv;
            this.actions = actions;
        }
    }

    /** v6.8.0 Two-row responsive header: full-width title/subtitle on row 1, horizontally scrollable action buttons on row 2. */
    private ResponsiveHeader buildResponsivePageHeader(String title, String subtitle) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(p.CARD);
        wrap.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 10), UiKit.dp(this, 16), UiKit.dp(this, 8));

        wrap.addView(UiKit.text(this, title, 17, p.FG, true));
        TextView sub = UiKit.text(this, subtitle, 11, p.MUTED, false);
        wrap.addView(sub, UiKit.gapTop(this, 2));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        wrap.addView(UiKit.scrollableRow(this, actions), UiKit.gapTop(this, 8));
        return new ResponsiveHeader(wrap, sub, actions);
    }

    private void styleSegButton(Button b, boolean active) {
        b.setTextColor(active ? p.ACCENT : p.FG);
        b.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setBackground(active
                ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, 26), UiKit.dp(this, 6), p.ACCENT, UiKit.dp(this, 1))
                : UiKit.roundBg(p.CARD, UiKit.dp(this, 6), p.EDGE, UiKit.dp(this, 1)));
    }

    private void runDockerQuick(String cmd, String okMsg) {
        if (!GuestService.canSend()) { promptStartEngine("此操作需要 Docker 引擎运行。"); return; }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 30000, null);
            ui.post(() -> {
                if (r.exitCode == 0) {
                    toast(okMsg);
                    refreshAllDockerData();
                } else {
                    showTextDialog("命令执行失败", cmd + "\n\n" + r.output);
                }
            });
        });
    }

    private void promptStartEngine(String msg) {
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("引擎未运行")
                .setMessage(msg)
                .setPositiveButton("启动引擎", (d, w) -> toggleEngine())
                .setNegativeButton("取消", null).show();
    }

    private void showTextDialog(String title, String body) {
        final String text = body == null ? "" : body;
        if (inspectorDrawer != null) {
            TextView tv = UiKit.mono(this, text, 11, p.terminalText);
            tv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(this, 8), p.EDGE, UiKit.dp(this, 1)));
            tv.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 10));
            tv.setTextIsSelectable(true);
            LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.END);
            Button copyBtn = UiKit.button(this, p, "一键复制", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            copyBtn.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39_text", text));
                toast("已复制到剪贴板");
            });
            footer.addView(copyBtn, UiKit.gapEnd(this, 8));
            Button closeBtn = UiKit.button(this, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
            closeBtn.setOnClickListener(v -> inspectorDrawer.close());
            footer.addView(closeBtn);
            inspectorDrawer.open("text:" + title, title, "", tv, footer, true, null);
            return;
        }
        ScrollView sv = new ScrollView(this);
        TextView tv = UiKit.mono(this, text, 11, p.FG);
        tv.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 12), UiKit.dp(this, 16), UiKit.dp(this, 12));
        tv.setTextIsSelectable(true);
        sv.addView(tv);
        new AlertDialog.Builder(this, p.dialogTheme).setTitle(title).setView(sv).setPositiveButton("确定", null).show();
    }

    private String detectLanIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private void pickFile(int reqCode) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, reqCode);
    }

    private InstanceContext activeInstanceContext() {
        return InstanceContext.resolveActive(getFilesDir(),
                GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2)),
                GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512)));
    }

    private void rebindActiveInstance() {
        InstanceContext ctx = activeInstanceContext();
        files.bindInstanceDir(ctx.instanceDir);
        installedAppStore = new InstalledAppStore(ctx.instanceDir);
        portStore = new PortForwardStore(ctx.instanceDir);
        GuestService.health.onInstanceSwitched(ctx.instanceId, ctx.displayName, System.currentTimeMillis());
        loadSettingsState();
        if (computeHubUi != null) {
            computeHubUi.loadComposeState();
            computeHubUi.refreshInstalledApps();
        }
        if (settingsHubUi != null) settingsHubUi.rebindInstance();
        if (networkCenterUi != null) networkCenterUi.refreshCurrentSubTab();
        syncEngineUi();
    }

    private BackupUiController backupUi() {
        if (backupUiController == null) {
            backupUiController = new BackupUiController(this, p, prefs, bg, ui, new BackupUiController.Host() {
                @Override public InstanceContext activeInstanceContext() { return MainActivity.this.activeInstanceContext(); }
                @Override public Map<String, String> collectBackupSettings() { return MainActivity.this.collectBackupSettings(); }
                @Override public void applyRestoredSettings(Map<String, String> settings) { MainActivity.this.applyRestoredSettings(settings); }
                @Override public void rebindActiveInstance() { MainActivity.this.rebindActiveInstance(); }
                @Override public void refreshInstancesUi() { if (instanceHubUi != null) instanceHubUi.refreshInstances(); }
                @Override public void syncGlobalActionButtons() { MainActivity.this.syncGlobalActionButtons(); }
                @Override public String appVersionName() { return MainActivity.this.appVersionName(); }
                @Override public long appVersionCode() { return MainActivity.this.appVersionCode(); }
                @Override public void toast(String msg) { MainActivity.this.toast(msg); }
                @Override public void showTextDialog(String title, String body) { MainActivity.this.showTextDialog(title, body); }
                @Override public void pickFile(int requestCode) { MainActivity.this.pickFile(requestCode); }
            }, REQ_EXPORT_BACKUP, REQ_IMPORT_BACKUP);
        }
        return backupUiController;
    }

    private void startFullBackupExport() { backupUi().startExport(); }
    private void startFullBackupImport() { backupUi().startImport(); }
    private void refreshGlobalUndoUi(boolean vmStopped) { if (settingsHubUi != null) settingsHubUi.refreshGlobalUndoUi(vmStopped); }
    private void confirmRollbackGlobalUndo() { backupUi().confirmRollbackGlobalUndo(); }
    private void confirmClearGlobalUndo() { backupUi().confirmClearGlobalUndo(); }

    private Map<String, String> collectBackupSettings() {
        return SettingsActionsHelper.collectBackupSettings(prefs);
    }

    private void applyRestoredSettings(Map<String, String> m) {
        SettingsActionsHelper.applyRestoredSettings(prefs, m);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String fname = queryFileName(uri);
        if (req == REQ_EXPORT_BACKUP) {
            backupUi().handleExportResult(uri);
            return;
        }
        if (req == REQ_IMPORT_BACKUP) {
            backupUi().handleImportResult(uri);
            return;
        }
        if (req == REQ_IMPORT_DISTRO) {
            String distroName = uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "custom.sq";
            toast("正在校验并导入 SquashFS 发行版镜像…");
            bg.execute(() -> {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    DistroStore.DistroInfo info = instanceHubUi.getDistroStore().importSquashFs(in, distroName, "custom");
                    ui.post(() -> {
                        showTextDialog("发行版导入成功", "名称：" + info.name + "\nID：" + info.id + "\nSHA-256：" + info.sha256);
                        instanceHubUi.refreshDistrosAndTemplates();
                    });
                } catch (Exception e) {
                    ui.post(() -> showTextDialog("发行版导入已拒绝", String.valueOf(e.getMessage())));
                }
            });
            return;
        }
        bg.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("无法打开文件");
                if (req == REQ_YAML) {
                    String display = fname == null ? "导入项目" : fname.replaceAll("\\.(ya?ml)$", "");
                    GuestFiles.ProjectEntry e = files.importYaml(in, display);
                    ui.post(() -> { if (computeHubUi != null) computeHubUi.onYamlImported(e); });
                } else if (req == REQ_TAR) {
                    files.importImages(in);
                    ui.post(() -> toast("已导入离线镜像包（重启引擎自动加载）"));
                }
            } catch (IOException e) {
                ui.post(() -> toast("导入失败: " + e.getMessage()));
            }
        });
    }

    private String queryFileName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (RuntimeException ignored) {}
        return null;
    }

    private String appVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) { return "2.2"; }
    }

    private long appVersionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) { return 22L; }
    }

    private void showRedactedDiagnostics(boolean copyToClipboard) {
        SettingsActionsHelper.showRedactedDiagnostics(this, prefs, portStore, bg, ui,
                appVersionName(), appVersionCode(), copyToClipboard, this::toast, this::showTextDialog);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
