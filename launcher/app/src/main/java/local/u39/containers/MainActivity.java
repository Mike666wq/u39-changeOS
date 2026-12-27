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
    private static final int REQ_FILE_UPLOAD = 106;
    private static final int REQ_FILE_DOWNLOAD = 107;
    static final int REQ_HOME_GATEWAY_VPN = 108;
    private static final int REQ_NOTES_FILE_CHOOSER = 109;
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
    private static final int NAV_REMOTE = 10;
    private static final int NAV_LAB = 11;
    private static final int NAV_NOTES = 12;
    private static final String PREF_SIDEBAR_COLLAPSED = "shell_sidebar_collapsed";
    private static final String PREF_NOTES_AUTO_IMMERSIVE = "notes_auto_immersive";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newCachedThreadPool();

    private ThemePalette p;
    private GuestFiles files;
    private SharedPreferences prefs;
    private RootManager.StateController rootController;

    private int activeNav = NAV_OVERVIEW;
    private WorkspaceNav.Workspace activeWorkspace = WorkspaceNav.Workspace.DASHBOARD;
    private final int[] wsSubTabMemory = new int[WorkspaceNav.Workspace.values().length];
    private String activeClusterNodeId = Arm64BuildWorkflow.LOCAL_NODE_ID;

    // v7.0-M1 macOS Cloud-Ops 5-Workspace Shell + Bottom Ops Bar + InspectorDrawer
    private FrameLayout activityRoot;
    private LinearLayout rootLayout, rightColumn, workspaceToolbar, opsStatusBar, bottomTabBar;
    private View sidebarView, sidebarDivider, topCompactBar, workspaceToolbarDivider;
    private FrameLayout contentHost, workspaceSegmentHost;
    private TextView workspaceTitleTv, opsStatusTv, opsStatusRightTv;
    private View opsStatusDot;
    private Button clusterTargetPillBtn, sidebarClusterBtn, topClusterBtn;
    private InspectorDrawer inspectorDrawer;
    private OpsAgentConfigStore opsAgentConfigStore;
    private McpServerStore mcpServerStore;
    private OpsAgentEngine opsAgentEngine;
    private OpsAgentOverlay opsAgentOverlay;
    private final LinearLayout[] wsNavItems = new LinearLayout[WorkspaceNav.Workspace.values().length];
    private final ImageView[] wsNavIcons = new ImageView[WorkspaceNav.Workspace.values().length];
    private final TextView[] wsNavLabels = new TextView[WorkspaceNav.Workspace.values().length];
    private final TextView[] wsNavBadges = new TextView[WorkspaceNav.Workspace.values().length];
    private final LinearLayout[] wsBottomTabs = new LinearLayout[WorkspaceNav.Workspace.values().length];
    private final ImageView[] wsBottomIcons = new ImageView[WorkspaceNav.Workspace.values().length];
    private final TextView[] wsBottomLabels = new TextView[WorkspaceNav.Workspace.values().length];
    private View engineDot, topEngineDot;
    private TextView brandSpecTv, engineStatusTv, engineSubTv, topEngineStatusTv;
    private Button engineToggleBtn, topEngineToggleBtn;
    private Button sidebarCollapseBtn;
    private View sidebarBrandDetails;
    private View sidebarDockDetails;
    private View sidebarMiniDock;
    private View sidebarMiniEngineDot;
    private final List<TextView> sidebarGroupHeaders = new ArrayList<>();

    // Pages
    private final View[] pages = new View[13];

    // v7.0-M3 Compute & Containers Hub (Containers + Compose + Images/Apps + InspectorDrawer)
    private ComputeHubUi computeHubUi;
    private RemoteClusterUi remoteClusterUi;
    private LabHubUi labHubUi;
    private NotesWebUi notesWebUi;
    private final ClusterStateStore clusterStateStore = new ClusterStateStore();
    private final Runnable clusterStateListener = () -> ui.post(this::onClusterStateChanged);
    private SshCredentialVault sshCredentialVault;
    private InstalledAppStore installedAppStore;
    private PortForwardStore portStore;

    // v7.0.0 Infra & Storage Hub (Finder-style /persist + Docker Named Volumes)
    private InfraHubUi infraHubUi;

    // Overview, Network, Terminal, Monitor & Instances/Cross-Env pages (1.6 / 1.7 / 2.0 / 2.6 / 2.9)
    private OverviewUi overviewUi;
    private NetworkCenterUi networkCenterUi;
    private TerminalTabsUi terminalTabsUi;
    private MonitorUi monitorUi;
    private InstanceHubUi instanceHubUi;

    // Settings page (v7.0-M2 macOS dual-pane SettingsHubUi)
    private SettingsHubUi settingsHubUi;
    private boolean tempScreenVisible;
    private boolean labWallboardActive = false;
    private boolean userSidebarCollapsed = false;
    private boolean notesImmersiveActive = false;
    private boolean allowWorkspaceToolbar = true;
    private ShellChromePolicy.SidebarMode currentSidebarMode = ShellChromePolicy.SidebarMode.EXPANDED;

    private boolean lastReadyState;
    private BackupUiController backupUiController;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        userSidebarCollapsed = prefs.getBoolean(PREF_SIDEBAR_COLLAPSED, false);
        ContainerRuntime.setActiveEngine(ContainerRuntime.Engine.fromId(
                prefs.getString("container_runtime_engine", "docker")));
        p = new ThemePalette(prefs.getString("theme", "dark"), getResources().getConfiguration());
        files = GuestFiles.forActiveInstance(getFilesDir(), new File(getApplicationInfo().nativeLibraryDir),
                prefs.getInt("vm_cpus", 2), prefs.getInt("vm_mem_mb", 512));
        installedAppStore = new InstalledAppStore(files.instanceDir);
        portStore = new PortForwardStore(files.instanceDir);
        sshCredentialVault = new SshCredentialVault(this);
        HomeGatewayManager.shared().init(this, files.home);
        RemoteAdbManager.shared().init(this, files.home);
        NativeSshManager.initShared(files.home, nodeId -> sshCredentialVault != null ? sshCredentialVault.getPassword(nodeId) : null);
        activeClusterNodeId = prefs.getString(ClusterContext.PREF_ACTIVE_NODE_ID, Arm64BuildWorkflow.LOCAL_NODE_ID);
        ClusterContext.setJumpNodeResolver(nodeId -> {
            if (files == null || nodeId == null || nodeId.trim().isEmpty()) return null;
            String jumpId = "";
            if (nodeId.startsWith(LabStore.LAB_ID_PREFIX)) {
                LabStore.LabHost lh = new LabStore(files.home).getHost(nodeId);
                if (lh != null) jumpId = lh.jumpNodeId;
            } else {
                NodeExtrasStore.NodeExtras ex = new NodeExtrasStore(files.home).get(nodeId);
                if (ex.hasJump()) jumpId = ex.jumpNodeId;
            }
            if (jumpId == null || jumpId.isEmpty() || jumpId.equals(nodeId)) return null;
            if (jumpId.startsWith(LabStore.LAB_ID_PREFIX)) {
                LabStore.LabHost jh = new LabStore(files.home).getHost(jumpId);
                return jh != null ? jh.toBuildNode() : null;
            }
            for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(files.home).listNodes()) {
                if (n != null && !n.isLocal() && jumpId.equals(n.id)) return n;
            }
            return null;
        });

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
            @Override public Arm64BuildWorkflow.BuildNode activeClusterNode() { return MainActivity.this.activeClusterNode(); }
            @Override public ClusterStateStore clusterStateStore() { return clusterStateStore; }
            @Override public void onSelectClusterNode(String nodeId) { setActiveClusterNode(nodeId); }
            @Override public void onProbeClusterNode(String nodeId) {
                if (remoteClusterUi != null) remoteClusterUi.probeNodeById(nodeId);
            }
            @Override public void onSilentProbeClusterNode(String nodeId) {
                if (remoteClusterUi != null) remoteClusterUi.silentProbeNodeById(nodeId);
            }
            @Override public void onOpenNodeDetail(String nodeId) {
                if (remoteClusterUi != null) remoteClusterUi.openNodeDetailById(nodeId);
            }
            @Override public List<DockerClient.ContainerInfo> cachedContainers() { return computeHubUi != null ? computeHubUi.cachedContainers() : Collections.emptyList(); }
            @Override public List<DockerClient.ImageInfo> cachedImages() { return computeHubUi != null ? computeHubUi.cachedImages() : Collections.emptyList(); }
            @Override public List<DockerClient.VolumeInfo> cachedVolumes() { return infraHubUi != null ? infraHubUi.cachedVolumes() : Collections.emptyList(); }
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
            @Override public Arm64BuildWorkflow.BuildNode activeClusterNode() { return MainActivity.this.activeClusterNode(); }
            @Override public void onOpenClusterSwitcher() { showClusterTargetSwitcherDialog(); }
            @Override public List<DockerClient.VolumeInfo> cachedVolumes() { return infraHubUi != null ? infraHubUi.cachedVolumes() : Collections.emptyList(); }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onPromptStartEngine(String msg) { promptStartEngine(msg); }
            @Override public void onRunDockerQuick(String cmd, String okMsg) { runDockerQuick(cmd, okMsg); }
            @Override public void onOpenInTerminal(String cmd) { openInTerminal(cmd); }
            @Override public void onOpenSshSession(String title, String sshCmd) { openSshInTerminal(title, sshCmd); }
            @Override public void onNavigateLegacy(int navIndex) { selectNav(navIndex); }
            @Override public void onPickFile(int reqCode) { pickFile(reqCode); }
            @Override public void onShowRemoteDirBrowser(String title, String dirPath) { if (infraHubUi != null) infraHubUi.showRemoteDirBrowser(title, dirPath); }
            @Override public void onShowTextViewer(String title, String body) { showTextDialog(title, body); }
            @Override public void onDataChanged() { updateNavBadges(); if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.refresh(); }
            @Override public void onSyncGlobalButtons() { syncGlobalActionButtons(); }
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }
            @Override public String detectLanIp() { return MainActivity.this.detectLanIp(); }
        }, REQ_YAML, REQ_TAR);
        infraHubUi = new InfraHubUi(this, p, bg, ui, new InfraHubUi.Host() {
            @Override public InspectorDrawer drawer() { return inspectorDrawer; }
            @Override public Arm64BuildWorkflow.BuildNode activeClusterNode() { return MainActivity.this.activeClusterNode(); }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onRunDockerQuick(String cmd, String okMsg) { runDockerQuick(cmd, okMsg); }
            @Override public void onShowRunContainerDrawer(String imageName, String mountSpec) {
                if (computeHubUi != null) computeHubUi.showRunContainerDrawer(imageName, mountSpec, null);
            }
            @Override public void onShowTextViewer(String title, String body) { showTextDialog(title, body); }
            @Override public void onRequestUploadFile() { pickFile(REQ_FILE_UPLOAD); }
            @Override public void onRequestDownloadFile(String suggestedName) {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_TITLE, (suggestedName == null || suggestedName.trim().isEmpty()) ? "download.bin" : suggestedName.trim());
                startActivityForResult(i, REQ_FILE_DOWNLOAD);
            }
            @Override public void onVolumesChanged() { updateNavBadges(); }
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }
        });
        pages[NAV_OVERVIEW] = overviewUi.buildPage();
        pages[NAV_CONTAINERS] = computeHubUi.buildContainersPage();
        pages[NAV_COMPOSE] = computeHubUi.buildComposePage();
        pages[NAV_IMAGES] = computeHubUi.buildImagesPage();
        pages[NAV_VOLUMES] = infraHubUi.buildPage();
        networkCenterUi = new NetworkCenterUi(this, p, bg, ui, new NetworkCenterUi.Host() {
            @Override public PortForwardStore activePortStore() { return portStore; }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onOpenNetworkSettings() { selectNav(NAV_SETTINGS); }
        });
        pages[NAV_NETWORK] = networkCenterUi.buildPage();
        rootController = new RootManager.StateController();
        terminalTabsUi = new TerminalTabsUi(this, p, prefs, bg, ui, rootController);
        terminalTabsUi.setClusterCallbacks(files.home, () -> selectNav(NAV_REMOTE));
        terminalTabsUi.setActiveNodeSupplier(this::activeClusterNode);
        terminalTabsUi.setNodeAuthRequester((node, onOk) -> {
            if (remoteClusterUi != null) remoteClusterUi.ensureNodeAuthenticated(node, onOk);
            else if (onOk != null) onOk.run();
        });
        pages[NAV_TERMINAL] = terminalTabsUi.buildPage();
        remoteClusterUi = new RemoteClusterUi(this, p, bg, ui, new RemoteClusterUi.Host() {
            @Override public GuestFiles activeFiles() { return files; }
            @Override public PortForwardStore activePortStore() { return portStore; }
            @Override public InspectorDrawer drawer() { return inspectorDrawer; }
            @Override public SshCredentialVault sshCredentialVault() { return sshCredentialVault; }
            @Override public ClusterStateStore clusterStateStore() { return clusterStateStore; }
            @Override public Arm64BuildWorkflow.BuildNode activeClusterNode() { return MainActivity.this.activeClusterNode(); }
            @Override public void onSelectClusterNode(String nodeId) { setActiveClusterNode(nodeId); }
            @Override public void onOpenNodeFiles(String nodeId) {
                setActiveClusterNode(nodeId);
                selectNav(NAV_VOLUMES);
            }
            @Override public void onOpenNodeContainers(String nodeId) {
                setActiveClusterNode(nodeId);
                selectNav(NAV_CONTAINERS);
            }
            @Override public String detectLanIp() { return MainActivity.this.detectLanIp(); }
            @Override public void onToggleEngine() { toggleEngine(); }
            @Override public void onOpenSshSession(String title, String sshCmd) { openSshInTerminal(title, sshCmd); }
            @Override public void onOpenNativeSsh(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd) {
                openNativeSshInTerminal(node, title, initialCmd);
            }
            @Override public void onOpenBuildForNode(String nodeId) {
                selectNav(NAV_IMAGES);
                if (computeHubUi != null) computeHubUi.openBuilderWithNode(nodeId);
            }
            @Override public void onOpenRegistryTab() {
                selectNav(NAV_IMAGES);
                if (computeHubUi != null) computeHubUi.openRegistrySubTab();
            }
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }
        });
        pages[NAV_REMOTE] = remoteClusterUi.buildPage();
        labHubUi = new LabHubUi(this, p, bg, ui, new LabHubUi.Host() {
            @Override public GuestFiles activeFiles() { return files; }
            @Override public SharedPreferences prefs() { return prefs; }
            @Override public InspectorDrawer drawer() { return inspectorDrawer; }
            @Override public SshCredentialVault sshCredentialVault() { return sshCredentialVault; }
            @Override public void onOpenNativeSsh(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd) {
                openNativeSshInTerminal(node, title, initialCmd);
            }
            @Override public void onShowTextViewer(String title, String body) { showTextDialog(title, body); }
            @Override public void onLabStateChanged() { refreshOpsAgentContext(); }
            @Override public void onOpenXiaoAWithPrompt(String prompt) {
                if (opsAgentOverlay != null) opsAgentOverlay.openWithPrompt(prompt);
            }
            @Override public void onSetWallboardMode(boolean enabled) { setLabWallboardMode(enabled); }
            @Override public boolean isWallboardMode() { return labWallboardActive; }
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }
        });
        pages[NAV_LAB] = labHubUi.buildPage();
        notesWebUi = new NotesWebUi(this, p, bg, ui, new NotesWebUi.Host() {
            @Override public OpsAgentConfigStore configStore() { return opsAgentConfigStore; }
            @Override public McpServerStore mcpServerStore() { return mcpServerStore; }
            @Override public McpClient mcpClient() { return opsAgentEngine != null ? opsAgentEngine.mcpClient() : new McpClient(); }
            @Override public InspectorDrawer drawer() { return inspectorDrawer; }
            @Override public SharedPreferences prefs() { return prefs; }
            @Override public boolean isNotesImmersive() { return notesImmersiveActive; }
            @Override public void onSetNotesImmersive(boolean immersive) {
                notesImmersiveActive = immersive;
                applyResponsiveLayout();
            }
            @Override public void onToggleNotesImmersive() {
                notesImmersiveActive = !notesImmersiveActive;
                applyResponsiveLayout();
            }
            @Override public void onNotesChromeChanged() { applyResponsiveLayout(); }
            @Override public void onLaunchNotesFileChooser(Intent intent) {
                try {
                    startActivityForResult(intent, REQ_NOTES_FILE_CHOOSER);
                } catch (ActivityNotFoundException e) {
                    if (notesWebUi != null) notesWebUi.onFileChooserResult(Activity.RESULT_CANCELED, null);
                    toast("未找到可用的文件选择器");
                }
            }
            @Override public void onPageContextChanged() { refreshOpsAgentContext(); }
            @Override public void onOpenInTerminal(String cmd) { openInTerminal(cmd); }
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }
        });
        pages[NAV_NOTES] = notesWebUi.buildPage();
        clusterStateStore.addListener(clusterStateListener);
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
        if (terminalTabsUi != null) terminalTabsUi.setInspectorDrawer(inspectorDrawer);
        activityRoot.addView(inspectorDrawer, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // v10.0.0 Global Non-Blocking Page-Aware Floating Ops Agent
        opsAgentConfigStore = new OpsAgentConfigStore(this, files.home);
        OpsToolRegistry opsTools = new OpsToolRegistry(new OpsToolRegistry.RuntimeBridge() {
            @Override public ClusterStateStore clusterStateStore() { return clusterStateStore; }
            @Override public LabStore labStore() { return labHubUi != null ? labHubUi.labStore() : (files != null ? new LabStore(files.home) : null); }
            @Override public String activeLabEnvId() { return labHubUi != null ? labHubUi.activeEnvId() : ""; }
            @Override public K8sProbeEngine.K8sSnapshot latestK8sSnapshot(String envId) { return labHubUi != null ? labHubUi.latestK8sSnapshot(envId) : null; }
            @Override public List<Arm64BuildWorkflow.BuildNode> allNodes() {
                return files == null ? Collections.emptyList() : new Arm64BuildWorkflow.NodeStore(files.home).listNodes();
            }
            @Override public Arm64BuildWorkflow.BuildNode activeNode() { return activeClusterNode(); }
            @Override public boolean isUmlRunning() { return GuestService.canSend(); }
            @Override public String umlSessionToken() { return GuestService.sessionToken; }
            @Override public PortForwardStore portForwardStore() { return portStore; }
            @Override public SshTunnelStore sshTunnelStore() { return files == null ? null : new SshTunnelStore(files.home); }
            @Override public String toggleUml(boolean wantRunning) {
                ui.post(() -> {
                    if (wantRunning && GuestService.idle()) toggleEngine();
                    else if (!wantRunning && GuestService.running && !GuestService.stopping) toggleEngine();
                });
                return wantRunning ? "已触发启动本机 UML 虚拟机" : "已触发安全关闭本机 UML 虚拟机";
            }
            @Override public String navigateApp(String target, String nodeId) {
                final String t = target == null ? "" : target.trim().toLowerCase(java.util.Locale.ROOT);
                ui.post(() -> {
                    if (nodeId != null && !nodeId.trim().isEmpty()) {
                        for (Arm64BuildWorkflow.BuildNode bn : new Arm64BuildWorkflow.NodeStore(files.home).listNodes()) {
                            if (nodeId.equalsIgnoreCase(bn.id) || nodeId.equalsIgnoreCase(bn.name)) {
                                setActiveClusterNode(bn.id);
                                break;
                            }
                        }
                    }
                    if ("cluster_compare".equals(t) && remoteClusterUi != null) {
                        selectNav(NAV_REMOTE);
                        remoteClusterUi.openCompareDrawer();
                    } else if ("node_detail".equals(t) && remoteClusterUi != null) {
                        selectNav(NAV_REMOTE);
                        remoteClusterUi.openNodeDetailById(
                                (nodeId == null || nodeId.trim().isEmpty()) ? activeClusterNode().id : nodeId);
                    } else {
                        WorkspaceNav.Route route = WorkspaceNav.resolveLegacy(t);
                        selectWorkspace(route.workspace, route.subTab, route.openMonitorDetail);
                    }
                    if (opsAgentOverlay != null) opsAgentOverlay.bringToFront();
                });
                return "已联动控制台打开: " + t + (nodeId != null && !nodeId.isEmpty() ? (" (节点=" + nodeId + ")") : "");
            }
            @Override public void onAfterMutation(String nodeId, String toolName) {
                ui.post(() -> {
                    if (remoteClusterUi != null) {
                        remoteClusterUi.refreshAll();
                        if (nodeId != null && !Arm64BuildWorkflow.LOCAL_NODE_ID.equals(nodeId)) {
                            remoteClusterUi.probeNodeById(nodeId);
                        }
                    }
                    if (computeHubUi != null && ClusterExec.isTargetReady(activeClusterNode(), GuestService.canSend())) {
                        computeHubUi.refreshContainers();
                    }
                    if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.refresh();
                });
            }
        });
        opsAgentEngine = new OpsAgentEngine(
                new OpsLlmClient(),
                opsTools,
                new OpsApprovalGate(),
                (nodeId, tool, risk, decision, summary) -> opsAgentConfigStore.appendAudit(nodeId, tool, risk, decision, summary));
        mcpServerStore = new McpServerStore(files.home);
        opsAgentEngine.attachMcp(mcpServerStore, new McpClient(), opsAgentConfigStore.asMcpTokenVault());
        opsAgentOverlay = new OpsAgentOverlay(
                this, p, bg, ui, opsAgentConfigStore,
                new OpsThreadStore(files.home),
                new OpsSkillCatalog(files.home),
                opsAgentEngine,
                this::captureCurrentPageContext,
                this::openInTerminal);
        activityRoot.addView(opsAgentOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        inspectorDrawer.setStateChangeListener(() -> {
            refreshOpsAgentContext();
            if (opsAgentOverlay != null) opsAgentOverlay.bringToFront();
        });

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
        if (opsAgentOverlay != null && opsAgentOverlay.isExpanded()) {
            opsAgentOverlay.collapse();
            return;
        }
        if (inspectorDrawer != null && inspectorDrawer.isOpen()) {
            inspectorDrawer.close();
            return;
        }
        if (labWallboardActive) {
            setLabWallboardMode(false);
            if (labHubUi != null) labHubUi.exitWallboardFromHost();
            return;
        }
        if (activeNav == NAV_NOTES && notesWebUi != null && notesWebUi.handleBackPress()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (labWallboardActive) {
            setLabWallboardMode(true);
        } else {
            applyResponsiveLayout();
        }
        if (inspectorDrawer != null) inspectorDrawer.applyLayoutForConfig();
        if (opsAgentOverlay != null) opsAgentOverlay.applyLayoutForConfig();
        if (settingsHubUi != null) settingsHubUi.applyResponsiveLayout();
        if (overviewUi != null) overviewUi.onConfigurationChanged();
        if (terminalTabsUi != null) terminalTabsUi.onConfigurationChanged();
        if (labHubUi != null && activeNav == NAV_LAB) labHubUi.refreshAll();
    }

    private void setLabWallboardMode(boolean enabled) {
        labWallboardActive = enabled;
        if (enabled) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            applyResponsiveLayout();
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            applyResponsiveLayout();
        }
    }

    private void applyResponsiveLayout() {
        if (rootLayout == null || rightColumn == null) return;
        ShellChromePolicy.ChromeState st = ShellChromePolicy.resolve(new ShellChromePolicy.ChromeInput(
                UiKit.isCompact(this),
                activeWorkspace,
                userSidebarCollapsed,
                labWallboardActive,
                notesImmersiveActive,
                notesWebUi != null && notesWebUi.isTopBarCollapsed()));
        allowWorkspaceToolbar = st.allowWorkspaceToolbar;
        rootLayout.setOrientation(st.showTopCompactBar ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        applySidebarMode(st.sidebarMode);
        if (sidebarDivider != null) sidebarDivider.setVisibility(st.showSidebarDivider ? View.VISIBLE : View.GONE);
        if (topCompactBar != null) topCompactBar.setVisibility(st.showTopCompactBar ? View.VISIBLE : View.GONE);
        if (bottomTabBar != null) bottomTabBar.setVisibility(st.showBottomTabBar ? View.VISIBLE : View.GONE);
        if (opsStatusBar != null) opsStatusBar.setVisibility(st.showOpsStatusBar ? View.VISIBLE : View.GONE);
        if (workspaceTitleTv != null) {
            workspaceTitleTv.setVisibility((!st.showTopCompactBar && st.allowWorkspaceToolbar) ? View.VISIBLE : View.GONE);
        }
        LinearLayout.LayoutParams rlp;
        if (st.showTopCompactBar) {
            rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        } else if (st.sidebarMode == ShellChromePolicy.SidebarMode.HIDDEN) {
            rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT);
        } else {
            rlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        }
        rightColumn.setLayoutParams(rlp);
        refreshWorkspaceToolbar();
        if (notesWebUi != null) notesWebUi.applyChromeState(st);
        if (computeHubUi != null) computeHubUi.applyResponsiveLayout();
    }

    private void applySidebarMode(ShellChromePolicy.SidebarMode mode) {
        currentSidebarMode = mode != null ? mode : ShellChromePolicy.SidebarMode.EXPANDED;
        if (sidebarView == null) return;
        if (currentSidebarMode == ShellChromePolicy.SidebarMode.HIDDEN) {
            sidebarView.setVisibility(View.GONE);
            if (sidebarDivider != null) sidebarDivider.setVisibility(View.GONE);
            return;
        }
        boolean rail = (currentSidebarMode == ShellChromePolicy.SidebarMode.RAIL);
        sidebarView.setVisibility(View.VISIBLE);
        if (sidebarDivider != null) sidebarDivider.setVisibility(View.VISIBLE);
        ViewGroup.LayoutParams svLp = sidebarView.getLayoutParams();
        int targetW = UiKit.dp(this, rail ? 56 : 212);
        if (svLp == null || svLp.width != targetW) {
            sidebarView.setLayoutParams(new LinearLayout.LayoutParams(targetW, LinearLayout.LayoutParams.MATCH_PARENT));
        }
        if (sidebarBrandDetails != null) sidebarBrandDetails.setVisibility(rail ? View.GONE : View.VISIBLE);
        if (sidebarCollapseBtn != null) {
            sidebarCollapseBtn.setText(rail ? "»" : "«");
            sidebarCollapseBtn.setContentDescription(rail ? "展开侧边栏" : "收起侧边栏");
        }
        for (TextView grp : sidebarGroupHeaders) {
            if (grp != null) grp.setVisibility(rail ? View.GONE : View.VISIBLE);
        }
        for (int i = 0; i < wsNavItems.length; i++) {
            LinearLayout item = wsNavItems[i];
            ImageView icon = wsNavIcons[i];
            TextView lbl = wsNavLabels[i];
            TextView bdg = wsNavBadges[i];
            if (item != null) {
                if (rail) {
                    item.setGravity(Gravity.CENTER);
                    item.setPadding(UiKit.dp(this, 6), UiKit.dp(this, 10), UiKit.dp(this, 6), UiKit.dp(this, 10));
                } else {
                    item.setGravity(Gravity.CENTER_VERTICAL);
                    item.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 8), UiKit.dp(this, 10), UiKit.dp(this, 8));
                }
            }
            if (icon != null && icon.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams icLp = (LinearLayout.LayoutParams) icon.getLayoutParams();
                icLp.setMarginEnd(rail ? 0 : UiKit.dp(this, 10));
                icon.setLayoutParams(icLp);
            }
            if (lbl != null) lbl.setVisibility(rail ? View.GONE : View.VISIBLE);
            if (bdg != null) {
                CharSequence txt = bdg.getText();
                boolean hasText = txt != null && txt.length() > 0;
                bdg.setVisibility((!rail && hasText) ? View.VISIBLE : View.GONE);
            }
        }
        if (sidebarDockDetails != null) sidebarDockDetails.setVisibility(rail ? View.GONE : View.VISIBLE);
        if (sidebarMiniDock != null) sidebarMiniDock.setVisibility(rail ? View.VISIBLE : View.GONE);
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
        if (remoteClusterUi != null && activeNav == NAV_REMOTE) remoteClusterUi.setActive(true);
        if (labHubUi != null && activeNav == NAV_LAB) labHubUi.setActive(true);
        if (notesWebUi != null && activeNav == NAV_NOTES) notesWebUi.setActive(true);
        if (ClusterExec.isTargetReady(activeClusterNode(), GuestService.canSend())) refreshAllDockerData();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (labWallboardActive) {
            setLabWallboardMode(false);
            if (labHubUi != null) labHubUi.exitWallboardFromHost();
        }
        if (monitorUi != null) monitorUi.setActive(false);
        if (overviewUi != null) overviewUi.setActive(false);
        if (remoteClusterUi != null) remoteClusterUi.setActive(false);
        if (labHubUi != null) labHubUi.setActive(false);
        if (notesWebUi != null) notesWebUi.setActive(false);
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
        if (remoteClusterUi != null) remoteClusterUi.setActive(false);
        if (labHubUi != null) labHubUi.setActive(false);
        if (notesWebUi != null) notesWebUi.destroy();
        clusterStateStore.removeListener(clusterStateListener);
        if (opsAgentOverlay != null) opsAgentOverlay.destroy();
        if (terminalTabsUi != null) terminalTabsUi.closeAllSessions();
        try { NativeSshManager.shared().disconnectAll(); } catch (Exception ignored) { }
        if (sshCredentialVault != null) sshCredentialVault.clearSessionPasswords();
        bg.shutdownNow();
    }

    // =========================================================================
    // v7.0-M1 macOS CLOUD-OPS 5-WORKSPACE SHELL (Sidebar + Bottom Tabs + Ops Bar)
    // =========================================================================

    private VectorIcon.Kind iconForWorkspace(WorkspaceNav.Workspace ws) {
        switch (ws) {
            case DASHBOARD: return VectorIcon.Kind.DASHBOARD;
            case CLUSTER: return VectorIcon.Kind.NETWORK;
            case LAB: return VectorIcon.Kind.LAB;
            case NOTES: return VectorIcon.Kind.NOTES;
            case COMPUTE: return VectorIcon.Kind.COMPUTE;
            case TERMINAL: return VectorIcon.Kind.TERMINAL;
            case INFRA: return VectorIcon.Kind.STORAGE;
            case SETTINGS: return VectorIcon.Kind.SETTINGS;
            default: return VectorIcon.Kind.DASHBOARD;
        }
    }

    private View buildSidebar() {
        sidebarGroupHeaders.clear();
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(p.SIDEBAR_BG);

        // macOS Brand Header with v11.8.0 collapse toggle (212dp <-> 56dp icon rail)
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        brand.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 8), UiKit.dp(this, 10));

        LinearLayout brandDetails = new LinearLayout(this);
        brandDetails.setOrientation(LinearLayout.VERTICAL);
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.addView(UiKit.text(this, "U39 Linux", 15, p.FG, true), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        brandRow.addView(UiKit.badge(this, "v" + appVersionName(), p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22)));
        brandDetails.addView(brandRow);
        brandSpecTv = UiKit.mono(this, "ARM64 UML · 2 核 / 512 MiB", 11, p.MUTED);
        brandDetails.addView(brandSpecTv, UiKit.gapTop(this, 3));
        sidebarClusterBtn = UiKit.button(this, p, "● 本机 UML ▾", UiKit.BtnStyle.SECONDARY, true);
        sidebarClusterBtn.setSingleLine(true);
        sidebarClusterBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sidebarClusterBtn.setOnClickListener(v -> showClusterTargetSwitcherDialog());
        brandDetails.addView(sidebarClusterBtn, UiKit.gapTop(this, 8));
        sidebarBrandDetails = brandDetails;
        brand.addView(brandDetails, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        sidebarCollapseBtn = UiKit.button(this, p, "«", UiKit.BtnStyle.GHOST, true);
        sidebarCollapseBtn.setContentDescription("收起侧边栏");
        sidebarCollapseBtn.setPadding(UiKit.dp(this, 6), UiKit.dp(this, 4), UiKit.dp(this, 6), UiKit.dp(this, 4));
        sidebarCollapseBtn.setMinWidth(UiKit.dp(this, 28));
        sidebarCollapseBtn.setMinimumWidth(UiKit.dp(this, 28));
        sidebarCollapseBtn.setOnClickListener(v -> {
            userSidebarCollapsed = !userSidebarCollapsed;
            prefs.edit().putBoolean(PREF_SIDEBAR_COLLAPSED, userSidebarCollapsed).apply();
            applyResponsiveLayout();
        });
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        collapseLp.setMarginStart(UiKit.dp(this, 4));
        brand.addView(sidebarCollapseBtn, collapseLp);

        rail.addView(brand);
        rail.addView(UiKit.divider(this, p, false));

        // Grouped 5-Workspace Navigation (CONSOLE / COMPUTE / SYSTEM)
        ScrollView navScroll = new ScrollView(this);
        navScroll.setVerticalScrollBarEnabled(false);
        LinearLayout navBox = new LinearLayout(this);
        navBox.setOrientation(LinearLayout.VERTICAL);
        navBox.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 8), UiKit.dp(this, 8), UiKit.dp(this, 10));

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
                sidebarGroupHeaders.add(grpTv);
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
            item.setOnLongClickListener(v -> {
                toast(ws.label);
                return true;
            });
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

        // Bottom Linux VM Power Pill Dock (expanded + compact rail mini dock)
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
        sidebarDockDetails = dock;
        rail.addView(dock);

        LinearLayout miniDock = new LinearLayout(this);
        miniDock.setOrientation(LinearLayout.VERTICAL);
        miniDock.setGravity(Gravity.CENTER);
        miniDock.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 12), UiKit.dp(this, 8), UiKit.dp(this, 12));
        FrameLayout miniPowerBtn = new FrameLayout(this);
        miniPowerBtn.setContentDescription("启动或关闭 Linux 虚拟机");
        miniPowerBtn.setBackground(UiKit.rippleBg(UiKit.withAlpha(p.EDGE, p.dark ? 90 : 50),
                UiKit.dp(this, 18), p.EDGE, UiKit.dp(this, 1), p.ripple));
        sidebarMiniEngineDot = new View(this);
        sidebarMiniEngineDot.setBackground(UiKit.roundBg(p.MUTED, UiKit.dp(this, 12), 0, 0));
        miniPowerBtn.addView(sidebarMiniEngineDot, new FrameLayout.LayoutParams(
                UiKit.dp(this, 12), UiKit.dp(this, 12), Gravity.CENTER));
        miniPowerBtn.setOnClickListener(v -> toggleEngine());
        miniPowerBtn.setOnLongClickListener(v -> {
            toast(engineStatusTv != null ? String.valueOf(engineStatusTv.getText()) : "Linux 虚拟机");
            return true;
        });
        miniDock.addView(miniPowerBtn, new LinearLayout.LayoutParams(UiKit.dp(this, 36), UiKit.dp(this, 36)));
        miniDock.setVisibility(View.GONE);
        sidebarMiniDock = miniDock;
        rail.addView(miniDock);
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

        topClusterBtn = UiKit.button(this, p, "本机 ▾", UiKit.BtnStyle.SECONDARY, true);
        topClusterBtn.setSingleLine(true);
        topClusterBtn.setOnClickListener(v -> showClusterTargetSwitcherDialog());
        topRow.addView(topClusterBtn, UiKit.gapEnd(this, 6));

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

        clusterTargetPillBtn = UiKit.button(this, p, "● 本机 UML ▾", UiKit.BtnStyle.SECONDARY, true);
        clusterTargetPillBtn.setSingleLine(true);
        clusterTargetPillBtn.setOnClickListener(v -> showClusterTargetSwitcherDialog());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMarginStart(UiKit.dp(this, 8));
        bar.addView(clusterTargetPillBtn, clp);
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

        opsStatusRightTv = UiKit.mono(this, "127.0.0.1:39488 · v" + appVersionName(), 10, p.MUTED);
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
        boolean showSeg = visLabels.size() > 1;
        boolean showBar = allowWorkspaceToolbar && (showSeg || ws == WorkspaceNav.Workspace.TERMINAL);
        workspaceToolbar.setVisibility(showBar ? View.VISIBLE : View.GONE);
        if (workspaceToolbarDivider != null) workspaceToolbarDivider.setVisibility(showBar ? View.VISIBLE : View.GONE);
        updateClusterSwitcherButtons();
        if (!showBar) return;

        if (workspaceTitleTv != null) workspaceTitleTv.setText(ws.label);
        workspaceSegmentHost.removeAllViews();
        if (!showSeg) return;
        int activeSub = wsSubTabMemory[ws.ordinal()];
        int segIdx = visSubIndices.indexOf(activeSub);
        if (segIdx < 0) segIdx = 0;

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
        if (idx != NAV_LAB && labWallboardActive) {
            setLabWallboardMode(false);
            if (labHubUi != null) labHubUi.exitWallboardFromHost();
        }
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
        if (idx != NAV_LAB && labWallboardActive) {
            setLabWallboardMode(false);
            if (labHubUi != null) labHubUi.exitWallboardFromHost();
        }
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
        if (ws == WorkspaceNav.Workspace.NOTES) {
            notesImmersiveActive = prefs.getBoolean(PREF_NOTES_AUTO_IMMERSIVE, true);
            if (notesWebUi != null) notesWebUi.onEnteredWorkspace();
            applyResponsiveLayout();
        } else if (notesImmersiveActive) {
            notesImmersiveActive = false;
            applyResponsiveLayout();
        } else {
            refreshWorkspaceToolbar();
        }

        if (overviewUi != null) {
            overviewUi.setActive(ws == WorkspaceNav.Workspace.DASHBOARD);
            if (ws == WorkspaceNav.Workspace.DASHBOARD) overviewUi.showSubTab(clampedSub);
        }
        if (remoteClusterUi != null) remoteClusterUi.setActive(idx == NAV_REMOTE);
        if (labHubUi != null) labHubUi.setActive(idx == NAV_LAB);
        if (notesWebUi != null) notesWebUi.setActive(idx == NAV_NOTES);
        if (idx == NAV_CONTAINERS && ClusterExec.isTargetReady(activeClusterNode(), GuestService.canSend()) && computeHubUi != null) computeHubUi.refreshContainers();
        else if (idx == NAV_COMPOSE && computeHubUi != null) computeHubUi.loadComposeState();
        else if (idx == NAV_IMAGES && ClusterExec.isTargetReady(activeClusterNode(), GuestService.canSend()) && computeHubUi != null) computeHubUi.refreshImages();
        else if (idx == NAV_VOLUMES && infraHubUi != null) {
            infraHubUi.refreshCurrentSubTab();
        } else if (idx == NAV_NETWORK) {
            if (networkCenterUi != null) networkCenterUi.refreshCurrentSubTab();
        } else if (idx == NAV_TERMINAL) {
            if (terminalTabsUi != null) terminalTabsUi.onTerminalTabShown();
        } else if (idx == NAV_ENV) {
            if (instanceHubUi != null) instanceHubUi.refreshCurrentSubTab();
        } else if (idx == NAV_REMOTE) {
            if (remoteClusterUi != null) remoteClusterUi.refreshAll();
        } else if (idx == NAV_LAB) {
            if (labHubUi != null) labHubUi.refreshAll();
        } else if (idx == NAV_SETTINGS) {
            refreshDiagnostics();
        }
        refreshOpsAgentContext();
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
            if (sidebarMiniEngineDot != null) sidebarMiniEngineDot.setBackground(UiKit.roundBg(p.SUCCESS, UiKit.dp(this, 12), 0, 0));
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
            if (sidebarMiniEngineDot != null) sidebarMiniEngineDot.setBackground(UiKit.roundBg(p.WARN, UiKit.dp(this, 12), 0, 0));
            engineStatusTv.setText(GuestService.stopping ? "UML 关机中…" : "UML 启动中…");
            engineSubTv.setText(GuestService.status);
            UiKit.setBtnEnabled(engineToggleBtn, false, GuestService.stopping ? "关机中…" : "启动中…");
            if (topEngineDot != null) topEngineDot.setBackground(UiKit.roundBg(p.WARN, UiKit.dp(this, 8), 0, 0));
            if (topEngineStatusTv != null) topEngineStatusTv.setText(GuestService.stopping ? "关机中…" : "启动中…");
            if (topEngineToggleBtn != null) UiKit.setBtnEnabled(topEngineToggleBtn, false, GuestService.stopping ? "关机中…" : "启动中…");
        } else {
            lastReadyState = false;
            engineDot.setBackground(UiKit.roundBg(p.MUTED, UiKit.dp(this, 9), 0, 0));
            if (sidebarMiniEngineDot != null) sidebarMiniEngineDot.setBackground(UiKit.roundBg(p.MUTED, UiKit.dp(this, 12), 0, 0));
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
            if (computeHubUi != null) computeHubUi.clearCachesOnStop();
            if (infraHubUi != null) infraHubUi.clearCachesOnStop();
            updateNavBadges();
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
        if (computeHubUi != null) computeHubUi.syncActionButtons();
        if (remoteClusterUi != null) remoteClusterUi.syncEngineState();
        if (infraHubUi != null) infraHubUi.syncActionButtons();
        if (settingsHubUi != null) settingsHubUi.syncActionButtons();
    }

    private void updateNavBadges() {
        List<DockerClient.ContainerInfo> cc = computeHubUi != null ? computeHubUi.cachedContainers() : Collections.emptyList();
        List<DockerClient.VolumeInfo> cv = infraHubUi != null ? infraHubUi.cachedVolumes() : Collections.emptyList();
        int runningCnt = 0;
        for (DockerClient.ContainerInfo c : cc) if (c.isRunning()) runningCnt++;
        GuestService.updateActiveContainers(runningCnt);
        setWorkspaceBadge(WorkspaceNav.Workspace.COMPUTE,
                cc.isEmpty() ? "" : (runningCnt + "/" + cc.size()),
                runningCnt > 0);
        setWorkspaceBadge(WorkspaceNav.Workspace.INFRA,
                cv.isEmpty() ? "" : String.valueOf(cv.size()),
                false);
        updateClusterWorkspaceBadge();
        updateOpsStatusBar();
    }

    private void onClusterStateChanged() {
        updateClusterWorkspaceBadge();
        if (overviewUi != null && activeNav == NAV_OVERVIEW) overviewUi.refresh();
        refreshOpsAgentContext();
    }

    private void refreshOpsAgentContext() {
        if (opsAgentOverlay != null) {
            opsAgentOverlay.refreshPageContext(captureCurrentPageContext());
        }
    }

    private OpsPageContext captureCurrentPageContext() {
        WorkspaceNav.Workspace ws = activeWorkspace != null ? activeWorkspace : WorkspaceNav.Workspace.DASHBOARD;
        int sub = wsSubTabMemory[ws.ordinal()];
        String subLabel = ws.subTabLabels[ws.clampSubTab(sub)];
        Arm64BuildWorkflow.BuildNode node = activeClusterNode();
        boolean remote = ClusterContext.isRemote(node);
        ClusterStateStore.NetworkScope scope = remote ? ClusterStateStore.classifyHost(node.host) : ClusterStateStore.NetworkScope.LOCAL;
        boolean umlUp = GuestService.ready && GuestService.running && !GuestService.stopping;
        InstanceContext actCtx = activeInstanceContext();
        String umlLine = actCtx.cpus + "C/" + actCtx.memMb + "MiB · :" + actCtx.webPort;

        String drwId = "";
        String drwTitle = "";
        String drwSub = "";
        if (inspectorDrawer != null && inspectorDrawer.isOpen()) {
            drwId = inspectorDrawer.currentTargetId();
            drwTitle = inspectorDrawer.currentTitle();
            drwSub = inspectorDrawer.currentSubtitle();
        }

        StringBuilder sum = new StringBuilder();
        if (ws == WorkspaceNav.Workspace.LAB) {
            if (labHubUi != null) sum.append(labHubUi.captureContextSummary());
        } else if (ws == WorkspaceNav.Workspace.NOTES) {
            if (notesWebUi != null) sum.append(notesWebUi.captureContextSummary());
        } else if (ws == WorkspaceNav.Workspace.CLUSTER || drwId.startsWith("srv_detail:") || "cluster_compare".equals(drwId)) {
            List<Arm64BuildWorkflow.BuildNode> all = files == null ? Collections.emptyList()
                    : new Arm64BuildWorkflow.NodeStore(files.home).listNodes();
            for (Arm64BuildWorkflow.BuildNode n : all) {
                if (n == null || n.isLocal()) continue;
                ClusterNodeState.NodeRuntime rt = clusterStateStore.getRuntime(n.id);
                ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(n.host);
                sum.append("- ").append(n.name).append(" [").append(sc.label).append("] ");
                if (rt != null && rt.telemetry != null) {
                    ClusterNodeState.RichTelemetry t = rt.telemetry;
                    sum.append(rt.connState.label);
                    if (rt.tcpLatencyMs >= 0) sum.append(' ').append(rt.tcpLatencyMs).append("ms");
                    sum.append(" CPU ").append(t.formatCpuPct())
                            .append(" MEM ").append(t.memPct()).append('%')
                            .append(" DISK ").append(t.diskPct).append('%')
                            .append(" 容器 ").append(t.runningContainers).append('/').append(t.totalContainers);
                    if (!t.formatTemp().isEmpty()) sum.append(" ").append(t.formatTemp());
                    if (t.failedServices > 0) sum.append(" 异常:").append(String.join(",", t.failedUnitNames));
                } else {
                    sum.append(rt != null ? rt.connState.label : "未连接");
                }
                sum.append('\n');
            }
        } else if (ws == WorkspaceNav.Workspace.COMPUTE) {
            if (computeHubUi != null) {
                if (sub == 0) {
                    List<DockerClient.ContainerInfo> cc = computeHubUi.cachedContainers();
                    sum.append("容器总数: ").append(cc.size()).append('\n');
                    int limit = Math.min(20, cc.size());
                    for (int i = 0; i < limit; i++) {
                        DockerClient.ContainerInfo c = cc.get(i);
                        sum.append("- ").append(c.name).append(" (").append(c.image).append(") ").append(c.status).append('\n');
                    }
                } else if (sub == 1) {
                    sum.append("当前编辑 Compose 项目: ").append(computeHubUi.activeComposeProjectName()).append('\n');
                    sum.append("容器数: ").append(computeHubUi.cachedContainers().size()).append('\n');
                } else {
                    List<DockerClient.ImageInfo> ci = computeHubUi.cachedImages();
                    sum.append("已缓存镜像数: ").append(ci.size()).append('\n');
                    int limit = Math.min(20, ci.size());
                    for (int i = 0; i < limit; i++) {
                        DockerClient.ImageInfo img = ci.get(i);
                        sum.append("- ").append(img.ref()).append(" ").append(img.size).append('\n');
                    }
                }
            }
        } else if (ws == WorkspaceNav.Workspace.TERMINAL) {
            if (terminalTabsUi != null) sum.append(terminalTabsUi.captureActiveTerminalContext());
        } else if (ws == WorkspaceNav.Workspace.INFRA) {
            if (sub == 0) {
                if (portStore != null) {
                    sum.append("本机端口转发:\n");
                    for (PortForwardStore.Mapping r : portStore.list()) {
                        sum.append("- ").append(r.hostPort).append("->").append(r.guestPort).append(" (").append(r.label).append(")\n");
                    }
                }
                if (files != null) {
                    SshTunnelStore ts = new SshTunnelStore(files.home);
                    for (SshTunnelStore.TunnelRule t : ts.listAll()) {
                        sum.append("- SSH隧道 ").append(t.name).append(" [").append(t.type.flag).append("] ")
                                .append(t.bindPort).append("->").append(t.targetHost).append(':').append(t.targetPort).append('\n');
                    }
                }
            } else if (infraHubUi != null) {
                if (infraHubUi.activeSubTab() == 0) {
                    sum.append("当前目录: ").append(infraHubUi.currentDir()).append('\n');
                    List<DockerClient.FileEntry> es = infraHubUi.lastRenderedEntries();
                    int limit = Math.min(25, es.size());
                    for (int i = 0; i < limit; i++) {
                        DockerClient.FileEntry e = es.get(i);
                        sum.append(e.isDir ? "d " : "- ").append(e.name).append('\n');
                    }
                } else {
                    List<DockerClient.VolumeInfo> vs = infraHubUi.cachedVolumes();
                    sum.append("Docker 命名卷数: ").append(vs.size()).append('\n');
                    for (int i = 0; i < Math.min(20, vs.size()); i++) {
                        sum.append("- ").append(vs.get(i).name).append('\n');
                    }
                }
            }
        } else if (ws == WorkspaceNav.Workspace.DASHBOARD) {
            List<DockerClient.ContainerInfo> cc = computeHubUi != null ? computeHubUi.cachedContainers() : Collections.emptyList();
            int run = 0;
            for (DockerClient.ContainerInfo c : cc) if (c.isRunning()) run++;
            sum.append("目标容器: ").append(run).append('/').append(cc.size()).append('\n');
            if (files != null) {
                List<Arm64BuildWorkflow.BuildNode> remotes = new ArrayList<>();
                for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(files.home).listNodes()) {
                    if (!n.isLocal()) remotes.add(n);
                }
                sum.append("纳管服务器在线: ").append(clusterStateStore.onlineCount(remotes)).append('/').append(remotes.size()).append('\n');
            }
        } else if (ws == WorkspaceNav.Workspace.SETTINGS) {
            sum.append("实例配置: ").append(umlLine).append('\n');
            sum.append("容器引擎: ").append(ContainerRuntime.activeEngine().bin).append('\n');
        }

        List<String> prompts = OpsPageContext.quickPromptsFor(ws.name(), subLabel, drwId, node.name);
        return new OpsPageContext(
                ws.name(),
                ws.label,
                subLabel,
                node.id,
                node.name,
                remote ? (node.host + ":" + node.sshPort) : ("127.0.0.1:" + actCtx.webPort),
                scope.label,
                umlUp,
                umlLine,
                drwId,
                drwTitle,
                drwSub,
                sum.toString().trim(),
                prompts);
    }

    private void updateClusterWorkspaceBadge() {
        if (files == null) return;
        List<Arm64BuildWorkflow.BuildNode> remotes = new ArrayList<>();
        for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(files.home).listNodes()) {
            if (!n.isLocal()) remotes.add(n);
        }
        int on = clusterStateStore.onlineCount(remotes);
        setWorkspaceBadge(WorkspaceNav.Workspace.CLUSTER,
                remotes.isEmpty() ? "" : (on + "/" + remotes.size()),
                on > 0);
    }

    private void setWorkspaceBadge(WorkspaceNav.Workspace ws, String text, boolean ok) {
        TextView tv = wsNavBadges[ws.ordinal()];
        if (tv == null) return;
        if (text == null || text.isEmpty()) {
            tv.setText("");
            tv.setVisibility(View.GONE);
        } else {
            tv.setText(text);
            tv.setVisibility(currentSidebarMode == ShellChromePolicy.SidebarMode.EXPANDED ? View.VISIBLE : View.GONE);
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
        Arm64BuildWorkflow.BuildNode target = activeClusterNode();
        String targetPrefix = ClusterContext.isRemote(target)
                ? ("目标: " + target.name + " (" + target.host + ") · ")
                : (stateTxt + " · ");
        opsStatusTv.setText(targetPrefix + "容器 " + runningCnt + "/" + cc.size() + " · 镜像 " + ci.size());
        if (opsStatusRightTv != null) {
            opsStatusRightTv.setText((ClusterContext.isRemote(target) ? (stateTxt + " · ") : ("127.0.0.1:" + actCtx.webPort + " · "))
                    + "v" + appVersionName());
        }
    }

    private Arm64BuildWorkflow.BuildNode activeClusterNode() {
        List<Arm64BuildWorkflow.BuildNode> nodes = files == null
                ? Collections.emptyList()
                : new Arm64BuildWorkflow.NodeStore(files.home).listNodes();
        return ClusterContext.resolveActiveNode(activeClusterNodeId, nodes);
    }

    private void setActiveClusterNode(String nodeId) {
        String want = (nodeId == null || nodeId.trim().isEmpty())
                ? Arm64BuildWorkflow.LOCAL_NODE_ID : nodeId.trim();
        List<Arm64BuildWorkflow.BuildNode> nodes = files == null
                ? Collections.emptyList()
                : new Arm64BuildWorkflow.NodeStore(files.home).listNodes();
        Arm64BuildWorkflow.BuildNode target = ClusterContext.resolveActiveNode(want, nodes);
        Runnable applySwitch = () -> {
            activeClusterNodeId = target.id;
            prefs.edit().putString(ClusterContext.PREF_ACTIVE_NODE_ID, activeClusterNodeId).apply();
            updateClusterSwitcherButtons();
            updateOpsStatusBar();
            if (computeHubUi != null) computeHubUi.onClusterTargetChanged();
            if (infraHubUi != null) infraHubUi.onClusterTargetChanged();
            if (remoteClusterUi != null) remoteClusterUi.refreshAll();
            if (terminalTabsUi != null) terminalTabsUi.syncActiveNode();
            if (overviewUi != null) overviewUi.refresh();
            if (ClusterExec.isTargetReady(target, GuestService.canSend())) refreshAllDockerData();
            refreshOpsAgentContext();
            toast("已切换集群目标至：" + target.name + (target.isLocal() ? "（本机）" : " (" + target.host + ")"));
        };
        if (ClusterContext.isRemote(target) && remoteClusterUi != null) {
            remoteClusterUi.ensureNodeAuthenticated(target, applySwitch);
        } else {
            applySwitch.run();
        }
    }

    private void updateClusterSwitcherButtons() {
        Arm64BuildWorkflow.BuildNode target = activeClusterNode();
        boolean remote = ClusterContext.isRemote(target);
        String scopeTag = "";
        if (remote) {
            ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(target.host);
            scopeTag = " [" + sc.label + "]";
        }
        String pillText = "● " + ClusterContext.shortTargetLabel(target) + scopeTag + " ▾";
        int bgColor = remote ? UiKit.withAlpha(p.ACCENT, p.dark ? 48 : 26) : UiKit.withAlpha(p.EDGE, p.dark ? 90 : 50);
        int fgColor = remote ? p.ACCENT : p.FG;
        int strokeColor = remote ? p.ACCENT : p.EDGE;
        if (clusterTargetPillBtn != null) {
            clusterTargetPillBtn.setText(pillText);
            clusterTargetPillBtn.setTextColor(fgColor);
            clusterTargetPillBtn.setBackground(UiKit.rippleBg(bgColor, UiKit.dp(this, 14), strokeColor, UiKit.dp(this, 1), p.ripple));
        }
        if (sidebarClusterBtn != null) {
            sidebarClusterBtn.setText(pillText);
            sidebarClusterBtn.setTextColor(fgColor);
            sidebarClusterBtn.setBackground(UiKit.rippleBg(bgColor, UiKit.dp(this, 8), strokeColor, UiKit.dp(this, 1), p.ripple));
        }
        if (topClusterBtn != null) {
            topClusterBtn.setText(remote ? (target.name.length() > 6 ? target.name.substring(0, 6) + "…" : target.name) + " ▾" : "本机 ▾");
            topClusterBtn.setTextColor(fgColor);
            topClusterBtn.setBackground(UiKit.rippleBg(bgColor, UiKit.dp(this, 8), strokeColor, UiKit.dp(this, 1), p.ripple));
        }
    }

    private void showClusterTargetSwitcherDialog() {
        ClusterTargetSwitcherDrawer.show(this, p, new ClusterTargetSwitcherDrawer.Callbacks() {
            @Override public InspectorDrawer drawer() { return inspectorDrawer; }
            @Override public java.io.File homeDir() { return files.home; }
            @Override public ClusterStateStore store() { return clusterStateStore; }
            @Override public Arm64BuildWorkflow.BuildNode activeNode() { return activeClusterNode(); }
            @Override public InstanceContext activeInstance() { return activeInstanceContext(); }
            @Override public void onSelectNode(String nodeId) { setActiveClusterNode(nodeId); }
            @Override public void onProbeNode(String nodeId) {
                if (remoteClusterUi != null) remoteClusterUi.probeNodeById(nodeId);
            }
            @Override public void onProbeAll() {
                if (remoteClusterUi != null) remoteClusterUi.probeAllNodesFromExternal();
            }
            @Override public void onOpenClusterPage() { selectNav(NAV_REMOTE); }
        });
    }

    private void refreshAllDockerData() {
        if (computeHubUi != null) {
            computeHubUi.refreshContainers();
            computeHubUi.refreshImages();
        }
        if (infraHubUi != null) infraHubUi.refreshAll();
    }

    // Volumes & /persist Finder Explorer extracted into InfraHubUi.java (v7.0.0)

    private void openInTerminal(String cmd) {
        Arm64BuildWorkflow.BuildNode target = activeClusterNode();
        if (ClusterContext.isRemote(target)) {
            if (remoteClusterUi != null) {
                remoteClusterUi.ensureNodeAuthenticated(target,
                        () -> openNativeSshInTerminal(target, "SSH: " + target.name, cmd));
            } else {
                openNativeSshInTerminal(target, "SSH: " + target.name, cmd);
            }
            return;
        }
        selectNav(NAV_TERMINAL);
        if (terminalTabsUi != null) terminalTabsUi.openCommand(cmd);
    }

    private void openNativeSshInTerminal(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd) {
        selectNav(NAV_TERMINAL);
        if (terminalTabsUi != null) terminalTabsUi.openNativeSshSession(node, title, initialCmd);
    }

    private void openSshInTerminal(String title, String sshCmd) {
        selectNav(NAV_TERMINAL);
        if (terminalTabsUi != null) terminalTabsUi.openSshSession(title, sshCmd);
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


    private void runDockerQuick(String cmd, String okMsg) {
        Arm64BuildWorkflow.BuildNode target = activeClusterNode();
        if (!ClusterExec.isTargetReady(target, GuestService.canSend())) {
            promptStartEngine("此操作需要 Linux 虚拟机运行。");
            return;
        }
        String tok = GuestService.sessionToken;
        int timeoutMs = ClusterContext.isRemote(target) ? 35000 : 30000;
        bg.execute(() -> {
            PtyClient.ExecResult r = ClusterExec.exec(tok, target, cmd, timeoutMs, null);
            ui.post(() -> {
                if (r.exitCode == 0) {
                    toast(okMsg);
                    refreshAllDockerData();
                } else {
                    showTextDialog("命令执行失败" + (ClusterContext.isRemote(target) ? (" · " + target.name) : ""),
                            cmd + "\n\n" + r.output);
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
        if (req == REQ_HOME_GATEWAY_VPN) {
            if (res == RESULT_OK) HomeGatewayManager.shared().onVpnPermissionGranted();
            else HomeGatewayManager.shared().onVpnPermissionDenied();
            return;
        }
        if (req == REQ_NOTES_FILE_CHOOSER) {
            if (notesWebUi != null) notesWebUi.onFileChooserResult(res, data);
            return;
        }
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
        if (req == REQ_FILE_UPLOAD) {
            if (infraHubUi != null) infraHubUi.handleUploadUri(uri, fname);
            return;
        }
        if (req == REQ_FILE_DOWNLOAD) {
            if (infraHubUi != null) infraHubUi.handleDownloadUri(uri);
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
