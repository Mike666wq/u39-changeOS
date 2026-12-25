package local.u39.containers;

import android.app.Activity;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * v9.2.0 Live In-Place Auto-Refreshing ServerBox-Grade Server Detail Drawer.
 * - Subscribes to ClusterStateStore + optional drawer-local live ticker (5s LAN / 10s PUBLIC)
 *   so charts, per-core spectrum, bars, GPU, NIC table, and failed systemd cards update
 *   in-place without closing or losing scroll position.
 * - Cleans up store listener and Handler ticker immediately on drawer close or direct reopen.
 * - Includes 1-tap Tmux persistent terminal session action.
 */
final class ClusterDetailDrawer {
    interface Callbacks {
        InspectorDrawer drawer();
        ClusterStateStore store();
        NodeExtrasStore extrasStore();
        void ensureAuthenticated(Arm64BuildWorkflow.BuildNode node, Runnable onOk);
        void onOpenSsh(Arm64BuildWorkflow.BuildNode node);
        void onOpenTmux(Arm64BuildWorkflow.BuildNode node);
        void onOpenContainers(Arm64BuildWorkflow.BuildNode node);
        void onOpenHostOps(Arm64BuildWorkflow.BuildNode node, int initialTab, String initialSvcFilter);
        void onOpenSnippets(Arm64BuildWorkflow.BuildNode node);
        void onOpenFiles(String nodeId);
        void onTriggerWol(Arm64BuildWorkflow.BuildNode node, NodeExtrasStore.NodeExtras extras);
        void onEditNode(Arm64BuildWorkflow.BuildNode node);
        void onShowPowerDialog(Arm64BuildWorkflow.BuildNode node);
        void onProbeNode(Arm64BuildWorkflow.BuildNode node);
        void onSilentProbeNode(Arm64BuildWorkflow.BuildNode node);
        void onServiceLogs(Arm64BuildWorkflow.BuildNode node, String unit);
        void onServiceRestart(Arm64BuildWorkflow.BuildNode node, String unit, Runnable afterOk);
        void onServiceResetFailed(Arm64BuildWorkflow.BuildNode node, String unit, Runnable afterOk);
    }

    private final class MetricBarHolder {
        final LinearLayout root;
        final TextView labelTv;
        final TextView valTv;
        final View fill;
        final View spacer;

