package local.u39.containers;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v11.5.0 Standalone Workspace: "测试场 (Lab)" + Kubernetes Dashboard.
 *
 * - Strictly isolated from production cluster (uses LabStore -> lab_environments.tsv / lab_hosts.tsv).
 * - Lifecycle-gated auto-refresh (5s / 10s / off, default 10s; immediately pauses when inactive).
 * - 3 segmented sub-tabs:
 *     0: 总览与节点 (KPI row + role-grouped host cards + SSH/kubelet logs/password/edit/delete)
 *     1: K8s 看板 (control plane banner + Namespace & abnormal-only filters + Nodes/Pods/Deployments/Services/Events + Pod InspectorDrawer)
 *     2: 批量导入与笔记 (IP-range generator + pasted hosts import + environment notes editor)
 */
final class LabHubUi {

    private static final String PREF_ACTIVE_LAB_ENV = "lab_active_env_id";
    private static final String PREF_REFRESH_SEC = "lab_refresh_interval_sec";
    private static final int[] REFRESH_OPTIONS_SEC = {10, 5, 0};

    interface Host {
        GuestFiles activeFiles();
        SharedPreferences prefs();
        InspectorDrawer drawer();
        SshCredentialVault sshCredentialVault();
        void onOpenNativeSsh(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd);
        void onShowTextViewer(String title, String body);
        void onLabStateChanged();
        default void onOpenXiaoAWithPrompt(String prompt) { }
        default void onSetWallboardMode(boolean enabled) { }
        default boolean isWallboardMode() { return false; }
        void toast(String msg);
    }

    private final Context ctx;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private LabStore labStore;
    private String activeEnvId = "";
    private int activeSubTab = 0; // 0=Overview/Hosts, 1=K8s, 2=Hypervisor/Batch, 3=Import/Notes
    private int refreshIntervalSec = 10;
    private boolean pageActive = false;
    private boolean wallboardMode = false;
    private long lastRefreshAtMs = 0L;
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    // K8s filter state
    private String k8sFilterNs = "";
    private boolean k8sOnlyAbnormal = false;

    // Hypervisor & Batch Exec state (v11.7.0)
    private final Map<String, LabHypervisorEngine.VmListResult> hypervisorCache = new ConcurrentHashMap<>();
    private final AtomicBoolean scanningHypervisor = new AtomicBoolean(false);
    private LabBatchExecEngine.RoleFilter batchRoleFilter = LabBatchExecEngine.RoleFilter.ALL;
    private String batchCommandDraft = "";
    private LabBatchExecEngine.BatchExecSummary lastBatchSummary = null;
    private final AtomicBoolean runningBatchExec = new AtomicBoolean(false);
    private final Map<String, Boolean> batchExpandedHostIds = new HashMap<>();

    // Runtime caches (per hostId / per envId)
    private final Map<String, K8sProbeEngine.LabHostRuntime> hostRuntimes = new ConcurrentHashMap<>();
    private final Map<String, K8sProbeEngine.K8sSnapshot> k8sSnapshots = new ConcurrentHashMap<>();
    private final Map<String, String> kubectlCache = new ConcurrentHashMap<>();

    // Top-level views
    private LinearLayout rootPage;
    private LinearLayout topBar;
    private View topBarDivider;
    private Button envSwitchBtn;
    private TextView envKindBadge;
    private Button wallboardBtn;
    private Button refreshCycleBtn;
    private Button refreshNowBtn;
    private Button addHostBtn;
    private FrameLayout segHost;
    private LinearLayout bodyHost;

    private final Runnable autoRefreshTask = new Runnable() {
        @Override
        public void run() {
            if (!pageActive || refreshIntervalSec <= 0) return;
            refreshActiveEnvAsync(true);
            scheduleNextAutoRefresh();
        }
    };

    LabHubUi(Context ctx, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.ctx = ctx;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
        if (host.activeFiles() != null) {
            this.labStore = new LabStore(host.activeFiles().home);
        }
        if (host.prefs() != null) {
            this.activeEnvId = host.prefs().getString(PREF_ACTIVE_LAB_ENV, "");
            this.refreshIntervalSec = host.prefs().getInt(PREF_REFRESH_SEC, 10);
        }
    }

    LabStore labStore() {
        if (labStore == null && host.activeFiles() != null) {
            labStore = new LabStore(host.activeFiles().home);
        }
        return labStore;
    }

    String activeEnvId() {
        LabStore.LabEnvironment env = resolveActiveEnv();
        return env != null ? env.id : "";
    }

    K8sProbeEngine.K8sSnapshot latestK8sSnapshot(String envId) {
        String id = (envId == null || envId.trim().isEmpty()) ? activeEnvId() : envId.trim();
        return id.isEmpty() ? null : k8sSnapshots.get(id);
    }

    /** Captures a concise summary of the active lab for OpsAgent (小 A) page awareness. */
    String captureContextSummary() {
        LabStore store = labStore();
        if (store == null) return "测试场尚未初始化";
        LabStore.LabEnvironment env = resolveActiveEnv();
        if (env == null) return "当前尚无测试场环境（可引导用户创建 K8s/K3s/Linux 测试场）";

        List<LabStore.LabHost> hosts = store.listHosts(env.id);
        int online = 0;
        for (LabStore.LabHost h : hosts) {
            K8sProbeEngine.LabHostRuntime rt = hostRuntimes.get(h.id);
            if (rt != null && rt.online) online++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前测试场: ").append(env.name).append(" (").append(env.kind.label).append(", id=").append(env.id).append(")\n");
        sb.append("实验节点在线: ").append(online).append('/').append(hosts.size()).append('\n');
        K8sProbeEngine.K8sSnapshot snap = k8sSnapshots.get(env.id);
        if (snap != null) {
            if (!snap.error.isEmpty()) {
                sb.append("K8s 状态: ").append(snap.error).append('\n');
            } else {
                sb.append("K8s Ready Nodes: ").append(snap.readyNodeCount()).append('/').append(snap.nodes.size())
                        .append(" | Pods: ").append(snap.pods.size()).append(" (异常 ").append(snap.abnormalPodCount()).append(")")
                        .append(" | Warning Events: ").append(snap.warningEventCount()).append('\n');
                int shown = 0;
                for (K8sProbeEngine.K8sPod pod : snap.pods) {
                    if (!pod.abnormal) continue;
                    sb.append("- 异常 Pod: ").append(pod.namespace).append('/').append(pod.name)
                            .append(" [").append(pod.phase).append("] Restarts=").append(pod.restarts).append('\n');
                    if (++shown >= 8) break;
                }
                int evShown = 0;
                for (K8sProbeEngine.K8sEvent ev : snap.events) {
                    if (!ev.isWarning()) continue;
                    sb.append("- Warning Event: ").append(ev.namespace).append('/').append(ev.object)
                            .append(" (").append(ev.reason).append("): ").append(ev.message).append('\n');
                    if (++evShown >= 5) break;
                }
            }
        }
        return sb.toString().trim();
    }

    // =========================================================================
    // PAGE LIFECYCLE & ROOT LAYOUT
    // =========================================================================

    View buildPage() {
        rootPage = new LinearLayout(ctx);
        rootPage.setOrientation(LinearLayout.VERTICAL);
        rootPage.setBackgroundColor(p.BG);

        // Top control bar
        topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setBackgroundColor(p.CARD_ELEVATED);
        topBar.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 10), UiKit.dp(ctx, 16), UiKit.dp(ctx, 10));

        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        envSwitchBtn = UiKit.button(ctx, p, "测试场 ▾", UiKit.BtnStyle.SECONDARY, true);
        envSwitchBtn.setSingleLine(true);
        envSwitchBtn.setEllipsize(TextUtils.TruncateAt.END);
        envSwitchBtn.setOnClickListener(v -> showEnvManagerDialog());
        row1.addView(envSwitchBtn, UiKit.gapEnd(ctx, 8));

