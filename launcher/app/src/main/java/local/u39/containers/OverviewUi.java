package local.u39.containers;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v5.0 Unified Monitor & Overview Command Center.
 * Sub-tab 0: Real-time Graphical Dashboard
 *   - 4 Android Host 240° Gauges + 8-core CPU frequency/online bar spectrum
 *   - 4 UML Guest 240° Gauges + 4-vCPU /proc/stat delta utilization bar spectrum
 *   - 2 Donut composition charts (4 GB Host RAM breakdown & /persist Disk breakdown)
 *   - 4 Rolling Area/Line Live Trend charts (Host RAM%, UML RAM%, UML Load 1m, Battery Temp °C)
 *   - Per-container CPU% (plus cumulative CPU seconds so idle 0.00% is clearly distinguished) & Memory bars
 *   - Quick actions, Health advisories, Installed apps & Service ports
 * Sub-tab 1: Embedded MonitorUi (unified UML/Docker/Debian services, CPU platform evidence, thermal, power buckets)
 */
final class OverviewUi {

    interface Host {
        InstanceContext activeContext();
        GuestFiles activeFiles();
        InstalledAppStore activeAppStore();
        PortForwardStore activePortStore();
        SharedPreferences prefs();
        Arm64BuildWorkflow.BuildNode activeClusterNode();
        ClusterStateStore clusterStateStore();
        void onSelectClusterNode(String nodeId);
        void onProbeClusterNode(String nodeId);
        void onSilentProbeClusterNode(String nodeId);
        void onOpenNodeDetail(String nodeId);
        List<DockerClient.ContainerInfo> cachedContainers();
        List<DockerClient.ImageInfo> cachedImages();
        List<DockerClient.VolumeInfo> cachedVolumes();
        void onToggleEngine();
        void onNavigate(String targetTab);
        void onContainerLogs(String containerName);
        void onContainerRestart(String containerName);
    }

