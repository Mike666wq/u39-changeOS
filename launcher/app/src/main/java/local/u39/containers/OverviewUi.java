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
import android.os.BatteryManager;
import android.os.Handler;
import android.view.*;
import android.widget.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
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

    // v7.0-M2 Slim Overview widgets
    private LinearLayout overviewKpiHost;
    private LinearLayout overviewClusterHost;
    private LinearLayout overviewRemoteHeroCard;
    private TextView overviewRemoteHeroTitleTv;
    private TextView overviewRemoteHeroBadgeTv;
    private TextView overviewRemoteHeroMetricsTv;
    private TextView overviewRemoteHeroWarnTv;
    private LiveTrendView overviewRemoteCpuTrend;
    private LiveTrendView overviewRemoteNetTrend;
    private LinearLayout overviewServicesHost;
    private LinearLayout overviewAlertsCard;
    private LinearLayout overviewAlertsBox;
    private TextView overviewServicesTitleTv;
    private String lastServicesFingerprint = "";
    private boolean lastKpiCompact = false;
    private String lastKpiSig = "";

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
            // v7.0-M2: High-frequency polling ONLY runs when Deep Telemetry (subTab == 1) is active
            if (!active || !autoRefresh || currentSubTab != 1 || telemetryInnerTab != 0) return;
            refresh();
            ui.postDelayed(this, pollIntervalMs);
        }
    };

    OverviewUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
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
            if (currentSubTab == 1 && telemetryInnerTab == 0 && autoRefresh) {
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
        if (detailMonitorUi != null) {
            detailMonitorUi.setActive(isActive && currentSubTab == 1 && telemetryInnerTab == 1);
        }
        if (isActive) {
            refresh();
            if (currentSubTab == 1 && telemetryInnerTab == 0 && autoRefresh) {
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
            if (active && currentSubTab == 1 && telemetryInnerTab == 0 && autoRefresh) {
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
            if (active && currentSubTab == 1 && telemetryInnerTab == 0 && autoRefresh) {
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

        // Row 1.75 (v9.0.0): Cluster-Aware Remote Server Hero Card (visible when targeting a remote node)
        overviewRemoteHeroCard = UiKit.panel(activity, p);
        overviewRemoteHeroCard.setVisibility(View.GONE);
        LinearLayout rhTop = new LinearLayout(activity);
        rhTop.setOrientation(LinearLayout.HORIZONTAL);
        rhTop.setGravity(Gravity.CENTER_VERTICAL);
        overviewRemoteHeroTitleTv = UiKit.text(activity, "远端主机概览", 14, p.FG, true);
        rhTop.addView(overviewRemoteHeroTitleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        overviewRemoteHeroBadgeTv = UiKit.badge(activity, "公网", p.INFO, UiKit.withAlpha(p.INFO, 28));
        rhTop.addView(overviewRemoteHeroBadgeTv);
        overviewRemoteHeroCard.addView(rhTop);

        overviewRemoteHeroMetricsTv = UiKit.mono(activity, "等待采集…", 11, p.MUTED);
        overviewRemoteHeroCard.addView(overviewRemoteHeroMetricsTv, UiKit.gapTop(activity, 6));

        overviewRemoteHeroWarnTv = UiKit.text(activity, "", 11, p.ERROR, true);
        overviewRemoteHeroWarnTv.setVisibility(View.GONE);
        overviewRemoteHeroCard.addView(overviewRemoteHeroWarnTv, UiKit.gapTop(activity, 4));

        LinearLayout rhCharts = new LinearLayout(activity);
        rhCharts.setOrientation(LinearLayout.HORIZONTAL);
        overviewRemoteCpuTrend = new LiveTrendView(activity, p, "CPU %", "%", p.ACCENT, 0f, 100f);
        overviewRemoteCpuTrend.setHeightDp(64);
        overviewRemoteNetTrend = new LiveTrendView(activity, p, "网络 ↓", "K/s", p.INFO, 0f, 0f);
        overviewRemoteNetTrend.setHeightDp(64);
        LinearLayout.LayoutParams clp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp1.setMarginEnd(UiKit.dp(activity, 8));
        rhCharts.addView(overviewRemoteCpuTrend, clp1);
        rhCharts.addView(overviewRemoteNetTrend, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        overviewRemoteHeroCard.addView(rhCharts, UiKit.gapTop(activity, 8));

        LinearLayout rhActs = new LinearLayout(activity);
        rhActs.setOrientation(LinearLayout.HORIZONTAL);
        Button rhRefresh = UiKit.button(activity, p, "刷新远端指标", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        rhRefresh.setOnClickListener(v -> {
            Arm64BuildWorkflow.BuildNode act = host.activeClusterNode();
            if (ClusterContext.isRemote(act)) host.onProbeClusterNode(act.id);
        });
        rhActs.addView(rhRefresh, UiKit.gapEnd(activity, 6));
        Button rhCluster = UiKit.button(activity, p, "打开服务器集群 →", UiKit.BtnStyle.PRIMARY, true);
        rhCluster.setOnClickListener(v -> host.onNavigate("cluster"));
        rhActs.addView(rhCluster, UiKit.gapEnd(activity, 6));
        Button rhTerm = UiKit.button(activity, p, "SSH 终端", UiKit.BtnStyle.SECONDARY, true);
        rhTerm.setOnClickListener(v -> host.onNavigate("terminal"));
        rhActs.addView(rhTerm);
        overviewRemoteHeroCard.addView(UiKit.scrollableRow(activity, rhActs), UiKit.gapTop(activity, 8));
        body.addView(overviewRemoteHeroCard, UiKit.gapTop(activity, 12));

        // Row 2: Active Cloud Services Adaptive Grid (2-3 cols landscape / 1 col portrait)
        LinearLayout svcCard = UiKit.panel(activity, p);
        Button deployBtn = UiKit.button(activity, p, "管理容器 →", UiKit.BtnStyle.SECONDARY, true);
        deployBtn.setOnClickListener(v -> host.onNavigate("containers"));
        LinearLayout svcHeader = UiKit.cardHeader(activity, p, VectorIcon.Kind.COMPUTE,
                "活跃云服务", "运行中的容器与快捷入口（状态未变时不重绘）", deployBtn);
        overviewServicesTitleTv = UiKit.mono(activity, "", 11, p.MUTED);
        svcCard.addView(svcHeader);
        svcCard.addView(overviewServicesTitleTv, UiKit.gapTop(activity, 4));
        overviewServicesHost = new LinearLayout(activity);
        overviewServicesHost.setOrientation(LinearLayout.VERTICAL);
        svcCard.addView(overviewServicesHost, UiKit.gapTop(activity, 10));
        body.addView(svcCard, UiKit.gapTop(activity, 12));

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
        int memPct;
        int cpuCurMhz, cpuMaxMhz, cpuCores, cpuPct, onlineCores;
        int[] coreCurMhz = new int[0];
        int[] coreMaxMhz = new int[0];
        boolean[] coreOnline = new boolean[0];
        long diskTotalBytes, diskFreeBytes, diskUsedBytes;
        int diskPct;
        int batPct;
        double batTempC;
        boolean charging;
        String batStatus;
    }

    private HostMetrics collectHostMetrics(GuestFiles f) {
        HostMetrics m = new HostMetrics();
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                m.memTotalMb = mi.totalMem / (1024L * 1024L);
                m.memAvailMb = mi.availMem / (1024L * 1024L);
                m.memUsedMb = Math.max(0L, m.memTotalMb - m.memAvailMb);
                m.memPct = m.memTotalMb > 0 ? (int) Math.min(100, Math.round(m.memUsedMb * 100.0 / m.memTotalMb)) : 0;
            }
        } catch (Exception ignored) {}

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
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                m.charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
                m.batStatus = status == BatteryManager.BATTERY_STATUS_FULL ? "已充满"
                        : (status == BatteryManager.BATTERY_STATUS_CHARGING ? "充电中" : "放电中");
            }
        } catch (Exception ignored) {}
        return m;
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

        // 2. UML Guest Gauges + 4-vCPU Utilization Spectrum
        boolean vmRunning = GuestService.ready && GuestService.running && !GuestService.stopping;
        long umlUsedMb = 0L;
        if (guestMemGauge != null) {
            if (vmRunning && gs != null) {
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
            if (vmRunning && gs != null) {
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
        // v9.0.0 Remote Server Hero Card when targeting a remote node
        if (overviewRemoteHeroCard != null) {
            boolean isRemoteTarget = ClusterContext.isRemote(activeNode);
            overviewRemoteHeroCard.setVisibility(isRemoteTarget ? View.VISIBLE : View.GONE);
            if (isRemoteTarget) {
                ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(activeNode.host);
                ClusterNodeState.NodeRuntime rt = store != null ? store.getRuntime(activeNode.id) : null;
                ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
                overviewRemoteHeroTitleTv.setText(activeNode.name + " · " + activeNode.sshUser + "@" + activeNode.host + ":" + activeNode.sshPort);
                int sCol = sc == ClusterStateStore.NetworkScope.PUBLIC ? p.INFO : p.SUCCESS;
                overviewRemoteHeroBadgeTv.setText(sc.label + (rt != null ? (" · " + rt.connState.label) : ""));
                overviewRemoteHeroBadgeTv.setTextColor(sCol);
                overviewRemoteHeroBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(sCol, 28), UiKit.dp(activity, 6), 0, 0));
                if (tel != null) {
                    String netStr = tel.hasNetRate
                            ? ("↓" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netRxBps)
                                    + " ↑" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netTxBps))
                            : "↓-- ↑--";
                    String ioStr = tel.hasDiskIoRate
                            ? (" · 磁盘IO R " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskReadBps)
                                    + " W " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskWriteBps))
                            : "";
                    String tempStr = tel.formatTemp().isEmpty() ? "" : (" · 温度 " + tel.formatTemp());
                    overviewRemoteHeroMetricsTv.setText(
                            "CPU " + tel.formatCpuPct() + " · 内存 " + tel.memPct() + "% (" + tel.memUsedMb + "/" + tel.memTotalMb + "M)"
                                    + " · 磁盘 " + tel.diskPct + "%" + tempStr
                                    + "\n" + tel.osName + " · 负载 " + tel.load1m + "/" + tel.load5m + "/" + tel.load15m
                                    + " · " + netStr + ioStr
                                    + " · 容器 " + tel.runningContainers + "/" + tel.totalContainers);
                    if (tel.failedServices > 0) {
                        overviewRemoteHeroWarnTv.setVisibility(View.VISIBLE);
                        overviewRemoteHeroWarnTv.setText("⚠ 异常 systemd (" + tel.failedServices + "): "
                                + (tel.failedUnitNames.isEmpty() ? "请前往服务器集群处理" : android.text.TextUtils.join(", ", tel.failedUnitNames)));
                    } else {
                        overviewRemoteHeroWarnTv.setVisibility(View.GONE);
                    }
                } else {
                    overviewRemoteHeroMetricsTv.setText(rt != null && !rt.errorMessage.isEmpty()
                            ? rt.errorMessage : "尚未采集到该服务器指标，点击下方「刷新远端指标」立即采样。");
                    overviewRemoteHeroWarnTv.setVisibility(View.GONE);
                }
                if (store != null && overviewRemoteCpuTrend != null && overviewRemoteNetTrend != null) {
                    ClusterStateStore.StatusHistory hist = store.history(activeNode.id);
                    overviewRemoteCpuTrend.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.CPU));
                    double[] rxBps = hist.values(ClusterStateStore.StatusHistory.Series.NET_RX_BPS);
                    double[] rxKb = new double[rxBps.length];
                    for (int i = 0; i < rxBps.length; i++) {
                        rxKb[i] = Double.isNaN(rxBps[i]) ? Double.NaN : (rxBps[i] / 1024.0);
                    }
                    overviewRemoteNetTrend.setSamples(rxKb);
                }
            }
        }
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

        String kpiSig = compact + "|" + nodeVal + "|" + nodeSub + "|" + memVal + "|" + diskVal + "|" + tempVal + "|" + tempSub;
        if (!kpiSig.equals(lastKpiSig) || compact != lastKpiCompact) {
            lastKpiSig = kpiSig;
            lastKpiCompact = compact;
            overviewKpiHost.removeAllViews();
            View[] cards = new View[]{
                    UiKit.kpiCard(activity, p, "计算节点", nodeVal, nodeSub, nodeCol),
                    UiKit.kpiCard(activity, p, "4GB 宿主内存", memVal, memSub, memCol),
                    UiKit.kpiCard(activity, p, "/persist 存储", diskVal, diskSub, diskCol),
                    UiKit.kpiCard(activity, p, "温控与看门狗", tempVal, tempSub, tempCol)
            };
            int cols = kpiGridColumns(compact);
            for (int r = 0; r < cards.length; r += cols) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < cols && (r + c) < cards.length; c++) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    if (c < cols - 1) lp.setMarginEnd(UiKit.dp(activity, 10));
                    row.addView(cards[r + c], lp);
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

        // 3. Conditional Health Alert Banner (hidden when all healthy!)
        if (overviewAlertsCard != null && overviewAlertsBox != null) {
            boolean showAlerts = snap != null && hasActionableAlerts(snap.advisories);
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