        MetricBarHolder(String label, String valueText, int pct) {
            root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            LinearLayout lr = new LinearLayout(activity);
            lr.setOrientation(LinearLayout.HORIZONTAL);
            labelTv = UiKit.text(activity, label, 10, p.MUTED, true);
            lr.addView(labelTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            valTv = UiKit.mono(activity, valueText, 10, p.SUCCESS);
            lr.addView(valTv);
            root.addView(lr);

            LinearLayout track = new LinearLayout(activity);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, 140), UiKit.dp(activity, 3), 0, 0));
            fill = new View(activity);
            spacer = new View(activity);
            track.addView(fill, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 5), 0));
            track.addView(spacer, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 5), 100));
            root.addView(track, UiKit.gapTop(activity, 4));
            update(label, valueText, pct);
        }

        void update(String label, String valueText, int pct) {
            if (label != null) labelTv.setText(label);
            int color = pct >= 85 ? p.ERROR : (pct >= 70 ? p.WARN : p.SUCCESS);
            valTv.setText(valueText);
            valTv.setTextColor(color);
            fill.setBackground(UiKit.roundBg(color, UiKit.dp(activity, 3), 0, 0));
            int clamped = Math.max(0, Math.min(100, pct));
            LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) fill.getLayoutParams();
            LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) spacer.getLayoutParams();
            flp.weight = clamped;
            slp.weight = Math.max(0, 100 - clamped);
            fill.setLayoutParams(flp);
            spacer.setLayoutParams(slp);
        }
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Callbacks cb;

    ClusterDetailDrawer(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Callbacks cb) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.cb = cb;
    }

    void show(Arm64BuildWorkflow.BuildNode n) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null || n == null) return;
        final ClusterStateStore store = cb.store();
        final ClusterStateStore.NetworkScope scope = ClusterStateStore.classifyHost(n.host);
        final String primaryEp = n.host + ":" + n.sshPort;
        final long tickMs = scope == ClusterStateStore.NetworkScope.PUBLIC ? 10_000L : 5_000L;
        final int tickSec = (int) (tickMs / 1000L);
        final String targetId = "srv_detail:" + n.id;

        final boolean[] liveEnabled = {true};
        final boolean[] manualRefreshing = {false};
        final long[] sessionTokRef = {0L};
        final String[][] lastFailedSig = {null};

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        // Scope, live status, alterHost & temp header badges
        LinearLayout badgeRow = new LinearLayout(activity);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        int scCol = scope == ClusterStateStore.NetworkScope.PUBLIC ? p.INFO : p.SUCCESS;
        badgeRow.addView(UiKit.badge(activity, scope.label + "主机", scCol, UiKit.withAlpha(scCol, 28)), UiKit.gapEnd(activity, 6));
        TextView liveBadgeTv = UiKit.badge(activity, "● 实时 " + tickSec + "s", p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 28));
        badgeRow.addView(liveBadgeTv, UiKit.gapEnd(activity, 6));
        TextView alterBadgeTv = UiKit.badge(activity, "", p.WARN, UiKit.withAlpha(p.WARN, 30));
        alterBadgeTv.setVisibility(View.GONE);
        badgeRow.addView(alterBadgeTv, UiKit.gapEnd(activity, 6));
        TextView tempBadgeTv = UiKit.badge(activity, "", p.INFO, UiKit.withAlpha(p.INFO, 26));
        tempBadgeTv.setVisibility(View.GONE);
        badgeRow.addView(tempBadgeTv);
        box.addView(UiKit.scrollableRow(activity, badgeRow));

        // Placeholder shown until telemetry arrives
        TextView noTelHintTv = UiKit.text(activity, "", 12, p.MUTED, false);
        box.addView(noTelHintTv, UiKit.gapTop(activity, 8));

        // Persistent live telemetry container (updated in-place)
        LinearLayout telContainer = new LinearLayout(activity);
        telContainer.setOrientation(LinearLayout.VERTICAL);
        box.addView(telContainer);

        telContainer.addView(UiKit.text(activity, "系统概览", 12, p.ACCENT, true), UiKit.gapTop(activity, 10));
        TextView sysTv = UiKit.mono(activity, "", 11, p.FG);
        sysTv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        sysTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        sysTv.setTextIsSelectable(true);
        telContainer.addView(sysTv, UiKit.gapTop(activity, 6));

        // 3x2 Rolling LiveTrendView Charts (+ GPU chart if GPU present)
        telContainer.addView(UiKit.text(activity, "实时趋势曲线（最多 100 次采样）", 12, p.ACCENT, true), UiKit.gapTop(activity, 12));
        LiveTrendView tCpu = new LiveTrendView(activity, p, "CPU %", "%", p.ACCENT, 0f, 100f);
        LiveTrendView tMem = new LiveTrendView(activity, p, "内存 %", "%", p.SUCCESS, 0f, 100f);
        LiveTrendView tNetRx = new LiveTrendView(activity, p, "网络 ↓", "K/s", p.INFO, 0f, 0f);
        LiveTrendView tNetTx = new LiveTrendView(activity, p, "网络 ↑", "K/s", 0xFF38BDF8, 0f, 0f);
        LiveTrendView tDisk = new LiveTrendView(activity, p, "磁盘读", "K/s", p.WARN, 0f, 0f);
        LiveTrendView tTcp = new LiveTrendView(activity, p, "TCP 活跃", "", 0xFFA78BFA, 0f, 0f);
        LiveTrendView tGpu = new LiveTrendView(activity, p, "GPU %", "%", p.ERROR, 0f, 100f);
        LiveTrendView[] allCharts = {tCpu, tMem, tNetRx, tNetTx, tDisk, tTcp, tGpu};
        for (LiveTrendView cv : allCharts) cv.setHeightDp(72);
        telContainer.addView(chartRow(tCpu, tMem), UiKit.gapTop(activity, 6));
        telContainer.addView(chartRow(tNetRx, tNetTx), UiKit.gapTop(activity, 6));
        telContainer.addView(chartRow(tDisk, tTcp), UiKit.gapTop(activity, 6));
        tGpu.setVisibility(View.GONE);
        telContainer.addView(tGpu, UiKit.gapTop(activity, 6));

        // Per-core CPU spectrum
        LinearLayout coreSection = new LinearLayout(activity);
        coreSection.setOrientation(LinearLayout.VERTICAL);
        TextView coreTitleTv = UiKit.text(activity, "逐核 CPU 频谱", 12, p.ACCENT, true);
        coreSection.addView(coreTitleTv);
        CpuCoresBarView coreBar = new CpuCoresBarView(activity, p);
        coreSection.addView(coreBar, UiKit.gapTop(activity, 4));
        coreSection.setVisibility(View.GONE);
        telContainer.addView(coreSection, UiKit.gapTop(activity, 12));

        // Resource Bars
        telContainer.addView(UiKit.text(activity, "资源使用", 12, p.ACCENT, true), UiKit.gapTop(activity, 12));
        MetricBarHolder cpuBar = new MetricBarHolder("CPU", "--", 0);
        telContainer.addView(cpuBar.root, UiKit.gapTop(activity, 6));
        TextView cpuDetailTv = UiKit.mono(activity, "", 10, p.MUTED);
        cpuDetailTv.setVisibility(View.GONE);
        telContainer.addView(cpuDetailTv, UiKit.gapTop(activity, 3));

        MetricBarHolder memBar = new MetricBarHolder("内存", "--", 0);
        telContainer.addView(memBar.root, UiKit.gapTop(activity, 8));
        TextView memCacheTv = UiKit.mono(activity, "", 10, p.MUTED);
        memCacheTv.setVisibility(View.GONE);
        telContainer.addView(memCacheTv, UiKit.gapTop(activity, 3));

        // GPU Card
        LinearLayout gpuSection = new LinearLayout(activity);
        gpuSection.setOrientation(LinearLayout.VERTICAL);
        gpuSection.addView(UiKit.text(activity, "GPU 显卡监控", 12, p.ACCENT, true));
        LinearLayout gCard = new LinearLayout(activity);
        gCard.setOrientation(LinearLayout.VERTICAL);
        gCard.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        gCard.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        LinearLayout gh = new LinearLayout(activity);
        gh.setOrientation(LinearLayout.HORIZONTAL);
        gh.setGravity(Gravity.CENTER_VERTICAL);
        TextView gpuNameTv = UiKit.text(activity, "", 12, p.FG, true);
        gh.addView(gpuNameTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView gpuTempBadge = UiKit.badge(activity, "", p.INFO, UiKit.withAlpha(p.INFO, 26));
        gpuTempBadge.setVisibility(View.GONE);
        gh.addView(gpuTempBadge, UiKit.gapEnd(activity, 4));
        TextView gpuPowerBadge = UiKit.badge(activity, "", p.WARN, UiKit.withAlpha(p.WARN, 26));
        gpuPowerBadge.setVisibility(View.GONE);
        gh.addView(gpuPowerBadge);
        gCard.addView(gh);
        MetricBarHolder gpuUtilBar = new MetricBarHolder("核心利用率", "0%", 0);
        gCard.addView(gpuUtilBar.root, UiKit.gapTop(activity, 6));
        MetricBarHolder gpuVramBar = new MetricBarHolder("显存 VRAM", "0%", 0);
        gpuVramBar.root.setVisibility(View.GONE);
        gCard.addView(gpuVramBar.root, UiKit.gapTop(activity, 6));
        gpuSection.addView(gCard, UiKit.gapTop(activity, 6));
        gpuSection.setVisibility(View.GONE);
        telContainer.addView(gpuSection, UiKit.gapTop(activity, 12));

        // Swap & Root Disk
        LinearLayout swapSection = new LinearLayout(activity);
        swapSection.setOrientation(LinearLayout.VERTICAL);
        MetricBarHolder swapBar = new MetricBarHolder("Swap", "--", 0);
        swapSection.addView(swapBar.root);
        TextView swapDetailTv = UiKit.mono(activity, "", 10, p.MUTED);
        swapDetailTv.setVisibility(View.GONE);
        swapSection.addView(swapDetailTv, UiKit.gapTop(activity, 2));
        swapSection.setVisibility(View.GONE);
        telContainer.addView(swapSection, UiKit.gapTop(activity, 8));

        MetricBarHolder diskBar = new MetricBarHolder("根分区 /", "--", 0);
        telContainer.addView(diskBar.root, UiKit.gapTop(activity, 8));

        // Resource Breakdown (CPU/MEM/Swap/PSI stacked bars)
        LinearLayout breakdownSection = new LinearLayout(activity);
        breakdownSection.setOrientation(LinearLayout.VERTICAL);
        breakdownSection.addView(UiKit.text(activity, "资源深度构成 (CPU / 内存 / PSI / Swap)", 12, p.ACCENT, true));
        LinearLayout breakdownBox = new LinearLayout(activity);
        breakdownBox.setOrientation(LinearLayout.VERTICAL);
        breakdownSection.addView(breakdownBox, UiKit.gapTop(activity, 6));
        breakdownSection.setVisibility(View.GONE);
        telContainer.addView(breakdownSection, UiKit.gapTop(activity, 12));

        // Multi-mount filesystems & block devices
        LinearLayout extraDiskSection = new LinearLayout(activity);
        extraDiskSection.setOrientation(LinearLayout.VERTICAL);
        extraDiskSection.setVisibility(View.GONE);
        telContainer.addView(extraDiskSection, UiKit.gapTop(activity, 8));

        // Multi-sensor temperatures
        LinearLayout sensorsSection = new LinearLayout(activity);
        sensorsSection.setOrientation(LinearLayout.VERTICAL);
        sensorsSection.setVisibility(View.GONE);
        telContainer.addView(sensorsSection, UiKit.gapTop(activity, 10));

        // Per-NIC Network Stats & TCP pill bar
        LinearLayout nicSection = new LinearLayout(activity);
        nicSection.setOrientation(LinearLayout.VERTICAL);
        nicSection.addView(UiKit.text(activity, "网卡流量与 TCP 连接明细", 12, p.ACCENT, true));
        LinearLayout nicTcpBox = new LinearLayout(activity);
        nicTcpBox.setOrientation(LinearLayout.VERTICAL);
        nicSection.addView(nicTcpBox, UiKit.gapTop(activity, 6));
        nicSection.setVisibility(View.GONE);
        telContainer.addView(nicSection, UiKit.gapTop(activity, 12));

        // Top 5 CPU processes
        LinearLayout procSection = new LinearLayout(activity);
        procSection.setOrientation(LinearLayout.VERTICAL);
        procSection.setVisibility(View.GONE);
        telContainer.addView(procSection, UiKit.gapTop(activity, 12));

        // Containers brief
        LinearLayout contSection = new LinearLayout(activity);
        contSection.setOrientation(LinearLayout.VERTICAL);
        contSection.setVisibility(View.GONE);
        telContainer.addView(contSection, UiKit.gapTop(activity, 12));

        // Security audit & kernel limits
        LinearLayout secSection = new LinearLayout(activity);
        secSection.setOrientation(LinearLayout.VERTICAL);
        secSection.setVisibility(View.GONE);
        telContainer.addView(secSection, UiKit.gapTop(activity, 12));

        // EasyTier mesh peers
        LinearLayout etSection = new LinearLayout(activity);
        etSection.setOrientation(LinearLayout.VERTICAL);
        etSection.setVisibility(View.GONE);
        telContainer.addView(etSection, UiKit.gapTop(activity, 12));

        // Failed Systemd Units
        LinearLayout failedSection = new LinearLayout(activity);
        failedSection.setOrientation(LinearLayout.VERTICAL);
        TextView failedHeaderTv = UiKit.text(activity, "异常 Systemd 单元", 12, p.ERROR, true);
        failedSection.addView(failedHeaderTv);
        LinearLayout failedCardsBox = new LinearLayout(activity);
        failedCardsBox.setOrientation(LinearLayout.VERTICAL);
        failedSection.addView(failedCardsBox, UiKit.gapTop(activity, 4));
        Button openAllFailedBtn = UiKit.button(activity, p, "在运维中心查看全部异常 →", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        openAllFailedBtn.setOnClickListener(v -> {
            drawer.close();
            cb.ensureAuthenticated(n, () -> cb.onOpenHostOps(n, 0, "FAILED"));
        });
        failedSection.addView(openAllFailedBtn, UiKit.gapTop(activity, 8));
        failedSection.setVisibility(View.GONE);
        telContainer.addView(failedSection, UiKit.gapTop(activity, 14));

        // Live binder helper
        final Runnable updateLiveBadge = () -> {
            int histN = store.history(n.id).size();
            if (manualRefreshing[0]) {
                liveBadgeTv.setText("↻ 刷新中… · 采样 " + histN);
                liveBadgeTv.setTextColor(p.INFO);
                liveBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(p.INFO, 28), UiKit.dp(activity, 6), 0, 0));
            } else if (liveEnabled[0]) {
                liveBadgeTv.setText("● 实时 " + tickSec + "s · 采样 " + histN);
                liveBadgeTv.setTextColor(p.SUCCESS);
                liveBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(p.SUCCESS, 28), UiKit.dp(activity, 6), 0, 0));
            } else {
                liveBadgeTv.setText("⏸ 已暂停 · 采样 " + histN);
                liveBadgeTv.setTextColor(p.MUTED);
                liveBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(p.MUTED, 28), UiKit.dp(activity, 6), 0, 0));
            }
        };

        final Runnable bindLive = () -> {
            ClusterNodeState.NodeRuntime rt = store.getRuntime(n.id);
            ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
            String activeEp = NativeSshManager.shared().activeEndpoint(n.id);
            boolean usingAlter = !activeEp.isEmpty() && !activeEp.equals(primaryEp);
            if (usingAlter) {
                alterBadgeTv.setText("备用通道: " + activeEp);
                alterBadgeTv.setVisibility(View.VISIBLE);
            } else {
                alterBadgeTv.setVisibility(View.GONE);
            }
            if (tel != null && !tel.formatTemp().isEmpty()) {
                int tCol = tel.tempCelsius >= 80 ? p.ERROR : (tel.tempCelsius >= 65 ? p.WARN : p.INFO);
                tempBadgeTv.setText((tel.tempLabel.isEmpty() ? "温度" : tel.tempLabel) + " " + tel.formatTemp());
                tempBadgeTv.setTextColor(tCol);
                tempBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(tCol, 26), UiKit.dp(activity, 6), 0, 0));
                tempBadgeTv.setVisibility(View.VISIBLE);
            } else {
                tempBadgeTv.setVisibility(View.GONE);
            }

            if (rt != null && rt.connState == ClusterNodeState.ConnState.FINISHED) {
                manualRefreshing[0] = false;
            }
            updateLiveBadge.run();

            if (tel == null) {
                noTelHintTv.setText("尚未采集到详细状态（状态："
                        + (rt != null ? rt.connState.label : "已断开") + "）。点击下方「立即刷新」立即采样。");
                noTelHintTv.setVisibility(View.VISIBLE);
                telContainer.setVisibility(View.GONE);
                return;
            }

            noTelHintTv.setVisibility(View.GONE);
            telContainer.setVisibility(View.VISIBLE);

            String netRateLine = tel.hasNetRate
                    ? ("↓ " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netRxBps)
                            + "  ↑ " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netTxBps))
                    : "↓ --  ↑ --（等待二次采样）";
            String diskIoLine = tel.hasDiskIoRate
                    ? ("R " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskReadBps)
                            + "  W " + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskWriteBps))
                    : "--（等待二次采样）";
            sysTv.setText("主机名: " + tel.hostname + "\n"
                    + "连接端点: " + (activeEp.isEmpty() ? primaryEp : activeEp)
                    + (usingAlter ? " (备用回退)" : "") + "\n"
                    + "系统: " + tel.osName + " (" + tel.arch + ")\n"
                    + (tel.virtType.isEmpty() ? "" : ("虚拟化: " + tel.virtType + "\n"))
                    + (tel.cpuBrand.isEmpty() ? "" : ("CPU 型号: " + tel.cpuBrand + "\n"))
                    + (tel.formatCpuFreq().isEmpty() ? "" : ("CPU 主频: " + tel.formatCpuFreq()
                            + (tel.cpuGovernor.isEmpty() ? "" : (" · " + tel.cpuGovernor)) + "\n"))
                    + "内核: " + tel.kernel + "\n"
                    + "运行时间: " + tel.uptimeHuman + (tel.serverTime.isEmpty() ? "" : (" · 时钟 " + tel.serverTime)) + "\n"
                    + "平均负载: " + tel.load1m + " / " + tel.load5m + " / " + tel.load15m + " (" + tel.cpuCores + " 核)\n"
                    + (tel.tasksTotal > 0 ? ("进程/任务: " + tel.tasksRunning + " 运行 / " + tel.tasksTotal + " 总计"
                            + (tel.zombieProcs > 0 ? (" · 僵尸 " + tel.zombieProcs) : "") + "\n") : "")
                    + (tel.fdMax > 0 ? ("文件句柄: " + tel.fdOpen + " / " + tel.fdMax + "\n") : "")
                    + (tel.rootInodePct >= 0 ? ("根分区 Inode: " + tel.rootInodePct + "%\n") : "")
                    + (tel.loggedInUsers > 0 ? ("在线会话用户: " + tel.loggedInUsers + "\n") : "")
                    + (tel.firewallStatus.isEmpty() ? "" : ("防火墙: " + tel.firewallStatus + "\n"))
                    + (tel.defaultGateway.isEmpty() ? "" : ("默认网关: " + tel.defaultGateway + "\n"))
                    + (tel.hasTcpStats ? ("TCP 连接: ESTAB " + tel.tcpEstab + " · LISTEN " + tel.tcpListen
                            + " · TW " + tel.tcpTimeWait
                            + (tel.tcpCloseWait > 0 ? (" · CW " + tel.tcpCloseWait) : "") + "\n") : "")
                    + "网络速率: " + netRateLine + "\n"
                    + "磁盘 I/O: " + diskIoLine + "\n"
                    + "Docker: " + tel.dockerVersion + " · 容器 " + tel.runningContainers + "/" + tel.totalContainers
                    + (tel.failedServices > 0 ? ("\n异常单元: " + tel.failedServices + " 个 failed") : ""));

            ClusterStateStore.StatusHistory hist = store.history(n.id);
            tCpu.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.CPU));
            tMem.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.MEM));
            tNetRx.setSamples(toKbps(hist.values(ClusterStateStore.StatusHistory.Series.NET_RX_BPS)));
            tNetTx.setSamples(toKbps(hist.values(ClusterStateStore.StatusHistory.Series.NET_TX_BPS)));
            tDisk.setSamples(toKbps(hist.values(ClusterStateStore.StatusHistory.Series.DISK_READ_BPS)));
            tTcp.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.TCP_ESTAB));
            if (tel.hasGpu()) {
                tGpu.setVisibility(View.VISIBLE);
                tGpu.setSamples(hist.values(ClusterStateStore.StatusHistory.Series.GPU_UTIL));
            } else {
                tGpu.setVisibility(View.GONE);
            }

            if (tel.perCoreCpuPct != null && tel.perCoreCpuPct.length > 0) {
                int showCount = Math.min(16, tel.perCoreCpuPct.length);
                String[] labels = new String[showCount];
                float[] pcts = new float[showCount];
                String[] vals = new String[showCount];
                boolean[] on = new boolean[showCount];
                for (int i = 0; i < showCount; i++) {
                    double v = tel.perCoreCpuPct[i];
                    labels[i] = "C" + i;
                    on[i] = v >= 0.0;
                    pcts[i] = v >= 0.0 ? (float) v : 0f;
                    vals[i] = v >= 0.0 ? String.format(Locale.US, "%.0f%%", v) : "--";
                }
                coreTitleTv.setText("逐核 CPU 频谱（" + tel.perCoreCpuPct.length + " 核"
                        + (tel.perCoreCpuPct.length > 16 ? "，显示前 16 核" : "") + "）");
                coreBar.setCores(labels, pcts, vals, on, p.ACCENT);
                coreSection.setVisibility(View.VISIBLE);
            } else {
                coreSection.setVisibility(View.GONE);
            }

            int cpuBarPct = (tel.cpuUsagePctPrecise > 0.0 && tel.cpuUsagePctPrecise < 1.0)
                    ? 1 : Math.max(0, tel.cpuUsagePct);
            cpuBar.update("CPU", tel.formatCpuPct(), cpuBarPct);
            if (tel.cpuUserPct >= 0.0) {
                cpuDetailTv.setText(String.format(Locale.US,
                        "CPU 明细: user %.1f%% · sys %.1f%% · iowait %.1f%%",
                        tel.cpuUserPct, Math.max(0.0, tel.cpuSysPct), Math.max(0.0, tel.cpuIowaitPct)));
                cpuDetailTv.setVisibility(View.VISIBLE);
            } else {
                cpuDetailTv.setVisibility(View.GONE);
            }

            memBar.update("内存", tel.memUsedMb + " / " + tel.memTotalMb + " MB (" + tel.memPct() + "%)", tel.memPct());
            if (tel.memBuffersMb > 0 || tel.memCachedMb > 0) {
                memCacheTv.setText("内存缓存: Buffers " + tel.memBuffersMb + " MB · Cached " + tel.memCachedMb + " MB");
                memCacheTv.setVisibility(View.VISIBLE);
            } else {
                memCacheTv.setVisibility(View.GONE);
            }

            if (tel.hasGpu()) {
                gpuNameTv.setText(tel.gpu.name);
                if (tel.gpu.tempC > 0) {
                    int gtCol = tel.gpu.tempC >= 80 ? p.ERROR : p.INFO;
                    gpuTempBadge.setText(String.format(Locale.US, "%.0f°C", tel.gpu.tempC));
                    gpuTempBadge.setTextColor(gtCol);
                    gpuTempBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(gtCol, 26), UiKit.dp(activity, 6), 0, 0));
                    gpuTempBadge.setVisibility(View.VISIBLE);
                } else {
                    gpuTempBadge.setVisibility(View.GONE);
                }
                if (tel.gpu.powerW > 0) {
                    gpuPowerBadge.setText(String.format(Locale.US, "%.1fW", tel.gpu.powerW));
                    gpuPowerBadge.setVisibility(View.VISIBLE);
                } else {
                    gpuPowerBadge.setVisibility(View.GONE);
                }
                gpuUtilBar.update("核心利用率", tel.gpu.utilPct + "%", tel.gpu.utilPct);
                if (tel.gpu.memTotalMb > 0) {
                    gpuVramBar.update("显存 VRAM",
                            tel.gpu.memUsedMb + " / " + tel.gpu.memTotalMb + " MB (" + tel.gpu.memPct() + "%)",
                            tel.gpu.memPct());
                    gpuVramBar.root.setVisibility(View.VISIBLE);
                } else {
                    gpuVramBar.root.setVisibility(View.GONE);
                }
                gpuSection.setVisibility(View.VISIBLE);
            } else {
                gpuSection.setVisibility(View.GONE);
            }

            if (tel.swapTotalMb > 0) {
                swapBar.update("Swap", tel.swapUsedMb + " / " + tel.swapTotalMb + " MB (" + tel.swapPct() + "%)", tel.swapPct());
                if (!tel.swapAreas.isEmpty()) {
                    StringBuilder ssb = new StringBuilder();
                    for (ClusterNodeState.SwapAreaStat sa : tel.swapAreas) {
                        if (ssb.length() > 0) ssb.append('\n');
                        ssb.append("  ↳ ").append(sa.path).append(" (").append(sa.type).append(") ")
                                .append(sa.usedMb).append('/').append(sa.totalMb).append(" MB (").append(sa.pct()).append("%)");
                    }
                    swapDetailTv.setText(ssb.toString());
                    swapDetailTv.setVisibility(View.VISIBLE);
                } else {
                    swapDetailTv.setVisibility(View.GONE);
                }
                swapSection.setVisibility(View.VISIBLE);
            } else {
                swapSection.setVisibility(View.GONE);
            }

            diskBar.update("根分区 /", tel.diskSummary + " (" + tel.diskPct + "%)"
                    + (tel.rootInodePct >= 0 ? (" · Inode " + tel.rootInodePct + "%") : ""), tel.diskPct);

            boolean compactDrawer = UiKit.isCompact(activity);
            breakdownBox.removeAllViews();
            breakdownBox.addView(ConsoleCockpitHelper.buildCpuMemoryBreakdownCard(activity, p, tel));
            breakdownSection.setVisibility(View.VISIBLE);

            if (!tel.disks.isEmpty() || !tel.blockDevices.isEmpty() || !tel.diskIoDevices.isEmpty()
                    || !tel.extra.readOnlyMounts.isEmpty()) {
                extraDiskSection.removeAllViews();
                extraDiskSection.addView(UiKit.text(activity, "文件系统 · 逐盘 I/O · 块设备 (" + tel.disks.size() + " 挂载)", 11, p.ACCENT, true));
                extraDiskSection.addView(ConsoleCockpitHelper.buildFilesystemsCard(
                        activity, p, tel.disks, tel.blockDevices, tel.diskIoDevices, tel.hasDiskIoRate,
                        tel.extra.readOnlyMounts),
                        UiKit.gapTop(activity, 4));
                extraDiskSection.setVisibility(View.VISIBLE);
            } else {
                extraDiskSection.setVisibility(View.GONE);
            }

            if (!tel.sensors.isEmpty()) {
                sensorsSection.removeAllViews();
                sensorsSection.addView(UiKit.text(activity, "温度传感器 (" + tel.sensors.size() + " 路)", 11, p.ACCENT, true));
                sensorsSection.addView(ConsoleCockpitHelper.buildSensorsGrid(activity, p, tel.sensors, compactDrawer),
                        UiKit.gapTop(activity, 4));
                sensorsSection.setVisibility(View.VISIBLE);
            } else {
                sensorsSection.setVisibility(View.GONE);
            }

            if (!tel.netIfaces.isEmpty() || tel.hasTcpStats) {
                nicTcpBox.removeAllViews();
                nicTcpBox.addView(ConsoleCockpitHelper.buildNetworkTcpCard(activity, p, tel));
                nicSection.setVisibility(View.VISIBLE);
            } else {
                nicSection.setVisibility(View.GONE);
            }

            if (!tel.topProcs.isEmpty() || !tel.topMemProcs.isEmpty()) {
                procSection.removeAllViews();
                procSection.addView(UiKit.text(activity, "Top 活跃进程 (CPU / 内存)", 11, p.ACCENT, true));
                procSection.addView(ConsoleCockpitHelper.buildDualTopProcsCard(
                        activity, p, tel.topProcs, tel.topMemProcs, true),
                        UiKit.gapTop(activity, 4));
                procSection.setVisibility(View.VISIBLE);
            } else {
                procSection.setVisibility(View.GONE);
            }

            if (!tel.extra.containers.isEmpty()) {
                contSection.removeAllViews();
                contSection.addView(UiKit.text(activity, "容器运行实况 (" + tel.extra.containers.size() + ")", 11, p.ACCENT, true));
                contSection.addView(ConsoleCockpitHelper.buildContainersCard(activity, p, tel.extra.containers),
                        UiKit.gapTop(activity, 4));
                contSection.setVisibility(View.VISIBLE);
            } else {
                contSection.setVisibility(View.GONE);
            }

            secSection.removeAllViews();
            secSection.addView(UiKit.text(activity, "安全审计与内核限额", 11, p.ACCENT, true));
            secSection.addView(ConsoleCockpitHelper.buildSecurityAuditCard(activity, p, tel, compactDrawer),
                    UiKit.gapTop(activity, 4));
            secSection.setVisibility(View.VISIBLE);

            if (!tel.extra.easyTierPeers.isEmpty() || !tel.extra.easyTierProxyCidrs.isEmpty()) {
                etSection.removeAllViews();
                etSection.addView(UiKit.text(activity, "EasyTier 组网拓扑 (" + tel.extra.easyTierPeers.size() + " 节点)", 11, p.ACCENT, true));
                etSection.addView(ConsoleCockpitHelper.buildEasyTierMeshCard(activity, p,
                        tel.extra.easyTierPeers, tel.extra.easyTierProxyCidrs), UiKit.gapTop(activity, 4));
                etSection.setVisibility(View.VISIBLE);
            } else {
                etSection.setVisibility(View.GONE);
            }

            if (tel.failedServices > 0) {
                failedHeaderTv.setText("异常 Systemd 单元 (" + tel.failedServices + ")");
                String[] sig = tel.failedUnitNames.toArray(new String[0]);
                if (!Arrays.equals(lastFailedSig[0], sig)) {
                    lastFailedSig[0] = sig;
                    failedCardsBox.removeAllViews();
                    for (String fu : tel.failedUnitNames) {
                        LinearLayout fcard = new LinearLayout(activity);
                        fcard.setOrientation(LinearLayout.VERTICAL);
                        fcard.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8),
                                UiKit.withAlpha(p.ERROR, 110), UiKit.dp(activity, 1)));
                        fcard.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                        fcard.addView(UiKit.mono(activity, fu, 11, p.ERROR));
                        LinearLayout facts = new LinearLayout(activity);
                        facts.setOrientation(LinearLayout.HORIZONTAL);
                        Button fLog = UiKit.button(activity, p, "日志", UiKit.BtnStyle.SECONDARY, true);
                        fLog.setOnClickListener(v -> cb.onServiceLogs(n, fu));
                        facts.addView(fLog, UiKit.gapEnd(activity, 6));
                        Button fRestart = UiKit.button(activity, p, "重启", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                        fRestart.setOnClickListener(v -> cb.onServiceRestart(n, fu, () -> cb.onSilentProbeNode(n)));
                        facts.addView(fRestart, UiKit.gapEnd(activity, 6));
                        Button fReset = UiKit.button(activity, p, "清除异常", UiKit.BtnStyle.DANGER, true);
                        fReset.setOnClickListener(v -> cb.onServiceResetFailed(n, fu, () -> cb.onSilentProbeNode(n)));
                        facts.addView(fReset);
                        fcard.addView(UiKit.scrollableRow(activity, facts), UiKit.gapTop(activity, 6));
                        failedCardsBox.addView(fcard, UiKit.gapTop(activity, 6));
                    }
                }
                failedSection.setVisibility(View.VISIBLE);
            } else {
                lastFailedSig[0] = new String[0];
                failedCardsBox.removeAllViews();
                failedSection.setVisibility(View.GONE);
            }
        };

        // Initial paint
        bindLive.run();

        // Quick Actions (with 1-tap Tmux persistent terminal)
        LinearLayout acts = new LinearLayout(activity);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        Button bSsh = UiKit.button(activity, p, "SSH 终端", UiKit.BtnStyle.PRIMARY, true);
        bSsh.setOnClickListener(v -> { drawer.close(); cb.onOpenSsh(n); });
        acts.addView(bSsh, UiKit.gapEnd(activity, 6));
        Button bTmux = UiKit.button(activity, p, "Tmux 持久终端", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        bTmux.setOnClickListener(v -> { drawer.close(); cb.onOpenTmux(n); });
        acts.addView(bTmux, UiKit.gapEnd(activity, 6));
        Button bCont = UiKit.button(activity, p, "容器", UiKit.BtnStyle.SECONDARY, true);
        bCont.setOnClickListener(v -> { drawer.close(); cb.ensureAuthenticated(n, () -> cb.onOpenContainers(n)); });
        acts.addView(bCont, UiKit.gapEnd(activity, 6));
        Button bSvc = UiKit.button(activity, p, "服务/进程", UiKit.BtnStyle.SECONDARY, true);
        bSvc.setOnClickListener(v -> { drawer.close(); cb.ensureAuthenticated(n, () -> cb.onOpenHostOps(n, 0, "ALL")); });
        acts.addView(bSvc, UiKit.gapEnd(activity, 6));
        Button bSnp = UiKit.button(activity, p, "运行脚本", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        bSnp.setOnClickListener(v -> { drawer.close(); cb.onOpenSnippets(n); });
        acts.addView(bSnp, UiKit.gapEnd(activity, 6));
        Button bFile = UiKit.button(activity, p, "远程文件", UiKit.BtnStyle.SECONDARY, true);
        bFile.setOnClickListener(v -> { drawer.close(); cb.onOpenFiles(n.id); });
        acts.addView(bFile);
        box.addView(UiKit.scrollableRow(activity, acts), UiKit.gapTop(activity, 14));

        // Power & WoL Controls
        final NodeExtrasStore.NodeExtras extras = cb.extrasStore().get(n.id);
        box.addView(UiKit.text(activity, "电源与唤醒", 12, p.ACCENT, true), UiKit.gapTop(activity, 14));
        LinearLayout pwrRow = new LinearLayout(activity);
        pwrRow.setOrientation(LinearLayout.HORIZONTAL);
        Button wolBtn = UiKit.button(activity, p, extras.hasWol() ? "WoL 远程唤醒" : "配置 WoL MAC…",
                extras.hasWol() ? UiKit.BtnStyle.ACCENT_OUTLINE : UiKit.BtnStyle.SECONDARY, true);
        wolBtn.setOnClickListener(v -> {
            if (extras.hasWol()) cb.onTriggerWol(n, extras);
            else { drawer.close(); cb.onEditNode(n); }
        });
        pwrRow.addView(wolBtn, UiKit.gapEnd(activity, 6));
        Button pwrBtn = UiKit.button(activity, p, "电源控制 (重启/休眠/关机)…", UiKit.BtnStyle.DANGER, true);
        pwrBtn.setOnClickListener(v -> { drawer.close(); cb.ensureAuthenticated(n, () -> cb.onShowPowerDialog(n)); });
        pwrRow.addView(pwrBtn);
        box.addView(UiKit.scrollableRow(activity, pwrRow), UiKit.gapTop(activity, 6));

        // Deep Hardware Snapshot (lazy-loaded & refreshable in-place)
        box.addView(UiKit.text(activity, "硬件传感器 · 分区磁盘 · 网卡与 TCP 状态", 12, p.ACCENT, true), UiKit.gapTop(activity, 14));
        LinearLayout hwBox = new LinearLayout(activity);
        hwBox.setOrientation(LinearLayout.VERTICAL);
        ClusterNodeState.NodeRuntime initRt = store.getRuntime(n.id);
        boolean initHwReady = NativeSshManager.shared().isConnected(n.id) || (initRt != null && initRt.isOnline());
        hwBox.addView(UiKit.text(activity,
                initHwReady ? "正在采集深度硬件与网络状态…" : "连接节点后自动采集温度、多分区磁盘、网卡 IP 与 TCP 连接态。",
                11, p.MUTED, false));
        box.addView(hwBox, UiKit.gapTop(activity, 6));

        final Runnable loadDeepSnapshot = () -> {
            ClusterNodeState.NodeRuntime curRt = store.getRuntime(n.id);
            boolean ready = NativeSshManager.shared().isConnected(n.id) || (curRt != null && curRt.isOnline());
            if (!ready) return;
            final boolean hasRunningConts = curRt != null && curRt.telemetry != null && curRt.telemetry.runningContainers > 0;
            String combinedScript = ServerOpsToolbox.rawDeepHardwareScript()
                    + "; echo U39_TOP_BEGIN; "
                    + "(ps -eo pid,pcpu,pmem,rss,comm --sort=-%cpu 2>/dev/null || ps -eo pid,pcpu,pmem,rss,comm) | head -n 6; "
                    + "echo U39_TOP_END"
                    + (hasRunningConts
                        ? "; echo U39_DSTAT_BEGIN; docker stats --no-stream --format '{{.Name}}|{{.CPUPerc}}|{{.MemUsage}}|{{.NetIO}}|{{.BlockIO}}' 2>/dev/null | head -n 12; echo U39_DSTAT_END"
                        : "");
            bg.execute(() -> {
                PtyClient.ExecResult r = NativeSshManager.shared().exec(n, combinedScript, 15000, null);
                String fullOut = r.output == null ? "" : r.output;
                ServerOpsToolbox.DeepHardwareSnapshot snap = ServerOpsToolbox.parseDeepHardware(fullOut);
                String topBlock = extractBetween(fullOut, "U39_TOP_BEGIN", "U39_TOP_END");
                String dstatBlock = extractBetween(fullOut, "U39_DSTAT_BEGIN", "U39_DSTAT_END");
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionTokRef[0], targetId)) return;
                    hwBox.removeAllViews();
                    if (snap == null) {
                        hwBox.addView(UiKit.text(activity, "暂未获取到深度硬件信息。", 11, p.MUTED, false));
                        return;
                    }
                    LinearLayout tcpRow = new LinearLayout(activity);
                    tcpRow.setOrientation(LinearLayout.HORIZONTAL);
                    tcpRow.addView(UiKit.badge(activity, "ESTAB " + snap.tcp.estab, p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 28)), UiKit.gapEnd(activity, 6));
                    tcpRow.addView(UiKit.badge(activity, "LISTEN " + snap.tcp.listen, p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(activity, 6));
                    tcpRow.addView(UiKit.badge(activity, "TIME_WAIT " + snap.tcp.timeWait, p.WARN, UiKit.withAlpha(p.WARN, 28)), UiKit.gapEnd(activity, 6));
                    tcpRow.addView(UiKit.badge(activity, "OTHER " + snap.tcp.other, p.MUTED, UiKit.withAlpha(p.MUTED, 28)));
                    hwBox.addView(UiKit.scrollableRow(activity, tcpRow));

                    if (!snap.temps.isEmpty()) {
                        LinearLayout tRow = new LinearLayout(activity);
                        tRow.setOrientation(LinearLayout.HORIZONTAL);
                        for (ServerOpsToolbox.TempSensor ts : snap.temps) {
                            int col = ts.celsius >= 80 ? p.ERROR : (ts.celsius >= 65 ? p.WARN : p.INFO);
                            tRow.addView(UiKit.badge(activity,
                                    ts.label + ": " + String.format(Locale.US, "%.1f°C", ts.celsius),
                                    col, UiKit.withAlpha(col, 26)), UiKit.gapEnd(activity, 6));
                        }
                        hwBox.addView(UiKit.scrollableRow(activity, tRow), UiKit.gapTop(activity, 8));
                    }

                    for (ServerOpsToolbox.DiskMount dm : snap.disks) {
                        MetricBarHolder mb = new MetricBarHolder(
                                dm.mountPoint + " (" + dm.fs + ")",
                                dm.used + "/" + dm.size + " · " + dm.pct + "%", dm.pct);
                        hwBox.addView(mb.root, UiKit.gapTop(activity, 8));
                    }

                    if (!snap.ifaces.isEmpty()) {
                        StringBuilder isb = new StringBuilder();
                        for (ServerOpsToolbox.NetIface ni : snap.ifaces) {
                            if (isb.length() > 0) isb.append('\n');
                            isb.append(String.format(Locale.US, "%-10s %-6s %s", ni.name, ni.state, ni.addrs));
                        }
                        TextView ifTv = UiKit.mono(activity, isb.toString(), 10, p.terminalText);
                        ifTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        ifTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                        ifTv.setTextIsSelectable(true);
                        hwBox.addView(ifTv, UiKit.gapTop(activity, 8));
                    }

                    if (!topBlock.isEmpty()) {
                        hwBox.addView(UiKit.text(activity, "Top 5 活跃进程", 12, p.ACCENT, true), UiKit.gapTop(activity, 12));
                        TextView topTv = UiKit.mono(activity, topBlock, 10, p.terminalText);
                        topTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        topTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                        topTv.setTextIsSelectable(true);
                        hwBox.addView(topTv, UiKit.gapTop(activity, 6));
                    }

                    if (!dstatBlock.isEmpty()) {
                        hwBox.addView(UiKit.text(activity, "容器实时资源占用 (docker stats)", 12, p.ACCENT, true), UiKit.gapTop(activity, 12));
                        StringBuilder csb = new StringBuilder();
                        for (String rowLn : dstatBlock.split("\n")) {
                            String[] parts = rowLn.split("\\|", -1);
                            if (parts.length < 5) continue;
                            if (csb.length() > 0) csb.append('\n');
                            csb.append(parts[0].trim()).append("  CPU ").append(parts[1].trim())
                                    .append(" · MEM ").append(parts[2].trim())
                                    .append("\n  NET ").append(parts[3].trim())
                                    .append(" · IO ").append(parts[4].trim());
                        }
                        if (csb.length() > 0) {
                            TextView dsTv = UiKit.mono(activity, csb.toString(), 10, p.terminalText);
                            dsTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                            dsTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                            dsTv.setTextIsSelectable(true);
                            hwBox.addView(dsTv, UiKit.gapTop(activity, 6));
                        }
                    }
                });
            });
        };

        // Live store listener + drawer-local ticker
        final Runnable storeListener = () -> ui.post(() -> {
            if (drawer.isSessionActive(sessionTokRef[0], targetId)) {
                bindLive.run();
            }
        });
        final Runnable[] liveTickerRef = new Runnable[1];
        liveTickerRef[0] = () -> {
            if (!liveEnabled[0] || !drawer.isSessionActive(sessionTokRef[0], targetId)) return;
            ClusterNodeState.NodeRuntime rt = store.getRuntime(n.id);
            boolean authBlocked = rt != null && (rt.connState == ClusterNodeState.ConnState.AUTH_REQUIRED
                    || rt.errorKind == ClusterNodeState.ErrorKind.AUTH_REQUIRED
                    || rt.errorKind == ClusterNodeState.ErrorKind.AUTH_FAILED);
            if (!authBlocked && !store.isProbing(n.id)) {
                cb.onSilentProbeNode(n);
            }
            ui.postDelayed(liveTickerRef[0], tickMs);
        };

        // Sticky Footer: 实时: 开/关 + 立即刷新 (in-place!) + 关闭
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

        Button liveToggleBtn = UiKit.button(activity, p, "实时: 开", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        liveToggleBtn.setOnClickListener(v -> {
            liveEnabled[0] = !liveEnabled[0];
            liveToggleBtn.setText(liveEnabled[0] ? "实时: 开" : "实时: 关");
            ui.removeCallbacks(liveTickerRef[0]);
            if (liveEnabled[0]) {
                ui.postDelayed(liveTickerRef[0], tickMs);
            }
            updateLiveBadge.run();
        });

        Button refBtn = UiKit.button(activity, p, "立即刷新", UiKit.BtnStyle.SECONDARY, true);
        refBtn.setOnClickListener(v -> {
            store.tryLimiter().reset(n.id);
            manualRefreshing[0] = true;
            updateLiveBadge.run();
            cb.ensureAuthenticated(n, () -> {
                cb.onSilentProbeNode(n);
                loadDeepSnapshot.run();
            });
            ui.postDelayed(() -> {
                if (manualRefreshing[0] && drawer.isSessionActive(sessionTokRef[0], targetId)) {
                    manualRefreshing[0] = false;
                    updateLiveBadge.run();
                }
            }, 6_000L);
        });

        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());

        footer.addView(liveToggleBtn, UiKit.gapEnd(activity, 6));
        footer.addView(refBtn, UiKit.gapEnd(activity, 6));
        footer.addView(closeBtn);

        sessionTokRef[0] = drawer.open(
                targetId,
                n.name,
                n.sshUser + "@" + n.host + ":" + n.sshPort,
                box,
                footer,
                true,
                () -> {
                    liveEnabled[0] = false;
                    manualRefreshing[0] = false;
                    store.removeListener(storeListener);
                    ui.removeCallbacks(liveTickerRef[0]);
                });

        store.addListener(storeListener);
        ui.postDelayed(liveTickerRef[0], tickMs);

        if (initHwReady) {
            loadDeepSnapshot.run();
        }
    }

    private static String extractBetween(String src, String startMarker, String endMarker) {
        if (src == null || src.isEmpty()) return "";
        int s = src.indexOf(startMarker);
        if (s < 0) return "";
        s += startMarker.length();
        int e = src.indexOf(endMarker, s);
        if (e < 0) return "";
        return src.substring(s, e).trim();
    }

    private View chartRow(LiveTrendView left, LiveTrendView right) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMarginEnd(UiKit.dp(activity, 8));
        row.addView(left, lp1);
        row.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private static double[] toKbps(double[] bps) {
        double[] out = new double[bps.length];
        for (int i = 0; i < bps.length; i++) {
            out[i] = Double.isNaN(bps[i]) ? Double.NaN : (bps[i] / 1024.0);
        }
        return out;
    }
}