    private long pollIntervalMs = 5_000L;
    private static final Pattern PCT_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)%");
    private static final Pattern MEM_PAIR_PATTERN = Pattern.compile("([0-9.]+)\\s*([KMGTP]?i?B)\\s*/\\s*([0-9.]+)\\s*([KMGTP]?i?B)");

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private TextView subtitleTv;
    private TextView updatedAtTv;
    private Switch autoSwitch;
    private Button intervalBtn;
    private Button primaryActionBtn;
    private View overviewPane;
    private LinearLayout telemetryWrap;
    private View dashPane;
    private FrameLayout detailHost;
    private MonitorUi detailMonitorUi;
    private int currentSubTab = 0; // 0 = 概览 (slim), 1 = 深度遥测 (charts + MonitorUi)
    private int telemetryInnerTab = 0; // 0 = 图形大盘, 1 = 硬件与功耗详情

    // v7.0-M2 / v10.5.0 Slim Overview & Comprehensive Native Telemetry Cockpit widgets
    private LinearLayout overviewKpiHost;
    private LinearLayout overviewClusterHost;
    private LinearLayout overviewRemoteHeroCard;
    private TextView overviewRemoteHeroTitleTv;
    private TextView overviewRemoteHeroBadgeTv;
    private TextView overviewRemoteHeroMetricsTv;
    private TextView overviewRemoteHeroWarnTv;
    private LinearLayout overviewRemoteFilterBar;
    private LiveTrendView overviewRemoteCpuTrend;
    private LiveTrendView overviewRemoteMemTrend;
    private LiveTrendView overviewRemoteNetTrend;
    private LiveTrendView overviewRemoteNetTxTrend;
    private LiveTrendView overviewRemoteDiskTrend;
    private LiveTrendView overviewRemoteTcpTrend;
    private LiveTrendView overviewRemoteGpuTrend;
    private LinearLayout overviewRemoteTrendsWrap;
    private LinearLayout overviewRemoteCoreWrap;
    private TextView overviewRemoteCoreTitleTv;
    private CpuCoresBarView overviewRemoteCoreBar;
    private LinearLayout overviewRemoteCardsHost;
    private LinearLayout overviewLocalCockpitCard;
    private LinearLayout overviewLocalFilterBar;
    private LinearLayout overviewLocalCoreWrap;
    private TextView overviewLocalCoreTitleTv;
    private CpuCoresBarView overviewLocalCoreBar;
    private LinearLayout overviewLocalCockpitHost;
    private LinearLayout overviewServicesCard;
    private LinearLayout overviewServicesHost;
    private LinearLayout overviewAlertsCard;
    private LinearLayout overviewAlertsBox;
    private TextView overviewServicesTitleTv;
    private int cockpitFilter = 0; // 0=全部 1=计算与内核 2=存储与I/O 3=网络与端口 4=进程与服务 5=硬件与安全
    private int localCockpitFilter = 0; // 0=全部 1=计算与内存 2=供电与热区 3=存储与网络 4=UML 客体
    private long prevHostNetRx = -1L;
    private long prevHostNetTx = -1L;
    private long prevHostNetAtMs = 0L;
    private String lastRemoteCockpitSig = "";
    private String lastLocalCockpitSig = "";
    private String lastAutoProbedRemoteId = "";
    private String lastServicesFingerprint = "";
    private boolean lastKpiCompact = false;
    private String lastKpiSig = "";
    private boolean storeListenerAttached = false;
    private final Runnable storeRefreshRunnable = this::refresh;
    private final Runnable clusterStoreListener;

    // Android Host Gauges + 8-Core CPU Spectrum
    private GaugeView hostMemGauge;
    private GaugeView hostCpuGauge;
    private GaugeView hostDiskGauge;
    private GaugeView hostBatGauge;
    private TextView hostCoresTitleTv;
    private CpuCoresBarView hostCoresBar;
    private TextView hostMetaTv;

    // UML Guest Gauges + 4-vCPU Utilization Spectrum
    private GaugeView guestMemGauge;
    private GaugeView guestLoadGauge;
    private GaugeView guestDiskGauge;
    private GaugeView guestContGauge;
    private TextView guestCoresTitleTv;
    private CpuCoresBarView guestCoresBar;
    private TextView guestMetaTv;

    // Donut Composition Charts
    private DonutChartView ramDonut;
    private DonutChartView diskDonut;

    // Rolling Area/Line Trend Charts
    private LiveTrendView trendHostMem;
    private LiveTrendView trendGuestMem;
    private LiveTrendView trendLoad;
    private LiveTrendView trendTemp;

    // Live Containers & bottom sections (deep telemetry)
    private LinearLayout containerBarsBox;
    private LinearLayout advisoriesBox;
    private LinearLayout servicesBox;

    private boolean active = true;
    private boolean autoRefresh = true;
    private volatile boolean pollingGuest = false;
    private volatile ResourceMonitor.GuestSnapshot lastGuestSnap;
    private Map<String, long[]> prevGuestCpuStats = Collections.emptyMap();

    private final Runnable pollTicker = new Runnable() {
        @Override public void run() {
            if (!active || !autoRefresh) return;
            Arm64BuildWorkflow.BuildNode act = host.activeClusterNode();
            boolean isRemote = ClusterContext.isRemote(act);
            if (currentSubTab == 0) {
                if (isRemote) {
                    ClusterStateStore st = host.clusterStateStore();
                    ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(act.host);
                    if (st != null && st.shouldAutoPoll(act.id, sc, (int) (pollIntervalMs / 1000L), System.currentTimeMillis())) {
                        host.onSilentProbeClusterNode(act.id);
                    }
                    ui.postDelayed(this, pollIntervalMs);
                }
                return;
            }
            if (currentSubTab == 1 && telemetryInnerTab == 0) {
                if (isRemote) {
                    ClusterStateStore st = host.clusterStateStore();
                    ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(act.host);
                    if (st != null && st.shouldAutoPoll(act.id, sc, (int) (pollIntervalMs / 1000L), System.currentTimeMillis())) {
                        host.onSilentProbeClusterNode(act.id);
                    }
                }
                refresh();
                ui.postDelayed(this, pollIntervalMs);
            }
        }
    };

    OverviewUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
        this.clusterStoreListener = () -> {
            this.ui.removeCallbacks(storeRefreshRunnable);
            this.ui.postDelayed(storeRefreshRunnable, 120L);
        };
    }

    /** Pure-Java responsive KPI column count: 4 in landscape, 2x2 in portrait. */
    static int kpiGridColumns(boolean compact) {
        return compact ? 2 : 4;
    }

    /** Pure-Java responsive active-services grid columns: 1 in portrait, 2-3 in landscape. */
    static int serviceGridColumns(boolean compact, int itemCount) {
        if (compact) return 1;
        return itemCount >= 6 ? 3 : 2;
    }

    /** Pure-Java deterministic fingerprint to skip redundant removeAllViews() redraws. */
    static String computeServicesFingerprint(List<DockerClient.ContainerInfo> conts,
                                             List<InstalledAppStore.AppRecord> apps,
                                             boolean compact) {
        StringBuilder sb = new StringBuilder();
        sb.append(compact ? "C|" : "W|");
        if (conts != null) {
            for (DockerClient.ContainerInfo c : conts) {
                if (c != null && c.isRunning()) {
                    sb.append(c.id).append(':').append(c.name).append(':').append(c.state)
                            .append(':').append(c.ports).append(';');
                }
            }
        }
        sb.append('#');
        if (apps != null) {
            for (InstalledAppStore.AppRecord a : apps) {
                if (a != null) {
                    sb.append(a.displayName).append(':').append(a.hostPort).append(';');
                }
            }
        }
        return sb.toString();
    }

    /** Pure-Java helper: returns true only when WARN or ERROR advisories exist. */
    static boolean hasActionableAlerts(List<OverviewModel.Advisory> advisories) {
        if (advisories == null) return false;
        for (OverviewModel.Advisory a : advisories) {
            if (a != null && (a.severity == OverviewModel.Severity.WARN || a.severity == OverviewModel.Severity.ERROR)) {
                return true;
            }
        }
        return false;
    }

    void attachDetailMonitor(MonitorUi monitorUi, View monitorPageView) {
        this.detailMonitorUi = monitorUi;
        if (detailHost != null && monitorPageView != null) {
            detailHost.removeAllViews();
            detailHost.addView(monitorPageView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
    }

    void onConfigurationChanged() {
        lastServicesFingerprint = "";
        lastKpiSig = "";
        lastRemoteCockpitSig = "";
        lastLocalCockpitSig = "";
        if (active) refresh();
    }

    void showSubTab(int tab) {
        currentSubTab = tab == 1 ? 1 : 0;
        if (overviewPane != null) overviewPane.setVisibility(currentSubTab == 0 ? View.VISIBLE : View.GONE);
        if (telemetryWrap != null) telemetryWrap.setVisibility(currentSubTab == 1 ? View.VISIBLE : View.GONE);
        ui.removeCallbacks(pollTicker);
        if (detailMonitorUi != null) {
            detailMonitorUi.setActive(active && currentSubTab == 1 && telemetryInnerTab == 1);
        }
        if (active) {
            refresh();
            if (autoRefresh && (currentSubTab == 0 || (currentSubTab == 1 && telemetryInnerTab == 0))) {
                ui.postDelayed(pollTicker, pollIntervalMs);
            }
        }
    }

    private void showTelemetryInnerTab(int idx) {
        telemetryInnerTab = idx == 1 ? 1 : 0;
        if (dashPane != null) dashPane.setVisibility(telemetryInnerTab == 0 ? View.VISIBLE : View.GONE);
        if (detailHost != null) detailHost.setVisibility(telemetryInnerTab == 1 ? View.VISIBLE : View.GONE);
        ui.removeCallbacks(pollTicker);
        if (detailMonitorUi != null) {
            detailMonitorUi.setActive(active && currentSubTab == 1 && telemetryInnerTab == 1);
        }
        if (active && currentSubTab == 1 && telemetryInnerTab == 0) {
            refresh();
            if (autoRefresh) ui.postDelayed(pollTicker, pollIntervalMs);
        }
    }

    void setActive(boolean isActive) {
        this.active = isActive;
        ui.removeCallbacks(pollTicker);
        ClusterStateStore st = host.clusterStateStore();
        if (st != null) {
            if (isActive && !storeListenerAttached) {
                st.addListener(clusterStoreListener);
                storeListenerAttached = true;
            } else if (!isActive && storeListenerAttached) {
                st.removeListener(clusterStoreListener);
                storeListenerAttached = false;
                ui.removeCallbacks(storeRefreshRunnable);
            }
        }
        if (detailMonitorUi != null) {
            detailMonitorUi.setActive(isActive && currentSubTab == 1 && telemetryInnerTab == 1);
        }
        if (isActive) {
            refresh();
            if (autoRefresh && (currentSubTab == 0 || (currentSubTab == 1 && telemetryInnerTab == 0))) {
                ui.postDelayed(pollTicker, pollIntervalMs);
            }
        }
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        // Compact macOS Header Bar (unified Segmented Control [概览 | 深度遥测] now lives in MainActivity toolbar)
        LinearLayout headerWrap = new LinearLayout(activity);
        headerWrap.setOrientation(LinearLayout.VERTICAL);
        headerWrap.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 10), UiKit.dp(activity, 16), UiKit.dp(activity, 8));

        headerWrap.addView(UiKit.text(activity, "系统与容器监控中心", 18, p.FG, true));
        subtitleTv = UiKit.mono(activity, "正在采集安卓宿主、UML 虚拟机与容器实时指标…", 11, p.MUTED);
        headerWrap.addView(subtitleTv, UiKit.gapTop(activity, 2));

        LinearLayout ctrlRow = new LinearLayout(activity);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER_VERTICAL);

        autoSwitch = new Switch(activity);
        autoSwitch.setText("遥测自动采样");
        autoSwitch.setTextColor(p.FG);
        autoSwitch.setTextSize(12);
        autoSwitch.setChecked(true);
        autoSwitch.setOnCheckedChangeListener((b, checked) -> {
            autoRefresh = checked;
            ui.removeCallbacks(pollTicker);
            if (active && autoRefresh && (currentSubTab == 0 || (currentSubTab == 1 && telemetryInnerTab == 0))) {
                ui.postDelayed(pollTicker, pollIntervalMs);
            }
        });
        ctrlRow.addView(autoSwitch, UiKit.gapEnd(activity, 6));

        intervalBtn = UiKit.button(activity, p, "5s", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        intervalBtn.setOnClickListener(v -> {
            if (pollIntervalMs == 3_000L) pollIntervalMs = 5_000L;
            else if (pollIntervalMs == 5_000L) pollIntervalMs = 10_000L;
            else pollIntervalMs = 3_000L;
            intervalBtn.setText((pollIntervalMs / 1000L) + "s");
            ui.removeCallbacks(pollTicker);
            if (active && autoRefresh && (currentSubTab == 0 || (currentSubTab == 1 && telemetryInnerTab == 0))) {
                ui.postDelayed(pollTicker, pollIntervalMs);
            }
            Toast.makeText(activity, "采样间隔已切换为 " + (pollIntervalMs / 1000L) + " 秒", Toast.LENGTH_SHORT).show();
        });
        ctrlRow.addView(intervalBtn, UiKit.gapEnd(activity, 8));

        Button auditBtn = UiKit.button(activity, p, "全栈自检", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        auditBtn.setOnClickListener(v -> runSelfAuditDialog());
        ctrlRow.addView(auditBtn, UiKit.gapEnd(activity, 8));

        Button refreshBtn = UiKit.button(activity, p, "立即采样", UiKit.BtnStyle.SECONDARY, true);
        refreshBtn.setOnClickListener(v -> {
            if (currentSubTab == 1 && telemetryInnerTab == 1 && detailMonitorUi != null) {
                detailMonitorUi.refreshNow(true);
            } else {
                lastServicesFingerprint = "";
                refresh();
            }
        });
        ctrlRow.addView(refreshBtn, UiKit.gapEnd(activity, 8));

        primaryActionBtn = UiKit.button(activity, p, "启动 Linux", UiKit.BtnStyle.PRIMARY, true);
        primaryActionBtn.setOnClickListener(v -> host.onToggleEngine());
        ctrlRow.addView(primaryActionBtn);

        headerWrap.addView(UiKit.scrollableRow(activity, ctrlRow), UiKit.gapTop(activity, 8));
        page.addView(headerWrap);
        page.addView(UiKit.divider(activity, p, false));

        // Main Pane Host: Pane 0 = Slim macOS Overview, Pane 1 = Deep Telemetry (Charts + MonitorUi)
        FrameLayout paneHost = new FrameLayout(activity);
        overviewPane = buildSlimOverviewPane();
        paneHost.addView(overviewPane, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        telemetryWrap = new LinearLayout(activity);
        telemetryWrap.setOrientation(LinearLayout.VERTICAL);
        telemetryWrap.setVisibility(View.GONE);

        LinearLayout innerSwitchRow = new LinearLayout(activity);
        innerSwitchRow.setOrientation(LinearLayout.HORIZONTAL);
        innerSwitchRow.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 8), UiKit.dp(activity, 16), UiKit.dp(activity, 6));
        UiKit.SegmentedBar innerSeg = UiKit.segmentedControl(activity, p,
                new String[]{"实时图形大盘（8 表盘 / 曲线）", "硬件平台与功耗分桶"}, 0,
                this::showTelemetryInnerTab);
        innerSwitchRow.addView(UiKit.scrollableRow(activity, innerSeg));
        telemetryWrap.addView(innerSwitchRow);

        FrameLayout telHost = new FrameLayout(activity);
        dashPane = buildDashboardPane();
        telHost.addView(dashPane, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        detailHost = new FrameLayout(activity);
        detailHost.setVisibility(View.GONE);
        telHost.addView(detailHost, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        telemetryWrap.addView(telHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        paneHost.addView(telemetryWrap, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        page.addView(paneHost, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    /** v7.0-M2 Slim macOS Overview Pane: 4 KPI cards + Active Cloud Services Grid + Conditional Alert Banner. */
    private View buildSlimOverviewPane() {
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 24));

        // Row 1: 4 Equal-Width KPI Cards (4-col landscape / 2x2 portrait)
        overviewKpiHost = new LinearLayout(activity);
        overviewKpiHost.setOrientation(LinearLayout.VERTICAL);
        body.addView(overviewKpiHost);

        // Row 1.5 (v7.3.0): Compact Cluster Nodes Switcher Strip
        LinearLayout clusterCard = UiKit.panel(activity, p);
        Button clusterMgrBtn = UiKit.button(activity, p, "集群管理 →", UiKit.BtnStyle.SECONDARY, true);
        clusterMgrBtn.setOnClickListener(v -> host.onNavigate("remote"));
        clusterCard.addView(UiKit.cardHeader(activity, p, VectorIcon.Kind.NETWORK,
                "集群节点", "点击节点切换全局受管目标（本机 UML · 内网 · 公网 Linux）", clusterMgrBtn));
        overviewClusterHost = new LinearLayout(activity);
        overviewClusterHost.setOrientation(LinearLayout.HORIZONTAL);
        overviewClusterHost.setGravity(Gravity.CENTER_VERTICAL);
        clusterCard.addView(UiKit.scrollableRow(activity, overviewClusterHost), UiKit.gapTop(activity, 8));
        body.addView(clusterCard, UiKit.gapTop(activity, 12));

        // Row 1.75 (v10.5.0): Full Native Remote Server Cockpit (visible when targeting a remote node)
        overviewRemoteHeroCard = UiKit.panel(activity, p);
        overviewRemoteHeroCard.setVisibility(View.GONE);
        LinearLayout rhTop = new LinearLayout(activity);
        rhTop.setOrientation(LinearLayout.HORIZONTAL);
        rhTop.setGravity(Gravity.CENTER_VERTICAL);
        overviewRemoteHeroTitleTv = UiKit.text(activity, "远端主机监控驾驶舱", 14, p.FG, true);
        rhTop.addView(overviewRemoteHeroTitleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        overviewRemoteHeroBadgeTv = UiKit.badge(activity, "公网", p.INFO, UiKit.withAlpha(p.INFO, 28));
        rhTop.addView(overviewRemoteHeroBadgeTv);
        overviewRemoteHeroCard.addView(rhTop);

        overviewRemoteHeroMetricsTv = UiKit.mono(activity, "等待采集…", 10, p.MUTED);
        overviewRemoteHeroCard.addView(overviewRemoteHeroMetricsTv, UiKit.gapTop(activity, 5));

        overviewRemoteHeroWarnTv = UiKit.text(activity, "", 11, p.ERROR, true);
        overviewRemoteHeroWarnTv.setVisibility(View.GONE);
        overviewRemoteHeroCard.addView(overviewRemoteHeroWarnTv, UiKit.gapTop(activity, 4));

        LinearLayout rhActs = new LinearLayout(activity);
        rhActs.setOrientation(LinearLayout.HORIZONTAL);
        Button rhRefresh = UiKit.button(activity, p, "刷新远端指标", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        rhRefresh.setOnClickListener(v -> {
            Arm64BuildWorkflow.BuildNode act = host.activeClusterNode();
            if (ClusterContext.isRemote(act)) host.onProbeClusterNode(act.id);
        });
        rhActs.addView(rhRefresh, UiKit.gapEnd(activity, 6));
        Button rhDetail = UiKit.button(activity, p, "详情抽屉", UiKit.BtnStyle.SECONDARY, true);
        rhDetail.setOnClickListener(v -> {
            Arm64BuildWorkflow.BuildNode act = host.activeClusterNode();
            if (ClusterContext.isRemote(act)) host.onOpenNodeDetail(act.id);
        });
        rhActs.addView(rhDetail, UiKit.gapEnd(activity, 6));
        Button rhCluster = UiKit.button(activity, p, "服务器集群 →", UiKit.BtnStyle.PRIMARY, true);
        rhCluster.setOnClickListener(v -> host.onNavigate("cluster"));
        rhActs.addView(rhCluster, UiKit.gapEnd(activity, 6));
        Button rhTerm = UiKit.button(activity, p, "SSH 终端", UiKit.BtnStyle.SECONDARY, true);
        rhTerm.setOnClickListener(v -> host.onNavigate("terminal"));
        rhActs.addView(rhTerm);
        overviewRemoteHeroCard.addView(UiKit.scrollableRow(activity, rhActs), UiKit.gapTop(activity, 8));

        // Category Filter Pill Bar
        overviewRemoteFilterBar = new LinearLayout(activity);
        overviewRemoteFilterBar.setOrientation(LinearLayout.HORIZONTAL);
        overviewRemoteFilterBar.setGravity(Gravity.CENTER_VERTICAL);
        overviewRemoteHeroCard.addView(UiKit.scrollableRow(activity, overviewRemoteFilterBar), UiKit.gapTop(activity, 10));

        // 3x2 Live Trend Matrix (+ GPU chart when present)
        overviewRemoteTrendsWrap = new LinearLayout(activity);
        overviewRemoteTrendsWrap.setOrientation(LinearLayout.VERTICAL);
        overviewRemoteCpuTrend = new LiveTrendView(activity, p, "CPU %", "%", p.ACCENT, 0f, 100f);
        overviewRemoteMemTrend = new LiveTrendView(activity, p, "内存 %", "%", p.SUCCESS, 0f, 100f);
        overviewRemoteNetTrend = new LiveTrendView(activity, p, "网络 ↓", "K/s", p.INFO, 0f, 0f);
        overviewRemoteNetTxTrend = new LiveTrendView(activity, p, "网络 ↑", "K/s", 0xFF38BDF8, 0f, 0f);
        overviewRemoteDiskTrend = new LiveTrendView(activity, p, "磁盘读", "K/s", p.WARN, 0f, 0f);
        overviewRemoteTcpTrend = new LiveTrendView(activity, p, "TCP 活跃", "", 0xFFA78BFA, 0f, 0f);
        overviewRemoteGpuTrend = new LiveTrendView(activity, p, "GPU %", "%", p.ERROR, 0f, 100f);
        LiveTrendView[] rCharts = {
                overviewRemoteCpuTrend, overviewRemoteMemTrend,
                overviewRemoteNetTrend, overviewRemoteNetTxTrend,
                overviewRemoteDiskTrend, overviewRemoteTcpTrend, overviewRemoteGpuTrend
        };
        for (LiveTrendView cv : rCharts) cv.setHeightDp(64);
        overviewRemoteTrendsWrap.addView(pairTrendRow(overviewRemoteCpuTrend, overviewRemoteMemTrend));
        overviewRemoteTrendsWrap.addView(pairTrendRow(overviewRemoteNetTrend, overviewRemoteNetTxTrend), UiKit.gapTop(activity, 6));
        overviewRemoteTrendsWrap.addView(pairTrendRow(overviewRemoteDiskTrend, overviewRemoteTcpTrend), UiKit.gapTop(activity, 6));
        overviewRemoteGpuTrend.setVisibility(View.GONE);
        overviewRemoteTrendsWrap.addView(overviewRemoteGpuTrend, UiKit.gapTop(activity, 6));
        overviewRemoteHeroCard.addView(overviewRemoteTrendsWrap, UiKit.gapTop(activity, 10));

        // Persistent Per-Core CPU Spectrum
        overviewRemoteCoreWrap = new LinearLayout(activity);
        overviewRemoteCoreWrap.setOrientation(LinearLayout.VERTICAL);
        overviewRemoteCoreTitleTv = UiKit.text(activity, "逐核 CPU 利用率", 11, p.ACCENT, true);
        overviewRemoteCoreWrap.addView(overviewRemoteCoreTitleTv);
        overviewRemoteCoreBar = new CpuCoresBarView(activity, p);
        overviewRemoteCoreWrap.addView(overviewRemoteCoreBar, UiKit.gapTop(activity, 4));
        overviewRemoteCoreWrap.setVisibility(View.GONE);
        overviewRemoteHeroCard.addView(overviewRemoteCoreWrap, UiKit.gapTop(activity, 10));

        // Dynamic Comprehensive Cockpit Cards Host (fingerprint-guarded)
        overviewRemoteCardsHost = new LinearLayout(activity);
        overviewRemoteCardsHost.setOrientation(LinearLayout.VERTICAL);
        overviewRemoteHeroCard.addView(overviewRemoteCardsHost, UiKit.gapTop(activity, 10));
        body.addView(overviewRemoteHeroCard, UiKit.gapTop(activity, 12));

        // Row 1.8 (v10.5.0): Comprehensive Local Tablet & UML Telemetry Card (visible when targeting local UML)
        overviewLocalCockpitCard = UiKit.panel(activity, p);
        Button deepBtn = UiKit.button(activity, p, "8表盘大盘 →", UiKit.BtnStyle.SECONDARY, true);
        deepBtn.setOnClickListener(v -> showSubTab(1));
        overviewLocalCockpitCard.addView(UiKit.cardHeader(activity, p, VectorIcon.Kind.DASHBOARD,
                "本机软硬件全景监控", "设备与内核 · 逐核频谱 · 内存与供电 · 网络流量 · 存储与热区", deepBtn));

        overviewLocalFilterBar = new LinearLayout(activity);
        overviewLocalFilterBar.setOrientation(LinearLayout.HORIZONTAL);
        overviewLocalFilterBar.setGravity(Gravity.CENTER_VERTICAL);
        overviewLocalCockpitCard.addView(UiKit.scrollableRow(activity, overviewLocalFilterBar), UiKit.gapTop(activity, 8));

        overviewLocalCoreWrap = new LinearLayout(activity);
        overviewLocalCoreWrap.setOrientation(LinearLayout.VERTICAL);
        overviewLocalCoreTitleTv = UiKit.text(activity, "宿主 CPU 逐核状态", 11, p.ACCENT, true);
        overviewLocalCoreWrap.addView(overviewLocalCoreTitleTv);
        overviewLocalCoreBar = new CpuCoresBarView(activity, p);
        overviewLocalCoreWrap.addView(overviewLocalCoreBar, UiKit.gapTop(activity, 4));
        overviewLocalCockpitCard.addView(overviewLocalCoreWrap, UiKit.gapTop(activity, 8));

        overviewLocalCockpitHost = new LinearLayout(activity);
        overviewLocalCockpitHost.setOrientation(LinearLayout.VERTICAL);
        overviewLocalCockpitCard.addView(overviewLocalCockpitHost, UiKit.gapTop(activity, 8));
        body.addView(overviewLocalCockpitCard, UiKit.gapTop(activity, 12));

        // Row 2: Active Cloud Services Adaptive Grid (2-3 cols landscape / 1 col portrait)
        overviewServicesCard = UiKit.panel(activity, p);
        Button deployBtn = UiKit.button(activity, p, "管理容器 →", UiKit.BtnStyle.SECONDARY, true);
        deployBtn.setOnClickListener(v -> host.onNavigate("containers"));
        LinearLayout svcHeader = UiKit.cardHeader(activity, p, VectorIcon.Kind.COMPUTE,
                "活跃云服务", "运行中的容器与快捷入口（状态未变时不重绘）", deployBtn);
        overviewServicesTitleTv = UiKit.mono(activity, "", 11, p.MUTED);
        overviewServicesCard.addView(svcHeader);
        overviewServicesCard.addView(overviewServicesTitleTv, UiKit.gapTop(activity, 4));
        overviewServicesHost = new LinearLayout(activity);
        overviewServicesHost.setOrientation(LinearLayout.VERTICAL);
        overviewServicesCard.addView(overviewServicesHost, UiKit.gapTop(activity, 10));
        body.addView(overviewServicesCard, UiKit.gapTop(activity, 12));

        // Row 3: Conditional Health Alert Banner (hidden when all healthy!)
        overviewAlertsCard = UiKit.panel(activity, p);
        overviewAlertsCard.setVisibility(View.GONE);
        overviewAlertsCard.addView(UiKit.cardHeader(activity, p, VectorIcon.Kind.BELL,
                "健康巡检告警", "仅在检测到需关注项时显示", null));
        overviewAlertsBox = new LinearLayout(activity);
        overviewAlertsBox.setOrientation(LinearLayout.VERTICAL);
        overviewAlertsCard.addView(overviewAlertsBox, UiKit.gapTop(activity, 8));
        body.addView(overviewAlertsCard, UiKit.gapTop(activity, 12));

        sv.addView(body);
        return sv;
    }

    private View buildDashboardPane() {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 24));

        // 1. Android Host Panel: 4 Gauges + 8-Core CPU Bar Spectrum
        LinearLayout hostCard = UiKit.panel(activity, p);
        LinearLayout hostHead = new LinearLayout(activity);
        hostHead.setOrientation(LinearLayout.HORIZONTAL);
        hostHead.setGravity(Gravity.CENTER_VERTICAL);
        hostHead.addView(UiKit.text(activity, "安卓宿主资源（Android Host）", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        updatedAtTv = UiKit.mono(activity, "等待采样…", 11, p.MUTED);
        hostHead.addView(updatedAtTv);
        hostCard.addView(hostHead);

        LinearLayout hostRow = new LinearLayout(activity);
        hostRow.setOrientation(LinearLayout.HORIZONTAL);
        hostRow.setGravity(Gravity.CENTER);
        hostMemGauge = new GaugeView(activity, p, "安卓内存");
        hostCpuGauge = new GaugeView(activity, p, "CPU 频点比");
        hostDiskGauge = new GaugeView(activity, p, "宿主存储");
        hostBatGauge = new GaugeView(activity, p, "电池 / 温度");
        GaugeView[] hGauges = {hostMemGauge, hostCpuGauge, hostDiskGauge, hostBatGauge};
        for (int i = 0; i < hGauges.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < hGauges.length - 1) lp.setMarginEnd(UiKit.dp(activity, 6));
            hostRow.addView(hGauges[i], lp);
        }
        hostCard.addView(hostRow, UiKit.gapTop(activity, 6));

        hostCoresTitleTv = UiKit.text(activity, "安卓 CPU 核心实时频谱（检测中…）", 12, p.MUTED, true);
        hostCard.addView(hostCoresTitleTv, UiKit.gapTop(activity, 8));
        hostCoresBar = new CpuCoresBarView(activity, p);
        hostCard.addView(hostCoresBar, UiKit.gapTop(activity, 4));

        hostMetaTv = UiKit.mono(activity, "正在读取宿主硬件信息…", 11, p.MUTED);
        hostCard.addView(hostMetaTv, UiKit.gapTop(activity, 4));
        body.addView(hostCard);

        // 2. UML Guest Panel: 4 Gauges + 4-vCPU Utilization Spectrum
        LinearLayout guestCard = UiKit.panel(activity, p);
        LinearLayout guestHead = new LinearLayout(activity);
        guestHead.setOrientation(LinearLayout.HORIZONTAL);
        guestHead.setGravity(Gravity.CENTER_VERTICAL);
        guestHead.addView(UiKit.text(activity, "UML Linux 虚拟机（Guest VM）", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button detailBtn = UiKit.button(activity, p, "硬件与服务详情 →", UiKit.BtnStyle.SECONDARY, true);
        detailBtn.setOnClickListener(v -> showSubTab(1));
        guestHead.addView(detailBtn);
        guestCard.addView(guestHead);

        LinearLayout guestRow = new LinearLayout(activity);
        guestRow.setOrientation(LinearLayout.HORIZONTAL);
        guestRow.setGravity(Gravity.CENTER);
        guestMemGauge = new GaugeView(activity, p, "UML 内存");
        guestLoadGauge = new GaugeView(activity, p, "CPU 负载");
        guestDiskGauge = new GaugeView(activity, p, "数据盘 /persist");
        guestContGauge = new GaugeView(activity, p, "运行容器");
        GaugeView[] gGauges = {guestMemGauge, guestLoadGauge, guestDiskGauge, guestContGauge};
        for (int i = 0; i < gGauges.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < gGauges.length - 1) lp.setMarginEnd(UiKit.dp(activity, 6));
            guestRow.addView(gGauges[i], lp);
        }
        guestCard.addView(guestRow, UiKit.gapTop(activity, 6));

        guestCoresTitleTv = UiKit.text(activity, "UML vCPU 逐核实时利用率（/proc/stat 差值）", 12, p.MUTED, true);
        guestCard.addView(guestCoresTitleTv, UiKit.gapTop(activity, 8));
        guestCoresBar = new CpuCoresBarView(activity, p);
        guestCard.addView(guestCoresBar, UiKit.gapTop(activity, 4));

        guestMetaTv = UiKit.mono(activity, "虚拟机状态检查中…", 11, p.MUTED);
        guestCard.addView(guestMetaTv, UiKit.gapTop(activity, 4));
        body.addView(guestCard, UiKit.gapTop(activity, 12));

        // 3. Composition Donut Charts (Host RAM breakdown + UML /persist Disk)
        LinearLayout donutRow = new LinearLayout(activity);
        donutRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout ramDonutCard = UiKit.panel(activity, p);
        ramDonutCard.addView(UiKit.text(activity, "宿主 4 GB 内存构成（环形图）", 13, p.FG, true));
        ramDonut = new DonutChartView(activity, p);
        ramDonutCard.addView(ramDonut, UiKit.gapTop(activity, 4));
        LinearLayout.LayoutParams dlp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dlp1.setMarginEnd(UiKit.dp(activity, 10));
        donutRow.addView(ramDonutCard, dlp1);

        LinearLayout diskDonutCard = UiKit.panel(activity, p);
        diskDonutCard.addView(UiKit.text(activity, "UML /persist 磁盘构成（环形图）", 13, p.FG, true));
        diskDonut = new DonutChartView(activity, p);
        diskDonutCard.addView(diskDonut, UiKit.gapTop(activity, 4));
        donutRow.addView(diskDonutCard, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(donutRow, UiKit.gapTop(activity, 12));

        // 4. Rolling Area/Line Trend Charts (2x2)
        LinearLayout trendCard = UiKit.panel(activity, p);
        trendCard.addView(UiKit.text(activity, "实时滚动走势图（最近 36 次采样 · 约 3 分钟）", 15, p.FG, true));
        trendHostMem = new LiveTrendView(activity, p, "宿主内存占用", "%", 0xFF38BDF8, 0f, 100f);
        trendGuestMem = new LiveTrendView(activity, p, "UML 内存占用", "%", p.ACCENT, 0f, 100f);
        trendLoad = new LiveTrendView(activity, p, "UML 1分钟负载", "", p.WARN, 0f, -1f);
        trendTemp = new LiveTrendView(activity, p, "电池温度", "°C", p.ERROR, 15f, 55f);

        LinearLayout tRow1 = new LinearLayout(activity);
        tRow1.setOrientation(LinearLayout.HORIZONTAL);
        tRow1.addView(trendHostMem, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tRow1.addView(new View(activity), new LinearLayout.LayoutParams(UiKit.dp(activity, 12), 1));
        tRow1.addView(trendGuestMem, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        trendCard.addView(tRow1, UiKit.gapTop(activity, 8));

        LinearLayout tRow2 = new LinearLayout(activity);
        tRow2.setOrientation(LinearLayout.HORIZONTAL);
        tRow2.addView(trendLoad, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tRow2.addView(new View(activity), new LinearLayout.LayoutParams(UiKit.dp(activity, 12), 1));
        tRow2.addView(trendTemp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        trendCard.addView(tRow2, UiKit.gapTop(activity, 8));
        body.addView(trendCard, UiKit.gapTop(activity, 12));

        // 5. Per-Container Live Resource Bars
        LinearLayout contCard = UiKit.panel(activity, p);
        LinearLayout contHead = new LinearLayout(activity);
        contHead.setOrientation(LinearLayout.HORIZONTAL);
        contHead.setGravity(Gravity.CENTER_VERTICAL);
        contHead.addView(UiKit.text(activity, "容器实时资源占用（Docker Stats + 累计 CPU 时间）", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button manageContBtn = UiKit.button(activity, p, "管理容器 →", UiKit.BtnStyle.SECONDARY, true);
        manageContBtn.setOnClickListener(v -> host.onNavigate("containers"));
        contHead.addView(manageContBtn);
        contCard.addView(contHead);

        containerBarsBox = new LinearLayout(activity);
        containerBarsBox.setOrientation(LinearLayout.VERTICAL);
        contCard.addView(containerBarsBox, UiKit.gapTop(activity, 8));
        body.addView(contCard, UiKit.gapTop(activity, 12));

        // 6. Quick Actions Card
        LinearLayout qaCard = UiKit.panel(activity, p);
        qaCard.addView(UiKit.text(activity, "平板快捷操作台", 15, p.FG, true));
        String[][] actions = {
                {"部署 GitHub 应用", "images"},
                {"打开终端", "terminal"},
                {"网络与服务访问", "network"},
                {"文件与数据卷", "volumes"},
                {"多实例与开发环境", "env"},
                {"备份与恢复设置", "settings"}
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout aRow = new LinearLayout(activity);
            aRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                int k = r * 3 + c;
                String label = actions[k][0];
                String tab = actions[k][1];
                Button btn = UiKit.button(activity, p, label,
                        k == 0 ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, false);
                btn.setMinimumHeight(UiKit.dp(activity, 44));
                btn.setOnClickListener(v -> host.onNavigate(tab));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (c < 2) blp.setMarginEnd(UiKit.dp(activity, 8));
                aRow.addView(btn, blp);
            }
            qaCard.addView(aRow, UiKit.gapTop(activity, r == 0 ? 8 : 6));
        }
        body.addView(qaCard, UiKit.gapTop(activity, 12));

        // 7. Health Advisories Card
        LinearLayout advCard = UiKit.panel(activity, p);
        advCard.addView(UiKit.text(activity, "平台健康巡检与建议", 15, p.FG, true));
        advisoriesBox = new LinearLayout(activity);
        advisoriesBox.setOrientation(LinearLayout.VERTICAL);
        advCard.addView(advisoriesBox, UiKit.gapTop(activity, 8));
        body.addView(advCard, UiKit.gapTop(activity, 12));

        // 8. Installed Apps & Service Ports Summary Card
        LinearLayout svcCard = UiKit.panel(activity, p);
        svcCard.addView(UiKit.text(activity, "已安装应用与服务端口速览", 15, p.FG, true));
        servicesBox = new LinearLayout(activity);
        servicesBox.setOrientation(LinearLayout.VERTICAL);
        svcCard.addView(servicesBox, UiKit.gapTop(activity, 8));
        body.addView(svcCard, UiKit.gapTop(activity, 12));

        scroll.addView(body);
        return scroll;
    }

    private static final class HostMetrics {
        long memTotalMb, memUsedMb, memAvailMb;
        long memBuffersMb, memCachedMb, memSlabMb;
        long swapTotalMb, swapUsedMb;
        boolean lowMemory;
        int memPct;
        int cpuCurMhz, cpuMaxMhz, cpuCores, cpuPct, onlineCores;
        String cpuGovernor = "";
        String loadAvg = "";
        int[] coreCurMhz = new int[0];
        int[] coreMaxMhz = new int[0];
        boolean[] coreOnline = new boolean[0];
        long diskTotalBytes, diskFreeBytes, diskUsedBytes;
        int diskPct;
        int batPct;
        int batVoltageMv;
        int batCurrentMa;
        double batPowerW;
        double batTempC;
        boolean charging;
        String batStatus;
        String batPlugged = "电池";
        String batHealth = "未知";
        String deviceModel = "";
        String hardwareSoc = "";
        String abi = "";
        String androidRelease = "";
        String kernelVersion = "";
        long uptimeSec;
        long appHeapMb, appHeapMaxMb;
        int appThreads;
        long netRxBytes = -1L, netTxBytes = -1L;
        long netRxBps = 0L, netTxBps = 0L;
        boolean hasNetRate;
        List<String> hostIfaces = Collections.emptyList();
        List<ClusterNodeState.SensorReading> thermalSensors = Collections.emptyList();
    }

    private HostMetrics collectHostMetrics(GuestFiles f) {
        HostMetrics m = new HostMetrics();
        m.deviceModel = (Build.BRAND == null ? "" : (Build.BRAND + " ")) + (Build.MODEL == null ? "" : Build.MODEL);
        m.hardwareSoc = Build.HARDWARE == null ? "" : Build.HARDWARE;
        m.abi = (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) ? Build.SUPPORTED_ABIS[0] : "";
        m.androidRelease = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        m.kernelVersion = System.getProperty("os.version", "");
        m.uptimeSec = SystemClock.elapsedRealtime() / 1000L;
        Runtime rt = Runtime.getRuntime();
        m.appHeapMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
        m.appHeapMaxMb = Math.max(1L, rt.maxMemory() / (1024L * 1024L));
        m.appThreads = Thread.activeCount();

        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                m.memTotalMb = mi.totalMem / (1024L * 1024L);
                m.memAvailMb = mi.availMem / (1024L * 1024L);
                m.memUsedMb = Math.max(0L, m.memTotalMb - m.memAvailMb);
                m.lowMemory = mi.lowMemory;
                m.memPct = m.memTotalMb > 0 ? (int) Math.min(100, Math.round(m.memUsedMb * 100.0 / m.memTotalMb)) : 0;
            }
        } catch (Exception ignored) {}

        // Optional /proc/meminfo breakdown (Buffers/Cached/Slab/Swap) if SELinux permits read
        File meminfo = new File("/proc/meminfo");
        if (meminfo.canRead()) {
            try (BufferedReader br = new BufferedReader(new FileReader(meminfo))) {
                long swapTotalKb = 0L, swapFreeKb = 0L;
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("Buffers:")) m.memBuffersMb = parseProcKb(line) / 1024L;
                    else if (line.startsWith("Cached:")) m.memCachedMb = parseProcKb(line) / 1024L;
                    else if (line.startsWith("Slab:")) m.memSlabMb = parseProcKb(line) / 1024L;
                    else if (line.startsWith("SwapTotal:")) swapTotalKb = parseProcKb(line);
                    else if (line.startsWith("SwapFree:")) swapFreeKb = parseProcKb(line);
                }
                m.swapTotalMb = swapTotalKb / 1024L;
                m.swapUsedMb = Math.max(0L, (swapTotalKb - swapFreeKb) / 1024L);
            } catch (Exception ignored) {}
        }

        // Optional /proc/loadavg
        File loadFile = new File("/proc/loadavg");
        if (loadFile.canRead()) {
            try (BufferedReader br = new BufferedReader(new FileReader(loadFile))) {
                String s = br.readLine();
                if (s != null) {
                    String[] toks = s.trim().split("\\s+");
                    if (toks.length >= 3) m.loadAvg = toks[0] + " / " + toks[1] + " / " + toks[2];
                }
            } catch (Exception ignored) {}
        }

        m.cpuCores = Math.min(16, Math.max(1, Runtime.getRuntime().availableProcessors()));
        m.coreCurMhz = new int[m.cpuCores];
        m.coreMaxMhz = new int[m.cpuCores];
        m.coreOnline = new boolean[m.cpuCores];
        long curSumKhz = 0, maxSumKhz = 0;
        int curCnt = 0, maxCnt = 0, onlineCnt = 0;
        for (int i = 0; i < m.cpuCores; i++) {
            long onVal = readSysLong("/sys/devices/system/cpu/cpu" + i + "/online");
            long c = readSysLong("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq");
            long mx = readSysLong("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
            boolean isOn = onVal == 1L || (onVal < 0L && (c > 0L || i == 0));
            m.coreOnline[i] = isOn;
            if (isOn) onlineCnt++;
            m.coreCurMhz[i] = c > 0 ? (int) (c / 1000L) : 0;
            m.coreMaxMhz[i] = mx > 0 ? (int) (mx / 1000L) : 0;
            if (isOn && c > 0) { curSumKhz += c; curCnt++; }
            if (mx > 0) { maxSumKhz += mx; maxCnt++; }
        }
        m.onlineCores = onlineCnt;
        if (curCnt > 0) m.cpuCurMhz = (int) (curSumKhz / curCnt / 1000L);
        if (maxCnt > 0) m.cpuMaxMhz = (int) (maxSumKhz / maxCnt / 1000L);
        if (m.cpuMaxMhz > 0 && m.cpuCurMhz > 0) {
            m.cpuPct = (int) Math.min(100, Math.round(m.cpuCurMhz * 100.0 / m.cpuMaxMhz));
        }
        m.cpuGovernor = readSysLine("/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor");

        try {
            m.diskTotalBytes = f.home.getTotalSpace();
            m.diskFreeBytes = f.home.getUsableSpace();
            m.diskUsedBytes = Math.max(0L, m.diskTotalBytes - m.diskFreeBytes);
            m.diskPct = m.diskTotalBytes > 0 ? (int) Math.min(100, Math.round(m.diskUsedBytes * 100.0 / m.diskTotalBytes)) : 0;
        } catch (Exception ignored) {}

        try {
            Intent bi = activity.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int lvl = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                m.batPct = (lvl >= 0 && scale > 0) ? (lvl * 100 / scale) : -1;
                int t10 = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                m.batTempC = t10 > 0 ? t10 / 10.0 : -1.0;
                m.batVoltageMv = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
                int plugged = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                if (plugged == BatteryManager.BATTERY_PLUGGED_AC) m.batPlugged = "AC 电源";
                else if (plugged == BatteryManager.BATTERY_PLUGGED_USB) m.batPlugged = "USB 供电";
                else if (plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS) m.batPlugged = "无线充电";
                else m.batPlugged = "电池供电";
                int health = bi.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN);
                if (health == BatteryManager.BATTERY_HEALTH_GOOD) m.batHealth = "良好";
                else if (health == BatteryManager.BATTERY_HEALTH_OVERHEAT) m.batHealth = "过热";
                else if (health == BatteryManager.BATTERY_HEALTH_DEAD) m.batHealth = "老化失效";
                else if (health == BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE) m.batHealth = "过压";
                else if (health == BatteryManager.BATTERY_HEALTH_COLD) m.batHealth = "过冷";
                else m.batHealth = "未知";
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                m.charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
                m.batStatus = status == BatteryManager.BATTERY_STATUS_FULL ? "已充满"
                        : (status == BatteryManager.BATTERY_STATUS_CHARGING ? "充电中" : "放电中");
            }
            BatteryManager bm = (BatteryManager) activity.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int rawCur = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (rawCur != Integer.MIN_VALUE && rawCur != 0) {
                    // Android reports uA on most devices, mA on some legacy kernels
                    m.batCurrentMa = Math.abs(rawCur) > 20_000 ? (rawCur / 1000) : rawCur;
                    if (m.batVoltageMv > 0) {
                        m.batPowerW = (m.batVoltageMv / 1000.0) * (Math.abs(m.batCurrentMa) / 1000.0);
                    }
                }
            }
        } catch (Exception ignored) {}

        // Host thermal zones + battery temp
        List<ClusterNodeState.SensorReading> sensors = new ArrayList<>();
        if (m.batTempC > 0) {
            sensors.add(new ClusterNodeState.SensorReading("电池热区", m.batTempC));
        }
        File thermalDir = new File("/sys/class/thermal");
        File[] zones = thermalDir.canRead() ? thermalDir.listFiles() : null;
        if (zones != null) {
            Arrays.sort(zones, Comparator.comparing(File::getName));
            int added = 0;
            for (File z : zones) {
                if (added >= 9 || !z.getName().startsWith("thermal_zone")) continue;
                long raw = readSysLong(new File(z, "temp").getAbsolutePath());
                if (raw <= 0L) continue;
                double c = raw > 200L ? (raw / 1000.0) : raw;
                if (c < 10.0 || c > 120.0) continue;
                String lbl = readSysLine(new File(z, "type").getAbsolutePath());
                if (lbl.isEmpty()) lbl = z.getName();
                sensors.add(new ClusterNodeState.SensorReading(lbl, c));
                added++;
            }
        }
        m.thermalSensors = sensors;

        // Host live network traffic via TrafficStats
        try {
            long rx = TrafficStats.getTotalRxBytes();
            long tx = TrafficStats.getTotalTxBytes();
            long now = System.currentTimeMillis();
            if (rx != TrafficStats.UNSUPPORTED && tx != TrafficStats.UNSUPPORTED) {
                m.netRxBytes = rx;
                m.netTxBytes = tx;
                if (prevHostNetAtMs > 0L && now > prevHostNetAtMs + 200L
                        && prevHostNetRx >= 0L && prevHostNetTx >= 0L
                        && rx >= prevHostNetRx && tx >= prevHostNetTx) {
                    double dt = (now - prevHostNetAtMs) / 1000.0;
                    m.netRxBps = Math.round((rx - prevHostNetRx) / dt);
                    m.netTxBps = Math.round((tx - prevHostNetTx) / dt);
                    m.hasNetRate = true;
                }
                prevHostNetRx = rx;
                prevHostNetTx = tx;
                prevHostNetAtMs = now;
            }
        } catch (Exception ignored) {}

        // Host active IPv4 network interfaces
        List<String> ifaces = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address) {
                        ifaces.add(ni.getName() + ": " + addr.getHostAddress());
                        break;
                    }
                }
                if (ifaces.size() >= 6) break;
            }
        } catch (Exception ignored) {}
        m.hostIfaces = ifaces;
        return m;
    }

    private static long parseProcKb(String line) {
        String[] toks = line.trim().split("\\s+");
        if (toks.length >= 2) {
            try { return Long.parseLong(toks[1]); } catch (Exception ignored) {}
        }
        return 0L;
    }

    private static String readSysLine(String path) {
        File file = new File(path);
        if (!file.canRead()) return "";
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String s = br.readLine();
            return s == null ? "" : s.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static long readSysLong(String path) {
        File file = new File(path);
        if (!file.canRead()) return -1L;
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String s = br.readLine();
            return s == null ? -1L : Long.parseLong(s.trim());
        } catch (Exception e) {
            return -1L;
        }
    }

    void refresh() {
        bg.execute(() -> {
            InstanceContext ctx = host.activeContext();
            GuestFiles f = host.activeFiles();
            InstalledAppStore appStore = host.activeAppStore();
            PortForwardStore pStore = host.activePortStore();
            SharedPreferences prefs = host.prefs();

            HostMetrics hm = collectHostMetrics(f);

            OverviewModel.Input in = new OverviewModel.Input();
            in.instanceId = ctx.instanceId;
            in.instanceName = ctx.displayName;
            in.cpus = ctx.cpus;
            in.memMb = ctx.memMb;
            in.webPort = ctx.webPort;
            in.diskBytes = f.diskSize();
            in.hostFreeBytes = hm.diskFreeBytes;
            in.linuxRunning = GuestService.ready && GuestService.running && !GuestService.stopping;
            in.ptyReady = GuestService.ptyReady;
            in.sessionOnline = GuestService.sessionOnline;
            in.nextOnline = prefs.getBoolean("online", false);
            in.lastBootDurationMs = GuestService.lastBootDurationMs;

            RecoveryManager.State rec = new RecoveryManager(f.home, f.instanceDir).loadState();
            in.cleanUnmount = rec.cleanUnmount;
            in.lastExitReason = rec.lastReason;

            List<DockerClient.ContainerInfo> conts = host.cachedContainers();
            int runCnt = 0;
            for (DockerClient.ContainerInfo c : conts) if (c.isRunning()) runCnt++;
            in.runningContainers = runCnt;
            in.totalContainers = conts.size();
            in.localImages = host.cachedImages().size();
            in.dockerVolumes = host.cachedVolumes().size();

            List<InstalledAppStore.AppRecord> apps = appStore.list();
            in.installedApps = apps.size();
            try { in.composeProjects = f.listProjects().size(); } catch (IOException ignored) {}

            List<PortForwardStore.Mapping> ports = pStore.list();
            in.portRules = ports.size();
            int lanCnt = 0;
            for (PortForwardStore.Mapping m : ports) if (m.lanExposed) lanCnt++;
            in.lanExposedPorts = lanCnt;

            StabilityTracker tracker = new StabilityTracker(f.home);
            List<StabilityTracker.Point> pts = tracker.load();
            in.historySamples = pts.size();
            in.stability = StabilityTracker.summarize(pts);
            in.hostMemAvailableMb = (int) hm.memAvailMb;
            in.hostMemTotalMb = (int) hm.memTotalMb;

            OverviewModel.Snapshot snap = OverviewModel.build(in);

            Map<String, long[]> oldStats = prevGuestCpuStats;
            if (in.linuxRunning && GuestService.ptyReady && !pollingGuest) {
                pollingGuest = true;
                try {
                    PtyClient.ExecResult res = PtyClient.exec(
                            GuestService.sessionToken, ResourceMonitor.GUEST_SNAPSHOT_CMD, 8_000, null);
                    ResourceMonitor.GuestSnapshot parsed = ResourceMonitor.parseGuestSnapshot(
                            res.output, System.currentTimeMillis());
                    lastGuestSnap = parsed;
                    if (!parsed.cpuStats.isEmpty()) prevGuestCpuStats = parsed.cpuStats;
                } catch (Exception ignored) {
                } finally {
                    pollingGuest = false;
                }
            } else if (!in.linuxRunning) {
                lastGuestSnap = null;
                prevGuestCpuStats = Collections.emptyMap();
            }

            ResourceMonitor.GuestSnapshot gs = lastGuestSnap;
            ui.post(() -> render(ctx, hm, gs, oldStats, snap, apps, ports, conts, in.diskBytes));
        });
    }

    private void render(InstanceContext ctx, HostMetrics hm, ResourceMonitor.GuestSnapshot gs,
                        Map<String, long[]> oldGuestCpuStats, OverviewModel.Snapshot snap,
                        List<InstalledAppStore.AppRecord> apps, List<PortForwardStore.Mapping> ports,
                        List<DockerClient.ContainerInfo> conts, long diskBytes) {
        if (subtitleTv != null) {
            subtitleTv.setText("活跃实例：" + ctx.displayName + " (" + ctx.instanceId + ") · "
                    + ctx.cpus + " 核 / " + ctx.memMb + " MiB · 主端口 :" + ctx.webPort);
        }
        if (updatedAtTv != null) {
            Calendar cal = Calendar.getInstance();
            updatedAtTv.setText(String.format(Locale.US, "采样 %02d:%02d:%02d",
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND)));
        }
        if (primaryActionBtn != null) {
            if (GuestService.ready && GuestService.running && !GuestService.stopping) {
                UiKit.setBtnEnabled(primaryActionBtn, true, "关闭 Linux");
            } else if (GuestService.starting || GuestService.stopping || GuestService.busy || GuestService.running) {
                UiKit.setBtnEnabled(primaryActionBtn, false, GuestService.stopping ? "关机中…" : "启动中…");
            } else {
                UiKit.setBtnEnabled(primaryActionBtn, true, "启动 Linux");
            }
        }

        // v7.0-M2: Always update slim macOS Overview cards (fingerprint-guarded, zero jump)
        renderSlimOverview(ctx, hm, gs, snap, apps, ports, conts, diskBytes);
        if (currentSubTab == 0) return;

        // 1. Android Host Gauges + 8-Core Spectrum (only rendered in Deep Telemetry subTab == 1)
        if (hostMemGauge != null) {
            hostMemGauge.setData(hm.memPct, hm.memPct + "%",
                    hm.memUsedMb + "/" + hm.memTotalMb + "M", true, 0, hm.memTotalMb > 0);
            String cpuVal = hm.cpuCurMhz > 0 ? (hm.cpuCurMhz + "MHz") : (hm.onlineCores + "/" + hm.cpuCores + "核");
            String cpuSub = hm.cpuMaxMhz > 0 ? ("峰值 " + hm.cpuMaxMhz + "MHz") : "在线核数";
            hostCpuGauge.setData(hm.cpuPct, hm.cpuPct > 0 ? (hm.cpuPct + "%") : cpuVal,
                    hm.cpuPct > 0 ? cpuVal : cpuSub, true, 0, hm.cpuCores > 0);
            hostDiskGauge.setData(hm.diskPct, hm.diskPct + "%",
                    "余 " + GuestFiles.formatDiskSize(Math.max(0L, hm.diskFreeBytes)), true, 0, hm.diskTotalBytes > 0);
            if (hm.batPct >= 0) {
                String tStr = hm.batTempC > 0 ? String.format(Locale.US, "%.1f°C", hm.batTempC) : "--";
                int bColor = hm.batTempC >= 43 ? p.ERROR : (hm.charging ? p.ACCENT : (hm.batPct <= 20 ? p.WARN : p.ACCENT));
                hostBatGauge.setData(hm.batPct, hm.batPct + "%",
                        tStr + " " + (hm.charging ? "充" : "电"), false, bColor, true);
            } else {
                hostBatGauge.setData(0f, "--", "无电池数据", false, p.MUTED, false);
            }

            // Build per-core bars
            String[] hLabels = new String[hm.cpuCores];
            float[] hPcts = new float[hm.cpuCores];
            String[] hVals = new String[hm.cpuCores];
            boolean anyFreq = false;
            for (int i = 0; i < hm.cpuCores; i++) {
                hLabels[i] = "C" + i;
                if (hm.coreCurMhz[i] > 0 && hm.coreMaxMhz[i] > 0) {
                    anyFreq = true;
                    hPcts[i] = Math.min(100f, hm.coreCurMhz[i] * 100f / hm.coreMaxMhz[i]);
                    hVals[i] = hm.coreCurMhz[i] >= 1000
                            ? String.format(Locale.US, "%.2fG", hm.coreCurMhz[i] / 1000.0)
                            : (hm.coreCurMhz[i] + "M");
                } else {
                    hPcts[i] = hm.coreOnline[i] ? 25f : 0f;
                    hVals[i] = hm.coreOnline[i] ? "在线" : "离线";
                }
            }
            hostCoresTitleTv.setText("安卓 " + hm.cpuCores + " 核实时频谱（"
                    + hm.onlineCores + "/" + hm.cpuCores + " 核心在线"
                    + (anyFreq ? " · 实时主频" : " · 频点节点受 SELinux 限制，已显示在线态") + "）");
            hostCoresBar.setCores(hLabels, hPcts, hVals, hm.coreOnline, 0xFF38BDF8);

            hostMetaTv.setText(String.format(Locale.US,
                    "宿主可用内存 %d MiB / %d MiB · CPU %d/%d 核在线 · 存储已用 %s / %s · 电池：%s",
                    hm.memAvailMb, hm.memTotalMb, hm.onlineCores, hm.cpuCores,
                    GuestFiles.formatDiskSize(hm.diskUsedBytes),
                    GuestFiles.formatDiskSize(hm.diskTotalBytes),
                    hm.batStatus == null ? "未知" : hm.batStatus));
        }

        // 2. UML Guest Gauges + 4-vCPU Utilization Spectrum (Target-aware for Remote Server or Local UML!)
        boolean vmRunning = GuestService.ready && GuestService.running && !GuestService.stopping;
        Arm64BuildWorkflow.BuildNode activeTarget = host.activeClusterNode();
        boolean isRemoteDeep = ClusterContext.isRemote(activeTarget);
        ClusterStateStore cStore = host.clusterStateStore();
        ClusterNodeState.NodeRuntime remoteRt = (isRemoteDeep && cStore != null) ? cStore.getRuntime(activeTarget.id) : null;
        ClusterNodeState.RichTelemetry remoteTel = remoteRt != null ? remoteRt.telemetry : null;
        long umlUsedMb = 0L;
        if (guestMemGauge != null) {
            if (isRemoteDeep && remoteTel != null) {
                guestMemGauge.setData(remoteTel.memPct(), remoteTel.memPct() + "%",
                        remoteTel.memUsedMb + "/" + remoteTel.memTotalMb + "M", true, 0, true);
                double l1 = parseLoad1m(remoteTel.load1m);
                int lPct = (int) Math.min(100, Math.round((l1 / Math.max(1, remoteTel.cpuCores)) * 100.0));
                guestLoadGauge.setData(Math.max(0, remoteTel.cpuUsagePct), remoteTel.formatCpuPct(),
                        "Load " + remoteTel.load1m + " / " + remoteTel.cpuCores + "核", true, 0, true);
                guestDiskGauge.setData(remoteTel.diskPct, remoteTel.diskPct + "%",
                        remoteTel.diskSummary, true, 0, true);
                int cPct = remoteTel.totalContainers > 0
                        ? (int) Math.min(100, Math.round(remoteTel.runningContainers * 100.0 / remoteTel.totalContainers)) : 0;
                guestContGauge.setData(cPct, remoteTel.runningContainers + "/" + remoteTel.totalContainers,
                        remoteTel.uptimeHuman, false, p.ACCENT, true);
                if (remoteTel.perCoreCpuPct != null && remoteTel.perCoreCpuPct.length > 0) {
                    int sc = Math.min(16, remoteTel.perCoreCpuPct.length);
                    String[] gL = new String[sc]; float[] gP = new float[sc]; String[] gV = new String[sc]; boolean[] gO = new boolean[sc];
                    for (int i = 0; i < sc; i++) {
                        double cv = remoteTel.perCoreCpuPct[i];
                        gL[i] = "C" + i; gO[i] = cv >= 0.0; gP[i] = cv >= 0.0 ? (float) cv : 0f;
                        gV[i] = cv >= 0.0 ? String.format(Locale.US, "%.0f%%", cv) : "--";
                    }
                    guestCoresTitleTv.setText("远端 " + activeTarget.name + " · " + remoteTel.perCoreCpuPct.length + " 核逐核利用率");
                    guestCoresBar.setCores(gL, gP, gV, gO, p.ACCENT);
                } else {
                    guestCoresTitleTv.setText("远端 " + activeTarget.name + " · 正在收集逐核采样…");
                }
                guestMetaTv.setText("远端目标: " + activeTarget.name + " (" + remoteTel.osName + " · " + remoteTel.kernel + ")"
                        + " · 负载 " + remoteTel.load1m + "/" + remoteTel.load5m + "/" + remoteTel.load15m
                        + " · Docker " + remoteTel.dockerVersion
                        + (remoteTel.failedServices > 0 ? (" · 异常systemd " + remoteTel.failedServices) : ""));
                if (cStore != null) {
                    ClusterStateStore.StatusHistory hist = cStore.history(activeTarget.id);
                    double[] memH = hist.values(ClusterStateStore.StatusHistory.Series.MEM);
                    if (memH.length > 0) trendGuestMem.setSamples(memH);
                    double[] cpuH = hist.values(ClusterStateStore.StatusHistory.Series.CPU);
                    if (cpuH.length > 0) trendLoad.setSamples(cpuH);
                }
            } else if (vmRunning && gs != null) {
                umlUsedMb = gs.memUsedKb / 1024L;
                long totMb = gs.memTotalKb / 1024L;
                guestMemGauge.setData(gs.memPercent, gs.memPercent + "%",
                        umlUsedMb + "/" + totMb + "M", true, 0, true);

                double load1m = parseLoad1m(gs.loadAvg);
                int loadPct = (int) Math.min(100, Math.round((load1m / Math.max(1, ctx.cpus)) * 100.0));
                guestLoadGauge.setData(loadPct, String.format(Locale.US, "%.2f", load1m),
                        "1m / " + ctx.cpus + "核", true, 0, true);

                int pPct = parsePercent(gs.persistLine);
                guestDiskGauge.setData(pPct, pPct + "%", compactPersist(gs.persistLine), true, 0, true);

                int totC = gs.dockerTotal > 0 ? gs.dockerTotal : conts.size();
                int runC = gs.dockerHealthy ? gs.dockerRunning : gs.containers.size();
                int cPct = totC > 0 ? (int) Math.min(100, Math.round(runC * 100.0 / totC)) : 0;
                guestContGauge.setData(cPct, runC + "/" + totC,
                        formatUptimeShort(gs.uptimeSec), false, p.ACCENT, true);

                // Per-vCPU delta spectrum
                int nCores = Math.max(ctx.cpus, gs.cpuStats.size());
                String[] gLabels = new String[nCores];
                float[] gPcts = new float[nCores];
                String[] gVals = new String[nCores];
                boolean[] gOnline = new boolean[nCores];
                int activeCount = 0;
                for (int i = 0; i < nCores; i++) {
                    String key = "cpu" + i;
                    gLabels[i] = "vC" + i;
                    long[] cur = gs.cpuStats.get(key);
                    long[] prev = oldGuestCpuStats == null ? null : oldGuestCpuStats.get(key);
                    if (cur != null) {
                        gOnline[i] = true;
                        activeCount++;
                        if (prev != null && cur[1] > prev[1]) {
                            float util = Math.max(0f, Math.min(100f,
                                    (cur[0] - prev[0]) * 100f / Math.max(1L, cur[1] - prev[1])));
                            gPcts[i] = util;
                            gVals[i] = String.format(Locale.US, "%.0f%%", util);
                        } else {
                            gPcts[i] = 8f;
                            gVals[i] = "采样中";
                        }
                    } else {
                        gOnline[i] = false;
                        gPcts[i] = 0f;
                        gVals[i] = "离线";
                    }
                }
                guestCoresTitleTv.setText("UML " + nCores + " vCPU 逐核实时利用率（"
                        + activeCount + "/" + nCores + " 在线 · /proc/stat 真实差值）");
                guestCoresBar.setCores(gLabels, gPcts, gVals, gOnline, p.ACCENT);

                guestMetaTv.setText("运行中 · 负载 " + gs.loadAvg
                        + " · Docker " + (gs.dockerVersion.isEmpty() ? "连接中" : ("v" + gs.dockerVersion))
                        + " · 在线 " + (GuestService.sessionOnline ? "是" : "否")
                        + " · 数据盘 " + gs.persistLine);

                // Push trend samples
                trendGuestMem.addSample(gs.memPercent);
                trendLoad.addSample((float) load1m);
            } else if (vmRunning) {
                guestMemGauge.setData(0f, "采样中", "连接 PTY…", false, p.ACCENT, true);
                guestLoadGauge.setData(0f, "--", ctx.cpus + " 核", false, p.ACCENT, true);
                guestDiskGauge.setData(0f, "--", GuestFiles.formatDiskSize(diskBytes), false, p.ACCENT, true);
                guestContGauge.setData(0f, "--", "Docker 就绪中", false, p.ACCENT, true);
                guestCoresTitleTv.setText("UML vCPU 逐核实时利用率（等待首次 PTY 快照…）");
                guestMetaTv.setText("UML 正在运行，等待首次客体资源快照…");
            } else {
                guestMemGauge.setData(0f, "关机", "分配 " + ctx.memMb + "M", false, p.MUTED, false);
                guestLoadGauge.setData(0f, "--", ctx.cpus + " 核待命", false, p.MUTED, false);
                guestDiskGauge.setData(0f, "--", "镜像 " + GuestFiles.formatDiskSize(diskBytes), false, p.MUTED, false);
                guestContGauge.setData(0f, "0/0", "已停止", false, p.MUTED, false);
                String[] offL = new String[ctx.cpus];
                float[] offP = new float[ctx.cpus];
                String[] offV = new String[ctx.cpus];
                boolean[] offO = new boolean[ctx.cpus];
                for (int i = 0; i < ctx.cpus; i++) { offL[i] = "vC" + i; offV[i] = "关机"; }
                guestCoresTitleTv.setText("UML " + ctx.cpus + " vCPU（已关机，0 占用）");
                guestCoresBar.setCores(offL, offP, offV, offO, p.MUTED);
                guestMetaTv.setText("UML 当前已关机（零后台 CPU 与内存占用） · " + snap.engineSubline);
            }
        }

        // Push host trend samples
        if (hm.memTotalMb > 0) trendHostMem.addSample(hm.memPct);
        if (hm.batTempC > 0) trendTemp.addSample((float) hm.batTempC);

        // 3. Composition Donut Charts
        if (ramDonut != null && hm.memTotalMb > 0) {
            long umlSlice = Math.min(hm.memUsedMb, umlUsedMb);
            long otherSlice = Math.max(0L, hm.memUsedMb - umlSlice);
            long freeSlice = hm.memAvailMb;
            ramDonut.setData(
                    hm.memPct + "%", "已用",
                    new float[]{umlSlice, otherSlice, freeSlice},
                    new int[]{p.ACCENT, 0xFF38BDF8, UiKit.withAlpha(p.FG, p.dark ? 42 : 30)},
                    new String[]{"UML 占用", "安卓其他", "空闲可用"},
                    new String[]{umlSlice + "M", otherSlice + "M", freeSlice + "M"}
            );
        }
        if (diskDonut != null) {
            if (isRemoteDeep && remoteTel != null) {
                diskDonut.setData(
                        remoteTel.diskPct + "%", "已用",
                        new float[]{remoteTel.diskPct, Math.max(0, 100 - remoteTel.diskPct)},
                        new int[]{remoteTel.diskPct >= 80 ? p.ERROR : p.WARN, UiKit.withAlpha(p.FG, p.dark ? 42 : 30)},
                        new String[]{"远端已用", "剩余可用"},
                        new String[]{remoteTel.diskPct + "%", (100 - remoteTel.diskPct) + "%"}
                );
            } else if (vmRunning && gs != null) {
                int pPct = parsePercent(gs.persistLine);
                diskDonut.setData(
                        pPct + "%", "已用",
                        new float[]{pPct, Math.max(0, 100 - pPct)},
                        new int[]{pPct >= 80 ? p.ERROR : p.WARN, UiKit.withAlpha(p.FG, p.dark ? 42 : 30)},
                        new String[]{"已用空间", "剩余可用"},
                        new String[]{compactPersist(gs.persistLine), (100 - pPct) + "%"}
                );
            } else {
                diskDonut.setData(
                        "--", "关机",
                        new float[]{1f},
                        new int[]{UiKit.withAlpha(p.MUTED, 50)},
                        new String[]{"数据盘镜像"},
                        new String[]{GuestFiles.formatDiskSize(diskBytes)}
                );
            }
        }

        // 4. Per-Container Live Resource Bars (with cumulative CPU seconds!)
        if (containerBarsBox != null) {
            containerBarsBox.removeAllViews();
            if (!vmRunning) {
                containerBarsBox.addView(UiKit.text(activity, "虚拟机未启动。启动 Linux 后，这里将实时显示每个容器的 CPU、累计 CPU 时间与内存表条。", 12, p.MUTED, false));
            } else if (gs == null || gs.containers.isEmpty()) {
                containerBarsBox.addView(UiKit.text(activity, "当前暂无运行中的容器（或正在等待 Docker Stats 首次采样）。", 12, p.MUTED, false));
            } else {
                for (ResourceMonitor.ContainerStat cs : gs.containers) {
                    Long ticks = gs.containerCpuTicks.get(cs.name);
                    containerBarsBox.addView(buildContainerCard(cs, ticks), UiKit.gapTop(activity, 8));
                }
            }
        }

        // 5. Health Advisories
        if (advisoriesBox != null) {
            advisoriesBox.removeAllViews();
            for (OverviewModel.Advisory adv : snap.advisories) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                int tint = adv.severity == OverviewModel.Severity.ERROR ? p.ERROR
                        : (adv.severity == OverviewModel.Severity.WARN ? p.WARN : p.ACCENT);
                row.setBackground(UiKit.roundBg(UiKit.withAlpha(tint, p.dark ? 28 : 18),
                        UiKit.dp(activity, 6), UiKit.withAlpha(tint, 80), UiKit.dp(activity, 1)));

                LinearLayout info = new LinearLayout(activity);
                info.setOrientation(LinearLayout.VERTICAL);
                info.addView(UiKit.text(activity, adv.title, 13, p.FG, true));
                info.addView(UiKit.text(activity, adv.detail, 11, p.MUTED, false), UiKit.gapTop(activity, 2));
                row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                Button actBtn = UiKit.button(activity, p, adv.actionLabel, UiKit.BtnStyle.SECONDARY, true);
                actBtn.setOnClickListener(v -> {
                    if ("boot".equals(adv.targetTab)) host.onToggleEngine();
                    else if ("monitor".equals(adv.targetTab)) showSubTab(1);
                    else host.onNavigate(adv.targetTab);
                });
                LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                actLp.setMarginStart(UiKit.dp(activity, 8));
                row.addView(actBtn, actLp);
                advisoriesBox.addView(row, UiKit.gapTop(activity, 6));
            }
        }

        // 6. Installed Apps & Service Ports
        if (servicesBox != null) {
            servicesBox.removeAllViews();
            if (apps.isEmpty() && ports.isEmpty()) {
                servicesBox.addView(UiKit.text(activity, "当前实例尚未记录已安装应用或端口映射。", 12, p.MUTED, false));
            } else {
                for (InstalledAppStore.AppRecord a : apps) {
                    String line = a.displayName + " [v" + a.configVersion + "] · " + a.imageRef
                            + (a.hostPort > 0 ? (" · 平板:" + a.hostPort + " → 虚拟机:" + a.guestPort + " → 容器:" + a.containerPort) : "");
                    servicesBox.addView(UiKit.mono(activity, line, 12, p.FG), UiKit.gapTop(activity, 4));
                }
                for (PortForwardStore.Mapping m : ports) {
                    LinearLayout pRow = new LinearLayout(activity);
                    pRow.setOrientation(LinearLayout.HORIZONTAL);
                    pRow.setGravity(Gravity.CENTER_VERTICAL);
                    pRow.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
                    pRow.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 6), p.EDGE, UiKit.dp(activity, 1)));
                    String url = "http" + "://127.0.0.1:" + m.hostPort + m.httpPath;
                    LinearLayout infoCol = new LinearLayout(activity);
                    infoCol.setOrientation(LinearLayout.VERTICAL);
                    infoCol.addView(UiKit.text(activity, m.label + (m.lanExposed ? " [局域网]" : " [仅本机]"), 12, p.FG, true));
                    infoCol.addView(UiKit.mono(activity, "平板 :" + m.hostPort + " → 虚拟机 :" + m.guestPort + "  (" + url + ")", 11, p.MUTED));
                    pRow.addView(infoCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    Button openBtn = UiKit.button(activity, p, "浏览器", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                    UiKit.setBtnEnabled(openBtn, vmRunning);
                    openBtn.setOnClickListener(v -> {
                        try {
                            activity.startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                        } catch (Exception e) {
                            Toast.makeText(activity, "无法打开浏览器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                    pRow.addView(openBtn, UiKit.gapEnd(activity, 6));

                    Button copyBtn = UiKit.button(activity, p, "复制", UiKit.BtnStyle.SECONDARY, true);
                    copyBtn.setOnClickListener(v -> {
                        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39-port-url", url));
                        Toast.makeText(activity, "已复制 " + url, Toast.LENGTH_SHORT).show();
                    });
                    pRow.addView(copyBtn);
                    servicesBox.addView(pRow, UiKit.gapTop(activity, 6));
                }
            }
        }
    }

    /** v7.0-M2 Slim macOS Overview renderer: 4 KPI cards + Fingerprint-guarded Adaptive Service Grid + Conditional Alerts. */
    private void renderSlimOverview(InstanceContext ctx, HostMetrics hm, ResourceMonitor.GuestSnapshot gs,
                                    OverviewModel.Snapshot snap, List<InstalledAppStore.AppRecord> apps,
                                    List<PortForwardStore.Mapping> ports, List<DockerClient.ContainerInfo> conts,
                                    long diskBytes) {
        if (overviewKpiHost == null || overviewServicesHost == null) return;
        boolean compact = UiKit.isCompact(activity);
        boolean vmRunning = GuestService.ready && GuestService.running && !GuestService.stopping;

        int runCnt = 0;
        List<DockerClient.ContainerInfo> runningList = new ArrayList<>();
        if (conts != null) {
            for (DockerClient.ContainerInfo c : conts) {
                if (c != null && c.isRunning()) {
                    runCnt++;
                    runningList.add(c);
                }
            }
        }

        // 1. 4 Equal-Width KPI Cards (rebuild only if values or orientation changed)
        ClusterStateStore store = host.clusterStateStore();
        Arm64BuildWorkflow.BuildNode activeNode = host.activeClusterNode();
        if (overviewClusterHost != null) {
            overviewClusterHost.removeAllViews();
            List<Arm64BuildWorkflow.BuildNode> allNodes = new Arm64BuildWorkflow.NodeStore(host.activeFiles().home).listNodes();
            for (Arm64BuildWorkflow.BuildNode n : allNodes) {
                boolean isCur = activeNode != null && n.id.equals(activeNode.id);
                String lbl;
                if (n.isLocal()) {
                    lbl = "● 平板本机 UML";
                } else {
                    ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(n.host);
                    ClusterNodeState.NodeRuntime rt = store != null ? store.getRuntime(n.id) : null;
                    String dot = (rt != null && rt.isOnline()) ? "● " : "○ ";
                    String cpuTail = (rt != null && rt.telemetry != null && rt.telemetry.cpuUsagePctPrecise >= 0.0)
                            ? (" · " + rt.telemetry.formatCpuPct()) : "";
                    lbl = dot + n.name + " [" + sc.label + "]" + cpuTail;
                }
                Button nb = UiKit.button(activity, p, lbl,
                        isCur ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
                nb.setOnClickListener(v -> host.onSelectClusterNode(n.id));
                overviewClusterHost.addView(nb, UiKit.gapEnd(activity, 8));
            }
        }
        // v9.0.0 / v10.5.0 Native Remote Cockpit & Enriched Local Tablet/UML Readout
        boolean isRemoteTarget = ClusterContext.isRemote(activeNode);
        if (overviewServicesCard != null) {
            overviewServicesCard.setVisibility(isRemoteTarget ? View.GONE : View.VISIBLE);
        }
        if (overviewRemoteHeroCard != null) {
            overviewRemoteHeroCard.setVisibility(isRemoteTarget ? View.VISIBLE : View.GONE);
            if (isRemoteTarget) {
                ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(activeNode.host);
                ClusterNodeState.NodeRuntime rt = store != null ? store.getRuntime(activeNode.id) : null;
                ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
                if (tel == null && rt == null && !activeNode.id.equals(lastAutoProbedRemoteId)) {
                    lastAutoProbedRemoteId = activeNode.id;
                    host.onSilentProbeClusterNode(activeNode.id);
                }
                overviewRemoteHeroTitleTv.setText(activeNode.name + " · " + activeNode.sshUser + "@" + activeNode.host + ":" + activeNode.sshPort);
                int sCol = sc == ClusterStateStore.NetworkScope.PUBLIC ? p.INFO : p.SUCCESS;
                String latStr = (rt != null && rt.tcpLatencyMs > 0) ? (" · " + rt.tcpLatencyMs + "ms") : "";
                overviewRemoteHeroBadgeTv.setText(sc.label + (rt != null ? (" · " + rt.connState.label) : "") + latStr);
                overviewRemoteHeroBadgeTv.setTextColor(sCol);
                overviewRemoteHeroBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(sCol, 28), UiKit.dp(activity, 6), 0, 0));

                renderCockpitFilterBar();

                if (tel != null) {
                    String netStr = tel.hasNetRate
                            ? ("↓" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netRxBps)
                                    + " ↑" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netTxBps))
                            : "↓-- ↑--";
                    String ioStr = tel.hasDiskIoRate
                            ? ("R " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskReadBps)
                                    + " W " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskWriteBps))
                            : "R/W --";
                    String tempStr = tel.formatTemp().isEmpty() ? "" : (" · " + tel.formatTemp());
                    overviewRemoteHeroMetricsTv.setText(
                            tel.osName + " · " + tel.kernel + " (" + tel.arch + ")"
                                    + (tel.virtType.isEmpty() ? "" : (" · " + tel.virtType))
                                    + "\n运行 " + tel.uptimeHuman + " · " + netStr + " · 磁盘IO " + ioStr + tempStr
                                    + " · 容器 " + tel.runningContainers + "/" + tel.totalContainers
                                    + (tel.activeServices > 0 ? (" · 服务 " + tel.activeServices) : ""));
                    StringBuilder warnSb = new StringBuilder();
                    if (tel.failedServices > 0) {
                        warnSb.append("⚠ 异常 systemd (").append(tel.failedServices).append("): ")
                                .append(tel.failedUnitNames.isEmpty() ? "请前往服务器集群处理" : android.text.TextUtils.join(", ", tel.failedUnitNames));
                    }
                    if (!tel.extra.readOnlyMounts.isEmpty()) {
                        if (warnSb.length() > 0) warnSb.append('\n');
                        warnSb.append("⚠ 只读挂载异常: ").append(android.text.TextUtils.join(", ", tel.extra.readOnlyMounts));
                    }
                    if (tel.extra.rebootRequired) {
                        if (warnSb.length() > 0) warnSb.append('\n');
                        warnSb.append("⚠ 系统需要重启以应用内核/安全更新");
                    }
                    if (warnSb.length() > 0) {
                        overviewRemoteHeroWarnTv.setVisibility(View.VISIBLE);
                        overviewRemoteHeroWarnTv.setText(warnSb.toString());
                    } else {
                        overviewRemoteHeroWarnTv.setVisibility(View.GONE);
                    }
                    // Trends updated in-place
                    boolean showTrends = cockpitFilter == 0 || cockpitFilter == 1;
                    overviewRemoteTrendsWrap.setVisibility(showTrends ? View.VISIBLE : View.GONE);
                    if (store != null && showTrends) {
                        ClusterStateStore.StatusHistory hist = store.history(activeNode.id);
                        overviewRemoteCpuTrend.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.CPU));
                        overviewRemoteMemTrend.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.MEM));
                        overviewRemoteNetTrend.setSamples(toKbps(hist.values(ClusterStateStore.StatusHistory.Series.NET_RX_BPS)));
                        overviewRemoteNetTxTrend.setSamples(toKbps(hist.values(ClusterStateStore.StatusHistory.Series.NET_TX_BPS)));
                        overviewRemoteDiskTrend.setSamples(toKbps(hist.values(ClusterStateStore.StatusHistory.Series.DISK_READ_BPS)));
                        overviewRemoteTcpTrend.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.TCP_ESTAB));
                        if (tel.hasGpu()) {
                            overviewRemoteGpuTrend.setVisibility(View.VISIBLE);
                            overviewRemoteGpuTrend.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.GPU_UTIL));
                        } else {
                            overviewRemoteGpuTrend.setVisibility(View.GONE);
                        }
                    }
                    // Per-core spectrum updated in-place
                    boolean showCores = (cockpitFilter == 0 || cockpitFilter == 1)
                            && tel.perCoreCpuPct != null && tel.perCoreCpuPct.length > 0;
                    overviewRemoteCoreWrap.setVisibility(showCores ? View.VISIBLE : View.GONE);
                    if (showCores) {
                        int showCount = Math.min(32, tel.perCoreCpuPct.length);
                        String[] labels = new String[showCount];
                        float[] pcts = new float[showCount];
                        String[] vals = new String[showCount];
                        boolean[] on = new boolean[showCount];
                        for (int i = 0; i < showCount; i++) {
                            double v = tel.perCoreCpuPct[i];
                            labels[i] = "C" + i; on[i] = v >= 0.0;
                            pcts[i] = v >= 0.0 ? (float) v : 0f;
                            vals[i] = v >= 0.0 ? String.format(Locale.US, "%.0f%%", v) : "--";
                        }
                        overviewRemoteCoreTitleTv.setText("逐核 CPU 利用率（" + tel.perCoreCpuPct.length + " 核"
                                + (tel.perCoreCpuPct.length > 32 ? "，显示前 32 核" : "") + "）");
                        overviewRemoteCoreBar.setCores(labels, pcts, vals, on, p.ACCENT);
                    }
                    // Dynamic Cockpit cards (fingerprint-guarded)
                    String sig = activeNode.id + "|" + tel.sampledAtMs + "|" + compact + "|" + cockpitFilter;
                    if (!sig.equals(lastRemoteCockpitSig)) {
                        lastRemoteCockpitSig = sig;
                        String ep = activeNode.host + ":" + activeNode.sshPort;
                        long latMs = rt != null ? rt.tcpLatencyMs : 0L;
                        renderRemoteCockpitCards(tel, ep, latMs, compact);
                    }
                } else {
                    overviewRemoteHeroMetricsTv.setText(rt != null && !rt.errorMessage.isEmpty()
                            ? rt.errorMessage : "正在尝试拉取全量指标，或点击上方「刷新远端指标」立即采样。");
                    overviewRemoteHeroWarnTv.setVisibility(View.GONE);
                    overviewRemoteTrendsWrap.setVisibility(View.GONE);
                    overviewRemoteCoreWrap.setVisibility(View.GONE);
                    lastRemoteCockpitSig = "";
                    overviewRemoteCardsHost.removeAllViews();
                }
            }
        }

        // Enriched Local Tablet & UML Cockpit Card
        if (overviewLocalCockpitCard != null) {
            overviewLocalCockpitCard.setVisibility(isRemoteTarget ? View.GONE : View.VISIBLE);
            if (!isRemoteTarget) {
                renderLocalFilterBar();
                boolean showHostCores = localCockpitFilter == 0 || localCockpitFilter == 1;
                if (overviewLocalCoreWrap != null && overviewLocalCoreBar != null) {
                    overviewLocalCoreWrap.setVisibility(showHostCores ? View.VISIBLE : View.GONE);
                    if (showHostCores) {
                        String[] lLabels = new String[hm.cpuCores];
                        float[] lPcts = new float[hm.cpuCores];
                        String[] lVals = new String[hm.cpuCores];
                        boolean anyFreq = false;
                        for (int i = 0; i < hm.cpuCores; i++) {
                            lLabels[i] = "C" + i;
                            if (hm.coreCurMhz[i] > 0 && hm.coreMaxMhz[i] > 0) {
                                anyFreq = true;
                                lPcts[i] = Math.min(100f, hm.coreCurMhz[i] * 100f / hm.coreMaxMhz[i]);
                                lVals[i] = hm.coreCurMhz[i] >= 1000
                                        ? String.format(Locale.US, "%.2fG", hm.coreCurMhz[i] / 1000.0)
                                        : (hm.coreCurMhz[i] + "M");
                            } else {
                                lPcts[i] = hm.coreOnline[i] ? 25f : 0f;
                                lVals[i] = hm.coreOnline[i] ? "在线" : "离线";
                            }
                        }
                        overviewLocalCoreTitleTv.setText("宿主 " + hm.cpuCores + " 核实时频谱（"
                                + hm.onlineCores + "/" + hm.cpuCores + " 在线"
                                + (anyFreq ? (" · " + (hm.cpuGovernor.isEmpty() ? "实时主频" : hm.cpuGovernor)) : " · 仅在线态") + "）");
                        overviewLocalCoreBar.setCores(lLabels, lPcts, lVals, hm.coreOnline, 0xFF38BDF8);
                    }
                }
                String lSig = compact + "|" + localCockpitFilter + "|" + vmRunning
                        + "|" + hm.memUsedMb + "|" + hm.batPct + "|" + hm.batCurrentMa
                        + "|" + (hm.netRxBps / 1024L) + "|" + (hm.netTxBps / 1024L)
                        + "|" + hm.thermalSensors.size() + "|" + hm.hostIfaces.size()
                        + "|" + (gs != null ? (gs.collectedAtMs / 2000L + ":" + gs.tcpEstab + ":" + gs.disks.size() + ":" + gs.topProcs.size()) : "no");
                if (!lSig.equals(lastLocalCockpitSig)) {
                    lastLocalCockpitSig = lSig;
                    renderLocalCockpitCard(ctx, hm, gs, vmRunning, compact, diskBytes);
                }
            }
        }

        // Target-aware Top 4 KPI Cards
        View[] kpiCards;
        String kpiSig;
        if (isRemoteTarget) {
            ClusterNodeState.NodeRuntime rt = store != null ? store.getRuntime(activeNode.id) : null;
            ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
            if (tel != null) {
                String kCpu = tel.formatCpuPct();
                String kCpuSub = "Load " + tel.load1m + " · " + tel.cpuCores + "C"
                        + (tel.formatCpuFreq().isEmpty() ? "" : (" · " + tel.formatCpuFreq()));
                int cCol = tel.cpuUsagePct >= 85 ? p.ERROR : (tel.cpuUsagePct >= 70 ? p.WARN : p.ACCENT);

                String kMem = tel.memPct() + "%";
                String kMemSub = tel.memUsedMb + "/" + tel.memTotalMb + "M"
                        + ((tel.memCachedMb + tel.memSlabMb) > 0 ? (" · 缓" + (tel.memCachedMb + tel.memSlabMb) + "M") : "");
                int mCol = tel.memPct() >= 85 ? p.ERROR : (tel.memPct() >= 70 ? p.WARN : p.SUCCESS);

                String kDisk = tel.diskPct + "%";
                String kDiskSub = tel.hasDiskIoRate
                        ? ("R " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskReadBps)
                                + " W " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskWriteBps))
                        : ("根分区 " + tel.diskSummary);
                int dCol = tel.diskPct >= 85 ? p.ERROR : (tel.diskPct >= 70 ? p.WARN : p.INFO);

                String kNet = tel.hasNetRate
                        ? ("↓" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netRxBps).replace(" /s", ""))
                        : ("容器 " + tel.runningContainers + "/" + tel.totalContainers);
                String kNetSub = (tel.hasNetRate ? ("↑" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netTxBps) + " · ") : "")
                        + (tel.formatTemp().isEmpty() ? "" : (tel.formatTemp() + " · "))
                        + (tel.failedServices > 0 ? ("异常 " + tel.failedServices) : "健康");
                int nCol = tel.failedServices > 0 ? p.ERROR : p.SUCCESS;

                kpiSig = "R|" + compact + "|" + activeNode.id + "|" + kCpu + "|" + kMem + "|" + kDisk + "|" + kNet + "|" + kNetSub;
                View cpuCard = UiKit.kpiCard(activity, p, "CPU 负载", kCpu, kCpuSub, cCol);
                View memCard = UiKit.kpiCard(activity, p, "内存与缓存", kMem, kMemSub, mCol);
                View diskCard = UiKit.kpiCard(activity, p, "存储与 I/O", kDisk, kDiskSub, dCol);
                View netCard = UiKit.kpiCard(activity, p, "网络与健康", kNet, kNetSub, nCol);

                final ClusterNodeState.RichTelemetry tSnap = tel;
                cpuCard.setOnClickListener(v -> {
                    String freqStr = tSnap.formatCpuFreq().isEmpty() ? "--" : tSnap.formatCpuFreq();
                    if (!tSnap.cpuGovernor.isEmpty()) freqStr += " · " + tSnap.cpuGovernor;
                    if (tSnap.cpuMaxMhz > 0 && tSnap.cpuMinMhz > 0) freqStr += " (" + tSnap.cpuMinMhz + "-" + tSnap.cpuMaxMhz + "M)";
                    ConsoleCockpitHelper.showMetricDetailDialog(
                            activity, p, "CPU 负载详情 · " + activeNode.name, tSnap.formatCpuPct(), cCol, tSnap.formatCpuPct(),
                            new String[][]{
                                    {"核心数 / 型号", tSnap.cpuCores + " 核" + (tSnap.cpuBrand.isEmpty() ? "" : (" · " + tSnap.cpuBrand))},
                                    {"用户 / 内核态", tSnap.cpuUserPct >= 0 ? String.format(Locale.US, "User %.1f%% · Sys %.1f%%", tSnap.cpuUserPct, Math.max(0, tSnap.cpuSysPct)) : "--"},
                                    {"I/O / 中断 / 抢占", tSnap.cpuUserPct >= 0 ? String.format(Locale.US, "IOWait %.1f%% · IRQ %.1f%% · Steal %.1f%%",
                                            Math.max(0, tSnap.cpuIowaitPct), Math.max(0, tSnap.cpuIrqPct), Math.max(0, tSnap.cpuStealPct)) : "--"},
                                    {"主频 / 调速器", freqStr},
                                    {"平均负载 (1/5/15)", tSnap.load1m + " / " + tSnap.load5m + " / " + tSnap.load15m},
                                    {"上下文切换 / 中断", (tSnap.ctxSwitchesPerSec >= 0 ? (tSnap.ctxSwitchesPerSec + "/s") : "--")
                                            + " · " + (tSnap.interruptsPerSec >= 0 ? (tSnap.interruptsPerSec + "/s") : "--")}
                            },
                            "总利用率低于 70% 为健康；若 IOWait 偏高请检查磁盘繁忙度，若 Steal 偏高说明云主机宿主机算力争抢。",
                            "CPU " + tSnap.formatCpuPct() + " Load " + tSnap.load1m + "/" + tSnap.load5m + "/" + tSnap.load15m,
                            "筛选计算板块", () -> { cockpitFilter = 1; lastRemoteCockpitSig = ""; refresh(); });
                });
                memCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                        activity, p, "内存与缓存详情 · " + activeNode.name, tSnap.memPct() + "%", mCol,
                        tSnap.memUsedMb + " / " + tSnap.memTotalMb + " MB",
                        new String[][]{
                                {"可用内存", tSnap.memAvailMb + " MB"},
                                {"Buffers / Cached", tSnap.memBuffersMb + " MB / " + tSnap.memCachedMb + " MB"},
                                {"Slab / Shmem / Dirty", tSnap.memSlabMb + "M / " + tSnap.memShmemMb + "M / " + tSnap.memDirtyMb + "M"},
                                {"Swap 交换分区", tSnap.swapTotalMb > 0 ? (tSnap.swapUsedMb + " / " + tSnap.swapTotalMb + " MB (" + tSnap.swapPct() + "%)") : "未启用"},
                                {"PSI 压力 (avg10)", (!tSnap.psiCpuAvg10.isEmpty() || !tSnap.psiMemAvg10.isEmpty())
                                        ? ("CPU " + tSnap.psiCpuAvg10 + "% · MEM " + tSnap.psiMemAvg10 + "% · IO " + tSnap.psiIoAvg10 + "%") : "--"}
                        },
                        "Linux 会充分利用空闲内存作为缓存加速磁盘，这部分可随时释放；重点关注可用内存、Swap 抖动与 OOM 次数。",
                        tSnap.memUsedMb + "/" + tSnap.memTotalMb + " MB (" + tSnap.memPct() + "%)",
                        "筛选计算板块", () -> { cockpitFilter = 1; lastRemoteCockpitSig = ""; refresh(); }));
                diskCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                        activity, p, "存储与 I/O 详情 · " + activeNode.name, tSnap.diskPct + "%", dCol,
                        tSnap.diskSummary.isEmpty() ? (tSnap.diskPct + "%") : tSnap.diskSummary,
                        new String[][]{
                                {"根分区 Inode", tSnap.rootInodePct >= 0 ? (tSnap.rootInodePct + "%") : "--"},
                                {"挂载分区数", tSnap.disks.size() + " 个"},
                                {"实时读写速率", tSnap.hasDiskIoRate
                                        ? ("R " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tSnap.diskReadBps)
                                                + " · W " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tSnap.diskWriteBps)) : "--"},
                                {"物理块设备", tSnap.blockDevices.size() + " 个"},
                                {"只读挂载告警", tSnap.extra.readOnlyMounts.isEmpty() ? "正常" : android.text.TextUtils.join(", ", tSnap.extra.readOnlyMounts)}
                        },
                        "建议保持根分区与 Inode 使用率低于 80%，避免日志写满导致服务异常。",
                        tSnap.diskSummary + " (" + tSnap.diskPct + "%)",
                        "筛选存储板块", () -> { cockpitFilter = 2; lastRemoteCockpitSig = ""; refresh(); }));
                netCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                        activity, p, "网络与健康详情 · " + activeNode.name,
                        tSnap.failedServices > 0 ? ("异常 " + tSnap.failedServices) : "健康", nCol,
                        kNet + (tSnap.hasNetRate ? (" ↑" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tSnap.netTxBps)) : ""),
                        new String[][]{
                                {"网关 / DNS", (tSnap.defaultGateway.isEmpty() ? "--" : tSnap.defaultGateway)
                                        + " / " + (tSnap.dnsServers.isEmpty() ? "--" : tSnap.dnsServers)},
                                {"TCP 连接状态", tSnap.hasTcpStats ? ("ESTAB " + tSnap.tcpEstab + " · LISTEN " + tSnap.tcpListen
                                        + " · TW " + tSnap.tcpTimeWait + " · CW " + tSnap.tcpCloseWait
                                        + (tSnap.extra.tcpSynRecv > 0 ? (" · SYN " + tSnap.extra.tcpSynRecv) : "")) : "--"},
                                {"UDP Socket", tSnap.extra.hasUdpStats ? ("总计 " + tSnap.extra.udpSockets + " · 监听 " + tSnap.extra.udpListen) : "--"},
                                {"Conntrack 表", (tSnap.extra.conntrackMax > 0 && tSnap.extra.conntrackCount >= 0)
                                        ? (tSnap.extra.conntrackCount + "/" + tSnap.extra.conntrackMax + " (" + tSnap.extra.conntrackPct() + "%)") : "未启用"},
                                {"监听端口数", tSnap.listeningPorts.size() + " 个"},
                                {"异常服务 / 重启", (tSnap.failedServices > 0 ? (tSnap.failedServices + " 个异常") : "无异常")
                                        + (tSnap.extra.rebootRequired ? " · 待重启" : "")}
                        },
                        "点击「筛选网络板块」可查看每个网卡 IPv4/IPv6/MAC/MTU 以及各监听端口的中文用途说明。",
                        kNet,
                        "筛选网络板块", () -> { cockpitFilter = 3; lastRemoteCockpitSig = ""; refresh(); }));
                kpiCards = new View[]{cpuCard, memCard, diskCard, netCard};
            } else {
                String stLbl = rt != null ? rt.connState.label : "待连接";
                kpiSig = "RW|" + compact + "|" + activeNode.id + "|" + stLbl;
                kpiCards = new View[]{
                        UiKit.kpiCard(activity, p, "CPU 负载", "--", stLbl, p.MUTED),
                        UiKit.kpiCard(activity, p, "内存与缓存", "--", "等待采样", p.MUTED),
                        UiKit.kpiCard(activity, p, "存储与 I/O", "--", "等待采样", p.MUTED),
                        UiKit.kpiCard(activity, p, "网络与健康", "--", activeNode.host, p.INFO)
                };
            }
        } else {
            String nodeVal = vmRunning ? "运行中" : (GuestService.starting || GuestService.stopping ? "切换中" : "已关机");
            String nodeSub = ctx.cpus + "C · " + ctx.memMb + "M · :" + ctx.webPort;
            int nodeCol = vmRunning ? p.SUCCESS : (GuestService.starting || GuestService.stopping ? p.WARN : p.MUTED);

            String memVal = hm.memTotalMb > 0 ? (hm.memPct + "%") : "--";
            String memSub = hm.memTotalMb > 0 ? (hm.memUsedMb + "/" + hm.memTotalMb + " MiB") : "读取中";
            int memCol = hm.memPct >= 85 ? p.ERROR : (hm.memPct >= 70 ? p.WARN : p.ACCENT);

            int pPct = (vmRunning && gs != null) ? parsePercent(gs.persistLine) : hm.diskPct;
            String diskVal = (vmRunning && gs != null) ? (pPct + "%") : GuestFiles.formatDiskSize(diskBytes);
            String diskSub = (vmRunning && gs != null) ? compactPersist(gs.persistLine) : ("宿主余 " + GuestFiles.formatDiskSize(Math.max(0L, hm.diskFreeBytes)));
            int diskCol = pPct >= 85 ? p.ERROR : (pPct >= 70 ? p.WARN : p.INFO);

            String tempVal = hm.batTempC > 0 ? String.format(Locale.US, "%.1f°C", hm.batTempC) : "--";
            String tempSub = "容器 " + runCnt + "/" + (conts != null ? conts.size() : 0) + " · " + (hm.charging ? "充电" : "电池");
            int tempCol = hm.batTempC >= 43 ? p.ERROR : (hm.batTempC >= 38 ? p.WARN : p.SUCCESS);

            kpiSig = "L|" + compact + "|" + nodeVal + "|" + nodeSub + "|" + memVal + "|" + diskVal + "|" + tempVal + "|" + tempSub;
            View lNodeCard = UiKit.kpiCard(activity, p, "计算节点", nodeVal, nodeSub, nodeCol);
            View lMemCard = UiKit.kpiCard(activity, p, "4GB 宿主内存", memVal, memSub, memCol);
            View lDiskCard = UiKit.kpiCard(activity, p, "/persist 存储", diskVal, diskSub, diskCol);
            View lTempCard = UiKit.kpiCard(activity, p, "温控与看门狗", tempVal, tempSub, tempCol);

            final int fRunCnt = runCnt;
            final int fTotCnt = conts != null ? conts.size() : 0;
            lNodeCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                    activity, p, "本机 UML 计算节点", nodeVal, nodeCol, ctx.displayName,
                    new String[][]{
                            {"实例 ID", ctx.instanceId},
                            {"分配规格", ctx.cpus + " 核 / " + ctx.memMb + " MiB"},
                            {"主 Web 端口", ":" + ctx.webPort},
                            {"运行容器", fRunCnt + " / " + fTotCnt},
                            {"宿主内核", hm.kernelVersion.isEmpty() ? "--" : hm.kernelVersion}
                    },
                    "本机 UML 虚拟机无需宿主 Root 即可运行 Alpine + Docker/Podman 容器；关机状态下仍可实时监测平板硬件并管理远程集群。",
                    ctx.displayName + " (" + ctx.cpus + "C/" + ctx.memMb + "M :" + ctx.webPort + ")",
                    "查看 UML 客体", () -> { localCockpitFilter = 4; lastLocalCockpitSig = ""; refresh(); }));
            lMemCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                    activity, p, "Android 宿主内存详情", memVal, memCol,
                    hm.memUsedMb + " / " + hm.memTotalMb + " MiB",
                    new String[][]{
                            {"可用内存", hm.memAvailMb + " MiB"},
                            {"Buffers / Cached / Slab", hm.memBuffersMb + "M / " + hm.memCachedMb + "M / " + hm.memSlabMb + "M"},
                            {"宿主 Swap", hm.swapTotalMb > 0 ? (hm.swapUsedMb + " / " + hm.swapTotalMb + " MB") : "--"},
                            {"App JVM 堆", hm.appHeapMb + " / " + hm.appHeapMaxMb + " MB"},
                            {"低内存状态", hm.lowMemory ? "⚠ 系统低内存" : "正常"}
                    },
                    "展示平板整体可用内存与内核缓存构成；启动 UML 虚拟机前建议至少保留 1.2 GiB 以上可用内存。",
                    hm.memUsedMb + "/" + hm.memTotalMb + " MiB (" + memVal + ")",
                    "筛选计算与内存", () -> { localCockpitFilter = 1; lastLocalCockpitSig = ""; refresh(); }));
            lDiskCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                    activity, p, "存储空间详情", diskVal, diskCol,
                    GuestFiles.formatDiskSize(Math.max(0L, diskBytes)) + " 镜像",
                    new String[][]{
                            {"宿主 /data 已用", GuestFiles.formatDiskSize(hm.diskUsedBytes)},
                            {"宿主 /data 可用", GuestFiles.formatDiskSize(Math.max(0L, hm.diskFreeBytes))},
                            {"宿主 /data 总量", GuestFiles.formatDiskSize(hm.diskTotalBytes)},
                            {"UML data.img", GuestFiles.formatDiskSize(Math.max(0L, diskBytes))},
                            {"客体 /persist", (vmRunning && gs != null) ? gs.persistLine : "UML 已关机"}
                    },
                    "扩容镜像或拉取大镜像前请留意宿主剩余空间。",
                    "余 " + GuestFiles.formatDiskSize(Math.max(0L, hm.diskFreeBytes)),
                    "筛选存储与网络", () -> { localCockpitFilter = 3; lastLocalCockpitSig = ""; refresh(); }));
            lTempCard.setOnClickListener(v -> ConsoleCockpitHelper.showMetricDetailDialog(
                    activity, p, "温控与供电详情", tempVal, tempCol,
                    (hm.batPct >= 0 ? (hm.batPct + "%") : "--") + " · " + tempVal,
                    new String[][]{
                            {"电池状态", hm.batStatus == null ? "未知" : hm.batStatus},
                            {"供电方式 / 健康", hm.batPlugged + " · " + hm.batHealth},
                            {"电池电压", hm.batVoltageMv > 0 ? (hm.batVoltageMv + " mV") : "--"},
                            {"实时电流 / 功率", hm.batCurrentMa != 0 ? (hm.batCurrentMa + " mA" + (hm.batPowerW > 0.01 ? String.format(Locale.US, " (%.2f W)", hm.batPowerW) : "")) : "--"},
                            {"热区传感器数", hm.thermalSensors.size() + " 路"}
                    },
                    "电池温度建议低于 38°C；持续 ≥ 43°C 时建议降低后台负载或改善通风散热。",
                    tempVal + " (" + hm.batPlugged + ")",
                    "筛选供电与热区", () -> { localCockpitFilter = 2; lastLocalCockpitSig = ""; refresh(); }));
            kpiCards = new View[]{lNodeCard, lMemCard, lDiskCard, lTempCard};
        }
        if (!kpiSig.equals(lastKpiSig) || compact != lastKpiCompact) {
            lastKpiSig = kpiSig;
            lastKpiCompact = compact;
            overviewKpiHost.removeAllViews();
            int cols = kpiGridColumns(compact);
            for (int r = 0; r < kpiCards.length; r += cols) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < cols && (r + c) < kpiCards.length; c++) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    if (c < cols - 1) lp.setMarginEnd(UiKit.dp(activity, 10));
                    row.addView(kpiCards[r + c], lp);
                }
                overviewKpiHost.addView(row, r == 0 ? new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        : UiKit.gapTop(activity, 10));
            }
        }

        // 2. Active Cloud Services Adaptive Grid (fingerprint-guarded to avoid scroll jumps)
        if (overviewServicesTitleTv != null) {
            overviewServicesTitleTv.setText("运行中 " + runCnt + " 个容器 · 已配置 " + (ports != null ? ports.size() : 0) + " 条端口映射");
        }
        String fp = computeServicesFingerprint(conts, apps, compact) + "|" + vmRunning;
        if (!fp.equals(lastServicesFingerprint)) {
            lastServicesFingerprint = fp;
            overviewServicesHost.removeAllViews();
            if (!vmRunning) {
                overviewServicesHost.addView(UiKit.emptyState(activity, p,
                        "Linux 计算节点已关机", "启动后自动拉起容器服务与局域网端口映射",
                        "启动 Linux", v -> host.onToggleEngine()));
            } else if (runningList.isEmpty()) {
                overviewServicesHost.addView(UiKit.emptyState(activity, p,
                        "暂无运行中的云服务", "可从「计算与容器 → 镜像与应用」或内置模板一键部署 ARM64 服务",
                        "部署服务", v -> host.onNavigate("images")));
            } else {
                int cols = serviceGridColumns(compact, runningList.size());
                for (int i = 0; i < runningList.size(); i += cols) {
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    for (int c = 0; c < cols; c++) {
                        int idx = i + c;
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                        if (c < cols - 1) lp.setMarginEnd(UiKit.dp(activity, 10));
                        if (idx < runningList.size()) {
                            row.addView(buildActiveServiceTile(runningList.get(idx), ports), lp);
                        } else {
                            row.addView(new View(activity), lp);
                        }
                    }
                    overviewServicesHost.addView(row, i == 0
                            ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                            : UiKit.gapTop(activity, 10));
                }
            }
        }

        // 3. Conditional Health Alert Banner (hidden when all healthy or targeting remote!)
        if (overviewAlertsCard != null && overviewAlertsBox != null) {
            boolean showAlerts = !isRemoteTarget && snap != null && hasActionableAlerts(snap.advisories);
            overviewAlertsCard.setVisibility(showAlerts ? View.VISIBLE : View.GONE);
            if (showAlerts) {
                overviewAlertsBox.removeAllViews();
                for (OverviewModel.Advisory adv : snap.advisories) {
                    if (adv.severity != OverviewModel.Severity.WARN && adv.severity != OverviewModel.Severity.ERROR) continue;
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                    int tint = adv.severity == OverviewModel.Severity.ERROR ? p.ERROR : p.WARN;
                    row.setBackground(UiKit.roundBg(UiKit.withAlpha(tint, p.dark ? 28 : 18),
                            UiKit.dp(activity, 8), UiKit.withAlpha(tint, 90), UiKit.dp(activity, 1)));
                    LinearLayout info = new LinearLayout(activity);
                    info.setOrientation(LinearLayout.VERTICAL);
                    info.addView(UiKit.text(activity, adv.title, 13, p.FG, true));
                    info.addView(UiKit.text(activity, adv.detail, 11, p.MUTED, false), UiKit.gapTop(activity, 2));
                    row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    Button actBtn = UiKit.button(activity, p, adv.actionLabel, UiKit.BtnStyle.SECONDARY, true);
                    actBtn.setOnClickListener(v -> {
                        if ("boot".equals(adv.targetTab)) host.onToggleEngine();
                        else if ("monitor".equals(adv.targetTab)) host.onNavigate("monitor");
                        else host.onNavigate(adv.targetTab);
                    });
                    LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    alp.setMarginStart(UiKit.dp(activity, 8));
                    row.addView(actBtn, alp);
                    overviewAlertsBox.addView(row, UiKit.gapTop(activity, 6));
                }
            }
        }
    }

    private void renderCockpitFilterBar() {
        if (overviewRemoteFilterBar == null) return;
        String[] labels = {"全部", "计算与内核", "存储与I/O", "网络与端口", "进程与服务", "硬件与安全"};
        overviewRemoteFilterBar.removeAllViews();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean sel = idx == cockpitFilter;
            TextView chip = UiKit.text(activity, labels[i], 10, sel ? p.ACCENT : p.MUTED, sel);
            chip.setBackground(UiKit.roundBg(
                    sel ? UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24) : p.BG,
                    UiKit.dp(activity, 10),
                    sel ? p.ACCENT : p.EDGE,
                    UiKit.dp(activity, 1)));
            chip.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5),
                    UiKit.dp(activity, 10), UiKit.dp(activity, 5));
            chip.setOnClickListener(v -> {
                cockpitFilter = idx;
                lastRemoteCockpitSig = "";
                refresh();
            });
            overviewRemoteFilterBar.addView(chip, UiKit.gapEnd(activity, 6));
        }
    }

    private void renderRemoteCockpitCards(ClusterNodeState.RichTelemetry tel,
                                          String endpoint, long latencyMs, boolean compact) {
        if (overviewRemoteCardsHost == null) return;
        overviewRemoteCardsHost.removeAllViews();
        int f = cockpitFilter;

        // 1. CPU / Memory / PSI / Swap breakdown
        if (f == 0 || f == 1) {
            addCockpitSection("资源深度构成（CPU / 内存 / PSI / Swap）",
                    ConsoleCockpitHelper.buildCpuMemoryBreakdownCard(activity, p, tel));
        }
        // 2. Comprehensive About + Kernel + Runtime + Security KV Grid (16 tiles)
        if (f == 0 || f == 1 || f == 5) {
            addCockpitSection("系统 / 内核 / 运行态与安全全景（16 项）",
                    ConsoleCockpitHelper.buildAboutAndSecurityGrid(activity, p, tel, endpoint, latencyMs, compact));
        }
        // 3. GPU Card
        if ((f == 0 || f == 5) && tel.hasGpu()) {
            addCockpitSection("GPU 显卡监控",
                    ConsoleCockpitHelper.buildGpuCard(activity, p, tel.gpu));
        }
        // 4. Multi-Sensor Temperatures
        if ((f == 0 || f == 5) && !tel.sensors.isEmpty()) {
            addCockpitSection("温度传感器（" + tel.sensors.size() + " 路）",
                    ConsoleCockpitHelper.buildSensorsGrid(activity, p, tel.sensors, compact));
        }
        // 5. Filesystems, Per-Device Disk I/O & Block Devices
        if ((f == 0 || f == 2) && (!tel.disks.isEmpty() || !tel.blockDevices.isEmpty()
                || !tel.diskIoDevices.isEmpty() || !tel.extra.readOnlyMounts.isEmpty())) {
            addCockpitSection("文件系统 · 逐盘 I/O · 块设备（" + tel.disks.size() + " 挂载）",
                    ConsoleCockpitHelper.buildFilesystemsCard(
                            activity, p, tel.disks, tel.blockDevices, tel.diskIoDevices, tel.hasDiskIoRate,
                            tel.extra.readOnlyMounts));
        }
        // 6. Network Interfaces, Gateway/DNS, Listening Ports, UDP/Conntrack & TCP 5-State Pill Bar
        if ((f == 0 || f == 3) && (tel.hasTcpStats || !tel.netIfaces.isEmpty()
                || !tel.listeningPorts.isEmpty() || tel.extra.hasUdpStats || tel.extra.conntrackMax > 0L)) {
            addCockpitSection("网络接口 · 监听端口 · TCP/UDP/Conntrack",
                    ConsoleCockpitHelper.buildNetworkTcpCard(activity, p, tel));
        }
        // 6.5 EasyTier Mesh Topology
        if ((f == 0 || f == 3) && (!tel.extra.easyTierPeers.isEmpty() || !tel.extra.easyTierProxyCidrs.isEmpty())) {
            addCockpitSection("EasyTier 组网拓扑（" + tel.extra.easyTierPeers.size() + " 节点）",
                    ConsoleCockpitHelper.buildEasyTierMeshCard(
                            activity, p, tel.extra.easyTierPeers, tel.extra.easyTierProxyCidrs));
        }
        // 7. Dual Top 5 Processes (CPU + Memory) & Containers List
        if ((f == 0 || f == 4) && (!tel.topProcs.isEmpty() || !tel.topMemProcs.isEmpty())) {
            addCockpitSection("活跃进程 Top 5（CPU / 内存）",
                    ConsoleCockpitHelper.buildDualTopProcsCard(activity, p, tel.topProcs, tel.topMemProcs, compact));
        }
        if ((f == 0 || f == 4) && !tel.extra.containers.isEmpty()) {
            addCockpitSection("容器运行实况（" + tel.extra.containers.size() + " 个）",
                    ConsoleCockpitHelper.buildContainersCard(activity, p, tel.extra.containers));
        }
        // 8. Security Audit & Kernel Limits
        if (f == 0 || f == 5) {
            addCockpitSection("安全审计与内核限额",
                    ConsoleCockpitHelper.buildSecurityAuditCard(activity, p, tel, compact));
        }
    }

    private void addCockpitSection(String title, View content) {
        LinearLayout sec = new LinearLayout(activity);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 28 : 16),
                UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
        sec.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8),
                UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        sec.addView(UiKit.text(activity, title, 11, p.ACCENT, true));
        sec.addView(content, UiKit.gapTop(activity, 6));
        overviewRemoteCardsHost.addView(sec, UiKit.gapBottom(activity, 8));
    }

    private void renderLocalFilterBar() {
        if (overviewLocalFilterBar == null) return;
        String[] labels = {"全部", "计算与内存", "供电与热区", "存储与网络", "UML 客体"};
        overviewLocalFilterBar.removeAllViews();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean sel = idx == localCockpitFilter;
            TextView chip = UiKit.text(activity, labels[i], 10, sel ? p.ACCENT : p.MUTED, sel);
            chip.setBackground(UiKit.roundBg(
                    sel ? UiKit.withAlpha(p.ACCENT, p.dark ? 42 : 24) : p.BG,
                    UiKit.dp(activity, 10),
                    sel ? p.ACCENT : p.EDGE,
                    UiKit.dp(activity, 1)));
            chip.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5),
                    UiKit.dp(activity, 10), UiKit.dp(activity, 5));
            chip.setOnClickListener(v -> {
                localCockpitFilter = idx;
                lastLocalCockpitSig = "";
                refresh();
            });
            overviewLocalFilterBar.addView(chip, UiKit.gapEnd(activity, 6));
        }
    }

    private void addLocalSection(String title, View content) {
        LinearLayout sec = new LinearLayout(activity);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 28 : 16),
                UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
        sec.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8),
                UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        sec.addView(UiKit.text(activity, title, 11, p.ACCENT, true));
        sec.addView(content, UiKit.gapTop(activity, 6));
        overviewLocalCockpitHost.addView(sec, UiKit.gapBottom(activity, 8));
    }

    private void renderLocalCockpitCard(InstanceContext ctx, HostMetrics hm,
                                        ResourceMonitor.GuestSnapshot gs,
                                        boolean vmRunning, boolean compact, long umlDiskBytes) {
        if (overviewLocalCockpitHost == null) return;
        overviewLocalCockpitHost.removeAllViews();
        int f = localCockpitFilter;

        // 1. Compute, Memory & Device/Kernel Overview
        if (f == 0 || f == 1) {
            LinearLayout memBox = new LinearLayout(activity);
            memBox.setOrientation(LinearLayout.VERTICAL);
            if (hm.memTotalMb > 0) {
                List<ConsoleCockpitHelper.Segment> hSegs = new ArrayList<>();
                long bufMb = hm.memBuffersMb;
                long chMb = hm.memCachedMb;
                long slMb = hm.memSlabMb;
                hSegs.add(new ConsoleCockpitHelper.Segment("已用 " + hm.memUsedMb + "M", hm.memUsedMb,
                        hm.lowMemory ? p.ERROR : p.INFO));
                if (bufMb > 0) hSegs.add(new ConsoleCockpitHelper.Segment("Buffers " + bufMb + "M", bufMb, p.ACCENT));
                if (chMb > 0) hSegs.add(new ConsoleCockpitHelper.Segment("Cached " + chMb + "M", chMb, 0xFF38BDF8));
                if (slMb > 0) hSegs.add(new ConsoleCockpitHelper.Segment("Slab " + slMb + "M", slMb, 0xFFA78BFA));
                long freeWeight = Math.max(0L, hm.memTotalMb - hm.memUsedMb - bufMb - chMb - slMb);
                hSegs.add(new ConsoleCockpitHelper.Segment("可用 " + hm.memAvailMb + "M",
                        (bufMb + chMb + slMb) > 0 ? freeWeight : hm.memAvailMb,
                        UiKit.withAlpha(p.EDGE, p.dark ? 110 : 75)));
                memBox.addView(ConsoleCockpitHelper.buildStackedBar(
                        activity, p,
                        "Android 宿主内存" + (hm.lowMemory ? " [低内存告警]" : ""),
                        hm.memUsedMb + "/" + hm.memTotalMb + "M (" + hm.memPct + "%)", hSegs));
            }
            if (hm.swapTotalMb > 0) {
                int sp = (int) Math.min(100, Math.round(hm.swapUsedMb * 100.0 / hm.swapTotalMb));
                int sCol = sp >= 85 ? p.ERROR : (sp >= 70 ? p.WARN : p.INFO);
                memBox.addView(UiKit.mono(activity, "宿主 Swap  " + hm.swapUsedMb + " / " + hm.swapTotalMb + " MB (" + sp + "%)",
                        10, sCol), UiKit.gapTop(activity, 8));
                memBox.addView(ConsoleCockpitHelper.buildSlimProgress(activity, p, sp, sCol), UiKit.gapTop(activity, 3));
            }

            String hostCpuStr = hm.onlineCores + "/" + hm.cpuCores + " 核"
                    + (hm.cpuCurMhz > 0 ? (" · " + hm.cpuCurMhz + "MHz") : "")
                    + (hm.cpuGovernor.isEmpty() ? "" : (" · " + hm.cpuGovernor));
            String devStr = hm.deviceModel.isEmpty() ? "Android 平板" : hm.deviceModel;
            if (!hm.hardwareSoc.isEmpty()) devStr += " (" + hm.hardwareSoc + ")";
            String[][] kvs = new String[][]{
                    {"设备 / SoC", devStr},
                    {"系统 / ABI", hm.androidRelease + (hm.abi.isEmpty() ? "" : (" · " + hm.abi))},
                    {"内核版本", hm.kernelVersion.isEmpty() ? "--" : hm.kernelVersion},
                    {"宿主运行时长", formatUptimeShort(hm.uptimeSec)},
                    {"宿主 CPU / 调速器", hostCpuStr},
                    {"平均负载 / 线程", (hm.loadAvg.isEmpty() ? "受限" : hm.loadAvg) + " · App " + hm.appThreads + " 线程"},
                    {"App JVM 堆", hm.appHeapMb + " / " + hm.appHeapMaxMb + " MB"},
                    {"UML 实例规格", ctx.cpus + " 核 / " + ctx.memMb + " MiB · " + (vmRunning ? "运行中" : "已关机")}
            };
            memBox.addView(ConsoleCockpitHelper.buildKernelMetricsGrid(activity, p, kvs, compact),
                    UiKit.gapTop(activity, 8));
            addLocalSection("设备 · 内核 · 计算与内存", memBox);
        }

        // 2. Power & Thermal Zones
        if (f == 0 || f == 2) {
            LinearLayout ptBox = new LinearLayout(activity);
            ptBox.setOrientation(LinearLayout.VERTICAL);
            String voltStr = hm.batVoltageMv > 0 ? (hm.batVoltageMv + " mV") : "--";
            String curStr = hm.batCurrentMa != 0
                    ? (hm.batCurrentMa + " mA" + (hm.batPowerW > 0.01 ? String.format(Locale.US, " (%.2f W)", hm.batPowerW) : ""))
                    : "--";
            String[][] pKvs = new String[][]{
                    {"电量与状态", (hm.batPct >= 0 ? (hm.batPct + "%") : "--") + " · " + (hm.batStatus == null ? "未知" : hm.batStatus)},
                    {"供电方式 / 健康", hm.batPlugged + " · " + hm.batHealth},
                    {"电池电压", voltStr},
                    {"实时电流 / 功率", curStr}
            };
            ptBox.addView(ConsoleCockpitHelper.buildKernelMetricsGrid(activity, p, pKvs, compact));
            if (!hm.thermalSensors.isEmpty()) {
                ptBox.addView(UiKit.text(activity, "热区温度传感器（" + hm.thermalSensors.size() + " 路）", 10, p.ACCENT, true),
                        UiKit.gapTop(activity, 8));
                ptBox.addView(ConsoleCockpitHelper.buildSensorsGrid(activity, p, hm.thermalSensors, compact),
                        UiKit.gapTop(activity, 4));
            }
            addLocalSection("供电 · 电池健康 · 热区温度", ptBox);
        }

        // 3. Storage & Host Network Traffic
        if (f == 0 || f == 3) {
            LinearLayout snBox = new LinearLayout(activity);
            snBox.setOrientation(LinearLayout.VERTICAL);
            List<ConsoleCockpitHelper.Segment> dSegs = new ArrayList<>();
            dSegs.add(new ConsoleCockpitHelper.Segment("已用 " + GuestFiles.formatDiskSize(hm.diskUsedBytes),
                    hm.diskUsedBytes, hm.diskPct >= 85 ? p.ERROR : p.INFO));
            dSegs.add(new ConsoleCockpitHelper.Segment("可用 " + GuestFiles.formatDiskSize(hm.diskFreeBytes),
                    hm.diskFreeBytes, UiKit.withAlpha(p.EDGE, p.dark ? 110 : 75)));
            snBox.addView(ConsoleCockpitHelper.buildStackedBar(
                    activity, p, "宿主 /data 存储空间",
                    GuestFiles.formatDiskSize(hm.diskUsedBytes) + " / " + GuestFiles.formatDiskSize(hm.diskTotalBytes)
                            + " (" + hm.diskPct + "%)", dSegs));

            String rateStr = hm.hasNetRate
                    ? ("↓ " + ClusterNodeState.RichTelemetry.formatBytesPerSec(hm.netRxBps)
                            + " · ↑ " + ClusterNodeState.RichTelemetry.formatBytesPerSec(hm.netTxBps))
                    : "等待二次采样";
            String totStr = hm.netRxBytes >= 0L
                    ? ("↓" + ClusterNodeState.RichTelemetry.formatBytesTotal(hm.netRxBytes)
                            + " ↑" + ClusterNodeState.RichTelemetry.formatBytesTotal(hm.netTxBytes))
                    : "不可读";
            String[][] nKvs = new String[][]{
                    {"宿主实时网速", rateStr},
                    {"宿主开机累计流量", totStr},
                    {"UML 磁盘镜像", GuestFiles.formatDiskSize(Math.max(0L, umlDiskBytes))},
                    {"活跃网卡数量", hm.hostIfaces.size() + " 个 IPv4 接口"}
            };
            snBox.addView(ConsoleCockpitHelper.buildKernelMetricsGrid(activity, p, nKvs, compact),
                    UiKit.gapTop(activity, 8));
            if (!hm.hostIfaces.isEmpty()) {
                LinearLayout iRow = new LinearLayout(activity);
                iRow.setOrientation(LinearLayout.HORIZONTAL);
                for (String s : hm.hostIfaces) {
                    iRow.addView(UiKit.badge(activity, s, p.INFO, UiKit.withAlpha(p.INFO, 24)),
                            UiKit.gapEnd(activity, 5));
                }
                snBox.addView(UiKit.scrollableRow(activity, iRow), UiKit.gapTop(activity, 6));
            }
            addLocalSection("存储空间 · 宿主网络流量与接口", snBox);
        }

        // 4. UML Guest Internals
        if (f == 0 || f == 4) {
            LinearLayout uBox = new LinearLayout(activity);
            uBox.setOrientation(LinearLayout.VERTICAL);
            if (vmRunning && gs != null) {
                if (gs.memTotalKb > 0) {
                    int usedMb = (int) (gs.memUsedKb / 1024L);
                    int totMb = (int) (gs.memTotalKb / 1024L);
                    int bufMb = (int) (gs.memBuffersKb / 1024L);
                    int chMb = (int) (gs.memCachedKb / 1024L);
                    int freeMb = Math.max(0, totMb - usedMb - bufMb - chMb);
                    List<ConsoleCockpitHelper.Segment> uSegs = new ArrayList<>();
                    uSegs.add(new ConsoleCockpitHelper.Segment("已用 " + usedMb + "M", usedMb, p.SUCCESS));
                    if (bufMb > 0) uSegs.add(new ConsoleCockpitHelper.Segment("Buffers " + bufMb + "M", bufMb, p.INFO));
                    if (chMb > 0) uSegs.add(new ConsoleCockpitHelper.Segment("Cached " + chMb + "M", chMb, 0xFF38BDF8));
                    uSegs.add(new ConsoleCockpitHelper.Segment("空闲 " + Math.max(0, totMb - usedMb) + "M", freeMb,
                            UiKit.withAlpha(p.EDGE, p.dark ? 110 : 75)));
                    uBox.addView(ConsoleCockpitHelper.buildStackedBar(
                            activity, p, "UML 客体内存构成", usedMb + "/" + totMb + "M (" + gs.memPercent + "%)", uSegs));
                }
                String[][] uKvs = new String[][]{
                        {"UML 运行时间", formatUptimeShort(gs.uptimeSec)},
                        {"UML 平均负载", gs.loadAvg},
                        {"UML 进程/任务", gs.tasksTotal > 0 ? (gs.tasksRunning + "/" + gs.tasksTotal) : "--"},
                        {"UML 文件句柄", gs.fdMax > 0 ? (gs.fdOpen + " / " + gs.fdMax) : "--"},
                        {"UML 累计流量", "↓" + ClusterNodeState.RichTelemetry.formatBytesTotal(gs.netRxBytes)
                                + " ↑" + ClusterNodeState.RichTelemetry.formatBytesTotal(gs.netTxBytes)},
                        {"UML Docker", gs.dockerHealthy ? ("v" + gs.dockerVersion + " · " + gs.dockerRunning + "/" + gs.dockerTotal) : "未就绪"}
                };
                uBox.addView(ConsoleCockpitHelper.buildKernelMetricsGrid(activity, p, uKvs, compact),
                        UiKit.gapTop(activity, 8));
                if (gs.hasTcpStats) {
                    uBox.addView(ConsoleCockpitHelper.buildTcpStateBar(
                            activity, p, gs.tcpEstab, gs.tcpListen, gs.tcpTimeWait, gs.tcpCloseWait, gs.tcpOther),
                            UiKit.gapTop(activity, 8));
                }
                if (!gs.disks.isEmpty()) {
                    uBox.addView(UiKit.text(activity, "UML 挂载分区 (" + gs.disks.size() + ")", 10, p.ACCENT, true),
                            UiKit.gapTop(activity, 8));
                    uBox.addView(ConsoleCockpitHelper.buildFilesystemsCard(
                            activity, p, gs.disks, Collections.emptyList()), UiKit.gapTop(activity, 4));
                }
                if (!gs.topProcs.isEmpty()) {
                    uBox.addView(UiKit.text(activity, "UML Top 5 内存进程", 10, p.ACCENT, true),
                            UiKit.gapTop(activity, 8));
                    uBox.addView(ConsoleCockpitHelper.buildTopProcsCard(
                            activity, p, gs.topProcs, true), UiKit.gapTop(activity, 4));
                }
            } else {
                uBox.addView(UiKit.text(activity,
                        "UML 虚拟机当前已关机；启动后将自动显示客体内存构成、句柄、TCP 连接状态、挂载分区与 Top 进程。"
                                + "（当前上方已实时采集宿主平板全量硬件/供电/热区/网络数据）",
                        10, p.MUTED, false));
            }
            addLocalSection("UML 客体 Linux 运行态", uBox);
        }
    }

    private LinearLayout pairTrendRow(LiveTrendView a, LiveTrendView b) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMarginEnd(UiKit.dp(activity, 6));
        row.addView(a, lp1);
        row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private static double[] toKbps(double[] bps) {
        double[] out = new double[bps.length];
        for (int i = 0; i < bps.length; i++) {
            out[i] = Double.isNaN(bps[i]) ? Double.NaN : (bps[i] / 1024.0);
        }
        return out;
    }

    private View buildActiveServiceTile(DockerClient.ContainerInfo c, List<PortForwardStore.Mapping> ports) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        card.setBackground(UiKit.roundBg(p.CARD_ELEVATED, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.dot(activity, p.SUCCESS, 8, 8));
        TextView nameTv = UiKit.text(activity, c.name, 13, p.FG, true);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(nameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(UiKit.badge(activity, "UP", p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 30)));
        card.addView(top);

        String meta = c.image + (c.ports != null && !c.ports.isEmpty() ? (" · " + c.ports) : "");
        TextView metaTv = UiKit.mono(activity, meta, 10, p.MUTED);
        metaTv.setSingleLine(true);
        metaTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(metaTv, UiKit.gapTop(activity, 4));

        LinearLayout acts = new LinearLayout(activity);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        Button logBtn = UiKit.button(activity, p, "日志", UiKit.BtnStyle.SECONDARY, true);
        logBtn.setOnClickListener(v -> host.onContainerLogs(c.name));
        acts.addView(logBtn, UiKit.gapEnd(activity, 6));
        Button rstBtn = UiKit.button(activity, p, "重启", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        rstBtn.setOnClickListener(v -> host.onContainerRestart(c.name));
        acts.addView(rstBtn, UiKit.gapEnd(activity, 6));
        Button ttyBtn = UiKit.button(activity, p, "终端", UiKit.BtnStyle.GHOST, true);
        ttyBtn.setOnClickListener(v -> host.onNavigate("terminal"));
        acts.addView(ttyBtn);
        card.addView(UiKit.scrollableRow(activity, acts), UiKit.gapTop(activity, 8));
        return card;
    }

    private View buildContainerCard(ResourceMonitor.ContainerStat cs, Long cpuTicks) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(activity);
        dot.setBackground(UiKit.roundBg(p.ACCENT, UiKit.dp(activity, 6), 0, 0));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(UiKit.dp(activity, 9), UiKit.dp(activity, 9));
        dlp.setMarginEnd(UiKit.dp(activity, 8));
        top.addView(dot, dlp);
        top.addView(UiKit.text(activity, cs.name, 13, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(UiKit.mono(activity, "网络 " + cs.netIo + " · 磁盘 " + cs.blockIo, 10, p.MUTED),
                UiKit.gapEnd(activity, 8));
        Button logBtn = UiKit.button(activity, p, "日志", UiKit.BtnStyle.SECONDARY, true);
        logBtn.setOnClickListener(v -> host.onContainerLogs(cs.name));
        top.addView(logBtn, UiKit.gapEnd(activity, 4));
        Button rstBtn = UiKit.button(activity, p, "重启", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        rstBtn.setOnClickListener(v -> host.onContainerRestart(cs.name));
        top.addView(rstBtn);
        card.addView(top);

        float cpuPct = parseCpuPct(cs.cpu);
        float memPct = parseMemPct(cs.mem);
        float cpuBarPct = Math.min(100f, cpuPct);
        int cpuColor = cpuPct >= 85f ? p.ERROR : (cpuPct >= 50f ? p.WARN : p.ACCENT);
        int memColor = memPct >= 80f ? p.ERROR : (memPct >= 55f ? p.WARN : p.ACCENT);

        String cpuLabel = cs.cpu;
        if (cpuTicks != null && cpuTicks >= 0L) {
            cpuLabel = cs.cpu + String.format(Locale.US, " (累计 %.2fs)", cpuTicks / 100.0);
        }

        LinearLayout barsRow = new LinearLayout(activity);
        barsRow.setOrientation(LinearLayout.HORIZONTAL);
        barsRow.addView(buildMeter("CPU 瞬时" + (cpuPct == 0f ? " · 空闲" : ""), cpuLabel, cpuBarPct, cpuColor),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        barsRow.addView(new View(activity), new LinearLayout.LayoutParams(UiKit.dp(activity, 14), 1));
        barsRow.addView(buildMeter("内存", cs.mem, memPct, memColor),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(barsRow, UiKit.gapTop(activity, 8));
        return card;
    }

    private View buildMeter(String label, String value, float pct, int color) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout line = new LinearLayout(activity);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.addView(UiKit.text(activity, label, 11, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        line.addView(UiKit.mono(activity, value, 11, p.FG));
        box.addView(line);

        FrameLayout track = new FrameLayout(activity);
        track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.FG, p.dark ? 32 : 24), UiKit.dp(activity, 5), 0, 0));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 8));
        tlp.topMargin = UiKit.dp(activity, 4);

        float clamped = Math.max(0.02f, Math.min(1f, pct / 100f));
        LinearLayout fillRow = new LinearLayout(activity);
        fillRow.setOrientation(LinearLayout.HORIZONTAL);
        View fill = new View(activity);
        fill.setBackground(UiKit.roundBg(color, UiKit.dp(activity, 5), 0, 0));
        fillRow.addView(fill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, clamped));
        fillRow.addView(new View(activity), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f - clamped));
        track.addView(fillRow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        box.addView(track, tlp);
        return box;
    }

    private static double parseLoad1m(String loadAvg) {
        if (loadAvg == null) return 0.0;
        String[] parts = loadAvg.split("[/\\s]+");
        if (parts.length == 0) return 0.0;
        try { return Double.parseDouble(parts[0].trim()); } catch (Exception e) { return 0.0; }
    }

    private static int parsePercent(String s) {
        if (s == null) return 0;
        Matcher m = PCT_PATTERN.matcher(s);
        if (m.find()) {
            try { return (int) Math.min(100, Math.round(Double.parseDouble(m.group(1)))); }
            catch (Exception ignored) {}
        }
        return 0;
    }

    private static float parseCpuPct(String s) {
        if (s == null) return 0f;
        Matcher m = PCT_PATTERN.matcher(s);
        if (m.find()) {
            try { return Float.parseFloat(m.group(1)); } catch (Exception ignored) {}
        }
        return 0f;
    }

    private static float parseMemPct(String s) {
        if (s == null) return 0f;
        Matcher m = MEM_PAIR_PATTERN.matcher(s);
        if (m.find()) {
            double used = toBytes(Double.parseDouble(m.group(1)), m.group(2));
            double lim = toBytes(Double.parseDouble(m.group(3)), m.group(4));
            if (lim > 0) return (float) Math.min(100.0, used * 100.0 / lim);
        }
        return 0f;
    }

    private static double toBytes(double v, String unit) {
        String u = unit.toUpperCase(Locale.US);
        if (u.startsWith("G")) return v * 1024 * 1024 * 1024;
        if (u.startsWith("M")) return v * 1024 * 1024;
        if (u.startsWith("K")) return v * 1024;
        if (u.startsWith("T")) return v * 1024 * 1024 * 1024 * 1024;
        return v;
    }

    private static String compactPersist(String s) {
        if (s == null || s.isEmpty() || "-".equals(s)) return "数据盘";
        int idx = s.indexOf('（');
        String head = idx > 0 ? s.substring(0, idx) : s;
        return head.replace("已用 ", "").trim();
    }

    private static String formatUptimeShort(long sec) {
        if (sec <= 0) return "刚启动";
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        if (h > 0) return "运行 " + h + "h" + m + "m";
        if (m > 0) return "运行 " + m + "m";
        return "运行 " + sec + "s";
    }

    private void runSelfAuditDialog() {
        bg.execute(() -> {
            InstanceContext ctx = host.activeContext();
            GuestFiles f = host.activeFiles();
            RecoveryManager.State rec = new RecoveryManager(f.home, f.instanceDir).loadState();
            int lanCnt = 0;
            for (PortForwardStore.Mapping m : host.activePortStore().list()) if (m.lanExposed) lanCnt++;
            boolean encOk = BackupEncryption.selfCheck();
            StabilityTracker tracker = new StabilityTracker(f.home);
            List<StabilityTracker.Point> pts = tracker.load();
            StabilityTracker.Summary sum = StabilityTracker.summarize(pts);
            RootManager.ManagerChecker mgrChecker = RootManagerUi.createManagerChecker(activity);
            RootManager.RootSnapshot rootSnap = RootManager.inspectReadOnly(
                    RootManager.DEFAULT_CANDIDATES, RootManager.DEFAULT_PATH_CHECKER,
                    EnvironmentHub.DEFAULT_RUNNER, RootManager.Backend.NONE, mgrChecker, System.currentTimeMillis());
            EnvironmentHub.HostMemorySnapshot hostMem = EnvironmentHub.readHostMemory();
            ReleaseReadiness.Report rep = ReleaseReadiness.evaluateV43(
                    ctx, rec.cleanUnmount, lanCnt, encOk, sum, pts.size(), rootSnap, hostMem);
            String text = ReleaseReadiness.formatV43Report(rep);
            ui.post(() -> new AlertDialog.Builder(activity)
                    .setTitle("U39 Linux 平板独立全栈自检")
                    .setMessage(text)
                    .setPositiveButton("复制报告", (d, w) -> {
                        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39-audit", text));
                        Toast.makeText(activity, "已复制全栈自检报告", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("关闭", null)
                    .show());
        });
    }
}