        envKindBadge = UiKit.badge(ctx, "K8s", p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22));
        row1.addView(envKindBadge, UiKit.gapEnd(ctx, 10));

        View spacer = new View(ctx);
        row1.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        wallboardBtn = UiKit.button(ctx, p, "大屏看板", UiKit.BtnStyle.SECONDARY, true);
        wallboardBtn.setOnClickListener(v -> setWallboardMode(!wallboardMode));
        row1.addView(wallboardBtn, UiKit.gapEnd(ctx, 6));

        refreshCycleBtn = UiKit.button(ctx, p, refreshCycleLabel(), UiKit.BtnStyle.GHOST, true);
        refreshCycleBtn.setOnClickListener(v -> cycleRefreshInterval());
        row1.addView(refreshCycleBtn, UiKit.gapEnd(ctx, 6));

        refreshNowBtn = UiKit.button(ctx, p, "立即刷新", UiKit.BtnStyle.SECONDARY, true);
        refreshNowBtn.setOnClickListener(v -> refreshActiveEnvAsync(false));
        row1.addView(refreshNowBtn, UiKit.gapEnd(ctx, 6));

        Button saveNoteTopBtn = UiKit.button(ctx, p, "存为笔记", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        saveNoteTopBtn.setOnClickListener(v -> triggerSaveToOpenWebUiNote());
        row1.addView(saveNoteTopBtn, UiKit.gapEnd(ctx, 6));

        addHostBtn = UiKit.button(ctx, p, "+ 节点 / 批量导入", UiKit.BtnStyle.PRIMARY, true);
        addHostBtn.setOnClickListener(v -> showAddNodeActionMenu());
        row1.addView(addHostBtn);
        topBar.addView(UiKit.scrollableRow(ctx, row1));

        segHost = new FrameLayout(ctx);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = UiKit.dp(ctx, 8);
        topBar.addView(segHost, slp);

        rootPage.addView(topBar);
        topBarDivider = UiKit.divider(ctx, p, false);
        rootPage.addView(topBarDivider);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        bodyHost = new LinearLayout(ctx);
        bodyHost.setOrientation(LinearLayout.VERTICAL);
        bodyHost.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 14), UiKit.dp(ctx, 16), UiKit.dp(ctx, 28));
        scroll.addView(bodyHost);
        rootPage.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        renderSegmentedBar();
        renderAll();
        return rootPage;
    }

    void setActive(boolean active) {
        this.pageActive = active;
        ui.removeCallbacks(autoRefreshTask);
        if (!active && wallboardMode) {
            wallboardMode = false;
            host.onSetWallboardMode(false);
        }
        if (active) {
            renderAll();
            refreshActiveEnvAsync(true);
            scheduleNextAutoRefresh();
        }
    }

    void exitWallboardFromHost() {
        if (!wallboardMode) return;
        wallboardMode = false;
        updateTopBarForWallboard();
        renderAll();
    }

    private void setWallboardMode(boolean enabled) {
        if (enabled && resolveActiveEnv() == null) {
            host.toast("请先创建一个测试场后再进入大屏看板");
            return;
        }
        wallboardMode = enabled;
        host.onSetWallboardMode(enabled);
        updateTopBarForWallboard();
        renderAll();
        if (enabled) {
            refreshActiveEnvAsync(true);
        }
    }

    private void updateTopBarForWallboard() {
        if (topBar != null) topBar.setVisibility(wallboardMode ? View.GONE : View.VISIBLE);
        if (topBarDivider != null) topBarDivider.setVisibility(wallboardMode ? View.GONE : View.VISIBLE);
        if (wallboardBtn != null) wallboardBtn.setText(wallboardMode ? "退出大屏" : "大屏看板");
    }

    void refreshAll() {
        renderAll();
        refreshActiveEnvAsync(false);
    }

    private void scheduleNextAutoRefresh() {
        ui.removeCallbacks(autoRefreshTask);
        if (pageActive && refreshIntervalSec > 0) {
            ui.postDelayed(autoRefreshTask, refreshIntervalSec * 1000L);
        }
    }

    private void cycleRefreshInterval() {
        int nextIdx = 0;
        for (int i = 0; i < REFRESH_OPTIONS_SEC.length; i++) {
            if (REFRESH_OPTIONS_SEC[i] == refreshIntervalSec) {
                nextIdx = (i + 1) % REFRESH_OPTIONS_SEC.length;
                break;
            }
        }
        refreshIntervalSec = REFRESH_OPTIONS_SEC[nextIdx];
        if (host.prefs() != null) {
            host.prefs().edit().putInt(PREF_REFRESH_SEC, refreshIntervalSec).apply();
        }
        if (refreshCycleBtn != null) refreshCycleBtn.setText(refreshCycleLabel());
        scheduleNextAutoRefresh();
        host.toast("测试场自动刷新：" + (refreshIntervalSec > 0 ? (refreshIntervalSec + "s") : "已关闭"));
    }

    private String refreshCycleLabel() {
        return refreshIntervalSec > 0 ? ("自动: " + refreshIntervalSec + "s") : "自动: 关";
    }

    private void renderSegmentedBar() {
        if (segHost == null) return;
        segHost.removeAllViews();
        UiKit.SegmentedBar bar = UiKit.segmentedControl(ctx, p,
                new String[]{"总览与节点", "K8s 看板", "宿主机与批量", "导入与笔记"},
                activeSubTab,
                idx -> {
                    activeSubTab = idx;
                    renderAll();
                });
        segHost.addView(UiKit.scrollableRow(ctx, bar));
    }

    private LabStore.LabEnvironment resolveActiveEnv() {
        LabStore store = labStore();
        if (store == null) return null;
        if (activeEnvId != null && !activeEnvId.isEmpty()) {
            LabStore.LabEnvironment e = store.getEnvironment(activeEnvId);
            if (e != null && !e.archived) return e;
        }
        List<LabStore.LabEnvironment> list = store.listEnvironments(false);
        if (list.isEmpty()) {
            activeEnvId = "";
            return null;
        }
        activeEnvId = list.get(0).id;
        if (host.prefs() != null) host.prefs().edit().putString(PREF_ACTIVE_LAB_ENV, activeEnvId).apply();
        return list.get(0);
    }

    private void setActiveEnvId(String envId) {
        this.activeEnvId = envId == null ? "" : envId.trim();
        this.k8sFilterNs = "";
        this.lastBatchSummary = null;
        if (host.prefs() != null) {
            host.prefs().edit().putString(PREF_ACTIVE_LAB_ENV, this.activeEnvId).apply();
        }
        renderAll();
        refreshActiveEnvAsync(false);
        host.onLabStateChanged();
    }

    // =========================================================================
    // BACKGROUND PROBE (NODES + K8S SNAPSHOT)
    // =========================================================================

    /**
     * Pure policy helper (v11.8.1): decides whether a 10s silent auto-refresh should
     * skip rebuilding the full view hierarchy so in-progress user input / soft keyboard
     * are not lost.
     */
    static boolean shouldSkipSilentUiRebuild(int activeSubTab, boolean wallboardMode, boolean hasFocusedEditText) {
        if (wallboardMode) return false;
        return hasFocusedEditText || activeSubTab == 2 || activeSubTab == 3;
    }

    private void refreshActiveEnvAsync(final boolean silent) {
        LabStore store = labStore();
        LabStore.LabEnvironment env = resolveActiveEnv();
        if (store == null || env == null) return;
        if (!refreshing.compareAndSet(false, true)) return;

        final List<LabStore.LabHost> hosts = store.listHosts(env.id);
        final LabStore.LabEnvironment targetEnv = env;
        ui.post(() -> {
            if (refreshNowBtn != null) UiKit.setBtnEnabled(refreshNowBtn, false, "刷新中…");
        });

        bg.execute(() -> {
            try {
                // 1. Concurrent probe of all hosts in the active lab environment
                if (!hosts.isEmpty()) {
                    CountDownLatch latch = new CountDownLatch(hosts.size());
                    for (final LabStore.LabHost h : hosts) {
                        bg.execute(() -> {
                            try {
                                K8sProbeEngine.LabHostRuntime rt = K8sProbeEngine.probeHost(h);
                                hostRuntimes.put(h.id, rt);
                            } catch (Exception ex) {
                                hostRuntimes.put(h.id, K8sProbeEngine.LabHostRuntime.offline(h.id, 0L, String.valueOf(ex.getMessage())));
                            } finally {
                                latch.countDown();
                            }
                        });
                    }
                    try { latch.await(12, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                }

                // 2. Fetch K8s snapshot if control plane node is available (and kind is K8S / K3S / MIXED)
                LabStore.LabHost ctrl = resolveControlHost(targetEnv, hosts);
                if (ctrl != null && (targetEnv.kind != LabStore.LabKind.LINUX || !targetEnv.controlNodeId.isEmpty())) {
                    String cachedK = kubectlCache.get(ctrl.id);
                    K8sProbeEngine.K8sSnapshot snap = K8sProbeEngine.fetchK8sSnapshot(ctrl, cachedK);
                    if (!snap.kubectlFlavor.isEmpty()) kubectlCache.put(ctrl.id, snap.kubectlFlavor);
                    k8sSnapshots.put(targetEnv.id, snap);
                }
            } finally {
                lastRefreshAtMs = System.currentTimeMillis();
                refreshing.set(false);
                ui.post(() -> {
                    if (refreshNowBtn != null) UiKit.setBtnEnabled(refreshNowBtn, true, "立即刷新");
                    boolean focusedEdit = bodyHost != null && (bodyHost.findFocus() instanceof EditText);
                    if (!silent || !shouldSkipSilentUiRebuild(activeSubTab, wallboardMode, focusedEdit)) {
                        renderAll();
                    }
                    host.onLabStateChanged();
                    if (!silent) host.toast("测试场状态已刷新");
                });
            }
        });
    }

    private LabStore.LabHost resolveControlHost(LabStore.LabEnvironment env, List<LabStore.LabHost> hosts) {
        if (env == null || hosts == null || hosts.isEmpty()) return null;
        if (!env.controlNodeId.isEmpty()) {
            for (LabStore.LabHost h : hosts) {
                if (env.controlNodeId.equals(h.id)) return h;
            }
        }
        for (LabStore.LabHost h : hosts) {
            if (h.role == LabStore.HostRole.CONTROL_PLANE) return h;
        }
        return null;
    }

    // =========================================================================
    // MAIN RENDERER
    // =========================================================================

    private void renderAll() {
        if (bodyHost == null) return;
        updateTopBarForWallboard();
        LabStore.LabEnvironment env = resolveActiveEnv();
        if (env == null) {
            if (wallboardMode) {
                wallboardMode = false;
                host.onSetWallboardMode(false);
                updateTopBarForWallboard();
            }
            if (envSwitchBtn != null) envSwitchBtn.setText("无测试场 ▾");
            if (envKindBadge != null) envKindBadge.setVisibility(View.GONE);
            if (addHostBtn != null) UiKit.setBtnEnabled(addHostBtn, false, "+ 节点");
            bodyHost.removeAllViews();
            bodyHost.addView(UiKit.emptyState(
                    ctx, p,
                    "还没有任何测试场（Lab）",
                    "独立隔离的实验环境，与生产集群完全分离。支持 K8s / K3s 看板、IP 段批量导入与跳板机直连。",
                    "快速创建 K8s 测试场",
                    v -> showCreateOrEditEnvDialog(null)));
            return;
        }

        if (envSwitchBtn != null) envSwitchBtn.setText(env.name + " ▾");
        if (envKindBadge != null) {
            envKindBadge.setVisibility(View.VISIBLE);
            envKindBadge.setText(env.kind.label);
        }
        if (addHostBtn != null) UiKit.setBtnEnabled(addHostBtn, true, "+ 节点 / 批量导入");

        bodyHost.removeAllViews();
        if (wallboardMode) {
            renderWallboardView(env);
            return;
        }
        if (activeSubTab == 0) {
            renderOverviewAndHostsTab(env);
        } else if (activeSubTab == 1) {
            renderK8sDashboardTab(env);
        } else if (activeSubTab == 2) {
            renderHypervisorAndBatchTab(env);
        } else {
            renderBatchImportAndNotesTab(env);
        }
    }

    // =========================================================================
    // SUB-TAB 0: 总览与节点
    // =========================================================================

    private void renderOverviewAndHostsTab(LabStore.LabEnvironment env) {
        List<LabStore.LabHost> hosts = labStore().listHosts(env.id);
        K8sProbeEngine.K8sSnapshot snap = k8sSnapshots.get(env.id);

        int onlineCnt = 0;
        double loadSum = 0.0;
        int loadCnt = 0;
        for (LabStore.LabHost h : hosts) {
            K8sProbeEngine.LabHostRuntime rt = hostRuntimes.get(h.id);
            if (rt != null && rt.online) {
                onlineCnt++;
                try {
                    if (!rt.load1.isEmpty()) {
                        loadSum += Double.parseDouble(rt.load1);
                        loadCnt++;
                    }
                } catch (NumberFormatException ignored) { }
            }
        }

        String k8sReadyVal = (snap != null && snap.error.isEmpty())
                ? (snap.readyNodeCount() + "/" + snap.nodes.size()) : "--";
        String k8sReadySub = (snap != null && snap.error.isEmpty())
                ? (snap.kubectlFlavor.isEmpty() ? "K8s Ready" : snap.kubectlFlavor) : "未探测 / 非 K8s";
        int abnPods = (snap != null && snap.error.isEmpty()) ? snap.abnormalPodCount() : 0;
        String podsVal = (snap != null && snap.error.isEmpty())
                ? ((snap.pods.size() - abnPods) + " / " + abnPods) : "--";
        String loadVal = loadCnt > 0 ? String.format(Locale.US, "%.2f", loadSum) : "--";

        // 4 KPI Cards (responsive 2x2 or 4x1)
        boolean compact = UiKit.isCompact(ctx);
        if (compact) {
            LinearLayout r1 = new LinearLayout(ctx);
            r1.setOrientation(LinearLayout.HORIZONTAL);
            r1.addView(UiKit.kpiCard(ctx, p, "节点在线", onlineCnt + "/" + hosts.size(), "实验主机",
                    onlineCnt > 0 ? p.SUCCESS : p.MUTED), kpiLp(true));
            r1.addView(UiKit.kpiCard(ctx, p, "K8s Ready", k8sReadyVal, k8sReadySub,
                    (snap != null && snap.error.isEmpty()) ? p.ACCENT : p.MUTED), kpiLp(false));
            bodyHost.addView(r1, UiKit.gapBottom(ctx, 8));

            LinearLayout r2 = new LinearLayout(ctx);
            r2.setOrientation(LinearLayout.HORIZONTAL);
            r2.addView(UiKit.kpiCard(ctx, p, "Pods 正常/异常", podsVal,
                    abnPods > 0 ? (abnPods + " 个异常需关注") : "全部健康",
                    abnPods > 0 ? p.ERROR : p.SUCCESS), kpiLp(true));
            r2.addView(UiKit.kpiCard(ctx, p, "汇总负载 (1m)", loadVal,
                    loadCnt + " 台已采集", p.ACCENT), kpiLp(false));
            bodyHost.addView(r2, UiKit.gapBottom(ctx, 14));
        } else {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(UiKit.kpiCard(ctx, p, "节点在线", onlineCnt + "/" + hosts.size(), "实验主机",
                    onlineCnt > 0 ? p.SUCCESS : p.MUTED), kpiLp(true));
            row.addView(UiKit.kpiCard(ctx, p, "K8s Ready", k8sReadyVal, k8sReadySub,
                    (snap != null && snap.error.isEmpty()) ? p.ACCENT : p.MUTED), kpiLp(true));
            row.addView(UiKit.kpiCard(ctx, p, "Pods 正常/异常", podsVal,
                    abnPods > 0 ? (abnPods + " 个异常需关注") : "全部健康",
                    abnPods > 0 ? p.ERROR : p.SUCCESS), kpiLp(true));
            row.addView(UiKit.kpiCard(ctx, p, "汇总负载 (1m)", loadVal,
                    loadCnt + " 台已采集", p.ACCENT), kpiLp(false));
            bodyHost.addView(row, UiKit.gapBottom(ctx, 14));
        }

        if (hosts.isEmpty()) {
            bodyHost.addView(UiKit.emptyState(
                    ctx, p,
                    "当前测试场尚无节点",
                    "支持添加单台节点，或使用 IP 段（如 192.168.122.11-14）批量导入多台实验机。",
                    "去批量导入节点",
                    v -> {
                        activeSubTab = 3;
                        renderSegmentedBar();
                        renderAll();
                    }));
            return;
        }

        // Group hosts into Control Plane / Worker / 其他节点
        List<LabStore.LabHost> cpHosts = new ArrayList<>();
        List<LabStore.LabHost> workerHosts = new ArrayList<>();
        List<LabStore.LabHost> otherHosts = new ArrayList<>();
        for (LabStore.LabHost h : hosts) {
            if (h.role == LabStore.HostRole.CONTROL_PLANE || h.id.equals(env.controlNodeId)) {
                cpHosts.add(h);
            } else if (h.role == LabStore.HostRole.WORKER) {
                workerHosts.add(h);
            } else {
                otherHosts.add(h);
            }
        }

        if (!cpHosts.isEmpty()) renderHostGroup(env, "Control Plane (" + cpHosts.size() + ")", cpHosts);
        if (!workerHosts.isEmpty()) renderHostGroup(env, "Worker (" + workerHosts.size() + ")", workerHosts);
        if (!otherHosts.isEmpty()) renderHostGroup(env, "其他节点 (" + otherHosts.size() + ")", otherHosts);
    }

    private LinearLayout.LayoutParams kpiLp(boolean marginEnd) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (marginEnd) lp.setMarginEnd(UiKit.dp(ctx, 8));
        return lp;
    }

    private void renderHostGroup(LabStore.LabEnvironment env, String title, List<LabStore.LabHost> group) {
        TextView hdr = UiKit.text(ctx, title, 12, p.MUTED, true);
        bodyHost.addView(hdr, UiKit.gapBottom(ctx, 6));
        for (LabStore.LabHost h : group) {
            bodyHost.addView(buildHostCard(env, h), UiKit.gapBottom(ctx, 8));
        }
        View gap = new View(ctx);
        bodyHost.addView(gap, new LinearLayout.LayoutParams(1, UiKit.dp(ctx, 6)));
    }

    private View buildHostCard(LabStore.LabEnvironment env, LabStore.LabHost h) {
        K8sProbeEngine.LabHostRuntime rt = hostRuntimes.get(h.id);
        boolean online = rt != null && rt.online;
        boolean isCtrl = h.id.equals(env.controlNodeId);

        LinearLayout card = UiKit.panel(ctx, p);
        // Header row: status dot + name + role badge + control badge + latency
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.dot(ctx, online ? p.SUCCESS : (rt == null ? p.MUTED : p.ERROR), 8, 8));
        top.addView(UiKit.text(ctx, h.name, 14, p.FG, true), UiKit.gapEnd(ctx, 8));
        top.addView(UiKit.badge(ctx, h.role.label, p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 34 : 22)), UiKit.gapEnd(ctx, 6));
        if (isCtrl) {
            top.addView(UiKit.badge(ctx, "控制面", p.SUCCESS, UiKit.withAlpha(p.SUCCESS, p.dark ? 36 : 24)), UiKit.gapEnd(ctx, 6));
        }
        View sp = new View(ctx);
        top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        String latTxt = online ? (rt.latencyMs + "ms") : (rt == null ? "未探测" : "离线");
        top.addView(UiKit.mono(ctx, latTxt, 11, online ? p.SUCCESS : p.MUTED));
        card.addView(top);

        // Subtitle: user@host:port + auth + jump node
        StringBuilder meta = new StringBuilder();
        meta.append(h.sshUser).append('@').append(h.host).append(':').append(h.port);
        if (h.authMode == SshKeyVault.AuthMode.KEYPAIR && !h.keyId.isEmpty()) {
            meta.append(" · 密钥:").append(SshKeyVault.keyAliasFromPath(h.keyId));
        } else {
            boolean hasPwd = host.sshCredentialVault() != null && host.sshCredentialVault().hasAnyPassword(h.id);
            meta.append(hasPwd ? " · 密码已就绪" : " · 未输入密码");
        }
        if (!h.jumpNodeId.isEmpty()) {
            meta.append(" · 跳板:").append(resolveJumpLabel(h.jumpNodeId));
        }
        card.addView(UiKit.mono(ctx, meta.toString(), 11, p.MUTED), UiKit.gapTop(ctx, 4));

        // Metrics + service state badges
        if (online) {
            String cpuTxt = rt.cpuPct >= 0 ? ("CPU " + rt.cpuPct + "%") : "CPU --";
            String memTxt = rt.memTotalMb > 0 ? ("MEM " + rt.memPct() + "% (" + rt.memUsedMb + "/" + rt.memTotalMb + "M)") : "MEM --";
            String diskTxt = rt.diskPct >= 0 ? ("DISK " + rt.diskPct + "%") : "DISK --";
            String loadTxt = rt.load1.isEmpty() ? "" : (" · Load " + rt.load1);
            card.addView(UiKit.mono(ctx, cpuTxt + " · " + memTxt + " · " + diskTxt + loadTxt, 11, p.FG), UiKit.gapTop(ctx, 6));

            LinearLayout svcRow = new LinearLayout(ctx);
            svcRow.setOrientation(LinearLayout.HORIZONTAL);
            addSvcBadgeIfPresent(svcRow, "kubelet", rt.kubeletState);
            addSvcBadgeIfPresent(svcRow, "containerd", rt.containerdState);
            addSvcBadgeIfPresent(svcRow, "etcd", rt.etcdState);
            addSvcBadgeIfPresent(svcRow, "docker", rt.dockerState);
            if (svcRow.getChildCount() > 0) {
                card.addView(UiKit.scrollableRow(ctx, svcRow), UiKit.gapTop(ctx, 6));
            }
        } else if (rt != null && !rt.error.isEmpty()) {
            card.addView(UiKit.mono(ctx, "错误: " + rt.error, 11, p.ERROR), UiKit.gapTop(ctx, 5));
        }

        // Action bar
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button sshBtn = UiKit.button(ctx, p, "SSH 终端", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        sshBtn.setOnClickListener(v -> ensureHostAuthThen(h, () ->
                host.onOpenNativeSsh(h.toBuildNode(), "Lab: " + h.name, null)));
        actions.addView(sshBtn, UiKit.gapEnd(ctx, 6));

        Button logBtn = UiKit.button(ctx, p, "kubelet 日志", UiKit.BtnStyle.SECONDARY, true);
        logBtn.setOnClickListener(v -> ensureHostAuthThen(h, () -> fetchKubeletLogs(h)));
        actions.addView(logBtn, UiKit.gapEnd(ctx, 6));

        if (!isCtrl) {
            Button ctrlBtn = UiKit.button(ctx, p, "设为控制面", UiKit.BtnStyle.GHOST, true);
            ctrlBtn.setOnClickListener(v -> setControlNode(env, h.id));
            actions.addView(ctrlBtn, UiKit.gapEnd(ctx, 6));
        }

        if (h.authMode == SshKeyVault.AuthMode.PASSWORD) {
            Button pwdBtn = UiKit.button(ctx, p, "密码", UiKit.BtnStyle.GHOST, true);
            pwdBtn.setOnClickListener(v -> showPasswordPromptDialog(h, () -> refreshActiveEnvAsync(false)));
            actions.addView(pwdBtn, UiKit.gapEnd(ctx, 6));
        }

        Button editBtn = UiKit.button(ctx, p, "编辑", UiKit.BtnStyle.GHOST, true);
        editBtn.setOnClickListener(v -> showCreateOrEditHostDialog(env, h));
        actions.addView(editBtn, UiKit.gapEnd(ctx, 6));

        Button delBtn = UiKit.button(ctx, p, "删除", UiKit.BtnStyle.DANGER, true);
        delBtn.setOnClickListener(v -> confirmDeleteHost(h));
        actions.addView(delBtn);

        card.addView(UiKit.scrollableRow(ctx, actions), UiKit.gapTop(ctx, 8));
        return card;
    }

    private void addSvcBadgeIfPresent(LinearLayout row, String name, String state) {
        if (state == null || state.isEmpty()) return;
        boolean ok = "active".equalsIgnoreCase(state);
        int fg = ok ? p.SUCCESS : p.WARN;
        int bgCol = UiKit.withAlpha(fg, p.dark ? 36 : 22);
        row.addView(UiKit.badge(ctx, name + ":" + state, fg, bgCol), UiKit.gapEnd(ctx, 6));
    }

    private void fetchKubeletLogs(LabStore.LabHost h) {
        host.toast("正在读取 " + h.name + " 的 kubelet 日志…");
        bg.execute(() -> {
            PtyClient.ExecResult res = NativeSshManager.shared().exec(
                    h.toBuildNode(), K8sProbeEngine.buildKubeletLogsCmd(80), 12_000, null);
            String body = (res.output == null || res.output.trim().isEmpty()) ? "(无输出)" : res.output;
            ui.post(() -> host.onShowTextViewer("kubelet 日志 · " + h.name, body));
        });
    }

    private void setControlNode(LabStore.LabEnvironment env, String hostId) {
        try {
            labStore().upsertEnvironment(env.withControlNodeId(hostId));
            kubectlCache.remove(hostId);
            host.toast("已指定控制面节点，正在探测 K8s…");
            renderAll();
            refreshActiveEnvAsync(false);
        } catch (IOException e) {
            host.toast("保存控制面失败: " + e.getMessage());
        }
    }

    // =========================================================================
    // SUB-TAB 1: K8s 看板
    // =========================================================================

    private void renderK8sDashboardTab(LabStore.LabEnvironment env) {
        List<LabStore.LabHost> hosts = labStore().listHosts(env.id);
        LabStore.LabHost ctrl = resolveControlHost(env, hosts);
        K8sProbeEngine.K8sSnapshot snap = k8sSnapshots.get(env.id);

        if (ctrl == null) {
            bodyHost.addView(UiKit.pageStateBanner(
                    ctx, p, UiKit.PageState.STALE,
                    "当前测试场尚未指定控制面节点（Control Plane），无法拉取 K8s 状态。",
                    "指定控制面节点",
                    v -> showPickControlNodeDialog(env, hosts)), UiKit.gapBottom(ctx, 12));
            return;
        }

        if (snap == null) {
            bodyHost.addView(UiKit.pageStateBanner(
                    ctx, p, UiKit.PageState.EMPTY,
                    "控制面: " + ctrl.name + " (" + ctrl.host + ") · 尚未拉取 K8s 快照。",
                    "立即拉取 K8s",
                    v -> refreshActiveEnvAsync(false)), UiKit.gapBottom(ctx, 12));
            return;
        }

        if (!snap.error.isEmpty()) {
            bodyHost.addView(UiKit.pageStateBanner(
                    ctx, p, UiKit.PageState.ERROR,
                    "控制面 " + ctrl.name + " K8s 探测失败：" + snap.error,
                    "切换控制面",
                    v -> showPickControlNodeDialog(env, hosts)), UiKit.gapBottom(ctx, 12));
            return;
        }

        // Control plane info + Namespace filter + Only-Abnormal toggle
        LinearLayout filterBar = new LinearLayout(ctx);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterBar.setGravity(Gravity.CENTER_VERTICAL);

        filterBar.addView(UiKit.badge(ctx, snap.kubectlFlavor, p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22)),
                UiKit.gapEnd(ctx, 8));
        if (!snap.contextName.isEmpty()) {
            filterBar.addView(UiKit.mono(ctx, snap.contextName, 11, p.MUTED), UiKit.gapEnd(ctx, 10));
        }

        Button nsBtn = UiKit.button(ctx, p,
                "NS: " + (k8sFilterNs.isEmpty() ? "全部" : k8sFilterNs) + " ▾",
                UiKit.BtnStyle.SECONDARY, true);
        nsBtn.setOnClickListener(v -> showNamespacePickerDialog(snap.namespaces));
        filterBar.addView(nsBtn, UiKit.gapEnd(ctx, 8));

        Button abnBtn = UiKit.button(ctx, p,
                k8sOnlyAbnormal ? "✓ 仅看异常" : "仅看异常",
                k8sOnlyAbnormal ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.GHOST, true);
        abnBtn.setOnClickListener(v -> {
            k8sOnlyAbnormal = !k8sOnlyAbnormal;
            renderAll();
        });
        filterBar.addView(abnBtn, UiKit.gapEnd(ctx, 8));

        Button switchCtrlBtn = UiKit.button(ctx, p, "控制面: " + ctrl.name, UiKit.BtnStyle.GHOST, true);
        switchCtrlBtn.setOnClickListener(v -> showPickControlNodeDialog(env, hosts));
        filterBar.addView(switchCtrlBtn, UiKit.gapEnd(ctx, 8));

        Button saveK8sNoteBtn = UiKit.button(ctx, p, "存为 OpenWebUI 笔记", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        saveK8sNoteBtn.setOnClickListener(v -> triggerSaveToOpenWebUiNote());
        filterBar.addView(saveK8sNoteBtn);

        bodyHost.addView(UiKit.scrollableRow(ctx, filterBar), UiKit.gapBottom(ctx, 12));

        // 1. Nodes section
        renderK8sNodesSection(snap);
        // 2. Pods section (abnormal first, clickable -> InspectorDrawer)
        renderK8sPodsSection(ctrl, snap);
        // 3. Deployments section
        renderK8sDeploymentsSection(snap);
        // 4. Services & Endpoints section
        renderK8sServicesSection(snap);
        // 5. Warning Events timeline
        renderK8sEventsSection(snap);
    }

    private void renderK8sNodesSection(K8sProbeEngine.K8sSnapshot snap) {
        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.NETWORK,
                "Nodes (" + snap.readyNodeCount() + "/" + snap.nodes.size() + " Ready)",
                "Kubernetes 节点状态与污点 (Taints)", null), UiKit.gapBottom(ctx, 8));
        if (snap.nodes.isEmpty()) {
            panel.addView(UiKit.mono(ctx, "(无节点记录)", 11, p.MUTED));
        } else {
            for (K8sProbeEngine.K8sNode n : snap.nodes) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                row.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                top.addView(UiKit.dot(ctx, n.isReady() ? p.SUCCESS : p.ERROR, 8, 8));
                top.addView(UiKit.text(ctx, n.name, 13, p.FG, true), UiKit.gapEnd(ctx, 8));
                top.addView(UiKit.badge(ctx, n.status, n.isReady() ? p.SUCCESS : p.ERROR,
                        UiKit.withAlpha(n.isReady() ? p.SUCCESS : p.ERROR, p.dark ? 36 : 22)), UiKit.gapEnd(ctx, 6));
                top.addView(UiKit.badge(ctx, n.roles, p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 20)));
                row.addView(top);

                row.addView(UiKit.mono(ctx,
                        n.internalIp + " · " + n.version + (n.cri.isEmpty() ? "" : (" · " + n.cri)) + " · Pods " + n.podCount,
                        11, p.MUTED), UiKit.gapTop(ctx, 4));
                if (!n.taints.isEmpty()) {
                    row.addView(UiKit.badge(ctx, "Taints: " + n.taints, p.WARN,
                            UiKit.withAlpha(p.WARN, p.dark ? 36 : 22)), UiKit.gapTop(ctx, 5));
                }
                panel.addView(row, UiKit.gapBottom(ctx, 6));
            }
        }
        bodyHost.addView(panel, UiKit.gapBottom(ctx, 12));
    }

    private void renderK8sPodsSection(LabStore.LabHost ctrl, K8sProbeEngine.K8sSnapshot snap) {
        List<K8sProbeEngine.K8sPod> filtered = new ArrayList<>();
        for (K8sProbeEngine.K8sPod pod : snap.pods) {
            if (!k8sFilterNs.isEmpty() && !k8sFilterNs.equals(pod.namespace)) continue;
            if (k8sOnlyAbnormal && !pod.abnormal) continue;
            filtered.add(pod);
        }

        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.COMPUTE,
                "Pods (" + filtered.size() + " / 异常 " + snap.abnormalPodCount() + ")",
                "异常置顶 · 点击任意 Pod 打开日志 / Describe / YAML / Exec 抽屉", null), UiKit.gapBottom(ctx, 8));

        if (filtered.isEmpty()) {
            panel.addView(UiKit.mono(ctx, k8sOnlyAbnormal ? "当前筛选下无异常 Pod ✓" : "(无 Pod)", 11, p.MUTED));
        } else {
            int limit = Math.min(80, filtered.size());
            for (int i = 0; i < limit; i++) {
                final K8sProbeEngine.K8sPod pod = filtered.get(i);
                int accent = pod.abnormal ? (pod.severityRank() == 0 ? p.ERROR : p.WARN) : p.SUCCESS;
                int bgCol = pod.abnormal ? UiKit.withAlpha(accent, p.dark ? 28 : 16) : p.CARD_ELEVATED;
                int strokeCol = pod.abnormal ? UiKit.withAlpha(accent, 130) : p.EDGE;

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                row.setBackground(UiKit.rippleBg(bgCol, UiKit.dp(ctx, 8), strokeCol, UiKit.dp(ctx, 1), p.ripple));
                row.setOnClickListener(v -> openPodInspectorDrawer(ctrl, snap.kubectlFlavor, pod));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                top.addView(UiKit.dot(ctx, accent, 8, 8));
                TextView nameTv = UiKit.text(ctx, pod.namespace + " / " + pod.name, 13, p.FG, true);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(nameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(UiKit.badge(ctx, pod.phase, accent, UiKit.withAlpha(accent, p.dark ? 40 : 24)));
                row.addView(top);

                row.addView(UiKit.mono(ctx,
                        "Ready " + pod.ready + " · Restarts " + pod.restarts
                                + " · Node " + (pod.nodeName.isEmpty() ? "-" : pod.nodeName)
                                + (pod.podIp.isEmpty() ? "" : (" · " + pod.podIp))
                                + " · Age " + pod.age,
                        11, p.MUTED), UiKit.gapTop(ctx, 4));

                panel.addView(row, UiKit.gapBottom(ctx, 6));
            }
        }
        bodyHost.addView(panel, UiKit.gapBottom(ctx, 12));
    }

    private void renderK8sDeploymentsSection(K8sProbeEngine.K8sSnapshot snap) {
        List<K8sProbeEngine.K8sDeployment> filtered = new ArrayList<>();
        for (K8sProbeEngine.K8sDeployment d : snap.deployments) {
            if (!k8sFilterNs.isEmpty() && !k8sFilterNs.equals(d.namespace)) continue;
            if (k8sOnlyAbnormal && d.isHealthy()) continue;
            filtered.add(d);
        }

        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.STORAGE,
                "Deployments (" + filtered.size() + ")",
                "副本就绪状态", null), UiKit.gapBottom(ctx, 8));
        if (filtered.isEmpty()) {
            panel.addView(UiKit.mono(ctx, "(无匹配 Deployment)", 11, p.MUTED));
        } else {
            for (K8sProbeEngine.K8sDeployment d : filtered) {
                int col = d.isHealthy() ? p.SUCCESS : p.WARN;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
                row.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
                row.addView(UiKit.dot(ctx, col, 7, 8));
                TextView tv = UiKit.mono(ctx, d.namespace + "/" + d.name, 12, p.FG);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(UiKit.badge(ctx, d.readyReplicas + "/" + d.desiredReplicas + " · " + d.age,
                        col, UiKit.withAlpha(col, p.dark ? 36 : 22)));
                panel.addView(row, UiKit.gapBottom(ctx, 5));
            }
        }
        bodyHost.addView(panel, UiKit.gapBottom(ctx, 12));
    }

    private void renderK8sServicesSection(K8sProbeEngine.K8sSnapshot snap) {
        List<K8sProbeEngine.K8sService> filtered = new ArrayList<>();
        for (K8sProbeEngine.K8sService s : snap.services) {
            if (!k8sFilterNs.isEmpty() && !k8sFilterNs.equals(s.namespace)) continue;
            if (k8sOnlyAbnormal && s.endpointCount > 0) continue;
            filtered.add(s);
        }

        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.NETWORK,
                "Services & Endpoints (" + filtered.size() + ")",
                "0 Endpoint 将以琥珀色告警，便于快速定位选择器/就绪探针问题", null), UiKit.gapBottom(ctx, 8));
        if (filtered.isEmpty()) {
            panel.addView(UiKit.mono(ctx, "(无匹配 Service)", 11, p.MUTED));
        } else {
            for (K8sProbeEngine.K8sService s : filtered) {
                boolean zeroEp = s.endpointCount == 0;
                int col = zeroEp ? p.WARN : p.SUCCESS;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
                row.setBackground(UiKit.roundBg(
                        zeroEp ? UiKit.withAlpha(p.WARN, p.dark ? 24 : 14) : p.CARD_ELEVATED,
                        UiKit.dp(ctx, 8), zeroEp ? UiKit.withAlpha(p.WARN, 130) : p.EDGE, UiKit.dp(ctx, 1)));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                TextView tv = UiKit.mono(ctx, s.namespace + "/" + s.name, 12, p.FG);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(UiKit.badge(ctx, s.type, p.ACCENT, UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 20)), UiKit.gapEnd(ctx, 6));
                top.addView(UiKit.badge(ctx, zeroEp ? "0 EP ⚠" : (s.endpointCount + " EP"),
                        col, UiKit.withAlpha(col, p.dark ? 38 : 22)));
                row.addView(top);

                row.addView(UiKit.mono(ctx,
                        s.clusterIp + (s.ports.isEmpty() ? "" : (" · " + s.ports)),
                        11, p.MUTED), UiKit.gapTop(ctx, 3));
                panel.addView(row, UiKit.gapBottom(ctx, 5));
            }
        }
        bodyHost.addView(panel, UiKit.gapBottom(ctx, 12));
    }

    private void renderK8sEventsSection(K8sProbeEngine.K8sSnapshot snap) {
        List<K8sProbeEngine.K8sEvent> filtered = new ArrayList<>();
        for (K8sProbeEngine.K8sEvent ev : snap.events) {
            if (!k8sFilterNs.isEmpty() && !k8sFilterNs.equals(ev.namespace)) continue;
            if (k8sOnlyAbnormal && !ev.isWarning()) continue;
            filtered.add(ev);
        }

        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.BELL,
                "Events 时间线 (Warning " + snap.warningEventCount() + ")",
                "Warning 置顶展示，最多保留 60 条", null), UiKit.gapBottom(ctx, 8));
        if (filtered.isEmpty()) {
            panel.addView(UiKit.mono(ctx, "(暂无事件)", 11, p.MUTED));
        } else {
            int limit = Math.min(30, filtered.size());
            for (int i = 0; i < limit; i++) {
                K8sProbeEngine.K8sEvent ev = filtered.get(i);
                int col = ev.isWarning() ? p.WARN : p.MUTED;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
                row.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                top.addView(UiKit.badge(ctx, ev.reason.isEmpty() ? ev.type : ev.reason, col,
                        UiKit.withAlpha(col, p.dark ? 36 : 22)), UiKit.gapEnd(ctx, 6));
                TextView objTv = UiKit.mono(ctx, ev.namespace + "/" + ev.object, 11, p.FG);
                objTv.setSingleLine(true);
                objTv.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(objTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(UiKit.mono(ctx, "x" + ev.count + " · " + ev.lastSeen, 10, p.MUTED));
                row.addView(top);

                row.addView(UiKit.text(ctx, ev.message, 12, p.MUTED, false), UiKit.gapTop(ctx, 4));
                panel.addView(row, UiKit.gapBottom(ctx, 5));
            }
        }
        bodyHost.addView(panel, UiKit.gapBottom(ctx, 12));
    }

    // =========================================================================
    // POD INSPECTOR DRAWER ([日志 | Describe & Events | YAML] + Exec / Delete)
    // =========================================================================

    private void openPodInspectorDrawer(LabStore.LabHost ctrl, String kubectl, K8sProbeEngine.K8sPod pod) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;

        final int[] tabIdx = {0}; // 0=Logs, 1=Describe, 2=YAML
        final boolean[] prevLogs = {false};
        final String[] selectedContainer = {pod.containers.isEmpty() ? "" : pod.containers.get(0)};

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);

        final TextView outputTv = UiKit.mono(ctx, "加载中…", 11, p.terminalText);
        outputTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        outputTv.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10));
        outputTv.setTextIsSelectable(true);

        final LinearLayout logControls = new LinearLayout(ctx);
        logControls.setOrientation(LinearLayout.HORIZONTAL);
        logControls.setGravity(Gravity.CENTER_VERTICAL);

        final long[] tokenRef = {0L};
        final String targetId = "lab_pod:" + pod.namespace + "/" + pod.name;

        final Runnable loadContent = () -> {
            outputTv.setText("正在从控制面 " + ctrl.name + " 拉取数据…");
            String cmd;
            if (tabIdx[0] == 0) {
                cmd = K8sProbeEngine.buildPodLogsCmd(kubectl, pod.namespace, pod.name, selectedContainer[0], prevLogs[0], 150);
            } else if (tabIdx[0] == 1) {
                cmd = K8sProbeEngine.buildPodDescribeCmd(kubectl, pod.namespace, pod.name);
            } else {
                cmd = K8sProbeEngine.buildPodYamlCmd(kubectl, pod.namespace, pod.name);
            }
            final String finalCmd = cmd;
            bg.execute(() -> {
                PtyClient.ExecResult res = NativeSshManager.shared().exec(ctrl.toBuildNode(), finalCmd, 18_000, null);
                String text = (res.output == null || res.output.trim().isEmpty()) ? "(无输出)" : res.output;
                ui.post(() -> {
                    if (drawer.isSessionActive(tokenRef[0], targetId)) {
                        outputTv.setText(text);
                    }
                });
            });
        };

        UiKit.SegmentedBar seg = UiKit.segmentedControl(ctx, p,
                new String[]{"日志", "Describe & Events", "YAML"}, 0,
                idx -> {
                    tabIdx[0] = idx;
                    logControls.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
                    loadContent.run();
                });
        content.addView(UiKit.scrollableRow(ctx, seg), UiKit.gapBottom(ctx, 8));

        // Log controls (--previous toggle + container picker + refresh)
        Button prevBtn = UiKit.button(ctx, p, "--previous: 关", UiKit.BtnStyle.GHOST, true);
        prevBtn.setOnClickListener(v -> {
            prevLogs[0] = !prevLogs[0];
            prevBtn.setText(prevLogs[0] ? "--previous: 开" : "--previous: 关");
            loadContent.run();
        });
        logControls.addView(prevBtn, UiKit.gapEnd(ctx, 6));

        if (pod.containers.size() > 1) {
            Button contBtn = UiKit.button(ctx, p, "容器: " + selectedContainer[0] + " ▾", UiKit.BtnStyle.SECONDARY, true);
            contBtn.setOnClickListener(v -> {
                String[] arr = pod.containers.toArray(new String[0]);
                new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle("选择容器")
                        .setItems(arr, (d, which) -> {
                            selectedContainer[0] = arr[which];
                            contBtn.setText("容器: " + selectedContainer[0] + " ▾");
                            loadContent.run();
                        }).show();
            });
            logControls.addView(contBtn, UiKit.gapEnd(ctx, 6));
        }

        Button reloadBtn = UiKit.button(ctx, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        reloadBtn.setOnClickListener(v -> loadContent.run());
        logControls.addView(reloadBtn, UiKit.gapEnd(ctx, 6));

        Button copyBtn = UiKit.button(ctx, p, "复制", UiKit.BtnStyle.GHOST, true);
        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("pod_out", outputTv.getText()));
            host.toast("已复制到剪贴板");
        });
        logControls.addView(copyBtn);

        content.addView(UiKit.scrollableRow(ctx, logControls), UiKit.gapBottom(ctx, 8));
        content.addView(outputTv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Sticky footer: Exec + Delete/Restart Pod
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);

        Button execBtn = UiKit.button(ctx, p, "Exec 进终端", UiKit.BtnStyle.PRIMARY, true);
        execBtn.setOnClickListener(v -> {
            String execCmd = K8sProbeEngine.buildPodExecCmd(kubectl, pod.namespace, pod.name, selectedContainer[0]);
            drawer.close();
            host.onOpenNativeSsh(ctrl.toBuildNode(), "Exec: " + pod.name, execCmd);
        });
        footer.addView(execBtn, UiKit.gapEnd(ctx, 8));

        Button deleteBtn = UiKit.button(ctx, p, "重启 / 删除 Pod", UiKit.BtnStyle.DANGER, true);
        deleteBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("确认删除 Pod")
                .setMessage("将执行 kubectl delete pod -n " + pod.namespace + " " + pod.name + "。\n若由 Deployment/StatefulSet 管理，控制器将自动重建以实现重启。")
                .setPositiveButton("确认删除", (d, w) -> {
                    String delCmd = K8sProbeEngine.buildPodDeleteCmd(kubectl, pod.namespace, pod.name);
                    host.toast("正在删除 Pod " + pod.name + "…");
                    bg.execute(() -> {
                        PtyClient.ExecResult r = NativeSshManager.shared().exec(ctrl.toBuildNode(), delCmd, 15_000, null);
                        ui.post(() -> {
                            if (r.exitCode == 0) {
                                host.toast("已删除 Pod " + pod.name);
                                drawer.close();
                                refreshActiveEnvAsync(false);
                            } else {
                                host.onShowTextViewer("删除 Pod 失败", r.output);
                            }
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show());
        footer.addView(deleteBtn);

        tokenRef[0] = drawer.open(
                targetId,
                pod.name,
                pod.namespace + " · " + pod.phase + " · Ready " + pod.ready + " · Node " + pod.nodeName,
                content,
                footer,
                true,
                null);
        loadContent.run();
    }

    // =========================================================================
    // WALLBOARD MODE (v11.7.0 大屏看板)
    // =========================================================================

    private void renderWallboardView(LabStore.LabEnvironment env) {
        List<LabStore.LabHost> hosts = labStore().listHosts(env.id);
        K8sProbeEngine.K8sSnapshot snap = k8sSnapshots.get(env.id);

        int onlineCnt = 0;
        for (LabStore.LabHost h : hosts) {
            K8sProbeEngine.LabHostRuntime rt = hostRuntimes.get(h.id);
            if (rt != null && rt.online) onlineCnt++;
        }

        boolean hasK8s = snap != null && snap.error.isEmpty();
        int readyNodes = hasK8s ? snap.readyNodeCount() : 0;
        int totalK8sNodes = hasK8s ? snap.nodes.size() : 0;
        int abnPods = hasK8s ? snap.abnormalPodCount() : 0;
        int runningPods = hasK8s ? Math.max(0, snap.pods.size() - abnPods) : 0;
        int warnEvents = hasK8s ? snap.warningEventCount() : 0;
        int totalAlerts = abnPods + warnEvents;

        // Compact wallboard status bar
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 10));
        bar.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 10), p.EDGE, UiKit.dp(ctx, 1)));

        bar.addView(UiKit.dot(ctx, totalAlerts > 0 ? p.ERROR : p.SUCCESS, 10, 10));
        bar.addView(UiKit.text(ctx, env.name, 16, p.FG, true), UiKit.gapEnd(ctx, 8));
        bar.addView(UiKit.badge(ctx, "WALLBOARD · " + env.kind.label, p.ACCENT,
                UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24)), UiKit.gapEnd(ctx, 10));
        bar.addView(UiKit.mono(ctx,
                "刷新: " + formatRefreshClock(lastRefreshAtMs) + " · " + refreshCycleLabel(),
                11, p.MUTED), UiKit.gapEnd(ctx, 10));

        View sp = new View(ctx);
        bar.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));

        Button wbRefreshBtn = UiKit.button(ctx, p, "立即刷新", UiKit.BtnStyle.SECONDARY, true);
        wbRefreshBtn.setOnClickListener(v -> refreshActiveEnvAsync(false));
        bar.addView(wbRefreshBtn, UiKit.gapEnd(ctx, 8));

        Button wbExitBtn = UiKit.button(ctx, p, "退出大屏", UiKit.BtnStyle.DANGER, true);
        wbExitBtn.setOnClickListener(v -> setWallboardMode(false));
        bar.addView(wbExitBtn);

        bodyHost.addView(UiKit.scrollableRow(ctx, bar), UiKit.gapBottom(ctx, 12));

        // Large 4-card KPI row (24sp numbers)
        View kpi1 = buildWallboardKpiCard("在线节点", onlineCnt + "/" + hosts.size(),
                hosts.isEmpty() ? "暂无节点" : "实验主机在线",
                onlineCnt == hosts.size() && !hosts.isEmpty() ? p.SUCCESS : (onlineCnt > 0 ? p.WARN : p.MUTED));
        View kpi2 = buildWallboardKpiCard("K8s Ready Nodes",
                hasK8s ? (readyNodes + "/" + totalK8sNodes) : "--",
                hasK8s ? (snap.kubectlFlavor.isEmpty() ? "集群就绪" : snap.kubectlFlavor) : "未探测 / 非 K8s",
                hasK8s ? (readyNodes == totalK8sNodes ? p.SUCCESS : p.WARN) : p.MUTED);
        View kpi3 = buildWallboardKpiCard("运行 Pods",
                hasK8s ? String.valueOf(runningPods) : "--",
                hasK8s ? ("总计 " + snap.pods.size() + " Pods") : "等待快照",
                hasK8s ? p.ACCENT : p.MUTED);
        View kpi4 = buildWallboardKpiCard("异常 Pods & Warnings",
                hasK8s ? (abnPods + " / " + warnEvents) : "--",
                totalAlerts > 0 ? "需立即排查告警" : "集群健康无告警",
                totalAlerts > 0 ? p.ERROR : p.SUCCESS);

        boolean compact = UiKit.isCompact(ctx);
        if (compact) {
            LinearLayout r1 = new LinearLayout(ctx);
            r1.setOrientation(LinearLayout.HORIZONTAL);
            r1.addView(kpi1, kpiLp(true));
            r1.addView(kpi2, kpiLp(false));
            bodyHost.addView(r1, UiKit.gapBottom(ctx, 8));

            LinearLayout r2 = new LinearLayout(ctx);
            r2.setOrientation(LinearLayout.HORIZONTAL);
            r2.addView(kpi3, kpiLp(true));
            r2.addView(kpi4, kpiLp(false));
            bodyHost.addView(r2, UiKit.gapBottom(ctx, 12));
        } else {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(kpi1, kpiLp(true));
            row.addView(kpi2, kpiLp(true));
            row.addView(kpi3, kpiLp(true));
            row.addView(kpi4, kpiLp(false));
            bodyHost.addView(row, UiKit.gapBottom(ctx, 12));
        }

        // Left column: Abnormal Pods & Warning Events real-time alert stream
        LinearLayout leftPanel = UiKit.panel(ctx, p);
        leftPanel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.BELL,
                "异常 Pods & Warning Events 实时告警流",
                hasK8s ? ("异常 Pod " + abnPods + " · Warning Event " + warnEvents) : "未探测 K8s 控制面",
                null), UiKit.gapBottom(ctx, 8));

        if (!hasK8s) {
            leftPanel.addView(UiKit.mono(ctx,
                    snap != null && !snap.error.isEmpty() ? ("K8s 探测错误: " + snap.error) : "尚未拉取 K8s 快照，请确认已指定控制面节点。",
                    12, p.MUTED));
        } else if (totalAlerts == 0) {
            LinearLayout okBox = new LinearLayout(ctx);
            okBox.setOrientation(LinearLayout.HORIZONTAL);
            okBox.setGravity(Gravity.CENTER_VERTICAL);
            okBox.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14));
            okBox.setBackground(UiKit.roundBg(UiKit.withAlpha(p.SUCCESS, p.dark ? 32 : 20),
                    UiKit.dp(ctx, 8), UiKit.withAlpha(p.SUCCESS, 120), UiKit.dp(ctx, 1)));
            okBox.addView(UiKit.dot(ctx, p.SUCCESS, 10, 10));
            okBox.addView(UiKit.text(ctx, "所有 Pod 与事件均健康，无异常告警 ✓", 14, p.SUCCESS, true));
            leftPanel.addView(okBox);
        } else {
            int shownPods = 0;
            for (K8sProbeEngine.K8sPod pod : snap.pods) {
                if (!pod.abnormal) continue;
                int col = pod.severityRank() == 0 ? p.ERROR : p.WARN;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                row.setBackground(UiKit.roundBg(UiKit.withAlpha(col, p.dark ? 30 : 16),
                        UiKit.dp(ctx, 8), UiKit.withAlpha(col, 130), UiKit.dp(ctx, 1)));
                LinearLayout t = new LinearLayout(ctx);
                t.setOrientation(LinearLayout.HORIZONTAL);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.addView(UiKit.badge(ctx, pod.phase, col, UiKit.withAlpha(col, p.dark ? 45 : 26)), UiKit.gapEnd(ctx, 6));
                TextView tv = UiKit.mono(ctx, pod.namespace + "/" + pod.name, 12, p.FG);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                t.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                t.addView(UiKit.mono(ctx, "Restarts " + pod.restarts, 11, col));
                row.addView(t);
                row.addView(UiKit.mono(ctx, "Ready " + pod.ready + " · Node " + (pod.nodeName.isEmpty() ? "-" : pod.nodeName), 11, p.MUTED), UiKit.gapTop(ctx, 3));
                leftPanel.addView(row, UiKit.gapBottom(ctx, 6));
                if (++shownPods >= 10) break;
            }
            int shownEv = 0;
            for (K8sProbeEngine.K8sEvent ev : snap.events) {
                if (!ev.isWarning()) continue;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
                row.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), UiKit.withAlpha(p.WARN, 110), UiKit.dp(ctx, 1)));
                LinearLayout t = new LinearLayout(ctx);
                t.setOrientation(LinearLayout.HORIZONTAL);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.addView(UiKit.badge(ctx, ev.reason.isEmpty() ? "Warning" : ev.reason, p.WARN,
                        UiKit.withAlpha(p.WARN, p.dark ? 38 : 22)), UiKit.gapEnd(ctx, 6));
                TextView objTv = UiKit.mono(ctx, ev.namespace + "/" + ev.object, 11, p.FG);
                objTv.setSingleLine(true);
                objTv.setEllipsize(TextUtils.TruncateAt.END);
                t.addView(objTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                t.addView(UiKit.mono(ctx, "x" + ev.count, 10, p.MUTED));
                row.addView(t);
                row.addView(UiKit.text(ctx, ev.message, 12, p.MUTED, false), UiKit.gapTop(ctx, 3));
                leftPanel.addView(row, UiKit.gapBottom(ctx, 6));
                if (++shownEv >= 8) break;
            }
        }

        // Right column: Lab hosts load overview
        LinearLayout rightPanel = UiKit.panel(ctx, p);
        rightPanel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.COMPUTE,
                "实验节点负载概览 (" + onlineCnt + "/" + hosts.size() + ")",
                "在线状态 · 角色 · CPU / 内存 / Load",
                null), UiKit.gapBottom(ctx, 8));

        if (hosts.isEmpty()) {
            rightPanel.addView(UiKit.mono(ctx, "(当前测试场尚无节点)", 12, p.MUTED));
        } else {
            for (LabStore.LabHost h : hosts) {
                K8sProbeEngine.LabHostRuntime rt = hostRuntimes.get(h.id);
                boolean online = rt != null && rt.online;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                row.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                top.addView(UiKit.dot(ctx, online ? p.SUCCESS : (rt == null ? p.MUTED : p.ERROR), 8, 8));
                top.addView(UiKit.text(ctx, h.name, 13, p.FG, true), UiKit.gapEnd(ctx, 6));
                top.addView(UiKit.badge(ctx, h.role.label, p.ACCENT,
                        UiKit.withAlpha(p.ACCENT, p.dark ? 34 : 22)), UiKit.gapEnd(ctx, 6));
                View sp2 = new View(ctx);
                top.addView(sp2, new LinearLayout.LayoutParams(0, 1, 1f));
                top.addView(UiKit.mono(ctx, online ? (rt.latencyMs + "ms") : (rt == null ? "未探测" : "离线"),
                        11, online ? p.SUCCESS : p.ERROR));
                row.addView(top);

                if (online) {
                    String cpuTxt = rt.cpuPct >= 0 ? ("CPU " + rt.cpuPct + "%") : "CPU --";
                    String memTxt = rt.memTotalMb > 0 ? ("MEM " + rt.memPct() + "%") : "MEM --";
                    String loadTxt = rt.load1.isEmpty() ? "Load --" : ("Load " + rt.load1);
                    row.addView(UiKit.mono(ctx, h.host + " · " + cpuTxt + " · " + memTxt + " · " + loadTxt, 11, p.FG), UiKit.gapTop(ctx, 4));
                } else {
                    row.addView(UiKit.mono(ctx, h.host + (rt != null && !rt.error.isEmpty() ? (" · " + rt.error) : ""), 11, p.MUTED), UiKit.gapTop(ctx, 4));
                }
                rightPanel.addView(row, UiKit.gapBottom(ctx, 6));
            }
        }

        if (compact) {
            bodyHost.addView(leftPanel, UiKit.gapBottom(ctx, 12));
            bodyHost.addView(rightPanel);
        } else {
            LinearLayout cols = new LinearLayout(ctx);
            cols.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lpL = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
            lpL.setMarginEnd(UiKit.dp(ctx, 12));
            LinearLayout.LayoutParams lpR = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f);
            cols.addView(leftPanel, lpL);
            cols.addView(rightPanel, lpR);
            bodyHost.addView(cols);
        }
    }

    private View buildWallboardKpiCard(String title, String bigValue, String sub, int accentColor) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12));
        card.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 10),
                UiKit.withAlpha(accentColor, 130), UiKit.dp(ctx, 1)));
        card.addView(UiKit.text(ctx, title, 12, p.MUTED, true));
        TextView valTv = UiKit.mono(ctx, bigValue, 24, accentColor);
        valTv.setTypeface(valTv.getTypeface(), android.graphics.Typeface.BOLD);
        card.addView(valTv, UiKit.gapTop(ctx, 4));
        card.addView(UiKit.text(ctx, sub, 11, p.MUTED, false), UiKit.gapTop(ctx, 4));
        return card;
    }

    private String formatRefreshClock(long ms) {
        if (ms <= 0L) return "--:--:--";
        return new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(ms));
    }

    // =========================================================================
    // SUB-TAB 2: 宿主机与批量 (v11.7.0 Hypervisor + Mini Ansible)
    // =========================================================================

    private void renderHypervisorAndBatchTab(LabStore.LabEnvironment env) {
        renderHypervisorSection(env);
        renderBatchExecSection(env);
    }

    private List<Arm64BuildWorkflow.BuildNode> listProductionNodes() {
        List<Arm64BuildWorkflow.BuildNode> out = new ArrayList<>();
        if (host.activeFiles() == null) return out;
        for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(host.activeFiles().home).listNodes()) {
            if (n != null && !n.isLocal()) out.add(n);
        }
        return out;
    }

    private Arm64BuildWorkflow.BuildNode findProductionNode(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return null;
        for (Arm64BuildWorkflow.BuildNode n : listProductionNodes()) {
            if (nodeId.equals(n.id)) return n;
        }
        return null;
    }

    private void renderHypervisorSection(final LabStore.LabEnvironment env) {
        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.COMPUTE,
                "宿主机 VM 发现与快照控制（Ubuntu KVM / Mac VMPal）",
                "绑定生产宿主机后可扫描虚拟机、启停电源、管理快照并一键导入测试场", null), UiKit.gapBottom(ctx, 10));

        final Arm64BuildWorkflow.BuildNode boundNode = findProductionNode(env.hypervisorNodeId);
        final LabHypervisorEngine.HypervisorType boundType = env.hypervisorType != null
                ? env.hypervisorType : LabHypervisorEngine.HypervisorType.NONE;

        LinearLayout bindRow = new LinearLayout(ctx);
        bindRow.setOrientation(LinearLayout.HORIZONTAL);
        bindRow.setGravity(Gravity.CENTER_VERTICAL);

        String nodeBtnLbl = boundNode != null
                ? ("宿主机: " + boundNode.name + " (" + boundNode.host + ") ▾")
                : "选择生产宿主机 ▾";
        Button pickNodeBtn = UiKit.button(ctx, p, nodeBtnLbl, UiKit.BtnStyle.SECONDARY, true);
        pickNodeBtn.setOnClickListener(v -> showPickHypervisorNodeDialog(env));
        bindRow.addView(pickNodeBtn, UiKit.gapEnd(ctx, 8));

        Button pickTypeBtn = UiKit.button(ctx, p, "类型: " + boundType.label + " ▾", UiKit.BtnStyle.SECONDARY, true);
        pickTypeBtn.setOnClickListener(v -> showPickHypervisorTypeDialog(env));
        bindRow.addView(pickTypeBtn, UiKit.gapEnd(ctx, 8));

        Button scanBtn = UiKit.button(ctx, p, scanningHypervisor.get() ? "扫描中…" : "扫描虚拟机", UiKit.BtnStyle.PRIMARY, true);
        scanBtn.setEnabled(!scanningHypervisor.get());
        scanBtn.setOnClickListener(v -> scanHypervisorVms(env));
        bindRow.addView(scanBtn);

        panel.addView(UiKit.scrollableRow(ctx, bindRow), UiKit.gapBottom(ctx, 10));

        LabHypervisorEngine.VmListResult cached = hypervisorCache.get(env.id);
        if (boundNode == null || boundType == LabHypervisorEngine.HypervisorType.NONE) {
            panel.addView(UiKit.mono(ctx, "请先选择生产宿主机与虚拟化类型（Ubuntu KVM / libvirt 或 Mac VMPal），再点击「扫描虚拟机」。", 11, p.MUTED));
        } else if (cached == null) {
            panel.addView(UiKit.mono(ctx, "已绑定 " + boundNode.name + " (" + boundType.label + ")，点击「扫描虚拟机」拉取列表。", 11, p.MUTED));
        } else if (cached.hasError()) {
            panel.addView(UiKit.mono(ctx, "扫描失败: " + cached.error, 11, p.ERROR));
        } else if (cached.vms.isEmpty()) {
            panel.addView(UiKit.mono(ctx, "宿主机上未发现任何虚拟机。", 11, p.MUTED));
        } else {
            for (final LabHypervisorEngine.VmEntry vm : cached.vms) {
                panel.addView(buildVmCard(env, boundNode, vm), UiKit.gapBottom(ctx, 8));
            }
        }
        bodyHost.addView(panel, UiKit.gapBottom(ctx, 14));
    }

    private View buildVmCard(final LabStore.LabEnvironment env,
                             final Arm64BuildWorkflow.BuildNode hyperNode,
                             final LabHypervisorEngine.VmEntry vm) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
        card.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));

        int stateColor = vm.isRunning() ? p.SUCCESS
                : (("paused".equalsIgnoreCase(vm.state) || "suspended".equalsIgnoreCase(vm.state)) ? p.WARN : p.MUTED);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.dot(ctx, stateColor, 8, 8));
        top.addView(UiKit.text(ctx, vm.name, 13, p.FG, true), UiKit.gapEnd(ctx, 8));
        top.addView(UiKit.badge(ctx, vm.state.isEmpty() ? "unknown" : vm.state, stateColor,
                UiKit.withAlpha(stateColor, p.dark ? 38 : 22)), UiKit.gapEnd(ctx, 6));
        View sp = new View(ctx);
        top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        if (!vm.ipAddress.isEmpty()) {
            top.addView(UiKit.mono(ctx, vm.ipAddress, 11, p.ACCENT));
        } else {
            top.addView(UiKit.mono(ctx, "无 IP", 11, p.MUTED));
        }
        card.addView(top);

        StringBuilder meta = new StringBuilder();
        if (!vm.osInfo.isEmpty()) meta.append(vm.osInfo);
        if (vm.vcpus > 0) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(vm.vcpus).append(" vCPU");
        }
        if (vm.memoryGb > 0.0) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(String.format(Locale.US, "%.1f GB RAM", vm.memoryGb));
        }
        if (vm.diskUsedGb > 0.0) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(String.format(Locale.US, "Disk %.1f GB", vm.diskUsedGb));
        }
        if (meta.length() > 0) {
            card.addView(UiKit.mono(ctx, meta.toString(), 11, p.MUTED), UiKit.gapTop(ctx, 4));
        }

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button startBtn = UiKit.button(ctx, p, "开机", UiKit.BtnStyle.SECONDARY, true);
        startBtn.setOnClickListener(v -> runVmPowerAction(env, hyperNode, vm, "start", false));
        actions.addView(startBtn, UiKit.gapEnd(ctx, 6));

        Button stopBtn = UiKit.button(ctx, p, "关机", UiKit.BtnStyle.GHOST, true);
        stopBtn.setOnClickListener(v -> runVmPowerAction(env, hyperNode, vm, "shutdown", true));
        actions.addView(stopBtn, UiKit.gapEnd(ctx, 6));

        Button forceBtn = UiKit.button(ctx, p, "强关", UiKit.BtnStyle.DANGER, true);
        forceBtn.setOnClickListener(v -> runVmPowerAction(env, hyperNode, vm, "destroy", true));
        actions.addView(forceBtn, UiKit.gapEnd(ctx, 6));

        Button snapBtn = UiKit.button(ctx, p, "快照", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        snapBtn.setOnClickListener(v -> showVmSnapshotsDialog(hyperNode, vm));
        actions.addView(snapBtn, UiKit.gapEnd(ctx, 6));

        Button importBtn = UiKit.button(ctx, p, "导入测试场", UiKit.BtnStyle.PRIMARY, true);
        importBtn.setOnClickListener(v -> showImportVmToLabDialog(env, hyperNode, vm));
        actions.addView(importBtn);

        card.addView(UiKit.scrollableRow(ctx, actions), UiKit.gapTop(ctx, 8));
        return card;
    }

    private void showPickHypervisorNodeDialog(final LabStore.LabEnvironment env) {
        final List<Arm64BuildWorkflow.BuildNode> prod = listProductionNodes();
        if (prod.isEmpty()) {
            host.toast("暂无可用的生产集群 SSH 节点，请先在集群页添加宿主机");
            return;
        }
        List<String> labels = new ArrayList<>();
        labels.add("取消绑定");
        for (Arm64BuildWorkflow.BuildNode n : prod) {
            labels.add(n.name + " (" + n.sshUser + "@" + n.host + ":" + n.sshPort + ")");
        }
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("绑定宿主机节点")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    try {
                        if (which == 0) {
                            labStore().upsertEnvironment(env.withHypervisor("", LabHypervisorEngine.HypervisorType.NONE));
                            hypervisorCache.remove(env.id);
                        } else {
                            Arm64BuildWorkflow.BuildNode picked = prod.get(which - 1);
                            LabHypervisorEngine.HypervisorType nextType = env.hypervisorType == LabHypervisorEngine.HypervisorType.NONE
                                    ? LabHypervisorEngine.HypervisorType.KVM_LIBVIRT : env.hypervisorType;
                            labStore().upsertEnvironment(env.withHypervisor(picked.id, nextType));
                            hypervisorCache.remove(env.id);
                        }
                        renderAll();
                        host.toast("宿主机绑定已更新");
                    } catch (IOException ex) {
                        host.toast("保存失败: " + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPickHypervisorTypeDialog(final LabStore.LabEnvironment env) {
        final LabHypervisorEngine.HypervisorType[] types = new LabHypervisorEngine.HypervisorType[] {
                LabHypervisorEngine.HypervisorType.KVM_LIBVIRT,
                LabHypervisorEngine.HypervisorType.MAC_VMPAL,
                LabHypervisorEngine.HypervisorType.NONE
        };
        String[] labels = new String[types.length];
        for (int i = 0; i < types.length; i++) labels[i] = types[i].label;
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("选择虚拟化类型")
                .setItems(labels, (d, which) -> {
                    try {
                        LabHypervisorEngine.HypervisorType t = types[which];
                        String nodeId = (t == LabHypervisorEngine.HypervisorType.NONE) ? "" : env.hypervisorNodeId;
                        labStore().upsertEnvironment(env.withHypervisor(nodeId, t));
                        hypervisorCache.remove(env.id);
                        renderAll();
                    } catch (IOException ex) {
                        host.toast("保存失败: " + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void scanHypervisorVms(final LabStore.LabEnvironment env) {
        final Arm64BuildWorkflow.BuildNode node = findProductionNode(env.hypervisorNodeId);
        final LabHypervisorEngine.HypervisorType type = env.hypervisorType;
        if (node == null || type == null || type == LabHypervisorEngine.HypervisorType.NONE) {
            host.toast("请先绑定生产宿主机与虚拟化类型");
            return;
        }
        if (!scanningHypervisor.compareAndSet(false, true)) return;
        renderAll();
        bg.execute(() -> {
            try {
                String cmd = type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                        ? LabHypervisorEngine.buildVmpalListCommand()
                        : LabHypervisorEngine.buildKvmListCommand();
                PtyClient.ExecResult res = NativeSshManager.shared().exec(node, cmd, 20_000, null);
                String out = res != null && res.output != null ? res.output : "";
                LabHypervisorEngine.VmListResult parsed;
                if (res == null || (res.exitCode != 0 && out.trim().isEmpty())) {
                    parsed = new LabHypervisorEngine.VmListResult(type, Collections.<LabHypervisorEngine.VmEntry>emptyList(),
                            "SSH 执行失败（请确认宿主机凭据已配置且网络可达）");
                } else {
                    parsed = type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                            ? LabHypervisorEngine.parseVmpalListJson(out)
                            : LabHypervisorEngine.parseKvmListOutput(out);
                }
                hypervisorCache.put(env.id, parsed);
            } catch (Exception ex) {
                hypervisorCache.put(env.id, new LabHypervisorEngine.VmListResult(
                        type, Collections.<LabHypervisorEngine.VmEntry>emptyList(),
                        "扫描异常: " + ex.getMessage()));
            } finally {
                scanningHypervisor.set(false);
                ui.post(this::renderAll);
            }
        });
    }

    private void runVmPowerAction(final LabStore.LabEnvironment env,
                                  final Arm64BuildWorkflow.BuildNode hyperNode,
                                  final LabHypervisorEngine.VmEntry vm,
                                  final String action,
                                  boolean confirm) {
        Runnable execTask = () -> {
            host.toast("正在执行 " + action + " -> " + vm.name + "…");
            bg.execute(() -> {
                try {
                    String cmd = vm.type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                            ? LabHypervisorEngine.buildVmpalActionCommand(vm.keyForAction(), action)
                            : LabHypervisorEngine.buildKvmActionCommand(vm.keyForAction(), action);
                    PtyClient.ExecResult r = NativeSshManager.shared().exec(hyperNode, cmd, 25_000, null);
                    ui.post(() -> {
                        if (r != null && r.exitCode == 0) {
                            host.toast("虚拟机 " + vm.name + " 操作完成 (" + action + ")");
                            scanHypervisorVms(env);
                        } else {
                            String err = r != null && r.output != null ? r.output : "SSH 执行失败";
                            host.onShowTextViewer("虚拟机操作失败 · " + vm.name, err);
                        }
                    });
                } catch (Exception ex) {
                    ui.post(() -> host.toast("操作异常: " + ex.getMessage()));
                }
            });
        };

        if (!confirm) {
            execTask.run();
            return;
        }
        String label = "destroy".equals(action) ? "强制断电关闭（强关）" : "关机";
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("确认" + label)
                .setMessage("确认对虚拟机「" + vm.name + "」执行" + label + "操作？"
                        + ("destroy".equals(action) ? "\n强关等价于直接拔电源，可能导致未刷盘数据丢失。" : ""))
                .setPositiveButton("确认", (d, w) -> execTask.run())
                .setNegativeButton("取消", null)
                .show();
    }

    private void showVmSnapshotsDialog(final Arm64BuildWorkflow.BuildNode hyperNode,
                                       final LabHypervisorEngine.VmEntry vm) {
        final LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 12), UiKit.dp(ctx, 16), UiKit.dp(ctx, 8));

        LinearLayout createRow = new LinearLayout(ctx);
        createRow.setOrientation(LinearLayout.HORIZONTAL);
        createRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText snapNameEt = UiKit.input(ctx, p, "新快照名（如 before-k8s-upgrade）", true);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        etLp.setMarginEnd(UiKit.dp(ctx, 8));
        createRow.addView(snapNameEt, etLp);
        final Button createBtn = UiKit.button(ctx, p, "新建快照", UiKit.BtnStyle.PRIMARY, true);
        createRow.addView(createBtn);
        box.addView(createRow, UiKit.gapBottom(ctx, 10));

        final LinearLayout listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.addView(UiKit.mono(ctx, "正在加载快照列表…", 11, p.MUTED));
        box.addView(listContainer);

        final Runnable[] reloadRef = {null};
        reloadRef[0] = () -> {
            listContainer.removeAllViews();
            listContainer.addView(UiKit.mono(ctx, "正在读取快照列表…", 11, p.MUTED));
            bg.execute(() -> {
                String cmd = vm.type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                        ? LabHypervisorEngine.buildVmpalSnapshotListCommand(vm.keyForAction())
                        : LabHypervisorEngine.buildKvmSnapshotListCommand(vm.keyForAction());
                PtyClient.ExecResult res = NativeSshManager.shared().exec(hyperNode, cmd, 20_000, null);
                String out = res != null && res.output != null ? res.output : "";
                LabHypervisorEngine.VmSnapshotListResult parsed = vm.type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                        ? LabHypervisorEngine.parseVmpalSnapshotListJson(vm.keyForAction(), out)
                        : LabHypervisorEngine.parseKvmSnapshotListOutput(vm.keyForAction(), out);
                ui.post(() -> {
                    listContainer.removeAllViews();
                    if (parsed.hasError()) {
                        listContainer.addView(UiKit.mono(ctx, "读取失败: " + parsed.error, 11, p.ERROR));
                        return;
                    }
                    if (parsed.snapshots.isEmpty()) {
                        listContainer.addView(UiKit.mono(ctx, "(暂无快照)", 11, p.MUTED));
                        return;
                    }
                    for (final LabHypervisorEngine.VmSnapshot snap : parsed.snapshots) {
                        LinearLayout row = new LinearLayout(ctx);
                        row.setOrientation(LinearLayout.VERTICAL);
                        row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                        row.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));

                        row.addView(UiKit.text(ctx, snap.name, 13, p.FG, true));
                        String sub = (snap.createdAt.isEmpty() ? "" : snap.createdAt)
                                + (snap.state.isEmpty() ? "" : (" · " + snap.state));
                        if (!sub.isEmpty()) row.addView(UiKit.mono(ctx, sub, 11, p.MUTED), UiKit.gapTop(ctx, 2));

                        LinearLayout btns = new LinearLayout(ctx);
                        btns.setOrientation(LinearLayout.HORIZONTAL);
                        Button revertBtn = UiKit.button(ctx, p, "回滚快照", UiKit.BtnStyle.DANGER, true);
                        revertBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                                .setTitle("高风险操作：确认回滚快照")
                                .setMessage("将把虚拟机「" + vm.name + "」回滚至快照「" + snap.name + "」。\n当前未保存的磁盘与内存状态将被覆盖！")
                                .setPositiveButton("确认回滚", (d2, w2) -> {
                                    host.toast("正在回滚快照 " + snap.name + "…");
                                    bg.execute(() -> {
                                        String rCmd = vm.type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                                                ? LabHypervisorEngine.buildVmpalSnapshotRevertCommand(vm.keyForAction(), snap.name)
                                                : LabHypervisorEngine.buildKvmSnapshotRevertCommand(vm.keyForAction(), snap.name);
                                        PtyClient.ExecResult r = NativeSshManager.shared().exec(hyperNode, rCmd, 35_000, null);
                                        ui.post(() -> {
                                            if (r != null && r.exitCode == 0) {
                                                host.toast("已回滚至快照 " + snap.name);
                                                reloadRef[0].run();
                                            } else {
                                                host.onShowTextViewer("回滚快照失败", r != null ? r.output : "SSH 失败");
                                            }
                                        });
                                    });
                                })
                                .setNegativeButton("取消", null)
                                .show());
                        btns.addView(revertBtn, UiKit.gapEnd(ctx, 6));

                        Button delBtn = UiKit.button(ctx, p, "删除", UiKit.BtnStyle.GHOST, true);
                        delBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                                .setTitle("确认删除快照")
                                .setMessage("确认删除虚拟机「" + vm.name + "」的快照「" + snap.name + "」？")
                                .setPositiveButton("删除", (d2, w2) -> {
                                    host.toast("正在删除快照 " + snap.name + "…");
                                    bg.execute(() -> {
                                        String dCmd = vm.type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                                                ? LabHypervisorEngine.buildVmpalSnapshotDeleteCommand(vm.keyForAction(), snap.name)
                                                : LabHypervisorEngine.buildKvmSnapshotDeleteCommand(vm.keyForAction(), snap.name);
                                        PtyClient.ExecResult r = NativeSshManager.shared().exec(hyperNode, dCmd, 25_000, null);
                                        ui.post(() -> {
                                            if (r != null && r.exitCode == 0) {
                                                host.toast("已删除快照 " + snap.name);
                                                reloadRef[0].run();
                                            } else {
                                                host.onShowTextViewer("删除快照失败", r != null ? r.output : "SSH 失败");
                                            }
                                        });
                                    });
                                })
                                .setNegativeButton("取消", null)
                                .show());
                        btns.addView(delBtn);

                        row.addView(btns, UiKit.gapTop(ctx, 6));
                        listContainer.addView(row, UiKit.gapBottom(ctx, 6));
                    }
                });
            });
        };

        createBtn.setOnClickListener(v -> {
            String safe = LabHypervisorEngine.sanitizeSnapshotName(snapNameEt.getText().toString());
            if (safe.isEmpty()) {
                host.toast("快照名不合法（仅允许字母、数字、点、下划线与连字符）");
                return;
            }
            host.toast("正在创建快照 " + safe + "…");
            bg.execute(() -> {
                String cCmd = vm.type == LabHypervisorEngine.HypervisorType.MAC_VMPAL
                        ? LabHypervisorEngine.buildVmpalSnapshotCreateCommand(vm.keyForAction(), safe)
                        : LabHypervisorEngine.buildKvmSnapshotCreateCommand(vm.keyForAction(), safe);
                PtyClient.ExecResult r = NativeSshManager.shared().exec(hyperNode, cCmd, 35_000, null);
                ui.post(() -> {
                    if (r != null && r.exitCode == 0) {
                        snapNameEt.setText("");
                        host.toast("快照 " + safe + " 创建成功");
                        reloadRef[0].run();
                    } else {
                        host.onShowTextViewer("创建快照失败", r != null ? r.output : "SSH 失败");
                    }
                });
            });
        });

        ScrollView sv = new ScrollView(ctx);
        sv.addView(box);
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("快照管理 · " + vm.name)
                .setView(sv)
                .setNegativeButton("关闭", null)
                .show();
        reloadRef[0].run();
    }

    private void showImportVmToLabDialog(final LabStore.LabEnvironment env,
                                         final Arm64BuildWorkflow.BuildNode hyperNode,
                                         final LabHypervisorEngine.VmEntry vm) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 8));

        EditText nameEt = UiKit.input(ctx, p, "节点名称", true);
        nameEt.setText(vm.name);
        EditText ipEt = UiKit.input(ctx, p, "虚拟机 IP（若未自动发现请手填）", true);
        ipEt.setText(vm.ipAddress);
        EditText userEt = UiKit.input(ctx, p, "SSH 用户（默认 root）", true);
        userEt.setText("root");
        EditText portEt = UiKit.input(ctx, p, "SSH 端口（默认 22）", true);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        portEt.setText("22");

        form.addView(nameEt, UiKit.gapBottom(ctx, 8));
        form.addView(ipEt, UiKit.gapBottom(ctx, 8));
        form.addView(userEt, UiKit.gapBottom(ctx, 8));
        form.addView(portEt, UiKit.gapBottom(ctx, 8));

        final LabStore.HostRole[] roles = LabStore.HostRole.values();
        String[] roleLabels = new String[roles.length];
        for (int i = 0; i < roles.length; i++) roleLabels[i] = roles[i].label;
        final int[] pickedRole = {LabStore.HostRole.WORKER.ordinal()};
        Button roleBtn = UiKit.button(ctx, p, "角色: " + roles[pickedRole[0]].label + " ▾", UiKit.BtnStyle.SECONDARY, true);
        roleBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("选择节点角色")
                .setItems(roleLabels, (d, w) -> {
                    pickedRole[0] = w;
                    roleBtn.setText("角色: " + roles[w].label + " ▾");
                }).show());
        form.addView(roleBtn, UiKit.gapBottom(ctx, 8));

        final String[] jumpRef = {hyperNode != null ? hyperNode.id : ""};
        Button jumpBtn = UiKit.button(ctx, p,
                "跳板机: " + (jumpRef[0].isEmpty() ? "无" : resolveJumpLabel(jumpRef[0])) + " ▾",
                UiKit.BtnStyle.SECONDARY, true);
        jumpBtn.setOnClickListener(v -> showJumpNodePicker(env.id, "", jumpRef, () ->
                jumpBtn.setText("跳板机: " + (jumpRef[0].isEmpty() ? "无" : resolveJumpLabel(jumpRef[0])) + " ▾")));
        form.addView(jumpBtn);

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("导入虚拟机到测试场 · " + env.name)
                .setView(form)
                .setPositiveButton("导入", (d, w) -> {
                    String ip = ipEt.getText().toString().trim();
                    if (ip.isEmpty()) {
                        host.toast("虚拟机 IP 不能为空");
                        return;
                    }
                    String finalName = nameEt.getText().toString().trim();
                    if (finalName.isEmpty()) finalName = ip;
                    LabHypervisorEngine.VmEntry filled = new LabHypervisorEngine.VmEntry(
                            vm.id, finalName, vm.state, vm.osInfo, ip, vm.vcpus, vm.memoryGb, vm.diskUsedGb, vm.type);
                    int port = parseIntSafe(portEt.getText().toString(), 22);
                    LabStore.LabHost h = LabHypervisorEngine.toLabHost(
                            env.id, filled, userEt.getText().toString(), port, jumpRef[0], roles[pickedRole[0]]);
                    if (h == null) {
                        host.toast("无法生成测试场节点");
                        return;
                    }
                    try {
                        labStore().upsertHost(h);
                        if (h.role == LabStore.HostRole.CONTROL_PLANE && env.controlNodeId.isEmpty()) {
                            labStore().upsertEnvironment(env.withControlNodeId(h.id));
                        }
                        host.toast("已导入 " + h.name + " 到测试场");
                        renderAll();
                        refreshActiveEnvAsync(true);
                    } catch (IOException ex) {
                        host.toast("导入失败: " + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void renderBatchExecSection(final LabStore.LabEnvironment env) {
        final List<LabStore.LabHost> allHosts = labStore().listHosts(env.id);
        final List<LabStore.LabHost> selectedHosts = LabBatchExecEngine.selectHosts(allHosts, batchRoleFilter, null);

        LinearLayout panel = UiKit.panel(ctx, p);
        panel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.TERMINAL,
                "按角色批量并发执行（迷你 Ansible）",
                "已选中 " + selectedHosts.size() + " / " + allHosts.size() + " 台测试场节点 · 受安全审批门控保护", null), UiKit.gapBottom(ctx, 10));

        // Role filter chips
        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (final LabBatchExecEngine.RoleFilter rf : LabBatchExecEngine.RoleFilter.values()) {
            int cnt = LabBatchExecEngine.selectHosts(allHosts, rf, null).size();
            boolean active = rf == batchRoleFilter;
            Button chip = UiKit.button(ctx, p, rf.label + " (" + cnt + ")",
                    active ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
            chip.setOnClickListener(v -> {
                batchRoleFilter = rf;
                renderAll();
            });
            chipRow.addView(chip, UiKit.gapEnd(ctx, 6));
        }
        panel.addView(UiKit.scrollableRow(ctx, chipRow), UiKit.gapBottom(ctx, 10));

        // Preset picker + command input
        final EditText cmdEt = UiKit.input(ctx, p, "输入要在目标节点并发执行的 Shell 命令…", true);
        cmdEt.setMinLines(2);
        cmdEt.setGravity(Gravity.TOP | Gravity.START);
        if (!batchCommandDraft.isEmpty()) cmdEt.setText(batchCommandDraft);
        cmdEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                batchCommandDraft = s == null ? "" : s.toString();
            }
        });

        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        Button presetBtn = UiKit.button(ctx, p, "常用预设 ▾", UiKit.BtnStyle.SECONDARY, true);
        presetBtn.setOnClickListener(v -> {
            final List<LabBatchExecEngine.CommandPreset> presets = LabBatchExecEngine.defaultPresets();
            String[] labels = new String[presets.size()];
            for (int i = 0; i < presets.size(); i++) {
                LabBatchExecEngine.CommandPreset pr = presets.get(i);
                labels[i] = "[" + pr.category + "] " + pr.title;
            }
            new AlertDialog.Builder(ctx, p.dialogTheme)
                    .setTitle("选择批量执行预设命令")
                    .setItems(labels, (d, which) -> {
                        batchCommandDraft = presets.get(which).command;
                        cmdEt.setText(batchCommandDraft);
                    }).show();
        });
        actionRow.addView(presetBtn, UiKit.gapEnd(ctx, 8));

        Button runBtn = UiKit.button(ctx, p,
                runningBatchExec.get() ? "并发执行中…" : ("并发执行 (" + selectedHosts.size() + " 台)"),
                UiKit.BtnStyle.PRIMARY, true);
        runBtn.setEnabled(!runningBatchExec.get());
        runBtn.setOnClickListener(v -> {
            String cmd = cmdEt.getText().toString().trim();
            batchCommandDraft = cmd;
            if (cmd.isEmpty()) {
                host.toast("请输入要执行的命令");
                return;
            }
            if (selectedHosts.isEmpty()) {
                host.toast("当前筛选下没有可执行的节点");
                return;
            }
            OpsApprovalGate.Assessment assess = OpsApprovalGate.classifyShellCommand(cmd);
            if (assess.hardBlocked) {
                host.toast("安全拦截：" + assess.reason);
                return;
            }
            if (assess.level == OpsApprovalGate.RiskLevel.L2_HIGH) {
                new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle("高危命令二次确认 (" + assess.level.label + ")")
                        .setMessage("风险提示：" + assess.reason
                                + "\n\n目标节点：" + selectedHosts.size() + " 台（" + batchRoleFilter.label + "）"
                                + "\n命令：\n" + cmd)
                        .setPositiveButton("确认并发执行", (d, w) -> executeBatchCommand(selectedHosts, cmd))
                        .setNegativeButton("取消", null)
                        .show();
            } else {
                executeBatchCommand(selectedHosts, cmd);
            }
        });
        actionRow.addView(runBtn);

        panel.addView(cmdEt, UiKit.gapBottom(ctx, 8));
        panel.addView(actionRow, UiKit.gapBottom(ctx, 10));

        // Summary & per-host collapsible cards
        if (lastBatchSummary != null) {
            final LabBatchExecEngine.BatchExecSummary sum = lastBatchSummary;
            LinearLayout sumBar = new LinearLayout(ctx);
            sumBar.setOrientation(LinearLayout.HORIZONTAL);
            sumBar.setGravity(Gravity.CENTER_VERTICAL);
            sumBar.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
            sumBar.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));

            int sumCol = sum.failCount() > 0 ? p.WARN : p.SUCCESS;
            sumBar.addView(UiKit.mono(ctx,
                    "成功 " + sum.passCount() + " / 失败 " + sum.failCount() + " · 总耗时 " + sum.totalMs + "ms",
                    12, sumCol), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button askAiBtn = UiKit.button(ctx, p, "发给小 A 分析", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            askAiBtn.setOnClickListener(v -> host.onOpenXiaoAWithPrompt(
                    "请帮我分析以下测试场批量命令执行结果，指出异常节点与排查建议：\n\n" + sum.toMarkdownReport()));
            sumBar.addView(askAiBtn);
            panel.addView(sumBar, UiKit.gapBottom(ctx, 8));

            for (final LabBatchExecEngine.HostExecResult r : sum.results) {
                boolean expanded = Boolean.TRUE.equals(batchExpandedHostIds.get(r.hostId)) || !r.ok;
                int col = r.ok ? p.SUCCESS : p.ERROR;

                LinearLayout card = new LinearLayout(ctx);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                card.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(ctx, 8),
                        r.ok ? p.EDGE : UiKit.withAlpha(p.ERROR, 120), UiKit.dp(ctx, 1)));

                LinearLayout hdr = new LinearLayout(ctx);
                hdr.setOrientation(LinearLayout.HORIZONTAL);
                hdr.setGravity(Gravity.CENTER_VERTICAL);
                hdr.addView(UiKit.dot(ctx, col, 8, 8));
                hdr.addView(UiKit.text(ctx, r.hostName, 13, p.FG, true), UiKit.gapEnd(ctx, 6));
                hdr.addView(UiKit.badge(ctx, r.role.label, p.ACCENT,
                        UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 20)), UiKit.gapEnd(ctx, 6));
                hdr.addView(UiKit.badge(ctx, "exit " + r.exitCode, col,
                        UiKit.withAlpha(col, p.dark ? 38 : 22)), UiKit.gapEnd(ctx, 6));
                View sp = new View(ctx);
                hdr.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
                hdr.addView(UiKit.mono(ctx, r.latencyMs + "ms " + (expanded ? "▾" : "▸"), 11, p.MUTED));
                hdr.setOnClickListener(v -> {
                    boolean cur = Boolean.TRUE.equals(batchExpandedHostIds.get(r.hostId));
                    batchExpandedHostIds.put(r.hostId, !cur);
                    renderAll();
                });
                card.addView(hdr);

                if (expanded) {
                    TextView outTv = UiKit.mono(ctx, r.output.trim().isEmpty() ? "(无输出)" : r.output.trim(), 11, p.terminalText);
                    outTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(ctx, 6), p.EDGE, UiKit.dp(ctx, 1)));
                    outTv.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 6), UiKit.dp(ctx, 8), UiKit.dp(ctx, 6));
                    outTv.setTextIsSelectable(true);
                    card.addView(outTv, UiKit.gapTop(ctx, 6));
                }
                panel.addView(card, UiKit.gapBottom(ctx, 6));
            }
        }

        bodyHost.addView(panel);
    }

    private void executeBatchCommand(final List<LabStore.LabHost> targets, final String command) {
        if (!runningBatchExec.compareAndSet(false, true)) return;
        renderAll();
        bg.execute(() -> {
            try {
                LabBatchExecEngine.BatchExecSummary summary = LabBatchExecEngine.runParallel(
                        targets,
                        command,
                        4,
                        new LabBatchExecEngine.HostRunner() {
                            @Override
                            public LabBatchExecEngine.HostExecResult run(LabStore.LabHost h, String cmd) {
                                long t0 = System.currentTimeMillis();
                                PtyClient.ExecResult r = NativeSshManager.shared().exec(h.toBuildNode(), cmd, 25_000, null);
                                long dt = System.currentTimeMillis() - t0;
                                int code = r != null ? r.exitCode : -1;
                                String out = r != null && r.output != null ? r.output : "SSH 执行失败";
                                return new LabBatchExecEngine.HostExecResult(h.id, h.name, h.role, code, dt, out, code == 0);
                            }
                        });
                lastBatchSummary = summary;
                batchExpandedHostIds.clear();
                for (LabBatchExecEngine.HostExecResult r : summary.results) {
                    batchExpandedHostIds.put(r.hostId, !r.ok || summary.results.size() <= 3);
                }
            } finally {
                runningBatchExec.set(false);
                ui.post(() -> {
                    renderAll();
                    if (lastBatchSummary != null) {
                        host.toast("批量执行完成：成功 " + lastBatchSummary.passCount()
                                + " / 失败 " + lastBatchSummary.failCount());
                    }
                });
            }
        });
    }

    // =========================================================================
    // SUB-TAB 3: 批量导入与笔记
    // =========================================================================

    private void renderBatchImportAndNotesTab(LabStore.LabEnvironment env) {
        // Section 1: IP-range batch generator
        LinearLayout ipPanel = UiKit.panel(ctx, p);
        ipPanel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.PLUS,
                "IP 段批量生成节点",
                "支持 192.168.122.11-14、192.168.122.11,12,13 或单 IP", null), UiKit.gapBottom(ctx, 10));

        EditText prefixEt = UiKit.input(ctx, p, "节点名前缀（留空则自动 master-1 / worker-1…）", true);
        ipPanel.addView(prefixEt, UiKit.gapBottom(ctx, 8));

        EditText ipSpecEt = UiKit.input(ctx, p, "IP 段，例如 192.168.122.11-14", true);
        ipPanel.addView(ipSpecEt, UiKit.gapBottom(ctx, 8));

        LinearLayout puRow = new LinearLayout(ctx);
        puRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText userEt = UiKit.input(ctx, p, "SSH 用户（默认 root）", true);
        userEt.setText("root");
        EditText portEt = UiKit.input(ctx, p, "端口（默认 22）", true);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        portEt.setText("22");
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMarginEnd(UiKit.dp(ctx, 8));
        puRow.addView(userEt, lp1);
        puRow.addView(portEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ipPanel.addView(puRow, UiKit.gapBottom(ctx, 8));

        final SshKeyVault.AuthMode[] batchAuth = {SshKeyVault.AuthMode.PASSWORD};
        final String[] batchKeyPath = {""};
        final String[] batchJumpId = {""};

        LinearLayout optRow = new LinearLayout(ctx);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        Button authBtn = UiKit.button(ctx, p, "认证: 密码 ▾", UiKit.BtnStyle.SECONDARY, true);
        authBtn.setOnClickListener(v -> showAuthAndKeyPicker(batchAuth, batchKeyPath, () -> {
            String lbl = batchAuth[0] == SshKeyVault.AuthMode.KEYPAIR
                    ? ("密钥: " + (batchKeyPath[0].isEmpty() ? "未选" : SshKeyVault.keyAliasFromPath(batchKeyPath[0])))
                    : "认证: 密码";
            authBtn.setText(lbl + " ▾");
        }));
        optRow.addView(authBtn, UiKit.gapEnd(ctx, 8));

        Button jumpBtn = UiKit.button(ctx, p, "跳板机: 无 ▾", UiKit.BtnStyle.SECONDARY, true);
        jumpBtn.setOnClickListener(v -> showJumpNodePicker(env.id, "", batchJumpId, () ->
                jumpBtn.setText("跳板机: " + (batchJumpId[0].isEmpty() ? "无" : resolveJumpLabel(batchJumpId[0])) + " ▾")));
        optRow.addView(jumpBtn);
        ipPanel.addView(UiKit.scrollableRow(ctx, optRow), UiKit.gapBottom(ctx, 8));

        CheckBox firstCpCb = new CheckBox(ctx);
        firstCpCb.setText("首台设为 Control Plane（并自动绑定为场景控制面）");
        firstCpCb.setTextColor(p.FG);
        firstCpCb.setChecked(true);
        ipPanel.addView(firstCpCb, UiKit.gapBottom(ctx, 8));

        TextView previewTv = UiKit.mono(ctx, "", 11, p.MUTED);
        previewTv.setVisibility(View.GONE);
        ipPanel.addView(previewTv, UiKit.gapBottom(ctx, 8));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button previewBtn = UiKit.button(ctx, p, "预览列表", UiKit.BtnStyle.SECONDARY, true);
        previewBtn.setOnClickListener(v -> {
            try {
                int port = parseIntSafe(portEt.getText().toString(), 22);
                List<LabStore.LabHost> list = LabStore.buildBatchHosts(
                        env.id, prefixEt.getText().toString(), ipSpecEt.getText().toString(),
                        port, userEt.getText().toString(), batchAuth[0], batchKeyPath[0],
                        batchJumpId[0], firstCpCb.isChecked());
                StringBuilder sb = new StringBuilder("将生成 " + list.size() + " 台节点：\n");
                for (LabStore.LabHost h : list) {
                    sb.append("- ").append(h.name).append(" [").append(h.role.label).append("] ")
                            .append(h.sshUser).append('@').append(h.host).append(':').append(h.port).append('\n');
                }
                previewTv.setText(sb.toString().trim());
                previewTv.setVisibility(View.VISIBLE);
            } catch (IllegalArgumentException ex) {
                host.toast(ex.getMessage());
            }
        });
        btnRow.addView(previewBtn, UiKit.gapEnd(ctx, 8));

        Button importBtn = UiKit.button(ctx, p, "一键导入节点", UiKit.BtnStyle.PRIMARY, true);
        importBtn.setOnClickListener(v -> {
            try {
                int port = parseIntSafe(portEt.getText().toString(), 22);
                List<LabStore.LabHost> list = LabStore.buildBatchHosts(
                        env.id, prefixEt.getText().toString(), ipSpecEt.getText().toString(),
                        port, userEt.getText().toString(), batchAuth[0], batchKeyPath[0],
                        batchJumpId[0], firstCpCb.isChecked());
                for (LabStore.LabHost h : list) labStore().upsertHost(h);
                if (firstCpCb.isChecked() && !list.isEmpty() && env.controlNodeId.isEmpty()) {
                    labStore().upsertEnvironment(env.withControlNodeId(list.get(0).id));
                }
                host.toast("已成功导入 " + list.size() + " 台节点");
                activeSubTab = 0;
                renderSegmentedBar();
                renderAll();
                refreshActiveEnvAsync(false);
            } catch (Exception ex) {
                host.toast("导入失败: " + ex.getMessage());
            }
        });
        btnRow.addView(importBtn);
        ipPanel.addView(btnRow);
        bodyHost.addView(ipPanel, UiKit.gapBottom(ctx, 12));

        // Section 2: Paste /etc/hosts block import
        LinearLayout hostsPanel = UiKit.panel(ctx, p);
        hostsPanel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.FILE,
                "粘贴 /etc/hosts 文本批量导入",
                "每行格式: <IP> <主机名> [role]，自动识别 master/worker/etcd/lb", null), UiKit.gapBottom(ctx, 8));
        EditText hostsEt = UiKit.input(ctx, p, "例如：\n192.168.122.11 k8s-master-1 control_plane\n192.168.122.12 k8s-worker-1 worker", true);
        hostsEt.setMinLines(4);
        hostsEt.setGravity(Gravity.TOP | Gravity.START);
        hostsPanel.addView(hostsEt, UiKit.gapBottom(ctx, 8));

        Button parseHostsBtn = UiKit.button(ctx, p, "解析并导入 Hosts", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        parseHostsBtn.setOnClickListener(v -> {
            try {
                int port = parseIntSafe(portEt.getText().toString(), 22);
                List<LabStore.LabHost> list = LabStore.parseHostsBlock(
                        env.id, hostsEt.getText().toString(), port,
                        userEt.getText().toString(), batchAuth[0], batchKeyPath[0], batchJumpId[0]);
                for (LabStore.LabHost h : list) labStore().upsertHost(h);
                if (env.controlNodeId.isEmpty()) {
                    for (LabStore.LabHost h : list) {
                        if (h.role == LabStore.HostRole.CONTROL_PLANE) {
                            labStore().upsertEnvironment(env.withControlNodeId(h.id));
                            break;
                        }
                    }
                }
                host.toast("已解析导入 " + list.size() + " 台节点");
                activeSubTab = 0;
                renderSegmentedBar();
                renderAll();
                refreshActiveEnvAsync(false);
            } catch (Exception ex) {
                host.toast("解析失败: " + ex.getMessage());
            }
        });
        hostsPanel.addView(parseHostsBtn);
        bodyHost.addView(hostsPanel, UiKit.gapBottom(ctx, 12));

        // Section 3: Environment Notes
        LinearLayout notesPanel = UiKit.panel(ctx, p);
        notesPanel.addView(UiKit.cardHeader(ctx, p, VectorIcon.Kind.FILE,
                "实验笔记 · " + env.name,
                "记录 kubeadm join 命令、排错过程或拓扑说明", null), UiKit.gapBottom(ctx, 8));
        EditText notesEt = UiKit.input(ctx, p, "输入实验记录或备忘…", false);
        notesEt.setMinLines(4);
        notesEt.setGravity(Gravity.TOP | Gravity.START);
        notesEt.setText(env.notes);
        notesPanel.addView(notesEt, UiKit.gapBottom(ctx, 8));

        Button saveNotesBtn = UiKit.button(ctx, p, "保存笔记", UiKit.BtnStyle.PRIMARY, true);
        saveNotesBtn.setOnClickListener(v -> {
            try {
                labStore().upsertEnvironment(env.withNotes(notesEt.getText().toString()));
                host.toast("实验笔记已保存");
            } catch (IOException ex) {
                host.toast("保存失败: " + ex.getMessage());
            }
        });
        notesPanel.addView(saveNotesBtn);
        bodyHost.addView(notesPanel);
    }

    // =========================================================================
    // DIALOGS: ENVIRONMENT MANAGER, HOST EDITOR, PASSWORD, JUMP, KEY, NS
    // =========================================================================

    private void showEnvManagerDialog() {
        List<LabStore.LabEnvironment> all = labStore().listEnvironments(true);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 12), UiKit.dp(ctx, 16), UiKit.dp(ctx, 8));

        AlertDialog[] dlgRef = {null};
        if (all.isEmpty()) {
            box.addView(UiKit.text(ctx, "尚无测试场，请点击下方「新建测试场」。", 13, p.MUTED, false), UiKit.gapBottom(ctx, 10));
        } else {
            for (final LabStore.LabEnvironment e : all) {
                int hostCnt = labStore().listHosts(e.id).size();
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                boolean isCur = e.id.equals(activeEnvId);
                row.setBackground(UiKit.roundBg(
                        isCur ? UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22) : p.CARD_ELEVATED,
                        UiKit.dp(ctx, 8), isCur ? p.ACCENT : p.EDGE, UiKit.dp(ctx, 1)));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                top.addView(UiKit.text(ctx, e.name + (e.archived ? " [已归档]" : ""), 13, p.FG, true),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(UiKit.badge(ctx, e.kind.label + " · " + hostCnt + "台", p.ACCENT,
                        UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 20)));
                row.addView(top);

                LinearLayout btns = new LinearLayout(ctx);
                btns.setOrientation(LinearLayout.HORIZONTAL);
                if (!e.archived && !isCur) {
                    Button sw = UiKit.button(ctx, p, "切换", UiKit.BtnStyle.PRIMARY, true);
                    sw.setOnClickListener(v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        setActiveEnvId(e.id);
                    });
                    btns.addView(sw, UiKit.gapEnd(ctx, 6));
                }
                Button ed = UiKit.button(ctx, p, "编辑", UiKit.BtnStyle.SECONDARY, true);
                ed.setOnClickListener(v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showCreateOrEditEnvDialog(e);
                });
                btns.addView(ed, UiKit.gapEnd(ctx, 6));

                Button arch = UiKit.button(ctx, p, e.archived ? "恢复" : "归档", UiKit.BtnStyle.GHOST, true);
                arch.setOnClickListener(v -> {
                    try {
                        labStore().setArchived(e.id, !e.archived);
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        renderAll();
                        host.toast(e.archived ? "已恢复测试场" : "已归档测试场");
                    } catch (IOException ex) {
                        host.toast("操作失败: " + ex.getMessage());
                    }
                });
                btns.addView(arch, UiKit.gapEnd(ctx, 6));

                Button del = UiKit.button(ctx, p, "删除", UiKit.BtnStyle.DANGER, true);
                del.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle("删除测试场")
                        .setMessage("确认永久删除「" + e.name + "」及其下全部 " + hostCnt + " 台节点记录？")
                        .setPositiveButton("删除", (d2, w2) -> {
                            try {
                                List<LabStore.LabHost> doomed = labStore().listHosts(e.id);
                                labStore().deleteEnvironment(e.id);
                                for (LabStore.LabHost h : doomed) {
                                    if (host.sshCredentialVault() != null) {
                                        host.sshCredentialVault().clearPassword(h.id);
                                    }
                                    hostRuntimes.remove(h.id);
                                    kubectlCache.remove(h.id);
                                }
                                hypervisorCache.remove(e.id);
                                k8sSnapshots.remove(e.id);
                                if (dlgRef[0] != null) dlgRef[0].dismiss();
                                renderAll();
                                host.onLabStateChanged();
                                host.toast("已删除测试场 " + e.name);
                            } catch (IOException ex) {
                                host.toast("删除失败: " + ex.getMessage());
                            }
                        })
                        .setNegativeButton("取消", null).show());
                btns.addView(del);
                row.addView(UiKit.scrollableRow(ctx, btns), UiKit.gapTop(ctx, 6));
                box.addView(row, UiKit.gapBottom(ctx, 8));
            }
        }

        ScrollView sv = new ScrollView(ctx);
        sv.addView(box);
        dlgRef[0] = new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("管理测试场（Lab）")
                .setView(sv)
                .setPositiveButton("+ 新建测试场", (d, w) -> showCreateOrEditEnvDialog(null))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showCreateOrEditEnvDialog(LabStore.LabEnvironment existing) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 8));

        EditText nameEt = UiKit.input(ctx, p, "测试场名称（例如 K8s v1.31 演练集群）", false);
        if (existing != null) nameEt.setText(existing.name);
        form.addView(nameEt, UiKit.gapBottom(ctx, 10));

        LabStore.LabKind[] kinds = LabStore.LabKind.values();
        String[] kindLabels = new String[kinds.length];
        int initKindIdx = 0;
        for (int i = 0; i < kinds.length; i++) {
            kindLabels[i] = kinds[i].label;
            if (existing != null && existing.kind == kinds[i]) initKindIdx = i;
        }
        final int[] pickedKind = {initKindIdx};
        UiKit.SegmentedBar kindSeg = UiKit.segmentedControl(ctx, p, kindLabels, initKindIdx, idx -> pickedKind[0] = idx);
        form.addView(UiKit.scrollableRow(ctx, kindSeg), UiKit.gapBottom(ctx, 10));

        EditText notesEt = UiKit.input(ctx, p, "备注（可选）", false);
        if (existing != null) notesEt.setText(existing.notes);
        form.addView(notesEt);

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle(existing == null ? "新建测试场" : "编辑测试场")
                .setView(form)
                .setPositiveButton("保存", (d, w) -> {
                    String name = nameEt.getText().toString().trim();
                    if (name.isEmpty()) {
                        host.toast("请输入测试场名称");
                        return;
                    }
                    try {
                        LabStore.LabKind k = kinds[pickedKind[0]];
                        LabStore.LabEnvironment env = existing == null
                                ? new LabStore.LabEnvironment(LabStore.generateEnvId(name), name, k, "", notesEt.getText().toString(), false, 0, 0)
                                : new LabStore.LabEnvironment(existing.id, name, k, existing.controlNodeId, notesEt.getText().toString(), existing.archived, existing.createdAtMs, 0,
                                        existing.hypervisorNodeId, existing.hypervisorType);
                        labStore().upsertEnvironment(env);
                        setActiveEnvId(env.id);
                        host.toast(existing == null ? ("已创建测试场：" + env.name) : "已更新测试场");
                    } catch (IOException ex) {
                        host.toast("保存失败: " + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddNodeActionMenu() {
        LabStore.LabEnvironment env = resolveActiveEnv();
        if (env == null) {
            showCreateOrEditEnvDialog(null);
            return;
        }
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("添加实验节点")
                .setItems(new String[]{"添加单台节点", "IP 段 / Hosts 批量导入"}, (d, which) -> {
                    if (which == 0) {
                        showCreateOrEditHostDialog(env, null);
                    } else {
                        activeSubTab = 3;
                        renderSegmentedBar();
                        renderAll();
                    }
                }).show();
    }

    private void showCreateOrEditHostDialog(LabStore.LabEnvironment env, LabStore.LabHost existing) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 8));

        EditText nameEt = UiKit.input(ctx, p, "节点名称（如 master-1）", true);
        EditText hostEt = UiKit.input(ctx, p, "IP 或主机名（如 192.168.122.11）", true);
        EditText portEt = UiKit.input(ctx, p, "SSH 端口（默认 22）", true);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText userEt = UiKit.input(ctx, p, "SSH 用户名（默认 root）", true);
        EditText notesEt = UiKit.input(ctx, p, "备注（可选）", false);

        if (existing != null) {
            nameEt.setText(existing.name);
            hostEt.setText(existing.host);
            portEt.setText(String.valueOf(existing.port));
            userEt.setText(existing.sshUser);
            notesEt.setText(existing.notes);
        } else {
            portEt.setText("22");
            userEt.setText("root");
        }

        form.addView(nameEt, UiKit.gapBottom(ctx, 8));
        form.addView(hostEt, UiKit.gapBottom(ctx, 8));
        form.addView(portEt, UiKit.gapBottom(ctx, 8));
        form.addView(userEt, UiKit.gapBottom(ctx, 8));

        LabStore.HostRole[] roles = LabStore.HostRole.values();
        String[] roleLabels = new String[roles.length];
        int initRole = existing != null ? existing.role.ordinal() : LabStore.HostRole.WORKER.ordinal();
        for (int i = 0; i < roles.length; i++) roleLabels[i] = roles[i].label;
        final int[] pickedRole = {initRole};
        Button roleBtn = UiKit.button(ctx, p, "角色: " + roles[initRole].label + " ▾", UiKit.BtnStyle.SECONDARY, true);
        roleBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("选择节点角色")
                .setItems(roleLabels, (d, w) -> {
                    pickedRole[0] = w;
                    roleBtn.setText("角色: " + roles[w].label + " ▾");
                }).show());
        form.addView(roleBtn, UiKit.gapBottom(ctx, 8));

        final SshKeyVault.AuthMode[] authMode = {existing != null ? existing.authMode : SshKeyVault.AuthMode.PASSWORD};
        final String[] keyPath = {existing != null ? existing.keyId : ""};
        final String[] jumpId = {existing != null ? existing.jumpNodeId : ""};

        Button authBtn = UiKit.button(ctx, p,
                (authMode[0] == SshKeyVault.AuthMode.KEYPAIR ? "密钥: " + SshKeyVault.keyAliasFromPath(keyPath[0]) : "认证: 密码") + " ▾",
                UiKit.BtnStyle.SECONDARY, true);
        authBtn.setOnClickListener(v -> showAuthAndKeyPicker(authMode, keyPath, () -> authBtn.setText(
                (authMode[0] == SshKeyVault.AuthMode.KEYPAIR ? "密钥: " + SshKeyVault.keyAliasFromPath(keyPath[0]) : "认证: 密码") + " ▾")));
        form.addView(authBtn, UiKit.gapBottom(ctx, 8));

        Button jumpBtn = UiKit.button(ctx, p,
                "跳板机: " + (jumpId[0].isEmpty() ? "无" : resolveJumpLabel(jumpId[0])) + " ▾",
                UiKit.BtnStyle.SECONDARY, true);
        jumpBtn.setOnClickListener(v -> showJumpNodePicker(env.id, existing != null ? existing.id : "", jumpId, () ->
                jumpBtn.setText("跳板机: " + (jumpId[0].isEmpty() ? "无" : resolveJumpLabel(jumpId[0])) + " ▾")));
        form.addView(jumpBtn, UiKit.gapBottom(ctx, 8));
        form.addView(notesEt);

        ScrollView sv = new ScrollView(ctx);
        sv.addView(form);
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle(existing == null ? "添加实验节点" : "编辑节点 · " + existing.name)
                .setView(sv)
                .setPositiveButton("保存", (d, w) -> {
                    String ip = hostEt.getText().toString().trim();
                    if (ip.isEmpty()) {
                        host.toast("IP / 主机名不能为空");
                        return;
                    }
                    int port = parseIntSafe(portEt.getText().toString(), 22);
                    String name = nameEt.getText().toString().trim();
                    if (name.isEmpty()) name = ip;
                    try {
                        LabStore.LabHost h = new LabStore.LabHost(
                                existing != null ? existing.id : "",
                                env.id, name, ip, port, userEt.getText().toString(),
                                authMode[0], keyPath[0], jumpId[0],
                                roles[pickedRole[0]], notesEt.getText().toString());
                        labStore().upsertHost(h);
                        if (h.role == LabStore.HostRole.CONTROL_PLANE && env.controlNodeId.isEmpty()) {
                            labStore().upsertEnvironment(env.withControlNodeId(h.id));
                        }
                        host.toast("已保存节点 " + h.name);
                        renderAll();
                        refreshActiveEnvAsync(false);
                    } catch (Exception ex) {
                        host.toast("保存失败: " + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteHost(LabStore.LabHost h) {
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("删除实验节点")
                .setMessage("确认从当前测试场移除节点「" + h.name + " (" + h.host + ")」？")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        labStore().deleteHost(h.id);
                        hostRuntimes.remove(h.id);
                        kubectlCache.remove(h.id);
                        if (host.sshCredentialVault() != null) host.sshCredentialVault().clearPassword(h.id);
                        renderAll();
                        host.onLabStateChanged();
                        host.toast("已删除节点 " + h.name);
                    } catch (IOException ex) {
                        host.toast("删除失败: " + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void ensureHostAuthThen(LabStore.LabHost h, Runnable onReady) {
        if (h.authMode == SshKeyVault.AuthMode.KEYPAIR) {
            onReady.run();
            return;
        }
        SshCredentialVault vault = host.sshCredentialVault();
        if (vault != null && vault.hasAnyPassword(h.id)) {
            onReady.run();
            return;
        }
        showPasswordPromptDialog(h, onReady);
    }

    private void showPasswordPromptDialog(LabStore.LabHost h, Runnable onSaved) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 8));
        box.addView(UiKit.mono(ctx, h.sshUser + "@" + h.host + ":" + h.port, 12, p.MUTED), UiKit.gapBottom(ctx, 8));

        EditText pwdEt = UiKit.input(ctx, p, "输入 SSH 密码", true);
        pwdEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pwdEt, UiKit.gapBottom(ctx, 8));

        CheckBox rememberCb = new CheckBox(ctx);
        rememberCb.setText("记住密码（Android Keystore AES-256 硬件加密）");
        rememberCb.setTextColor(p.FG);
        rememberCb.setChecked(true);
        box.addView(rememberCb);

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("SSH 认证 · " + h.name)
                .setView(box)
                .setPositiveButton("确认", (d, w) -> {
                    String pwd = pwdEt.getText().toString();
                    if (pwd.isEmpty()) {
                        host.toast("密码不能为空");
                        return;
                    }
                    SshCredentialVault vault = host.sshCredentialVault();
                    if (vault != null) {
                        char[] chars = pwd.toCharArray();
                        if (rememberCb.isChecked()) {
                            vault.savePersistentPassword(h.id, chars);
                        } else {
                            vault.putSessionPassword(h.id, chars);
                        }
                        java.util.Arrays.fill(chars, '\0');
                    }
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAuthAndKeyPicker(SshKeyVault.AuthMode[] modeRef, String[] keyRef, Runnable onPicked) {
        List<String> labels = new ArrayList<>();
        List<String> keyPaths = new ArrayList<>();
        labels.add("密码登录（默认）");
        keyPaths.add("");

        if (host.activeFiles() != null) {
            java.io.File sshDir = new java.io.File(host.activeFiles().home, ".ssh");
            java.io.File[] files = sshDir.listFiles();
            if (files != null) {
                for (java.io.File f : files) {
                    String n = f.getName();
                    if (!f.isFile() || n.startsWith(".") || n.endsWith(".pub")
                            || n.startsWith("known_hosts") || n.startsWith("authorized_keys") || "config".equals(n)) {
                        continue;
                    }
                    labels.add("密钥: " + n);
                    keyPaths.add(SshKeyVault.SSH_DIR + "/" + n);
                }
            }
        }
        labels.add("自定义密钥路径…");
        keyPaths.add("__CUSTOM__");

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("选择 SSH 认证方式")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        modeRef[0] = SshKeyVault.AuthMode.PASSWORD;
                        keyRef[0] = "";
                        if (onPicked != null) onPicked.run();
                    } else if ("__CUSTOM__".equals(keyPaths.get(which))) {
                        EditText et = UiKit.input(ctx, p, SshKeyVault.SSH_DIR + "/id_ed25519", true);
                        et.setText(keyRef[0]);
                        new AlertDialog.Builder(ctx, p.dialogTheme)
                                .setTitle("输入私钥路径")
                                .setView(et)
                                .setPositiveButton("确定", (d2, w2) -> {
                                    String path = et.getText().toString().trim();
                                    if (!path.isEmpty()) {
                                        modeRef[0] = SshKeyVault.AuthMode.KEYPAIR;
                                        keyRef[0] = path;
                                        if (onPicked != null) onPicked.run();
                                    }
                                })
                                .setNegativeButton("取消", null).show();
                    } else {
                        modeRef[0] = SshKeyVault.AuthMode.KEYPAIR;
                        keyRef[0] = keyPaths.get(which);
                        if (onPicked != null) onPicked.run();
                    }
                }).show();
    }

    private void showJumpNodePicker(String envId, String excludeHostId, String[] jumpRef, Runnable onPicked) {
        List<String> labels = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        labels.add("无跳板机（直连）");
        ids.add("");

        if (host.activeFiles() != null) {
            for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(host.activeFiles().home).listNodes()) {
                if (n == null || n.isLocal()) continue;
                labels.add("[生产] " + n.name + " (" + n.host + ")");
                ids.add(n.id);
            }
        }
        for (LabStore.LabHost h : labStore().listHosts(envId)) {
            if (h.id.equals(excludeHostId)) continue;
            labels.add("[测试场] " + h.name + " (" + h.host + ")");
            ids.add(h.id);
        }

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("选择跳板机（ProxyJump）")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    jumpRef[0] = ids.get(which);
                    if (onPicked != null) onPicked.run();
                }).show();
    }

    private void showPickControlNodeDialog(LabStore.LabEnvironment env, List<LabStore.LabHost> hosts) {
        if (hosts == null || hosts.isEmpty()) {
            host.toast("当前测试场尚无节点，请先添加节点");
            return;
        }
        String[] labels = new String[hosts.size()];
        for (int i = 0; i < hosts.size(); i++) {
            LabStore.LabHost h = hosts.get(i);
            labels[i] = h.name + " (" + h.host + ") · " + h.role.label;
        }
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("指定 K8s 控制面节点")
                .setItems(labels, (d, which) -> setControlNode(env, hosts.get(which).id))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showNamespacePickerDialog(List<String> namespaces) {
        List<String> opts = new ArrayList<>();
        opts.add("全部 Namespace");
        if (namespaces != null) opts.addAll(namespaces);
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("筛选 Namespace")
                .setItems(opts.toArray(new String[0]), (d, which) -> {
                    k8sFilterNs = (which == 0) ? "" : opts.get(which);
                    renderAll();
                }).show();
    }

    private String resolveJumpLabel(String jumpId) {
        if (jumpId == null || jumpId.isEmpty()) return "";
        if (jumpId.startsWith(LabStore.LAB_ID_PREFIX)) {
            LabStore.LabHost h = labStore().getHost(jumpId);
            return h != null ? h.name : jumpId;
        }
        if (host.activeFiles() != null) {
            for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(host.activeFiles().home).listNodes()) {
                if (n != null && jumpId.equals(n.id)) return n.name;
            }
        }
        return jumpId;
    }

    private void triggerSaveToOpenWebUiNote() {
        LabStore.LabEnvironment env = resolveActiveEnv();
        String envName = env != null ? env.name : "当前测试场";
        String summary = captureContextSummary();
        String prompt = "请将当前测试场「" + envName + "」的节点状态、异常 Pod 与 Warning Events 整理成一份结构化的 Markdown 排错巡检报告，"
                + "并调用 OpenWebUI MCP 的 create_note 工具保存到我的笔记中。\n\n当前现场摘要：\n" + summary;
        host.onOpenXiaoAWithPrompt(prompt);
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
    }
}
