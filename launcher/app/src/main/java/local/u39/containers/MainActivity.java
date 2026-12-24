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
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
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
    private int containerFilter = 0; // 0=all, 1=running, 2=stopped
    private int imagesSubTab = 0;    // 0=local, 1=catalog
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

    // Containers page
    private LinearLayout containersList;
    private TextView containersMeta;
    private final Button[] filterBtns = new Button[3];
    private EditText containersSearchEt;
    private Button containersRunBtn, containersPruneBtn, containersRefreshBtn;
    private List<DockerClient.ContainerInfo> cachedContainers = Collections.emptyList();

    // Compose page
    private LinearLayout composeSplit, composeStackList, composeRightPane;
    private ScrollView composeLeftScroll;
    private View composeSplitDiv;
    private TextView composeEditorTitle, composeStatusBadge;
    private Button composeValBtn, composeUpBtn, composeStopBtn, composeDownBtn, composeLogBtn;
    private EditText composeEditor;
    private String editingProjectId; // null = built-in
    private String editingProjectName = "持久 Nginx 示例";

    // Images page (2.5: GitHub Open-Source Projects + Installed Apps + Local + Official/Hub)
    private Button imgSubGitHubBtn, imgSubAppsBtn, imgSubLocalBtn, imgSubCatalogBtn;
    private Button imgTarBtn, imgPruneBtn, imgRefreshBtn, imgPullBtn;
    private View imgGitHubPane, imgAppsPane, imgLocalPane, imgCatalogPane;
    private GitHubUi gitHubUi;
    private AppDeployWizard appDeployWizard;
    private InstalledAppStore installedAppStore;
    private PortForwardStore portStore;
    private PortForwardUi portForwardUi;
    private LinearLayout localImagesList, catalogList, hubResultsList;
    private EditText pullInput;
    private List<DockerClient.ImageInfo> cachedImages = Collections.emptyList();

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

    // Settings page
    private final Button[] vmProfileBtns = new Button[4];
    private final Button[] vmCpuBtns = new Button[3];
    private final Button[] vmMemBtns = new Button[3];
    private int selectedCpus = 2, selectedMemMb = 512;
    private CheckBox autoComposeCheck, onlineCheck;
    private final Button[] proxyModeBtns = new Button[3];
    private String selectedProxyMode = "auto";
    private LinearLayout manualProxyRow;
    private EditText proxyHostInput, proxyPortInput, mirrorInput;
    private TextView vmResSummaryTv, netSummaryTv, snapshotInfoTv, globalUndoInfoTv, diagTv;
    private Button snapCreateBtn, snapRestoreBtn, backupExportBtn, backupImportBtn, globalUndoRollbackBtn, globalUndoClearBtn;
    private DiskExpandUi diskExpandUi;
    private RecoveryUi recoveryUi;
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
            @Override public List<DockerClient.ContainerInfo> cachedContainers() { return cachedContainers; }
            @Override public List<DockerClient.ImageInfo> cachedImages() { return cachedImages; }
            @Override public List<DockerClient.VolumeInfo> cachedVolumes() { return cachedVolumes; }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onNavigate(String targetTab) {
                WorkspaceNav.Route r = WorkspaceNav.resolveLegacy(targetTab);
                selectWorkspace(r.workspace, r.subTab, r.openMonitorDetail);
            }
            @Override public void onContainerLogs(String containerName) {
                for (DockerClient.ContainerInfo c : cachedContainers) {
                    if (containerName.equals(c.name)) { showContainerLogs(c); return; }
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
        pages[NAV_OVERVIEW] = overviewUi.buildPage();
        pages[NAV_CONTAINERS] = buildContainersPage();
        pages[NAV_COMPOSE] = buildComposePage();
        pages[NAV_IMAGES] = buildImagesPage();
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
                if (composeEditor != null) composeEditor.setText(yaml);
                if (composeEditorTitle != null) composeEditorTitle.setText("模板草稿：" + name + "（未保存）");
                toast("已将版本化模板「" + name + "」载入编排编辑器");
            }
            @Override public void onImportTemplateToComposeWithEnv(String name, String yaml, String envContent) {
                selectNav(NAV_COMPOSE);
                try {
                    GuestFiles.ProjectEntry entry = files.importYaml(
                            new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), name);
                    if (envContent != null && !envContent.trim().isEmpty()) {
                        new ComposeEnvStore(activeInstanceContext().instanceDir).save(entry.id, envContent);
                    }
                    editingProjectId = entry.id;
                    editingProjectName = entry.name;
                    if (composeEditor != null) composeEditor.setText(yaml);
                    if (composeEditorTitle != null) composeEditorTitle.setText("项目：" + entry.name + "（已绑定 .env）");
                    loadComposeState();
                    toast("已创建项目「" + entry.name + "」并同步绑定 .env");
                } catch (IOException ex) {
                    if (composeEditor != null) composeEditor.setText(yaml);
                    if (composeEditorTitle != null) composeEditorTitle.setText("模板草稿：" + name + "（保存失败）");
                    toast("创建项目或保存 .env 失败：" + ex.getMessage());
                }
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
        loadComposeState();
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

        if (composeSplit != null && composeLeftScroll != null && composeRightPane != null) {
            composeSplit.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            if (compact) {
                composeLeftScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 136)));
                if (composeSplitDiv != null) {
                    composeSplitDiv.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 1)));
                }
                composeRightPane.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            } else {
                composeLeftScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 0.30f));
                if (composeSplitDiv != null) {
                    composeSplitDiv.setLayoutParams(new LinearLayout.LayoutParams(
                            UiKit.dp(this, 1), LinearLayout.LayoutParams.MATCH_PARENT));
                }
                composeRightPane.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 0.70f));
            }
        }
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

        opsStatusRightTv = UiKit.mono(this, "127.0.0.1:39488 · v7.0-M1", 10, p.MUTED);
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
        activeWorkspace = ws;
        wsSubTabMemory[ws.ordinal()] = clampedSub;
        int idx = ws.legacyIndexFor(clampedSub);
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

        if (monitorUi != null) monitorUi.setActive(idx == NAV_MONITOR);
        if (overviewUi != null) {
            overviewUi.setActive(idx == NAV_OVERVIEW);
            if (idx == NAV_OVERVIEW && openMonitorDetail) overviewUi.showSubTab(1);
        }
        if (idx == NAV_CONTAINERS && GuestService.canSend()) refreshContainers();
        else if (idx == NAV_COMPOSE) loadComposeState();
        else if (idx == NAV_IMAGES && GuestService.canSend()) refreshImages();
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
                ui.postDelayed(this::refreshContainers, 1500);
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
            cachedContainers = Collections.emptyList();
            cachedImages = Collections.emptyList();
            cachedVolumes = Collections.emptyList();
            cachedVolumeSnapshot = null;
            updateNavBadges();
            renderContainers();
            renderImages();
            renderVolumes();
            renderDir(Collections.emptyList());
        }
        updateOpsStatusBar();
        syncGlobalActionButtons();
        if (portForwardUi != null) portForwardUi.render();
        if (networkCenterUi != null) networkCenterUi.syncEngineState();
        if (diskExpandUi != null) diskExpandUi.refresh();
        if (recoveryUi != null) recoveryUi.refresh();
        if (instanceHubUi != null) instanceHubUi.onEngineStateChanged();
        if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
        if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.refresh();
    }

    private void syncGlobalActionButtons() {
        boolean vmReady = GuestService.canSend();
        boolean vmStopped = GuestService.idle();
        int stoppedCnt = 0;
        for (DockerClient.ContainerInfo c : cachedContainers) if (!c.isRunning()) stoppedCnt++;
        UiKit.setBtnEnabled(containersRunBtn, vmReady);
        UiKit.setBtnEnabled(containersRefreshBtn, vmReady);
        UiKit.setBtnEnabled(containersPruneBtn, vmReady && stoppedCnt > 0);
        UiKit.setBtnEnabled(imgTarBtn, vmReady);
        UiKit.setBtnEnabled(imgPruneBtn, vmReady);
        UiKit.setBtnEnabled(imgRefreshBtn, vmReady);
        UiKit.setBtnEnabled(imgPullBtn, vmReady);
        UiKit.setBtnEnabled(fileSearchBtn, vmReady);
        UiKit.setBtnEnabled(fileMkdirBtn, vmReady);
        UiKit.setBtnEnabled(fileNewFileBtn, vmReady);
        UiKit.setBtnEnabled(fileMountRunBtn, vmReady);
        boolean hasDisk = files != null && files.validDisk();
        boolean hasSnap = files != null && files.hasSnapshot();
        UiKit.setBtnEnabled(snapCreateBtn, vmStopped && hasDisk, vmStopped ? "创建快照" : "停机后可快照");
        UiKit.setBtnEnabled(snapRestoreBtn, vmStopped && hasSnap);
        UiKit.setBtnEnabled(backupExportBtn, vmStopped && hasDisk);
        UiKit.setBtnEnabled(backupImportBtn, vmStopped);
        refreshGlobalUndoUi(vmStopped);
        syncComposeButtons();
    }

    private void syncComposeButtons() {
        boolean vmReady = GuestService.canSend();
        String cname = "u39demo";
        try { if (editingProjectId != null) cname = files.composeProjectName(editingProjectId); } catch (IOException ignored) {}
        DockerClient.ComposeStackStatus st = DockerClient.resolveComposeStackStatus(cname, cachedContainers);
        if (composeStatusBadge != null) {
            if (!vmReady) {
                composeStatusBadge.setText("虚拟机未启动");
                composeStatusBadge.setTextColor(p.MUTED);
                composeStatusBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(p.MUTED, 28), UiKit.dp(this, 10), 0, 0));
            } else {
                int fg = st.running > 0 ? p.ACCENT : (st.total > 0 ? p.WARN : p.MUTED);
                composeStatusBadge.setText(st.label);
                composeStatusBadge.setTextColor(fg);
                composeStatusBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(fg, 30), UiKit.dp(this, 10), 0, 0));
            }
        }
        UiKit.setBtnEnabled(composeValBtn, vmReady);
        UiKit.setBtnEnabled(composeUpBtn, vmReady, (vmReady && st.running > 0) ? "更新 up -d" : "部署 up -d");
        UiKit.setBtnEnabled(composeStopBtn, vmReady && st.canStop());
        UiKit.setBtnEnabled(composeDownBtn, vmReady && st.canDown());
        UiKit.setBtnEnabled(composeLogBtn, vmReady && st.canLogs());
    }

    private void updateNavBadges() {
        int runningCnt = 0;
        for (DockerClient.ContainerInfo c : cachedContainers) if (c.isRunning()) runningCnt++;
        GuestService.updateActiveContainers(runningCnt);
        setWorkspaceBadge(WorkspaceNav.Workspace.COMPUTE,
                cachedContainers.isEmpty() ? "" : (runningCnt + "/" + cachedContainers.size()),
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
        int runningCnt = 0;
        for (DockerClient.ContainerInfo c : cachedContainers) if (c.isRunning()) runningCnt++;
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
        opsStatusTv.setText(stateTxt + " · 容器 " + runningCnt + "/" + cachedContainers.size() + " · 镜像 " + cachedImages.size());
        if (opsStatusRightTv != null) {
            opsStatusRightTv.setText("127.0.0.1:" + actCtx.webPort + " · v7.0-M1");
        }
    }

    private void refreshAllDockerData() {
        refreshContainers();
        refreshImages();
        refreshVolumes();
        refreshDir();
    }

    // =========================================================================
    // PAGE 0: CONTAINERS (Docker Desktop Table + Run Wizard + Inspector)
    // =========================================================================

    private View buildContainersPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        ResponsiveHeader rh = buildResponsivePageHeader("容器", "管理全部 " + ContainerRuntime.active().displayName() + " 容器、端口与挂载卷");
        TextView subtitleTv = rh.subtitleTv;
        String[] fl = {"全部", "运行中", "已停止"};
        for (int i = 0; i < 3; i++) {
            final int f = i;
            Button b = UiKit.button(this, p, fl[i], i == 0 ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.GHOST, true);
            b.setOnClickListener(v -> {
                containerFilter = f;
                updateFilterButtons();
                renderContainers();
            });
            filterBtns[i] = b;
            rh.actions.addView(b, UiKit.gapEnd(this, 4));
        }
        containersPruneBtn = UiKit.button(this, p, "清理已停止", UiKit.BtnStyle.SECONDARY, true);
        containersPruneBtn.setOnClickListener(v -> new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("清理所有已停止容器？")
                .setMessage("将执行 docker container prune -f，仅移除已停止容器，/persist 目录与命名卷数据会保留。")
                .setPositiveButton("清理", (d, w) -> runDockerQuick("docker container prune -f", "已清理所有已停止容器"))
                .setNegativeButton("取消", null).show());
        rh.actions.addView(containersPruneBtn, UiKit.gapEnd(this, 6));

        containersRunBtn = UiKit.button(this, p, "+ 运行容器", UiKit.BtnStyle.PRIMARY, true);
        containersRunBtn.setOnClickListener(v -> showRunContainerDialog("", ""));
        rh.actions.addView(containersRunBtn, UiKit.gapEnd(this, 6));

        Button runtimeBtn = UiKit.button(this, p, "引擎: " + ContainerRuntime.active().displayName(), UiKit.BtnStyle.SECONDARY, true);
        runtimeBtn.setOnClickListener(v -> {
            ContainerRuntime.Engine next = ContainerRuntime.activeEngine() == ContainerRuntime.Engine.DOCKER
                    ? ContainerRuntime.Engine.PODMAN : ContainerRuntime.Engine.DOCKER;
            ContainerRuntime.setActiveEngine(next);
            prefs.edit().putString("container_runtime_engine", next.bin).apply();
            runtimeBtn.setText("引擎: " + next.label);
            if (subtitleTv != null) {
                subtitleTv.setText("管理全部 " + next.label + " 容器、端口与挂载卷");
            }
            toast("已切换容器引擎至 " + next.label);
            if (GuestService.canSend()) {
                refreshContainers();
                refreshImages();
            }
        });
        rh.actions.addView(runtimeBtn, UiKit.gapEnd(this, 6));

        containersRefreshBtn = UiKit.button(this, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        containersRefreshBtn.setOnClickListener(v -> refreshContainers());
        rh.actions.addView(containersRefreshBtn);

        page.addView(rh.root);
        page.addView(UiKit.divider(this, p, false));

        LinearLayout metaBar = new LinearLayout(this);
        metaBar.setOrientation(LinearLayout.HORIZONTAL);
        metaBar.setGravity(Gravity.CENTER_VERTICAL);
        metaBar.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 6), UiKit.dp(this, 16), UiKit.dp(this, 6));
        containersMeta = UiKit.text(this, "", 12, p.MUTED, false);
        metaBar.addView(containersMeta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        containersSearchEt = UiKit.input(this, p, "筛选容器名 / 镜像 / 端口…", false);
        containersSearchEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        containersSearchEt.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 5), UiKit.dp(this, 10), UiKit.dp(this, 5));
        containersSearchEt.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { renderContainers(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        metaBar.addView(containersSearchEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(metaBar);

        ScrollView scroll = new ScrollView(this);
        containersList = new LinearLayout(this);
        containersList.setOrientation(LinearLayout.VERTICAL);
        containersList.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 10), UiKit.dp(this, 16), UiKit.dp(this, 20));
        scroll.addView(containersList);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void updateFilterButtons() {
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == containerFilter);
            filterBtns[i].setTextColor(sel ? p.ACCENT : p.MUTED);
            filterBtns[i].setBackground(sel
                    ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, 26), UiKit.dp(this, 6), p.ACCENT, UiKit.dp(this, 1))
                    : null);
        }
    }

    private void refreshContainers() {
        if (!GuestService.canSend()) { renderContainers(); return; }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.ContainerInfo> list = DockerClient.listContainers(tok);
            ui.post(() -> {
                cachedContainers = list;
                updateNavBadges();
                renderContainers();
            });
        });
    }

    private void renderContainers() {
        containersList.removeAllViews();
        if (!GuestService.canSend()) {
            containersMeta.setText("客体端口 18080 自动转发至本机 http://127.0.0.1:39488");
            containersList.addView(UiKit.emptyState(this, p, "Docker 引擎尚未启动",
                    "启动引擎后可查看容器状态、运行新容器或直接进入 Linux 终端。", "启动引擎", v -> toggleEngine()));
            return;
        }
        int running = 0;
        for (DockerClient.ContainerInfo c : cachedContainers) if (c.isRunning()) running++;
        String query = containersSearchEt == null ? "" : containersSearchEt.getText().toString();
        List<DockerClient.ContainerInfo> shown = DockerClient.filterContainers(cachedContainers, containerFilter, query);
        syncGlobalActionButtons();
        containersMeta.setText("共 " + cachedContainers.size() + " 个容器（运行中 " + running + " · 匹配 " + shown.size() + "） · 主转发 :" + activeInstanceContext().webPort);
        if (shown.isEmpty()) {
            containersList.addView(UiKit.emptyState(this, p, "当前没有符合条件的容器",
                    "点击右上角「+ 运行容器」可直接指定镜像、端口和本地挂载卷，或清空右侧筛选词。", "+ 运行容器",
                    v -> showRunContainerDialog("", "")));
            return;
        }
        for (DockerClient.ContainerInfo c : shown) {
            boolean isRun = c.isRunning();
            int tint = isRun ? p.ACCENT : p.MUTED;
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
            card.setBackground(UiKit.roundBg(
                    isRun ? UiKit.withAlpha(p.ACCENT, p.dark ? 16 : 8) : p.CARD,
                    UiKit.dp(this, 10),
                    isRun ? UiKit.withAlpha(p.ACCENT, 85) : p.EDGE,
                    UiKit.dp(this, 1)));

            // Row 1: status pill + name + image badge + uptime
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.badge(this, isRun ? "运行中" : "已停止", tint, UiKit.withAlpha(tint, 35)),
                    UiKit.gapEnd(this, 8));
            top.addView(UiKit.text(this, c.name, 15, p.FG, true), UiKit.gapEnd(this, 8));
            top.addView(UiKit.badge(this, c.image, p.INFO, UiKit.withAlpha(p.INFO, 28)),
                    UiKit.gapEnd(this, 8));
            TextView stTv = UiKit.text(this, c.status, 11, p.MUTED, false);
            stTv.setGravity(Gravity.END);
            top.addView(stTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.setOnClickListener(v -> showContainerInspector(c));
            card.addView(top);

            // Row 2: port mapping chips
            List<PortForwardStore.Mapping> fwdList = portStore != null ? portStore.list() : Collections.emptyList();
            int defaultWebPort = activeInstanceContext().webPort;
            List<DockerClient.PortBinding> bindings = DockerClient.parsePortBindings(c.ports, fwdList, defaultWebPort);
            List<DockerClient.PortBinding> webBindings = new ArrayList<>();
            LinearLayout portRow = new LinearLayout(this);
            portRow.setOrientation(LinearLayout.HORIZONTAL);
            portRow.setGravity(Gravity.CENTER_VERTICAL);
            if (bindings.isEmpty()) {
                portRow.addView(UiKit.badge(this, "未映射端口", p.MUTED, UiKit.withAlpha(p.EDGE, 80)));
            } else {
                for (DockerClient.PortBinding b : bindings) {
                    if (b.isBrowserAccessible()) webBindings.add(b);
                    int pColor = b.isBrowserAccessible() ? p.INFO : p.MUTED;
                    portRow.addView(UiKit.badge(this, b.humanLabel(), pColor, UiKit.withAlpha(pColor, 26)),
                            UiKit.gapEnd(this, 6));
                }
            }
            card.addView(portRow, UiKit.gapTop(this, 8));

            // Row 3: action buttons
            LinearLayout acts = new LinearLayout(this);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            acts.setGravity(Gravity.CENTER_VERTICAL);

            if (!webBindings.isEmpty()) {
                Button webBtn = UiKit.button(this, p, "浏览器", UiKit.BtnStyle.PRIMARY, true);
                UiKit.setBtnEnabled(webBtn, isRun);
                webBtn.setOnClickListener(v -> openContainerInBrowser(c.name, webBindings));
                acts.addView(webBtn, UiKit.gapEnd(this, 6));
            }

            Button toggle = UiKit.button(this, p, isRun ? "停止" : "启动",
                    isRun ? UiKit.BtnStyle.SECONDARY : UiKit.BtnStyle.PRIMARY, true);
            toggle.setOnClickListener(v -> {
                UiKit.setBtnEnabled(toggle, false, isRun ? "停止中…" : "启动中…");
                runDockerQuick((isRun ? "docker stop " : "docker start ") + DockerClient.shQuote(c.id),
                        isRun ? "已停止 " + c.name : "已启动 " + c.name);
            });
            acts.addView(toggle, UiKit.gapEnd(this, 6));

            Button restart = UiKit.button(this, p, "重启", UiKit.BtnStyle.SECONDARY, true);
            UiKit.setBtnEnabled(restart, isRun);
            restart.setOnClickListener(v -> {
                UiKit.setBtnEnabled(restart, false, "重启中…");
                runDockerQuick("docker restart " + DockerClient.shQuote(c.id), "已重启 " + c.name);
            });
            acts.addView(restart, UiKit.gapEnd(this, 6));

            Button execBtn = UiKit.button(this, p, "终端", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            UiKit.setBtnEnabled(execBtn, isRun);
            execBtn.setOnClickListener(v -> openInTerminal("docker exec -it " + DockerClient.shQuote(c.name) + " sh"));
            acts.addView(execBtn, UiKit.gapEnd(this, 6));

            Button logBtn = UiKit.button(this, p, "日志", UiKit.BtnStyle.SECONDARY, true);
            logBtn.setOnClickListener(v -> showContainerLogs(c));
            acts.addView(logBtn, UiKit.gapEnd(this, 6));

            Button inspBtn = UiKit.button(this, p, "详情", UiKit.BtnStyle.SECONDARY, true);
            inspBtn.setOnClickListener(v -> showContainerInspector(c));
            acts.addView(inspBtn, UiKit.gapEnd(this, 6));

            Button rmBtn = UiKit.button(this, p, "删除", UiKit.BtnStyle.DANGER, true);
            rmBtn.setOnClickListener(v -> new AlertDialog.Builder(this, p.dialogTheme)
                    .setTitle("删除容器 " + c.name + "？")
                    .setMessage("仅移除容器实例，/persist 目录与命名卷数据会保留。")
                    .setPositiveButton("删除", (d, w) -> runDockerQuick("docker rm -f " + DockerClient.shQuote(c.id), "已删除 " + c.name))
                    .setNegativeButton("取消", null).show());
            acts.addView(rmBtn);

            card.addView(acts, UiKit.gapTop(this, 10));
            containersList.addView(card, UiKit.gapTop(this, 10));
        }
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
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("在浏览器打开「" + containerName + "」")
                .setItems(labels, (d, which) -> launchBrowserUrl(webBindings.get(which).browserUrl()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void launchBrowserUrl(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39-url", url));
            toast("无法直接拉起浏览器，已复制地址：" + url);
        }
    }

    private void showContainerInspector(DockerClient.ContainerInfo c) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.MountInfo> mounts = DockerClient.inspectMounts(tok, c.id);
            String summary = DockerClient.inspectSummary(tok, c.id);
            ui.post(() -> {
                ScrollView sv = new ScrollView(this);
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 12), UiKit.dp(this, 18), UiKit.dp(this, 12));

                box.addView(UiKit.text(this, "挂载卷与绑定目录（" + mounts.size() + "）", 13, p.ACCENT, true));
                if (mounts.isEmpty()) {
                    box.addView(UiKit.text(this, "该容器未配置挂载卷。", 12, p.MUTED, false), UiKit.gapTop(this, 4));
                } else {
                    for (DockerClient.MountInfo m : mounts) {
                        LinearLayout mrow = new LinearLayout(this);
                        mrow.setOrientation(LinearLayout.HORIZONTAL);
                        mrow.setGravity(Gravity.CENTER_VERTICAL);
                        mrow.setBackground(UiKit.roundBg(p.BG, UiKit.dp(this, 6), p.EDGE, UiKit.dp(this, 1)));
                        mrow.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 8), UiKit.dp(this, 10), UiKit.dp(this, 8));
                        TextView mtv = UiKit.mono(this, "[" + m.type + "/" + m.mode + "] " + m.source + " → " + m.destination, 11, p.FG);
                        mrow.addView(mtv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        if (m.source.startsWith("/")) {
                            Button openDir = UiKit.button(this, p, "浏览文件", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                            openDir.setOnClickListener(v -> showRemoteDirBrowser("挂载目录 " + m.destination, m.source));
                            mrow.addView(openDir);
                        }
                        box.addView(mrow, UiKit.gapTop(this, 6));
                    }
                }

                box.addView(UiKit.text(this, "容器配置（docker inspect）", 13, p.ACCENT, true), UiKit.gapTop(this, 14));
                TextView sumTv = UiKit.mono(this, summary, 11, p.FG);
                sumTv.setTextIsSelectable(true);
                box.addView(sumTv, UiKit.gapTop(this, 6));
                sv.addView(box);

                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle("容器详情 · " + c.name)
                        .setView(sv)
                        .setNeutralButton("进入终端", (d, w) -> openInTerminal("docker exec -it " + DockerClient.shQuote(c.name) + " sh"))
                        .setPositiveButton("关闭", null)
                        .show();
            });
        });
    }

    private void showContainerLogs(DockerClient.ContainerInfo c) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, "docker logs --tail 120 " + DockerClient.shQuote(c.id), 8000, null);
            ui.post(() -> {
                ScrollView sv = new ScrollView(this);
                TextView tv = UiKit.mono(this, r.output.isEmpty() ? "(无日志输出)" : r.output, 11, p.terminalText);
                tv.setBackgroundColor(p.TERM);
                tv.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12));
                tv.setTextIsSelectable(true);
                sv.addView(tv);
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle("日志 · " + c.name)
                        .setView(sv)
                        .setNeutralButton("在终端实时跟踪", (d, w) -> openInTerminal("docker logs -f --tail 60 " + DockerClient.shQuote(c.name)))
                        .setPositiveButton("关闭", null)
                        .show();
            });
        });
    }

    /** Full Docker Desktop-style "Run a new container" wizard with ports, mounts, env, and command preview. */
    private void showRunContainerDialog(String prefillImage, String prefillMount) {
        showRunContainerDialog(prefillImage, prefillMount, null);
    }

    private void showRunContainerDialog(String prefillImage, String prefillMount, String prefillPort) {
        if (!GuestService.canSend()) {
            promptStartEngine("运行新容器需要先启动 Docker 引擎。");
            return;
        }
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 12), UiKit.dp(this, 18), UiKit.dp(this, 12));

        final boolean hasPrefillMount = prefillMount != null && !prefillMount.trim().isEmpty();
        final boolean[] mountAutoManaged = { hasPrefillMount && (prefillImage == null || prefillImage.trim().isEmpty()) };
        final boolean[] programmaticMountEdit = { false };

        // Image row
        box.addView(UiKit.text(this, "镜像名称（必填，可从本地镜像选择或输入任意镜像）", 12, p.FG, true));
        LinearLayout imgRow = new LinearLayout(this);
        imgRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText imgEt = UiKit.input(this, p, "例如 alpine:latest / python:3.12-slim / nginx:alpine", true);
        if (prefillImage != null && !prefillImage.isEmpty()) imgEt.setText(prefillImage);
        imgRow.addView(imgEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button pickImgBtn = UiKit.button(this, p, "选本地镜像", UiKit.BtnStyle.SECONDARY, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.setMarginStart(UiKit.dp(this, 6));
        imgRow.addView(pickImgBtn, plp);
        box.addView(imgRow, UiKit.gapTop(this, 4));

        // Quick-pick chips for locally installed images
        android.widget.HorizontalScrollView imgChipScroll = new android.widget.HorizontalScrollView(this);
        imgChipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout imgChips = new LinearLayout(this);
        imgChips.setOrientation(LinearLayout.HORIZONTAL);
        imgChipScroll.addView(imgChips);
        if (!cachedImages.isEmpty()) {
            box.addView(imgChipScroll, UiKit.gapTop(this, 6));
        }

        // Name + Port row
        LinearLayout npRow = new LinearLayout(this);
        npRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout nameWrap = new LinearLayout(this);
        nameWrap.setOrientation(LinearLayout.VERTICAL);
        nameWrap.addView(UiKit.text(this, "容器名称（可选）", 12, p.FG, true));
        EditText nameEt = UiKit.input(this, p, "例如 my-container", true);
        nameWrap.addView(nameEt, UiKit.gapTop(this, 4));
        npRow.addView(nameWrap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout portWrap = new LinearLayout(this);
        portWrap.setOrientation(LinearLayout.VERTICAL);
        portWrap.addView(UiKit.text(this, "端口映射（18080 → 39488，更多见设置端口表）", 12, p.FG, true));
        EditText portEt = UiKit.input(this, p, "可选，如 18080:80", true);
        if (prefillPort != null && !prefillPort.trim().isEmpty()) portEt.setText(prefillPort.trim());
        else {
            String suggestedPort = VolumeMountHelper.suggestDefaultPort(prefillImage);
            if (!suggestedPort.isEmpty()) portEt.setText(suggestedPort);
        }
        portWrap.addView(portEt, UiKit.gapTop(this, 4));
        LinearLayout.LayoutParams pwl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pwl.setMarginStart(UiKit.dp(this, 10));
        npRow.addView(portWrap, pwl);
        box.addView(npRow, UiKit.gapTop(this, 10));

        // Mounts (2.6: multi-mount + :ro/:rw + conflict & bare-/persist check)
        box.addView(UiKit.text(this, "挂载卷 / 本地目录（支持多行，格式：源路径或卷名:容器路径[:rw|:ro]）", 12, p.FG, true), UiKit.gapTop(this, 10));
        EditText mountEt = UiKit.input(this, p, "/persist/apps/my-app:/data:rw 或 卷名:/config:ro", true);
        mountEt.setSingleLine(false);
        mountEt.setMinLines(2);
        if (hasPrefillMount) mountEt.setText(prefillMount);
        box.addView(mountEt, UiKit.gapTop(this, 4));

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
            if (cachedImages.isEmpty()) { toast("暂无本地镜像，可先去「镜像」页拉取"); return; }
            String[] items = new String[cachedImages.size()];
            for (int i = 0; i < cachedImages.size(); i++) items[i] = cachedImages.get(i).ref();
            new AlertDialog.Builder(this, p.dialogTheme).setTitle("选择本地镜像")
                    .setItems(items, (d, idx) -> applySelectedImage.accept(items[idx])).show();
        });
        int maxChips = Math.min(cachedImages.size(), 6);
        for (int i = 0; i < maxChips; i++) {
            String ref = cachedImages.get(i).ref();
            Button chip = UiKit.button(this, p, ref, UiKit.BtnStyle.ACCENT_OUTLINE, true);
            chip.setOnClickListener(v -> applySelectedImage.accept(ref));
            imgChips.addView(chip, UiKit.gapEnd(this, 6));
        }

        android.widget.HorizontalScrollView mountChipScroll = new android.widget.HorizontalScrollView(this);
        mountChipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout mountChips = new LinearLayout(this);
        mountChips.setOrientation(LinearLayout.HORIZONTAL);
        mountChipScroll.addView(mountChips);
        if (hasPrefillMount) {
            String[] quickTargets = { "/data", "/workspace", "/app", "/usr/share/nginx/html" };
            for (String qt : quickTargets) {
                Button tc = UiKit.button(this, p, "→ " + qt, UiKit.BtnStyle.SECONDARY, true);
                tc.setOnClickListener(v -> {
                    mountAutoManaged[0] = false;
                    programmaticMountEdit[0] = true;
                    mountEt.setText(VolumeMountHelper.rewritePrimaryMountTarget(mountEt.getText().toString(), qt));
                    programmaticMountEdit[0] = false;
                });
                mountChips.addView(tc, UiKit.gapEnd(this, 6));
            }
        }
        Button chipIso = UiKit.button(this, p, "+ 隔离目录(:rw)", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        chipIso.setOnClickListener(v -> appendLine(mountEt,
                VolumeMountHelper.suggestIsolatedHostDir(imgEt.getText().toString())
                        + ":" + VolumeMountHelper.suggestMountTarget(imgEt.getText().toString()) + ":rw"));
        mountChips.addView(chipIso, UiKit.gapEnd(this, 6));

        Button chipRo = UiKit.button(this, p, "+ 只读配置(:ro)", UiKit.BtnStyle.SECONDARY, true);
        chipRo.setOnClickListener(v -> appendLine(mountEt,
                VolumeMountHelper.suggestIsolatedHostDir(imgEt.getText().toString()) + "/config:/config:ro"));
        mountChips.addView(chipRo, UiKit.gapEnd(this, 6));

        Button chipVol = UiKit.button(this, p, "+ 选命名卷", UiKit.BtnStyle.SECONDARY, true);
        chipVol.setOnClickListener(v -> {
            String target = VolumeMountHelper.suggestMountTarget(imgEt.getText().toString());
            if (cachedVolumes.isEmpty()) {
                appendLine(mountEt, "my_data:" + target + ":rw");
                return;
            }
            String[] vNames = new String[cachedVolumes.size()];
            for (int i = 0; i < cachedVolumes.size(); i++) vNames[i] = cachedVolumes.get(i).name;
            new AlertDialog.Builder(this, p.dialogTheme).setTitle("选择要挂载的命名卷")
                    .setItems(vNames, (d, idx) -> appendLine(mountEt, vNames[idx] + ":" + target + ":rw")).show();
        });
        mountChips.addView(chipVol);
        box.addView(mountChipScroll, UiKit.gapTop(this, 6));

        TextView mountWarnTv = UiKit.text(this, "", 11, p.WARN, false);
        mountWarnTv.setVisibility(View.GONE);
        box.addView(mountWarnTv, UiKit.gapTop(this, 4));

        // Env + Extra command
        box.addView(UiKit.text(this, "环境变量（可选，每行 KEY=VALUE）", 12, p.FG, true), UiKit.gapTop(this, 10));
        EditText envEt = UiKit.input(this, p, "TZ=Asia/Shanghai", true);
        envEt.setSingleLine(false);
        envEt.setMinLines(2);
        box.addView(envEt, UiKit.gapTop(this, 4));

        box.addView(UiKit.text(this, "附加启动命令（可选）", 12, p.FG, true), UiKit.gapTop(this, 8));
        EditText cmdEt = UiKit.input(this, p, "留空使用镜像默认命令", true);
        box.addView(cmdEt, UiKit.gapTop(this, 4));

        // v6.5 Container resource hard limits (--memory / --cpus)
        box.addView(UiKit.text(this, "资源硬限额（防单容器 OOM，留空不限）", 12, p.FG, true), UiKit.gapTop(this, 8));
        LinearLayout resRow = new LinearLayout(this);
        resRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText memLimEt = UiKit.input(this, p, "内存如 256m / 512m", true);
        EditText cpuLimEt = UiKit.input(this, p, "CPU 如 0.5 / 1.0", true);
        resRow.addView(memLimEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        resRow.addView(UiKit.text(this, "  ", 12, p.MUTED, false));
        resRow.addView(cpuLimEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(resRow, UiKit.gapTop(this, 4));
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] presets = {{"128m/0.5核", "128m", "0.5"}, {"256m/1核", "256m", "1.0"}, {"512m/1.5核", "512m", "1.5"}, {"不限", "", ""}};
        for (String[] pr : presets) {
            Button b = UiKit.button(this, p, pr[0], UiKit.BtnStyle.SECONDARY, true);
            b.setOnClickListener(v -> { memLimEt.setText(pr[1]); cpuLimEt.setText(pr[2]); });
            presetRow.addView(b, UiKit.gapEnd(this, 6));
        }
        box.addView(presetRow, UiKit.gapTop(this, 4));

        // Restart policy
        final String[] restartSel = {"unless-stopped"};
        LinearLayout rsRow = new LinearLayout(this);
        rsRow.setOrientation(LinearLayout.HORIZONTAL);
        rsRow.setGravity(Gravity.CENTER_VERTICAL);
        rsRow.addView(UiKit.text(this, "重启策略：", 12, p.FG, true), UiKit.gapEnd(this, 6));
        String[] policies = {"unless-stopped", "no", "always"};
        Button[] policyBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int pi = i;
            Button pb = UiKit.button(this, p, policies[i], i == 0 ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.SECONDARY, true);
            policyBtns[i] = pb;
            rsRow.addView(pb, UiKit.gapEnd(this, 6));
        }
        box.addView(rsRow, UiKit.gapTop(this, 10));

        // Live command preview
        box.addView(UiKit.text(this, "将执行的底层命令预览", 11, p.MUTED, true), UiKit.gapTop(this, 10));
        TextView previewTv = UiKit.mono(this, "", 11, p.terminalText);
        previewTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(this, 6), p.EDGE, UiKit.dp(this, 1)));
        previewTv.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 8), UiKit.dp(this, 10), UiKit.dp(this, 8));
        box.addView(previewTv, UiKit.gapTop(this, 4));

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
        for (int i = 0; i < 3; i++) {
            final int pi = i;
            policyBtns[i].setOnClickListener(v -> {
                restartSel[0] = policies[pi];
                for (int j = 0; j < 3; j++) {
                    policyBtns[j].setTextColor(j == pi ? p.ACCENT : p.FG);
                    policyBtns[j].setBackground(j == pi
                            ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, 26), UiKit.dp(this, 6), p.ACCENT, UiKit.dp(this, 1))
                            : UiKit.roundBg(p.CARD, UiKit.dp(this, 6), p.EDGE, UiKit.dp(this, 1)));
                }
                updatePreview.run();
            });
        }
        updatePreview.run();
        sv.addView(box);

        String dialogTitle = (hasPrefillMount && (prefillImage == null || prefillImage.trim().isEmpty()))
                ? "挂载到新容器（docker run）" : "运行新容器（docker run）";
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle(dialogTitle)
                .setView(sv)
                .setPositiveButton("立即运行", (d, w) -> {
                    String img = imgEt.getText().toString().trim();
                    if (img.isEmpty()) { toast("请填写镜像名称"); return; }
                    VolumeMountHelper.ConflictReport rep = VolumeMountHelper.detectMountConflicts(mountEt.getText().toString());
                    if (rep.hasErrors()) { toast("挂载配置存在冲突：" + rep.errors.get(0)); return; }
                    String cmd = DockerClient.buildRunCommand(img, nameEt.getText().toString(),
                            portEt.getText().toString(), mountEt.getText().toString(),
                            envEt.getText().toString(), cmdEt.getText().toString(),
                            restartSel[0], memLimEt.getText().toString(), cpuLimEt.getText().toString());
                    runDockerQuick(cmd, "容器已创建并启动");
                    selectNav(NAV_CONTAINERS);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void appendLine(EditText et, String line) {
        String cur = et.getText().toString().trim();
        if (cur.contains(line)) return;
        et.setText(cur.isEmpty() ? line : (cur + "\n" + line));
    }

    // =========================================================================
    // PAGE 1: COMPOSE (Master-Detail Stack List + Inline YAML Editor)
    // =========================================================================

    private View buildComposePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        ResponsiveHeader rh = buildResponsivePageHeader("编排（Compose）", "切换项目后直接编辑 YAML 并热部署（竖屏自动上下分栏）");
        Button tplBtn = UiKit.button(this, p, "+ 模板", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        tplBtn.setOnClickListener(v -> showComposeTemplates());
        rh.actions.addView(tplBtn, UiKit.gapEnd(this, 6));

        Button impBtn = UiKit.button(this, p, "导入 YAML", UiKit.BtnStyle.SECONDARY, true);
        impBtn.setOnClickListener(v -> pickFile(REQ_YAML));
        rh.actions.addView(impBtn);
        page.addView(rh.root);
        page.addView(UiKit.divider(this, p, false));

        composeSplit = new LinearLayout(this);
        composeSplit.setOrientation(LinearLayout.HORIZONTAL);

        // Left / Top: Stack List
        composeLeftScroll = new ScrollView(this);
        composeLeftScroll.setBackgroundColor(UiKit.headerBg(p));
        composeStackList = new LinearLayout(this);
        composeStackList.setOrientation(LinearLayout.VERTICAL);
        composeStackList.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 10), UiKit.dp(this, 10), UiKit.dp(this, 10));
        composeLeftScroll.addView(composeStackList);
        composeSplit.addView(composeLeftScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.30f));
        composeSplitDiv = UiKit.divider(this, p, true);
        composeSplit.addView(composeSplitDiv);

        // Right / Bottom: Active YAML editor + actions
        composeRightPane = new LinearLayout(this);
        composeRightPane.setOrientation(LinearLayout.VERTICAL);
        composeRightPane.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 12));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        composeEditorTitle = UiKit.text(this, "持久 Nginx 示例", 15, p.FG, true);
        titleRow.addView(composeEditorTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        composeStatusBadge = UiKit.badge(this, "未部署", p.MUTED, UiKit.withAlpha(p.MUTED, 28));
        titleRow.addView(composeStatusBadge);
        composeRightPane.addView(titleRow);

        LinearLayout actBar = new LinearLayout(this);
        actBar.setOrientation(LinearLayout.HORIZONTAL);
        actBar.setGravity(Gravity.CENTER_VERTICAL);

        Button saveBtn = UiKit.button(this, p, "保存", UiKit.BtnStyle.SECONDARY, true);
        saveBtn.setOnClickListener(v -> saveCurrentYaml(false));
        actBar.addView(saveBtn, UiKit.gapEnd(this, 4));

        Button envBtn = UiKit.button(this, p, ".env", UiKit.BtnStyle.SECONDARY, true);
        envBtn.setOnClickListener(v -> showComposeEnvDialog());
        actBar.addView(envBtn, UiKit.gapEnd(this, 4));

        composeValBtn = UiKit.button(this, p, "校验", UiKit.BtnStyle.SECONDARY, true);
        composeValBtn.setOnClickListener(v -> runComposeAction("config -q", "Compose YAML 校验通过"));
        actBar.addView(composeValBtn, UiKit.gapEnd(this, 4));

        composeUpBtn = UiKit.button(this, p, "部署 up -d", UiKit.BtnStyle.PRIMARY, true);
        composeUpBtn.setOnClickListener(v -> saveCurrentYaml(true));
        actBar.addView(composeUpBtn, UiKit.gapEnd(this, 4));

        composeStopBtn = UiKit.button(this, p, "停止 stop", UiKit.BtnStyle.SECONDARY, true);
        composeStopBtn.setOnClickListener(v -> runComposeAction("stop", "Compose 容器已停止（保留容器与数据卷）"));
        actBar.addView(composeStopBtn, UiKit.gapEnd(this, 4));

        composeDownBtn = UiKit.button(this, p, "移除 down", UiKit.BtnStyle.DANGER, true);
        composeDownBtn.setOnClickListener(v -> runComposeAction("down", "Compose 容器已移除（保留命名卷数据）"));
        actBar.addView(composeDownBtn, UiKit.gapEnd(this, 4));

        composeLogBtn = UiKit.button(this, p, "日志", UiKit.BtnStyle.SECONDARY, true);
        composeLogBtn.setOnClickListener(v -> {
            String id = editingProjectId == null ? "builtin" : editingProjectId;
            String cname = "u39demo";
            try { if (editingProjectId != null) cname = files.composeProjectName(editingProjectId); } catch (IOException ignored) {}
            openInTerminal(DockerClient.buildComposeCommand(cname, id, "logs -f --tail 50"));
        });
        actBar.addView(composeLogBtn);
        composeRightPane.addView(UiKit.scrollableRow(this, actBar), UiKit.gapTop(this, 6));

        composeEditor = new EditText(this);
        composeEditor.setTypeface(Typeface.MONOSPACE);
        composeEditor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        composeEditor.setTextColor(p.terminalText);
        composeEditor.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(this, 8), p.EDGE, UiKit.dp(this, 1)));
        composeEditor.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12));
        composeEditor.setGravity(Gravity.TOP | Gravity.START);
        composeEditor.setHorizontallyScrolling(true);
        composeEditor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        elp.topMargin = UiKit.dp(this, 10);
        composeRightPane.addView(composeEditor, elp);

        composeSplit.addView(composeRightPane, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.70f));
        page.addView(composeSplit, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void loadComposeState() {
        composeStackList.removeAllViews();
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
            toast("读取 Compose 项目失败");
        }
        updateNavBadges();
        syncComposeButtons();
    }

    private void addStackRow(String id, String name, boolean selected, boolean isActiveBoot) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 10), UiKit.dp(this, 10));
        row.setBackground(UiKit.roundBg(selected ? UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 24) : p.CARD,
                UiKit.dp(this, 10), selected ? p.ACCENT : p.EDGE, UiKit.dp(this, 1)));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.addView(UiKit.text(this, name, 13, selected ? p.ACCENT : p.FG, selected));
        if (isActiveBoot) {
            LinearLayout tagRow = new LinearLayout(this);
            tagRow.setOrientation(LinearLayout.HORIZONTAL);
            tagRow.addView(UiKit.badge(this, "默认启动", p.ACCENT, UiKit.withAlpha(p.ACCENT, 34)));
            textCol.addView(tagRow, UiKit.gapTop(this, 4));
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (id != null) {
            Button del = UiKit.button(this, p, "删", UiKit.BtnStyle.DANGER, true);
            del.setOnClickListener(v -> new AlertDialog.Builder(this, p.dialogTheme)
                    .setTitle("删除项目 " + name + "？")
                    .setPositiveButton("删除", (d, w) -> {
                        try {
                            files.deleteProject(id);
                            if (id.equals(editingProjectId)) { editingProjectId = null; editingProjectName = "持久 Nginx 示例"; }
                            loadComposeState();
                        } catch (IOException ex) { toast("删除失败"); }
                    }).setNegativeButton("取消", null).show());
            row.addView(del);
        }
        row.setOnClickListener(v -> {
            editingProjectId = id;
            editingProjectName = name;
            try { files.selectProject(id); } catch (IOException ignored) {}
            loadComposeState();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(this, 6);
        composeStackList.addView(row, lp);
    }

    private void showComposeEnvDialog() {
        final String id = editingProjectId == null ? "builtin" : editingProjectId;
        final String pname = editingProjectName == null ? "内置项目" : editingProjectName;
        final ComposeEnvStore envStore = new ComposeEnvStore(activeInstanceContext().instanceDir);
        String existing = "";
        try { existing = envStore.read(id); } catch (IOException ignored) {}

        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 12), UiKit.dp(this, 18), UiKit.dp(this, 8));
        box.addView(UiKit.text(this, "与 compose.yml 同目录同步为 /persist/projects/" + id + "/.env（chmod 600）。", 12, p.MUTED, false));
        String curYaml = composeEditor == null ? "" : composeEditor.getText().toString();
        List<TemplateCatalog.EnvVarSpec> detected = TemplateCatalog.extractYamlEnvSpecs(curYaml);
        if (!detected.isEmpty()) {
            box.addView(UiKit.text(this, TemplateCatalog.buildEnvGuideText(detected), 11, p.INFO, false), UiKit.gapTop(this, 6));
        } else {
            box.addView(UiKit.text(this, "当前 YAML 未检测到 ${VAR} 占位符；如有需要也可按 KEY=VALUE 格式手动添加。", 11, p.MUTED, false), UiKit.gapTop(this, 4));
        }
        EditText et = UiKit.input(this, p, "KEY=VALUE（每行一条，# 开头为注释）", false);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        et.setMinLines(6);
        if (existing.trim().isEmpty() && !detected.isEmpty()) {
            et.setText(TemplateCatalog.buildEnvContent(pname, detected, null));
        } else {
            et.setText(existing);
        }
        if (!detected.isEmpty()) {
            Button fillMissingBtn = UiKit.button(this, p, "一键补齐 YAML 缺失变量", UiKit.BtnStyle.GHOST, true);
            fillMissingBtn.setOnClickListener(v -> {
                String before = et.getText().toString();
                String merged = TemplateCatalog.mergeMissingEnvVars(before, pname, detected);
                if (merged.equals(before)) {
                    toast("YAML 中的全部环境变量均已存在，无需补齐");
                } else {
                    et.setText(merged);
                    et.setSelection(merged.length());
                    toast("已按 YAML 占位符补齐缺失变量");
                }
            });
            box.addView(fillMissingBtn, UiKit.gapTop(this, 4));
        }
        box.addView(et, UiKit.gapTop(this, 6));
        sv.addView(box);

        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("编辑 .env · " + pname)
                .setView(sv)
                .setPositiveButton("保存并同步", (d, w) -> {
                    String raw = et.getText().toString();
                    List<String> errs = ComposeEnvStore.validateEnvContent(raw);
                    if (!errs.isEmpty()) {
                        toast("语法错误：" + errs.get(0));
                        return;
                    }
                    try {
                        envStore.save(id, raw);
                        String norm = ComposeEnvStore.normalizeContent(raw);
                        if (GuestService.canSend()) {
                            String tok = GuestService.sessionToken;
                            byte[] bytes = norm.isEmpty() ? null : norm.getBytes(StandardCharsets.UTF_8);
                            bg.execute(() -> {
                                boolean ok = PtyClient.syncProjectEnv(tok, id, bytes);
                                ui.post(() -> toast(ok ? ".env 已保存并安全同步到客体" : ".env 已保存本地（客体同步失败）"));
                            });
                        } else {
                            toast(".env 已保存（启动 Linux 并部署时自动同步）");
                        }
                    } catch (IOException ex) {
                        toast("保存 .env 失败：" + ex.getMessage());
                    }
                })
                .setNeutralButton("清空", (d, w) -> {
                    envStore.delete(id);
                    if (GuestService.canSend()) {
                        String tok = GuestService.sessionToken;
                        bg.execute(() -> PtyClient.syncProjectEnv(tok, id, null));
                    }
                    toast("已清空该项目 .env");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveCurrentYaml(boolean deployAfter) {
        String yaml = composeEditor.getText().toString();
        if (yaml.trim().isEmpty()) { toast("YAML 内容不能为空"); return; }
        String saveName = editingProjectId == null ? "自定义站点" : editingProjectName;
        try {
            GuestFiles.ProjectEntry entry = files.importYaml(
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
                        ui.post(() -> toast(ok ? "已保存并同步到客体" : "已保存本地（客体同步失败）"));
                    });
                } else {
                    toast("已保存到项目库");
                }
            } else {
                runComposeAction("up -d", "Compose 部署完成");
            }
        } catch (IOException e) {
            toast("保存 YAML 失败: " + e.getMessage());
        }
    }

    private void runComposeAction(String composeArgs, String okMsg) {
        if (!GuestService.canSend()) {
            promptStartEngine("执行 docker compose 需要先启动 Linux 虚拟机。");
            return;
        }
        final String tok = GuestService.sessionToken;
        final long sid = GuestService.activeSessionId;
        final String id = editingProjectId == null ? "builtin" : editingProjectId;
        final String pname = editingProjectName == null ? "内置项目" : editingProjectName;
        final String yaml = composeEditor.getText().toString();
        String resolvedCname = "u39demo";
        try { if (editingProjectId != null) resolvedCname = files.composeProjectName(editingProjectId); } catch (IOException ignored) {}
        final String cname = resolvedCname;
        toast("[" + pname + " / " + cname + "] 正在执行 docker compose " + composeArgs + " …");
        bg.execute(() -> {
            byte[] yamlBytes = yaml.getBytes(StandardCharsets.UTF_8);
            boolean synced = PtyClient.syncProjectYaml(tok, id, yamlBytes);
            try {
                String envStr = new ComposeEnvStore(activeInstanceContext().instanceDir).read(id);
                if (!envStr.isEmpty()) PtyClient.syncProjectEnv(tok, id, envStr.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {}
            if (!synced) {
                GuestService.health.onProjectStatus(sid, HealthState.Level.ERROR, "同步失败", "YAML 同步到客体失败，已中止 " + composeArgs, "syncProjectYaml", System.currentTimeMillis());
                ui.post(() -> showTextDialog("同步 Compose 配置失败（已中止执行）", "项目 " + pname + " (" + cname + ") 的 compose.yml 未能安全写入客体 /persist/projects/" + id + "，未执行 " + composeArgs + "。"));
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
                    toast("[" + cname + "] " + okMsg);
                    refreshContainers();
                } else {
                    showTextDialog("[" + pname + " / " + cname + "] docker compose " + composeArgs + " 失败", r.output);
                }
            });
        });
    }

    private void showComposeTemplates() {
        String[] names = {
                "Nginx 静态站点（绑定目录 /persist/www）",
                "Nginx 静态站点（命名卷 site_html）",
                "BusyBox 轻量 HTTP 测试服务"
        };
        String[] yamls = {
                "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports:\n      - \"18080:80\"\n    volumes:\n      - /persist/www:/usr/share/nginx/html\n",
                "services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports:\n      - \"18080:80\"\n    volumes:\n      - site_html:/usr/share/nginx/html\nvolumes:\n  site_html:\n    name: site_html\n",
                "services:\n  httpd:\n    image: busybox:1.37.0\n    restart: unless-stopped\n    ports:\n      - \"18080:8080\"\n    volumes:\n      - /persist/www:/www\n    command: [\"httpd\", \"-f\", \"-p\", \"8080\", \"-h\", \"/www\"]\n"
        };
        new AlertDialog.Builder(this, p.dialogTheme)
                .setTitle("选择 Compose 模板（ARM64）")
                .setItems(names, (d, i) -> {
                    try {
                        GuestFiles.ProjectEntry e = files.importYaml(
                                new ByteArrayInputStream(yamls[i].getBytes(StandardCharsets.UTF_8)),
                                i == 0 ? "Nginx绑定目录" : (i == 1 ? "Nginx命名卷" : "BusyBox静态服"));
                        editingProjectId = e.id;
                        editingProjectName = e.name;
                        loadComposeState();
                        toast("已载入模板，点击「部署 up -d」立即生效");
                    } catch (IOException ex) { toast("载入模板失败"); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // PAGE 2: IMAGES (Local Images with "Run" + Official Catalog & Hub Search)
    // =========================================================================

    private View buildImagesPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        ResponsiveHeader rh = buildResponsivePageHeader("镜像与应用中心", "GitHub 开源发现、9 维兼容检测、图形化部署与本地镜像管理");
        imgTarBtn = UiKit.button(this, p, "导入 .tar", UiKit.BtnStyle.SECONDARY, true);
        imgTarBtn.setOnClickListener(v -> pickFile(REQ_TAR));
        rh.actions.addView(imgTarBtn, UiKit.gapEnd(this, 6));

        imgPruneBtn = UiKit.button(this, p, "清理悬空", UiKit.BtnStyle.SECONDARY, true);
        imgPruneBtn.setOnClickListener(v -> runDockerQuick("docker image prune -f", "已清理悬空镜像"));
        rh.actions.addView(imgPruneBtn, UiKit.gapEnd(this, 6));

        imgRefreshBtn = UiKit.button(this, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        imgRefreshBtn.setOnClickListener(v -> refreshImages());
        rh.actions.addView(imgRefreshBtn);

        page.addView(rh.root);

        // Dedicated sub-tab bar (prevents header crowding & title wrapping on tablet screens)
        HorizontalScrollView subScroll = new HorizontalScrollView(this);
        subScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout subBar = new LinearLayout(this);
        subBar.setOrientation(LinearLayout.HORIZONTAL);
        subBar.setGravity(Gravity.CENTER_VERTICAL);
        subBar.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 2), UiKit.dp(this, 20), UiKit.dp(this, 10));

        imgSubGitHubBtn = UiKit.button(this, p, "GitHub 开源项目", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        imgSubGitHubBtn.setOnClickListener(v -> switchImagesSubTab(0));
        subBar.addView(imgSubGitHubBtn, UiKit.gapEnd(this, 8));

        imgSubAppsBtn = UiKit.button(this, p, "已安装应用", UiKit.BtnStyle.SECONDARY, true);
        imgSubAppsBtn.setOnClickListener(v -> switchImagesSubTab(3));
        subBar.addView(imgSubAppsBtn, UiKit.gapEnd(this, 8));

        imgSubLocalBtn = UiKit.button(this, p, "本地镜像", UiKit.BtnStyle.SECONDARY, true);
        imgSubLocalBtn.setOnClickListener(v -> switchImagesSubTab(1));
        subBar.addView(imgSubLocalBtn, UiKit.gapEnd(this, 8));

        imgSubCatalogBtn = UiKit.button(this, p, "官方目录 / Hub", UiKit.BtnStyle.SECONDARY, true);
        imgSubCatalogBtn.setOnClickListener(v -> switchImagesSubTab(2));
        subBar.addView(imgSubCatalogBtn);

        subScroll.addView(subBar);
        page.addView(subScroll);
        page.addView(UiKit.divider(this, p, false));

        FrameLayout host = new FrameLayout(this);

        // Sub-tab 0: Local images cards (v5.5 unified)
        LinearLayout localPane = new LinearLayout(this);
        localPane.setOrientation(LinearLayout.VERTICAL);
        ScrollView localScroll = new ScrollView(this);
        localImagesList = new LinearLayout(this);
        localImagesList.setOrientation(LinearLayout.VERTICAL);
        localImagesList.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 10), UiKit.dp(this, 16), UiKit.dp(this, 20));
        localScroll.addView(localImagesList);
        localPane.addView(localScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        imgLocalPane = localPane;
        host.addView(localPane);

        // Sub-tab 1: Pull + Docker Hub Search + Curated ARM64 Catalog
        ScrollView catScroll = new ScrollView(this);
        LinearLayout catPane = new LinearLayout(this);
        catPane.setOrientation(LinearLayout.VERTICAL);
        catPane.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 14), UiKit.dp(this, 16), UiKit.dp(this, 18));

        LinearLayout pullBar = new LinearLayout(this);
        pullBar.setOrientation(LinearLayout.HORIZONTAL);
        pullInput = UiKit.input(this, p, "输入镜像名，例如 alpine:latest / redis:7-alpine / nginx:alpine", true);
        pullBar.addView(pullInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        imgPullBtn = UiKit.button(this, p, "拉取镜像", UiKit.BtnStyle.PRIMARY, false);
        imgPullBtn.setOnClickListener(v -> {
            String ref = pullInput.getText().toString().trim();
            if (ref.isEmpty()) { toast("请输入镜像名"); return; }
            requestPullImage(ref);
        });
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pblp.setMarginStart(UiKit.dp(this, 8));
        pullBar.addView(imgPullBtn, pblp);

        Button hubBtn = UiKit.button(this, p, "搜 Docker Hub", UiKit.BtnStyle.SECONDARY, false);
        hubBtn.setOnClickListener(v -> searchDockerHub());
        pullBar.addView(hubBtn, pblp);
        catPane.addView(pullBar);

        hubResultsList = new LinearLayout(this);
        hubResultsList.setOrientation(LinearLayout.VERTICAL);
        catPane.addView(hubResultsList, UiKit.gapTop(this, 10));

        catPane.addView(UiKit.text(this, "官方常用镜像目录（ARM64 兼容）", 14, p.FG, true), UiKit.gapTop(this, 12));
        catalogList = new LinearLayout(this);
        catalogList.setOrientation(LinearLayout.VERTICAL);
        catPane.addView(catalogList, UiKit.gapTop(this, 8));

        catScroll.addView(catPane);
        imgCatalogPane = catScroll;
        imgCatalogPane.setVisibility(View.GONE);
        host.addView(catScroll);

        // 2.5.3 / 2.5.4 Graphical Deployment Wizard & Installed Apps Manager
        appDeployWizard = new AppDeployWizard(this, p, bg, ui, new AppDeployWizard.Callbacks() {
            @Override public boolean isLinuxRunning() { return GuestService.canSend(); }
            @Override public int activeInstanceMemMb() { return activeInstanceContext().memMb; }
            @Override public long activeInstanceFreeDiskBytes() { return files.instanceDir.getUsableSpace(); }
            @Override public boolean isOnlineEnabled() { return prefs.getBoolean("online", false); }
            @Override public InstalledAppStore appStore() { return installedAppStore; }
            @Override public PortForwardStore portStore() { return portStore; }
            @Override public void onDeployComposeApp(InstalledAppStore.AppRecord record, String composeYaml, boolean startNow) {
                deployInstalledApp(record, composeYaml, startNow);
            }
            @Override public void onAppAction(InstalledAppStore.AppRecord record, String action, String extraYaml) {
                handleInstalledAppAction(record, action, extraYaml);
            }
            @Override public void onOpenAppTerminal(InstalledAppStore.AppRecord record) {
                if (!GuestService.canSend()) { toast("请先启动 Linux 虚拟机"); return; }
                String safeProj = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
                String shellCmd = "CID=$(docker compose -p " + DockerClient.shQuote(safeProj)
                        + " -f /persist/projects/" + safeProj + "/compose.yml ps --status running -q 2>/dev/null | head -n 1); "
                        + "[ -n \"$CID\" ] && docker exec -it \"$CID\" sh || echo '未找到运行中的容器'";
                openInTerminal(shellCmd);
            }
            @Override public void onOpenAppLogs(InstalledAppStore.AppRecord record) {
                if (!GuestService.canSend()) { toast("请先启动 Linux 虚拟机"); return; }
                runInstalledAppCommand(record, "logs --tail 80", "应用日志 · " + record.displayName);
            }
        });
        imgAppsPane = appDeployWizard.buildInstalledAppsPane();
        imgAppsPane.setVisibility(View.GONE);
        host.addView(imgAppsPane);

        // Sub-tab 0 (default): GitHub Open-Source Projects Discovery & ARM64 Check
        gitHubUi = new GitHubUi(this, p, new GitHubCatalog.HistoryStore(files.home), portStore, bg, ui, new GitHubUi.Callbacks() {
            @Override public boolean isOnlineEnabled() { return prefs.getBoolean("online", false); }
            @Override public java.net.Proxy resolveHttpProxy() { return resolveAppHttpProxy(); }
            @Override public int activeInstanceMemMb() { return activeInstanceContext().memMb; }
            @Override public long activeInstanceFreeDiskBytes() { return files.instanceDir.getUsableSpace(); }
            @Override public void onPullImage(String imageRef) { requestPullImage(imageRef); }
            @Override public void onConfigureSingleContainer(String imageRef, String prefillMount, String prefillPort) {
                showRunContainerDialog(imageRef, prefillMount, prefillPort);
            }
            @Override public void onOpenDeployWizard(AppDeployWizard.WizardInput input) {
                if (appDeployWizard != null) appDeployWizard.showWizard(input);
            }
            @Override public void onImportCompose(String suggestedName, String rawComposeYaml) {
                try {
                    GuestFiles.ProjectEntry e = files.importYaml(
                            new ByteArrayInputStream(rawComposeYaml.getBytes(StandardCharsets.UTF_8)), suggestedName);
                    editingProjectId = e.id;
                    editingProjectName = e.name;
                    loadComposeState();
                    selectNav(NAV_COMPOSE);
                    toast("已导入 GitHub Compose 项目：" + e.name + "（请核对端口与配置后部署）");
                } catch (IOException ex) {
                    toast("导入 Compose 失败：" + ex.getMessage());
                }
            }
            @Override public void onOpenNetworkSettings() { selectNav(NAV_SETTINGS); }
        });
        imgGitHubPane = gitHubUi.buildPane();
        host.addView(imgGitHubPane);

        page.addView(host, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        renderCatalog();
        switchImagesSubTab(0);
        return page;
    }

    private void deployInstalledApp(InstalledAppStore.AppRecord record, String composeYaml, boolean startNow) {
        if (!startNow || !GuestService.canSend()) {
            toast("Linux 未运行或已阻止直接启动，已保留「" + record.displayName + "」可编辑草稿（未标记为已安装）");
            return;
        }
        InstalledAppStore.AppRecord existing = installedAppStore.find(record.appId);
        String prevYaml = existing != null ? installedAppStore.readRevisionYaml(existing.appId, existing.configVersion) : "";
        DeployTransaction.DeployRequest req = new DeployTransaction.DeployRequest(
                record.appId, record.displayName, record.sourceRepo, record.imageRef, record.imageDigest,
                record.deployMode, record.projectName, record.hostPort, record.guestPort, record.containerPort,
                record.dataDir, record.hasDatabase, composeYaml, existing != null, existing, prevYaml);
        DeployTransaction tx = new DeployTransaction(req);
        switchImagesSubTab(3);
        toast("正在事务化部署「" + record.displayName + "」（保留草稿直至健康检查通过）…");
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
                        GuestFiles.ProjectEntry e = files.importYaml(new ByteArrayInputStream(r.composeYaml.getBytes(StandardCharsets.UTF_8)), r.projectName);
                        editingProjectId = e.id; editingProjectName = e.name;
                        installedAppStore.recordInstallOrUpdate(r.appId, r.displayName, r.sourceRepo, r.imageRef, r.imageDigest,
                                r.deployType, r.projectName, r.hostPort, r.guestPort, r.containerPort, r.dataDir, r.hasDatabase, r.composeYaml);
                        installedAppStore.deleteDraft(r.appId);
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
                new AlertDialog.Builder(this, p.dialogTheme)
                        .setTitle(ok ? ("部署完成 · " + record.displayName) : ("部署失败并已回滚 · " + record.displayName))
                        .setMessage(msg.toString()).setPositiveButton("确定", null).show();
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
            try { installedAppStore.remove(record.appId); } catch (IOException ignored) {}
            if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
            toast(purge ? ("已彻底卸载「" + record.displayName + "」") : ("已卸载「" + record.displayName + "」（保留数据目录 " + record.dataDir + "）"));
            return;
        }
        if (!GuestService.canSend()) { toast("请先启动 Linux 虚拟机"); return; }
        if ("start".equals(action)) runInstalledAppCommand(record, "up -d", "启动 · " + record.displayName);
        else if ("stop".equals(action)) runInstalledAppCommand(record, "stop", "停止 · " + record.displayName);
        else if ("restart".equals(action)) runInstalledAppCommand(record, "restart", "重启 · " + record.displayName);
        else if ("update".equals(action)) updateInstalledApp(record);
    }

    /** v6.2 Pulls latest image, recreates containers, and records the new image digest + config revision for rollback. */
    private void updateInstalledApp(InstalledAppStore.AppRecord record) {
        String tok = GuestService.sessionToken;
        String safeName = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
        String title = "更新 · " + record.displayName;
        toast("正在更新「" + record.displayName + "」…");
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
                String curYaml = installedAppStore.readRevisionYaml(record.appId, record.configVersion);
                if (curYaml == null) curYaml = "";
                try {
                    installedAppStore.recordInstallOrUpdate(
                            record.appId, record.displayName, record.sourceRepo, record.imageRef, newDigest,
                            record.deployMode, record.projectName, record.hostPort, record.guestPort,
                            record.containerPort, record.dataDir, record.hasDatabase, curYaml);
                } catch (IOException ignored) { }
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
                ScrollView sv = new ScrollView(this);
                TextView tv = UiKit.mono(this, body, 11, p.terminalText);
                tv.setBackgroundColor(p.TERM);
                tv.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12));
                tv.setTextIsSelectable(true);
                sv.addView(tv);
                new AlertDialog.Builder(this, p.dialogTheme).setTitle(title).setView(sv).setPositiveButton("确定", null).show();
            });
        });
    }

    private void runInstalledAppCommand(InstalledAppStore.AppRecord record, String subCmd, String title) {
        String tok = GuestService.sessionToken;
        String safeName = record.projectName.replaceAll("[^a-zA-Z0-9_-]", "-");
        toast("正在执行：" + title + " …");
        bg.execute(() -> {
            String cmd = "docker compose -p " + safeName + " -f /persist/projects/" + safeName + "/compose.yml " + subCmd + " 2>&1";
            PtyClient.ExecResult er = PtyClient.exec(tok, cmd, 120000, null);
            ui.post(() -> {
                refreshContainers();
                if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
                String body = (er.output == null || er.output.trim().isEmpty()) ? (er.exitCode == 0 ? "操作完成" : "执行失败") : er.output;
                ScrollView sv = new ScrollView(this);
                TextView tv = UiKit.mono(this, body, 11, p.terminalText);
                tv.setBackgroundColor(p.TERM);
                tv.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12));
                tv.setTextIsSelectable(true);
                sv.addView(tv);
                new AlertDialog.Builder(this, p.dialogTheme).setTitle(title).setView(sv).setPositiveButton("确定", null).show();
            });
        });
    }

    private java.net.Proxy resolveAppHttpProxy() {
        String mode = prefs.getString("proxy_mode", "auto");
        if ("manual".equals(mode)) {
            String h = prefs.getString("proxy_host", "").trim();
            int port = prefs.getInt("proxy_port", 0);
            if (!h.isEmpty() && port > 0 && port <= 65535) {
                return new java.net.Proxy(java.net.Proxy.Type.HTTP, new java.net.InetSocketAddress(h, port));
            }
        }
        return null;
    }

    private void switchImagesSubTab(int sub) {
        imagesSubTab = sub;
        imgGitHubPane.setVisibility(sub == 0 ? View.VISIBLE : View.GONE);
        imgLocalPane.setVisibility(sub == 1 ? View.VISIBLE : View.GONE);
        imgCatalogPane.setVisibility(sub == 2 ? View.VISIBLE : View.GONE);
        if (imgAppsPane != null) imgAppsPane.setVisibility(sub == 3 ? View.VISIBLE : View.GONE);
        styleSegButton(imgSubGitHubBtn, sub == 0);
        styleSegButton(imgSubLocalBtn, sub == 1);
        styleSegButton(imgSubCatalogBtn, sub == 2);
        if (imgSubAppsBtn != null) styleSegButton(imgSubAppsBtn, sub == 3);
        if (sub == 3 && appDeployWizard != null) appDeployWizard.refreshInstalledApps();
    }

    private void refreshImages() {
        if (!GuestService.canSend()) { renderImages(); return; }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            List<DockerClient.ImageInfo> list = DockerClient.listImages(tok);
            ui.post(() -> {
                cachedImages = list;
                updateNavBadges();
                renderImages();
                renderCatalog();
            });
        });
    }

    private void renderImages() {
        localImagesList.removeAllViews();
        if (!GuestService.canSend()) {
            localImagesList.addView(UiKit.emptyState(this, p, "Docker 引擎未启动",
                    "启动引擎后可查看本地镜像、一键运行容器或拉取新镜像。", "启动引擎", v -> toggleEngine()));
            return;
        }
        if (cachedImages.isEmpty()) {
            localImagesList.addView(UiKit.emptyState(this, p, "本地暂无镜像",
                    "切换到「镜像商店与拉取」或导入离线 .tar 包。", "去镜像商店", v -> switchImagesSubTab(1)));
            return;
        }
        for (DockerClient.ImageInfo img : cachedImages) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(this, 10), p.EDGE, UiKit.dp(this, 1)));

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.addView(UiKit.text(this, img.ref(), 14, p.FG, true));
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setGravity(Gravity.CENTER_VERTICAL);
            meta.addView(UiKit.badge(this, img.size, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(this, 6));
            meta.addView(UiKit.badge(this, img.id, p.MUTED, UiKit.withAlpha(p.EDGE, 85)), UiKit.gapEnd(this, 8));
            meta.addView(UiKit.text(this, img.created, 11, p.MUTED, false));
            info.addView(meta, UiKit.gapTop(this, 6));
            card.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout acts = new LinearLayout(this);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            Button runBtn = UiKit.button(this, p, "▶ 运行", UiKit.BtnStyle.PRIMARY, true);
            runBtn.setOnClickListener(v -> showRunContainerDialog(img.ref(),
                    img.ref().contains("nginx") ? "/persist/www:/usr/share/nginx/html" : ""));
            acts.addView(runBtn, UiKit.gapEnd(this, 6));

            Button delBtn = UiKit.button(this, p, "删除", UiKit.BtnStyle.DANGER, true);
            delBtn.setOnClickListener(v -> new AlertDialog.Builder(this, p.dialogTheme)
                    .setTitle("删除镜像 " + img.ref() + "？")
                    .setPositiveButton("删除", (d, w) -> runDockerQuick("docker rmi " + DockerClient.shQuote(img.id), "已删除镜像"))
                    .setNegativeButton("取消", null).show());
            acts.addView(delBtn);

            card.addView(acts);
            localImagesList.addView(card, UiKit.gapTop(this, 8));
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
                catalogList.addView(UiKit.text(this, lastCat, 12, p.ACCENT, true), UiKit.gapTop(this, 10));
            }
            catalogList.addView(buildCatalogRow(item, localRefs.contains(item.ref)), UiKit.gapTop(this, 6));
        }
    }

    private View buildCatalogRow(OfficialCatalog.Item item, boolean cached) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(this, 7), p.EDGE, UiKit.dp(this, 1)));
        row.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 10));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(UiKit.mono(this, item.ref, 13, p.FG), UiKit.gapEnd(this, 8));
        if (cached) titleRow.addView(UiKit.badge(this, "已下载", p.ACCENT, UiKit.withAlpha(p.ACCENT, 34)));
        info.addView(titleRow);
        info.addView(UiKit.text(this, item.desc, 12, p.MUTED, false), UiKit.gapTop(this, 2));
        row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (cached) {
            Button runBtn = UiKit.button(this, p, "▶ 运行", UiKit.BtnStyle.PRIMARY, true);
            runBtn.setOnClickListener(v -> showRunContainerDialog(item.ref,
                    item.ref.contains("nginx") ? "/persist/www:/usr/share/nginx/html" : ""));
            row.addView(runBtn, UiKit.gapEnd(this, 6));
        }
        Button pullBtn = UiKit.button(this, p, cached ? "更新" : "拉取", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        pullBtn.setOnClickListener(v -> requestPullImage(item.ref));
        row.addView(pullBtn);
        return row;
    }

    private void searchDockerHub() {
        String q = pullInput.getText().toString().trim();
        if (q.isEmpty()) { toast("请输入要搜索的关键词"); return; }
        hubResultsList.removeAllViews();
        hubResultsList.addView(UiKit.text(this, "正在搜索 Docker Hub: " + q + " …", 12, p.MUTED, false));
        bg.execute(() -> {
            try {
                List<OfficialCatalog.Item> items = OfficialCatalog.searchDockerHub(q);
                ui.post(() -> {
                    hubResultsList.removeAllViews();
                    if (items.isEmpty()) {
                        hubResultsList.addView(UiKit.text(this, "未找到匹配镜像", 12, p.MUTED, false));
                        return;
                    }
                    hubResultsList.addView(UiKit.text(this, "Docker Hub 搜索结果（" + items.size() + "）", 12, p.INFO, true));
                    for (OfficialCatalog.Item it : items) {
                        hubResultsList.addView(buildCatalogRow(it, false), UiKit.gapTop(this, 6));
                    }
                });
            } catch (IOException e) {
                ui.post(() -> {
                    hubResultsList.removeAllViews();
                    hubResultsList.addView(UiKit.text(this, "搜索失败（请检查平板网络/代理）：" + e.getMessage(), 12, p.ERROR, false));
                });
            }
        });
    }

    private void requestPullImage(String ref) {
        if (!GuestService.canSend()) {
            new AlertDialog.Builder(this, p.dialogTheme)
                    .setTitle("Linux 虚拟机（UML）尚未启动")
                    .setMessage("拉取镜像 " + ref + " 需要在 Linux 虚拟机（UML）内部执行 docker pull（容器均运行在 UML 中）。请先启动 UML 虚拟机。")
                    .setPositiveButton("启动 UML 虚拟机", (d, w) -> toggleEngine())
                    .setNeutralButton("UML 网络与代理", (d, w) -> selectNav(NAV_SETTINGS))
                    .setNegativeButton("取消", null).show();
            return;
        }
        if (!GuestService.sessionOnline) {
            new AlertDialog.Builder(this, p.dialogTheme)
                    .setTitle("Linux 虚拟机（UML）为离线模式")
                    .setMessage("容器网络与代理统一由 UML 管理。请在「设置 → 网络与代理配置」中开启 UML 联网并重启虚拟机后再拉取 " + ref + "。")
                    .setPositiveButton("前往 UML 网络与代理", (d, w) -> selectNav(NAV_SETTINGS))
                    .setNegativeButton("取消", null).show();
            return;
        }
        openInTerminal("docker pull " + DockerClient.shQuote(ref));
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
            showRunContainerDialog("", mountSrc + ":/data:rw");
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
                mountBtn.setOnClickListener(v -> showRunContainerDialog("", fullPath + ":/data:rw"));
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
            mountVolBtn.setOnClickListener(view -> showRunContainerDialog("", v.name + ":/data:rw"));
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
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = buildPageHeader("设置", "Linux 虚拟机资源与启动、网络代理与加速源、数据盘快照、外观与安全");
        Button logsBtn = UiKit.button(this, p, "系统事件日志", UiKit.BtnStyle.SECONDARY, false);
        logsBtn.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder();
            for (String ev : GuestService.events) sb.append(ev).append('\n');
            showTextDialog("Linux 虚拟机事件日志", sb.length() == 0 ? "(暂无事件)" : sb.toString());
        });
        header.addView(logsBtn);
        page.addView(header);
        page.addView(UiKit.divider(this, p, false));

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 14), UiKit.dp(this, 18), UiKit.dp(this, 24));

        // Panel 0: Linux VM Resources & Startup Behavior
        LinearLayout vmPanel = UiKit.panel(this, p);
        vmPanel.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 12 : 6),
                UiKit.dp(this, 10), UiKit.withAlpha(p.ACCENT, 75), UiKit.dp(this, 1)));
        LinearLayout vmHead = new LinearLayout(this);
        vmHead.setOrientation(LinearLayout.HORIZONTAL);
        vmHead.setGravity(Gravity.CENTER_VERTICAL);
        vmHead.addView(UiKit.text(this, "Linux 虚拟机资源与启动（UML）", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        vmHead.addView(UiKit.badge(this, "高频核心配置", p.ACCENT, UiKit.withAlpha(p.ACCENT, 30)));
        vmPanel.addView(vmHead);
        vmResSummaryTv = UiKit.text(this, "", 12, p.MUTED, false);
        vmPanel.addView(vmResSummaryTv, UiKit.gapTop(this, 4));

        LinearLayout profileRow = new LinearLayout(this);
        profileRow.setOrientation(LinearLayout.HORIZONTAL);
        profileRow.setGravity(Gravity.CENTER_VERTICAL);
        profileRow.addView(UiKit.text(this, "资源档位：", 12, p.FG, true), UiKit.gapEnd(this, 8));
        ServerPolicy.ResourceProfile[] profiles = ServerPolicy.ResourceProfile.values();
        for (int i = 0; i < profiles.length; i++) {
            final ServerPolicy.ResourceProfile prof = profiles[i];
            Button pb = UiKit.button(this, p, prof.label, UiKit.BtnStyle.SECONDARY, true);
            pb.setOnClickListener(v -> {
                if (prof != ServerPolicy.ResourceProfile.CUSTOM) {
                    selectedCpus = prof.cpus;
                    selectedMemMb = prof.memMb;
                }
                updateVmResourceUi();
            });
            vmProfileBtns[i] = pb;
            profileRow.addView(pb, UiKit.gapEnd(this, 6));
        }
        vmPanel.addView(profileRow, UiKit.gapTop(this, 8));

        LinearLayout cpuRow = new LinearLayout(this);
        cpuRow.setOrientation(LinearLayout.HORIZONTAL);
        cpuRow.setGravity(Gravity.CENTER_VERTICAL);
        cpuRow.addView(UiKit.text(this, "CPU 核数：", 12, p.FG, true), UiKit.gapEnd(this, 8));
        int[] cpuVals = {1, 2, 4};
        for (int i = 0; i < 3; i++) {
            final int cv = cpuVals[i];
            Button cb = UiKit.button(this, p, cv + " 核", UiKit.BtnStyle.SECONDARY, true);
            cb.setOnClickListener(v -> { selectedCpus = cv; updateVmResourceUi(); });
            vmCpuBtns[i] = cb;
            cpuRow.addView(cb, UiKit.gapEnd(this, 6));
        }
        vmPanel.addView(cpuRow, UiKit.gapTop(this, 8));

        LinearLayout memRow = new LinearLayout(this);
        memRow.setOrientation(LinearLayout.HORIZONTAL);
        memRow.setGravity(Gravity.CENTER_VERTICAL);
        memRow.addView(UiKit.text(this, "内存大小：", 12, p.FG, true), UiKit.gapEnd(this, 8));
        int[] memVals = {512, 768, 1024};
        for (int i = 0; i < 3; i++) {
            final int mv = memVals[i];
            Button mb = UiKit.button(this, p, mv + " MiB", UiKit.BtnStyle.SECONDARY, true);
            mb.setOnClickListener(v -> { selectedMemMb = mv; updateVmResourceUi(); });
            vmMemBtns[i] = mb;
            memRow.addView(mb, UiKit.gapEnd(this, 6));
        }
        vmPanel.addView(memRow, UiKit.gapTop(this, 8));

        autoComposeCheck = new CheckBox(this);
        autoComposeCheck.setText("开机自动部署默认 Compose 项目（关闭则仅启动 Linux + Docker + 终端，更快更干净）");
        autoComposeCheck.setTextColor(p.FG);
        vmPanel.addView(autoComposeCheck, UiKit.gapTop(this, 8));

        Button saveVmBtn = UiKit.button(this, p, "保存资源配置", UiKit.BtnStyle.PRIMARY, true);
        saveVmBtn.setOnClickListener(v -> saveVmResourceSettings());
        LinearLayout.LayoutParams vblp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vblp.topMargin = UiKit.dp(this, 8);
        vmPanel.addView(saveVmBtn, vblp);
        body.addView(vmPanel);

        // Panel 1: Network & Proxy
        LinearLayout netPanel = UiKit.panel(this, p);
        LinearLayout netHead = new LinearLayout(this);
        netHead.setOrientation(LinearLayout.HORIZONTAL);
        netHead.setGravity(Gravity.CENTER_VERTICAL);
        netHead.addView(UiKit.text(this, "网络与镜像加速", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        netHead.addView(UiKit.badge(this, "联网与代理", p.INFO, UiKit.withAlpha(p.INFO, 30)));
        netPanel.addView(netHead);
        netSummaryTv = UiKit.text(this, "", 12, p.MUTED, false);
        netPanel.addView(netSummaryTv, UiKit.gapTop(this, 4));

        onlineCheck = new CheckBox(this);
        onlineCheck.setText("允许 Linux 客体联网（修改后需重启 Linux 生效）");
        onlineCheck.setTextColor(p.FG);
        netPanel.addView(onlineCheck, UiKit.gapTop(this, 8));

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] mLabels = {"自动(系统)", "手动代理", "直连(无代理)"};
        String[] mVals = {"auto", "manual", "none"};
        for (int i = 0; i < 3; i++) {
            final String mv = mVals[i];
            Button mb = UiKit.button(this, p, mLabels[i], UiKit.BtnStyle.SECONDARY, true);
            mb.setOnClickListener(v -> { selectedProxyMode = mv; updateProxyModeUi(); });
            proxyModeBtns[i] = mb;
            modeRow.addView(mb, UiKit.gapEnd(this, 6));
        }
        netPanel.addView(modeRow, UiKit.gapTop(this, 8));

        manualProxyRow = new LinearLayout(this);
        manualProxyRow.setOrientation(LinearLayout.HORIZONTAL);
        manualProxyRow.setGravity(Gravity.CENTER_VERTICAL);
        proxyHostInput = UiKit.input(this, p, "代理主机 (127.0.0.1)", true);
        manualProxyRow.addView(proxyHostInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f));
        proxyPortInput = UiKit.input(this, p, "端口 (7890)", true);
        proxyPortInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams portLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f);
        portLp.setMarginStart(UiKit.dp(this, 6));
        manualProxyRow.addView(proxyPortInput, portLp);

        Button clashBtn = UiKit.button(this, p, "Clash 7890", UiKit.BtnStyle.SECONDARY, true);
        clashBtn.setOnClickListener(v -> { proxyHostInput.setText("127.0.0.1"); proxyPortInput.setText("7890"); });
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ml.setMarginStart(UiKit.dp(this, 6));
        manualProxyRow.addView(clashBtn, ml);

        Button testProxyBtn = UiKit.button(this, p, "测试代理", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        testProxyBtn.setOnClickListener(v -> testProxyConnectivity());
        manualProxyRow.addView(testProxyBtn, ml);
        netPanel.addView(manualProxyRow, UiKit.gapTop(this, 8));

        netPanel.addView(UiKit.text(this, "Docker 镜像加速源（可选，写入 daemon.json）", 12, p.MUTED, false), UiKit.gapTop(this, 10));
        LinearLayout mirrorRow = new LinearLayout(this);
        mirrorRow.setOrientation(LinearLayout.HORIZONTAL);
        mirrorInput = UiKit.input(this, p, "例如 https://docker.m.daocloud.io", true);
        mirrorRow.addView(mirrorInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button testMirrorBtn = UiKit.button(this, p, "测试", UiKit.BtnStyle.SECONDARY, true);
        testMirrorBtn.setOnClickListener(v -> testMirrorConnectivity());
        mirrorRow.addView(testMirrorBtn, ml);
        Button saveNetBtn = UiKit.button(this, p, "保存配置", UiKit.BtnStyle.PRIMARY, true);
        saveNetBtn.setOnClickListener(v -> saveNetworkSettings());
        mirrorRow.addView(saveNetBtn, ml);
        netPanel.addView(mirrorRow, UiKit.gapTop(this, 4));
        body.addView(netPanel, UiKit.gapTop(this, 12));

        // Panel 1.5: Dynamic Port Forwarding & HTTP Health (1.3)
        portForwardUi = new PortForwardUi(this, p, portStore, bg, ui, null);
        body.addView(portForwardUi.buildPanel(), UiKit.gapTop(this, 12));

        // Panel 2: Disk Expansion, Snapshot & Full Environment Backup (1.4)
        LinearLayout snapPanel = UiKit.panel(this, p);
        snapPanel.addView(UiKit.text(this, "数据盘扩容、快照与完整环境备份（1.4 安全机制）", 15, p.FG, true));
        snapPanel.addView(UiKit.text(this, "• 离线扩容：仅扩不缩（2–16 GiB），先在隔离副本执行 e2fsck + resize2fs + 只读校验后再原子切换并保留撤销副本\n• 完整环境导出/导入：兼容旧 2 GiB 与新可变容量备份包（含全部 Compose 项目、设置与 SHA-256 清单，不含会话令牌）", 11, p.MUTED, false), UiKit.gapTop(this, 4));
        diskExpandUi = new DiskExpandUi(this, p, files, bg, ui, () -> { updateSettingsSummary(); refreshDiagnostics(); });
        snapPanel.addView(diskExpandUi.buildSection(), UiKit.gapTop(this, 4));
        snapshotInfoTv = UiKit.text(this, "", 12, p.MUTED, false);
        snapPanel.addView(snapshotInfoTv, UiKit.gapTop(this, 8));
        LinearLayout snapRow = new LinearLayout(this);
        snapRow.setOrientation(LinearLayout.HORIZONTAL);
        snapCreateBtn = UiKit.button(this, p, "创建快照", UiKit.BtnStyle.SECONDARY, true);
        snapCreateBtn.setOnClickListener(v -> runSnapshot(false));
        snapRow.addView(snapCreateBtn, UiKit.gapEnd(this, 6));
        snapRestoreBtn = UiKit.button(this, p, "恢复快照", UiKit.BtnStyle.DANGER, true);
        snapRestoreBtn.setOnClickListener(v -> runSnapshot(true));
        snapRow.addView(snapRestoreBtn, UiKit.gapEnd(this, 10));
        backupExportBtn = UiKit.button(this, p, "导出完整环境 (.zip)", UiKit.BtnStyle.PRIMARY, true);
        backupExportBtn.setOnClickListener(v -> startFullBackupExport());
        snapRow.addView(backupExportBtn, UiKit.gapEnd(this, 6));
        backupImportBtn = UiKit.button(this, p, "导入完整环境 (.zip)", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        backupImportBtn.setOnClickListener(v -> startFullBackupImport());
        snapRow.addView(backupImportBtn);
        snapPanel.addView(snapRow, UiKit.gapTop(this, 8));
        globalUndoInfoTv = UiKit.text(this, "", 11, p.MUTED, false);
        snapPanel.addView(globalUndoInfoTv, UiKit.gapTop(this, 6));
        LinearLayout undoRow = new LinearLayout(this);
        undoRow.setOrientation(LinearLayout.HORIZONTAL);
        globalUndoRollbackBtn = UiKit.button(this, p, "回退上次全局恢复", UiKit.BtnStyle.DANGER, true);
        globalUndoRollbackBtn.setOnClickListener(v -> confirmRollbackGlobalUndo());
        undoRow.addView(globalUndoRollbackBtn, UiKit.gapEnd(this, 6));
        globalUndoClearBtn = UiKit.button(this, p, "清理全局撤销副本", UiKit.BtnStyle.SECONDARY, true);
        globalUndoClearBtn.setOnClickListener(v -> confirmClearGlobalUndo());
        undoRow.addView(globalUndoClearBtn);
        snapPanel.addView(undoRow, UiKit.gapTop(this, 4));
        body.addView(snapPanel, UiKit.gapTop(this, 12));

        // Panel 2.5: Background Keep-Alive, Recovery & Optional Boot Autostart (1.5)
        recoveryUi = new RecoveryUi(this, p, files, bg, ui, () -> { updateSettingsSummary(); refreshDiagnostics(); });
        body.addView(recoveryUi.buildSection(), UiKit.gapTop(this, 12));

        // Panel 2.6: Unattended Remote Alert Webhook (v6.4)
        body.addView(buildWebhookAlertPanel(), UiKit.gapTop(this, 12));

        // Panel 3: Theme, UI Mode, Security & Diagnostics (v6.0)
        LinearLayout appPanel = UiKit.panel(this, p);
        appPanel.addView(UiKit.text(this, "外观、界面模式、隐私与诊断（v6.0）", 15, p.FG, true));
        LinearLayout uiModeRow = new LinearLayout(this);
        uiModeRow.setOrientation(LinearLayout.HORIZONTAL);
        uiModeRow.setGravity(Gravity.CENTER_VERTICAL);
        uiModeRow.addView(UiKit.text(this, "界面模式：", 12, p.FG, true), UiKit.gapEnd(this, 8));
        ProductExperience.UiMode curUiMode = ProductExperience.UiMode.fromId(prefs.getString("ui_mode", "pro"));
        for (ProductExperience.UiMode um : ProductExperience.UiMode.values()) {
            boolean sel = um == curUiMode;
            Button umb = UiKit.button(this, p, um.label, sel ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.SECONDARY, true);
            umb.setOnClickListener(v -> {
                prefs.edit().putString("ui_mode", um.id).apply();
                applyUiModeToNav();
                toast("已切换为" + um.label + "（" + um.summary + "）");
                recreate();
            });
            uiModeRow.addView(umb, UiKit.gapEnd(this, 6));
        }
        Button guideBtn = UiKit.button(this, p, "使用向导与能力状态", UiKit.BtnStyle.SECONDARY, true);
        guideBtn.setOnClickListener(v -> showOnboardingGuideDialog());
        uiModeRow.addView(guideBtn);
        appPanel.addView(uiModeRow, UiKit.gapTop(this, 8));

        LinearLayout themeRow = new LinearLayout(this);
        themeRow.setOrientation(LinearLayout.HORIZONTAL);
        String curTheme = prefs.getString("theme", "light");
        String[][] themes = {{"明亮", "light"}, {"深色", "dark"}, {"跟随系统", "system"}};
        for (String[] t : themes) {
            boolean sel = curTheme.equals(t[1]);
            Button tb = UiKit.button(this, p, t[0], sel ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.SECONDARY, true);
            tb.setOnClickListener(v -> { prefs.edit().putString("theme", t[1]).apply(); recreate(); });
            themeRow.addView(tb, UiKit.gapEnd(this, 6));
        }
        Button secBtn = UiKit.button(this, p, "临时允许截图", UiKit.BtnStyle.SECONDARY, true);
        secBtn.setOnClickListener(v -> {
            if (tempScreenVisible) {
                tempScreenVisible = false;
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                secBtn.setText("临时允许截图");
                toast("已恢复防截图保护");
            } else {
                tempScreenVisible = true;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                secBtn.setText("恢复防截图");
                toast("已临时允许截图（离开应用自动恢复）");
            }
        });
        themeRow.addView(secBtn);
        appPanel.addView(themeRow, UiKit.gapTop(this, 8));

        LinearLayout diagActRow = new LinearLayout(this);
        diagActRow.setOrientation(LinearLayout.HORIZONTAL);
        Button viewDiagBtn = UiKit.button(this, p, "查看脱敏诊断", UiKit.BtnStyle.SECONDARY, true);
        viewDiagBtn.setOnClickListener(v -> showRedactedDiagnostics(false));
        diagActRow.addView(viewDiagBtn, UiKit.gapEnd(this, 8));
        Button copyDiagBtn = UiKit.button(this, p, "复制脱敏诊断报告", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        copyDiagBtn.setOnClickListener(v -> showRedactedDiagnostics(true));
        diagActRow.addView(copyDiagBtn);
        appPanel.addView(diagActRow, UiKit.gapTop(this, 8));

        diagTv = UiKit.mono(this, "正在检查…", 11, p.MUTED);
        appPanel.addView(diagTv, UiKit.gapTop(this, 10));
        body.addView(appPanel, UiKit.gapTop(this, 12));

        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void loadSettingsState() {
        selectedCpus = GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2));
        selectedMemMb = GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512));
        autoComposeCheck.setChecked(prefs.getBoolean("auto_compose", false));
        updateVmResourceUi();

        onlineCheck.setChecked(prefs.getBoolean("online", false));
        selectedProxyMode = prefs.getString("proxy_mode", "auto");
        proxyHostInput.setText(prefs.getString("proxy_host", "127.0.0.1"));
        int pt = prefs.getInt("proxy_port", 7890);
        proxyPortInput.setText(pt > 0 ? String.valueOf(pt) : "");
        mirrorInput.setText(prefs.getString("registry_mirror", ""));
        updateProxyModeUi();
        updateSettingsSummary();
    }

    private void updateVmResourceUi() {
        int[] cpuVals = {1, 2, 4};
        int[] memVals = {512, 768, 1024};
        ServerPolicy.ResourceProfile matched = ServerPolicy.ResourceProfile.match(selectedCpus, selectedMemMb);
        ServerPolicy.ResourceProfile[] profiles = ServerPolicy.ResourceProfile.values();
        for (int i = 0; i < profiles.length; i++) {
            if (vmProfileBtns[i] != null) styleSegButton(vmProfileBtns[i], profiles[i] == matched);
        }
        for (int i = 0; i < 3; i++) styleSegButton(vmCpuBtns[i], cpuVals[i] == selectedCpus);
        for (int i = 0; i < 3; i++) styleSegButton(vmMemBtns[i], memVals[i] == selectedMemMb);
    }

    private void saveVmResourceSettings() {
        prefs.edit()
                .putInt("vm_cpus", selectedCpus)
                .putInt("vm_mem_mb", selectedMemMb)
                .putBoolean("auto_compose", autoComposeCheck.isChecked())
                .apply();
        updateSettingsSummary();
        syncEngineUi();
        toast("Linux 资源配置已保存（重启 Linux 后生效）");
    }

    private void updateProxyModeUi() {
        String[] mVals = {"auto", "manual", "none"};
        for (int i = 0; i < 3; i++) styleSegButton(proxyModeBtns[i], mVals[i].equals(selectedProxyMode));
        manualProxyRow.setVisibility("manual".equals(selectedProxyMode) ? View.VISIBLE : View.GONE);
    }

    private void updateSettingsSummary() {
        int cpus = GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2));
        int mem = GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512));
        boolean ac = prefs.getBoolean("auto_compose", false);
        ServerPolicy.ResourceProfile prof = ServerPolicy.ResourceProfile.match(cpus, mem);
        vmResSummaryTv.setText("当前档位：" + prof.label + "（" + cpus + " 核 / " + mem + " MiB） · 开机自动部署 Compose=" + (ac ? "开启" : "关闭"));
        InstanceContext actCtx = activeInstanceContext();
        if (brandSpecTv != null) brandSpecTv.setText("ARM64 UML · " + actCtx.cpus + " 核 / " + actCtx.memMb + " MiB");
        boolean on = prefs.getBoolean("online", false);
        String mode = prefs.getString("proxy_mode", "auto");
        String ms = "manual".equals(mode) ? "手动代理" : ("none".equals(mode) ? "直连" : "跟随系统");
        netSummaryTv.setText("当前配置：" + (on ? "联网" : "离线") + " · 代理=" + ms);
        snapshotInfoTv.setText(files.hasSnapshot() ? "已有本地 " + GuestFiles.formatDiskSize(files.snapshotDiskSize()) + " 数据盘快照（停机后可恢复）" : "暂无快照（停机后可创建）");
        syncGlobalActionButtons();
        if (diskExpandUi != null) diskExpandUi.refresh();
        if (recoveryUi != null) recoveryUi.refresh();
        if (diagTv != null) diagTv.setText("六维健康状态：" + GuestService.health.summaryBadgeText());
    }

    private void saveNetworkSettings() {
        String host = proxyHostInput.getText().toString().trim();
        int port = 0;
        try { port = Integer.parseInt(proxyPortInput.getText().toString().trim()); } catch (NumberFormatException ignored) {}
        String mirror = mirrorInput.getText().toString().trim();
        if (!mirror.isEmpty() && !mirror.matches("https?://[A-Za-z0-9.:-]+/?")) {
            toast("镜像加速源格式无效，需以 http:// 或 https:// 开头");
            return;
        }
        prefs.edit()
                .putBoolean("online", onlineCheck.isChecked())
                .putString("proxy_mode", selectedProxyMode)
                .putString("proxy_host", host)
                .putInt("proxy_port", port)
                .putString("registry_mirror", mirror)
                .apply();
        updateSettingsSummary();
        syncEngineUi();
        toast("网络配置已保存（重启 Linux 后生效）");
    }

    private void testProxyConnectivity() {
        String host = proxyHostInput.getText().toString().trim();
        int port;
        try { port = Integer.parseInt(proxyPortInput.getText().toString().trim()); }
        catch (NumberFormatException e) { toast("端口无效"); return; }
        if (host.isEmpty() || port <= 0 || port > 65535) { toast("请先填写有效的代理主机和端口"); return; }
        toast("正在测试 " + host + ":" + port + " …");
        bg.execute(() -> {
            long t0 = System.currentTimeMillis();
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 3000);
                long dt = System.currentTimeMillis() - t0;
                ui.post(() -> toast("代理连通 (" + dt + " ms)"));
            } catch (IOException e) {
                ui.post(() -> toast("代理不可达: " + e.getMessage()));
            }
        });
    }

    private void testMirrorConnectivity() {
        String raw = mirrorInput.getText().toString().trim();
        if (!raw.matches("https?://[A-Za-z0-9.:-]+/?")) { toast("请填写有效的镜像加速源 URL"); return; }
        String base = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        toast("正在测试加速源…");
        bg.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                HttpURLConnection c = (HttpURLConnection) new java.net.URL(base + "/v2/").openConnection();
                c.setRequestMethod("HEAD");
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                int code = c.getResponseCode();
                c.disconnect();
                long dt = System.currentTimeMillis() - t0;
                ui.post(() -> toast("加速源响应 HTTP " + code + " (" + dt + " ms)"));
            } catch (IOException e) {
                ui.post(() -> toast("加速源不可达: " + e.getMessage()));
            }
        });
    }

    private void runSnapshot(boolean restore) {
        if (!GuestService.idle()) { toast("请先停止引擎后再操作快照"); return; }
        toast(restore ? "正在恢复 2 GiB 快照…" : "正在创建 2 GiB 快照…");
        bg.execute(() -> {
            try {
                if (restore) files.restoreSnapshot(); else files.snapshot();
                ui.post(() -> { toast(restore ? "快照恢复完成" : "快照创建完成"); updateSettingsSummary(); });
            } catch (IOException e) {
                ui.post(() -> toast("快照操作失败: " + e.getMessage()));
            }
        });
    }

    private void refreshDiagnostics() {
        bg.execute(() -> {
            StatusCheck sc = new StatusCheck(this, files);
            ui.post(() -> diagTv.setText("SELinux: " + sc.security + "\n端口 39488: " + sc.port + "\n" + sc.storage));
        });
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

    private LinearLayout buildPageHeader(String title, String subtitle) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(p.CARD);
        bar.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 10), UiKit.dp(this, 16), UiKit.dp(this, 10));

        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        tcol.addView(UiKit.text(this, title, 17, p.FG, true));
        tcol.addView(UiKit.text(this, subtitle, 11, p.MUTED, false));
        bar.addView(tcol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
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
        ScrollView sv = new ScrollView(this);
        TextView tv = UiKit.mono(this, body == null ? "" : body, 11, p.FG);
        tv.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 12), UiKit.dp(this, 16), UiKit.dp(this, 12));
        tv.setTextIsSelectable(true);
        sv.addView(tv);
        new AlertDialog.Builder(this, p.dialogTheme).setTitle(title).setView(sv).setPositiveButton("确定", null).show();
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
        loadComposeState();
        if (diskExpandUi != null) diskExpandUi.refresh();
        if (recoveryUi != null) recoveryUi.refresh();
        if (appDeployWizard != null) appDeployWizard.refreshInstalledApps();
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
    private void refreshGlobalUndoUi(boolean vmStopped) { backupUi().refreshGlobalUndoUi(globalUndoInfoTv, globalUndoRollbackBtn, globalUndoClearBtn, vmStopped); }
    private void confirmRollbackGlobalUndo() { backupUi().confirmRollbackGlobalUndo(); }
    private void confirmClearGlobalUndo() { backupUi().confirmClearGlobalUndo(); }

    private LinearLayout buildWebhookAlertPanel() {
        LinearLayout card = UiKit.panel(this, p);
        card.addView(UiKit.text(this, "无人值守远程告警 Webhook（v6.4）", 15, p.FG, true));
        card.addView(UiKit.text(this, "支持飞书、钉钉、Bark 与通用 JSON Webhook。当看门狗检测到 PTY 心跳连续 3 次超时、电池高温（≥48°C）或宿主内存告急时自动推送（内置 15 分钟冷却防刷屏）。", 11, p.MUTED, false), UiKit.gapTop(this, 4));
        TextView statusTv = UiKit.text(this, "", 12, p.ACCENT, false);
        card.addView(statusTv, UiKit.gapTop(this, 6));
        CheckBox enCheck = new CheckBox(this);
        enCheck.setText("启用看门狗远程 Webhook 告警");
        enCheck.setTextColor(p.FG);
        enCheck.setChecked(prefs.getBoolean("webhook_enabled", false));
        card.addView(enCheck, UiKit.gapTop(this, 4));
        EditText urlInput = UiKit.input(this, p, "输入完整 Webhook 地址（留空保持当前配置）", false);
        card.addView(urlInput, UiKit.gapTop(this, 4));
        Runnable refreshStatus = () -> {
            String saved = prefs.getString("webhook_url", "");
            boolean en = prefs.getBoolean("webhook_enabled", false);
            statusTv.setText("当前状态：" + (en ? "已启用" : "未启用") + " · " + WebhookNotifier.maskUrl(saved));
        };
        refreshStatus.run();
        enCheck.setOnCheckedChangeListener((b, c) -> {
            prefs.edit().putBoolean("webhook_enabled", c).apply();
            refreshStatus.run();
        });
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button saveBtn = UiKit.button(this, p, "保存地址", UiKit.BtnStyle.PRIMARY, true);
        saveBtn.setOnClickListener(v -> {
            String u = urlInput.getText().toString().trim();
            if (!WebhookNotifier.isValidWebhookUrl(u)) {
                toast("请输入有效的 http/https Webhook 地址");
                return;
            }
            prefs.edit().putString("webhook_url", u).putBoolean("webhook_enabled", true).apply();
            enCheck.setChecked(true);
            urlInput.setText("");
            refreshStatus.run();
            toast("Webhook 地址已保存（已脱敏存储展示）");
        });
        row.addView(saveBtn, UiKit.gapEnd(this, 6));
        Button testBtn = UiKit.button(this, p, "发送测试告警", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        testBtn.setOnClickListener(v -> {
            String u = urlInput.getText().toString().trim();
            if (u.isEmpty()) u = prefs.getString("webhook_url", "").trim();
            if (!WebhookNotifier.isValidWebhookUrl(u)) {
                toast("请先输入并保存有效的 Webhook 地址");
                return;
            }
            final String targetUrl = u;
            toast("正在发送测试 Webhook 告警…");
            bg.execute(() -> {
                WebhookNotifier.SendResult res = WebhookNotifier.send(targetUrl,
                        "U39 Linux 测试告警",
                        "来自优学派 U39 Linux 管理器 v" + appVersionName() + " 的连通性测试消息。",
                        "INFO", 8000);
                ui.post(() -> toast(res.summary));
            });
        });
        row.addView(testBtn, UiKit.gapEnd(this, 6));
        Button clearBtn = UiKit.button(this, p, "清除", UiKit.BtnStyle.SECONDARY, true);
        clearBtn.setOnClickListener(v -> {
            prefs.edit().remove("webhook_url").putBoolean("webhook_enabled", false).apply();
            enCheck.setChecked(false);
            urlInput.setText("");
            refreshStatus.run();
            toast("已清除 Webhook 配置");
        });
        row.addView(clearBtn);
        card.addView(row, UiKit.gapTop(this, 8));
        return card;
    }

    private Map<String, String> collectBackupSettings() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("vm_cpus", String.valueOf(prefs.getInt("vm_cpus", 2)));
        m.put("vm_mem_mb", String.valueOf(prefs.getInt("vm_mem_mb", 512)));
        m.put("auto_compose", String.valueOf(prefs.getBoolean("auto_compose", false)));
        m.put("online", String.valueOf(prefs.getBoolean("online", false)));
        m.put("proxy_mode", prefs.getString("proxy_mode", "auto"));
        m.put("proxy_host", prefs.getString("proxy_host", "127.0.0.1"));
        m.put("proxy_port", String.valueOf(prefs.getInt("proxy_port", 7890)));
        m.put("registry_mirror", prefs.getString("registry_mirror", ""));
        m.put("theme_mode", prefs.getString("theme", "light"));
        return m;
    }

    private void applyRestoredSettings(Map<String, String> m) {
        if (m == null || m.isEmpty()) return;
        SharedPreferences.Editor ed = prefs.edit();
        try { if (m.containsKey("vm_cpus")) ed.putInt("vm_cpus", GuestFiles.sanitizeCpus(Integer.parseInt(m.get("vm_cpus")))); } catch (NumberFormatException ignored) {}
        try { if (m.containsKey("vm_mem_mb")) ed.putInt("vm_mem_mb", GuestFiles.sanitizeMemMb(Integer.parseInt(m.get("vm_mem_mb")))); } catch (NumberFormatException ignored) {}
        if (m.containsKey("auto_compose")) ed.putBoolean("auto_compose", Boolean.parseBoolean(m.get("auto_compose")));
        if (m.containsKey("online")) ed.putBoolean("online", Boolean.parseBoolean(m.get("online")));
        if (m.containsKey("proxy_mode")) ed.putString("proxy_mode", m.get("proxy_mode"));
        if (m.containsKey("proxy_host")) ed.putString("proxy_host", m.get("proxy_host"));
        try { if (m.containsKey("proxy_port")) ed.putInt("proxy_port", Integer.parseInt(m.get("proxy_port"))); } catch (NumberFormatException ignored) {}
        if (m.containsKey("registry_mirror")) ed.putString("registry_mirror", m.get("registry_mirror"));
        if (m.containsKey("theme_mode")) ed.putString("theme", m.get("theme_mode"));
        ed.apply();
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
                    ui.post(() -> {
                        editingProjectId = e.id;
                        editingProjectName = e.name;
                        loadComposeState();
                        toast("已导入 Compose: " + e.name);
                    });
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
        bg.execute(() -> {
            String devSummary = android.os.Build.MODEL + " · Android " + android.os.Build.VERSION.RELEASE
                    + " (API " + android.os.Build.VERSION.SDK_INT + ") · " + android.os.Build.SUPPORTED_ABIS[0];
            String se = DiagnosticsReport.readSelinuxMode();
            StringBuilder evSb = new StringBuilder();
            synchronized (GuestService.events) {
                for (String ev : GuestService.events) evSb.append(ev).append('\n');
            }
            String report = DiagnosticsReport.build(
                    appVersionName(), appVersionCode(), devSummary, se,
                    prefs.getBoolean("online", false), prefs.getBoolean("auto_compose", false),
                    GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2)),
                    GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512)),
                    getFilesDir(), GuestService.health, portStore, evSb.toString());
            ui.post(() -> {
                if (copyToClipboard) {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39_diagnostics", report));
                    toast("已复制脱敏诊断报告到剪贴板");
                } else {
                    showTextDialog("脱敏诊断报告（v" + appVersionName() + "）", report);
                }
            });
        });
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
