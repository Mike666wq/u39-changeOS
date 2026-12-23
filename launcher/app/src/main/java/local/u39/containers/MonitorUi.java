package local.u39.containers;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 1.6 / 3.4 Linux Service & Resource Management Center:
 * - Unified Service Management (UML Linux Guest, Docker Daemon, Debian Chroot):
 *   manual start, stop, restart, and live health check
 * - Full Device Resource Dashboard:
 *   device/OS/kernel, multi-source CPU platform with confidence labels (never guesses exact SoC),
 *   CPU cores/freq/load, Android total/avail RAM, Linux allocated/used RAM, GPU info,
 *   storage total/free, battery & readable thermal sensors, network IP/state, Android & Linux uptime
 * - Rate-limited (>=5s) background sampling, paused automatically on tab leave / background
 */
final class MonitorUi {
    interface ServiceCallbacks {
        void startUml();
        void stopUml();
        void restartUml();
        int getAllocatedMemMb();
        int getAllocatedCpus();
        void openContainersTab();
    }

    private final Activity activity;
    private final ThemePalette p;
    private final GuestFiles files;
    private final PortForwardStore portStore;
    private final ExecutorService bg;
    private final Handler ui;
    private final ServiceCallbacks serviceCb;
    private final ResourceMonitor monitor = new ResourceMonitor();
    private final StabilityTracker stability;

    private LinearLayout servicesBox;
    private TextView deviceSummaryTv;
    private TextView cpuEvidenceTv;
    private TextView thermalNetTv;
    private TextView powerBucketTv;
    private TrendChartView trendChart;
    private TextView guestSummaryTv;
    private TextView portsSummaryTv;
    private LinearLayout containersBox;
    private Switch autoRefreshSwitch;

    private boolean active;
    private boolean autoRefresh = true;
    private volatile boolean polling;
    private volatile long sessionBootAtMs = 0L;
    private volatile int lastBatPct = -1;
    private volatile double lastBatTempC = -1.0;
    private volatile boolean lastCharging = false;
    private volatile double lastPowerWatts = -1.0;
    private volatile ResourceMonitor.GuestSnapshot lastGuestSnap;
    private volatile EnvironmentHub.EnvSnapshot lastDebianSnap;

    private final Runnable pollTicker = new Runnable() {
        @Override public void run() {
            if (!active || !autoRefresh) return;
            refreshNow(false);
            ui.postDelayed(this, ResourceMonitor.MIN_POLL_INTERVAL_MS);
        }
    };

    MonitorUi(Activity activity, ThemePalette p, GuestFiles files, PortForwardStore portStore,
              ExecutorService bg, Handler ui, ServiceCallbacks serviceCb) {
        this.activity = activity;
        this.p = p;
        this.files = files;
        this.portStore = portStore;
        this.bg = bg;
        this.ui = ui;
        this.serviceCb = serviceCb;
        this.stability = new StabilityTracker(files.home);
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 10));
        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(UiKit.text(activity, "服务与资源管理中心", 18, p.FG, true));
        titleBox.addView(UiKit.text(activity, "统一纳管 UML / Docker / Debian 服务与设备硬件仪表盘（只读限频 ≥5s）", 11, p.MUTED, false), UiKit.gapTop(activity, 2));
        header.addView(titleBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        autoRefreshSwitch = new Switch(activity);
        autoRefreshSwitch.setText("自动采样 (5s)");
        autoRefreshSwitch.setTextColor(p.FG);
        autoRefreshSwitch.setTextSize(12);
        autoRefreshSwitch.setChecked(true);
        autoRefreshSwitch.setOnCheckedChangeListener((b, checked) -> {
            autoRefresh = checked;
            ui.removeCallbacks(pollTicker);
            if (active && autoRefresh) ui.postDelayed(pollTicker, ResourceMonitor.MIN_POLL_INTERVAL_MS);
        });
        header.addView(autoRefreshSwitch, UiKit.gapEnd(activity, 10));

        Button refreshBtn = UiKit.button(activity, p, "立即采样", UiKit.BtnStyle.PRIMARY, true);
        refreshBtn.setOnClickListener(v -> refreshNow(true));
        header.addView(refreshBtn);
        page.addView(header);
        page.addView(UiKit.divider(activity, p, false));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 24));

        // Card 0 (v3.4): Unified Service Management Center
        LinearLayout svcCard = UiKit.panel(activity, p);
        LinearLayout svcHead = new LinearLayout(activity);
        svcHead.setOrientation(LinearLayout.HORIZONTAL);
        svcHead.setGravity(Gravity.CENTER_VERTICAL);
        svcHead.addView(UiKit.text(activity, "统一服务管理（UML / Docker / Debian）", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button healthAllBtn = UiKit.button(activity, p, "全量健康检查", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        healthAllBtn.setOnClickListener(v -> runAllHealthChecks());
        svcHead.addView(healthAllBtn);
        svcCard.addView(svcHead);
        servicesBox = new LinearLayout(activity);
        servicesBox.setOrientation(LinearLayout.VERTICAL);
        svcCard.addView(servicesBox, UiKit.gapTop(activity, 8));
        body.addView(svcCard);

        // Card 1 (v3.4): Device Resource Dashboard
        LinearLayout devCard = UiKit.panel(activity, p);
        devCard.addView(UiKit.text(activity, "设备资源仪表盘（机型 / 内存 / 存储 / GPU / 电池 / 运行时长）", 15, p.FG, true));
        deviceSummaryTv = UiKit.mono(activity, "正在采集设备与系统指标…", 12, p.MUTED);
        devCard.addView(deviceSummaryTv, UiKit.gapTop(activity, 8));
        body.addView(devCard, UiKit.gapTop(activity, 12));

        // Card 1.2 (v3.4): Multi-Source CPU Platform Evidence & Confidence
        LinearLayout cpuCard = UiKit.panel(activity, p);
        cpuCard.addView(UiKit.text(activity, "CPU 平台多源识别依据、可信度与频率", 15, p.FG, true));
        cpuEvidenceTv = UiKit.mono(activity, "正在采集 CPU 原始字段…", 12, p.MUTED);
        cpuCard.addView(cpuEvidenceTv, UiKit.gapTop(activity, 8));
        body.addView(cpuCard, UiKit.gapTop(activity, 12));

        // Card 1.3 (v3.4): Thermal Sensors & Network Summary
        LinearLayout tnCard = UiKit.panel(activity, p);
        tnCard.addView(UiKit.text(activity, "温度传感器与网络连接状态", 15, p.FG, true));
        thermalNetTv = UiKit.mono(activity, "正在扫描可读传感器与网络接口…", 12, p.MUTED);
        tnCard.addView(thermalNetTv, UiKit.gapTop(activity, 8));
        body.addView(tnCard, UiKit.gapTop(activity, 12));

        // Card 1.5 (2.8): Long-Running Trend Chart & Charge/Discharge Power Buckets
        LinearLayout trendCard = UiKit.panel(activity, p);
        LinearLayout trendHeader = new LinearLayout(activity);
        trendHeader.setOrientation(LinearLayout.HORIZONTAL);
        trendHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView trendTitle = UiKit.text(activity, "长期运行历史趋势与充放电功耗分桶", 15, p.FG, true);
        trendHeader.addView(trendTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button clearTrendBtn = UiKit.button(activity, p, "清空趋势", UiKit.BtnStyle.SECONDARY, true);
        clearTrendBtn.setOnClickListener(v -> bg.execute(() -> {
            stability.clear();
            ui.post(this::refreshTrendUi);
        }));
        trendHeader.addView(clearTrendBtn);
        trendCard.addView(trendHeader);
        trendChart = new TrendChartView(activity, p);
        LinearLayout.LayoutParams chartLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 145));
        chartLp.topMargin = UiKit.dp(activity, 8);
        trendCard.addView(trendChart, chartLp);
        powerBucketTv = UiKit.mono(activity, "正在加载历史采样…", 12, p.MUTED);
        trendCard.addView(powerBucketTv, UiKit.gapTop(activity, 8));
        body.addView(trendCard, UiKit.gapTop(activity, 12));
        refreshTrendUi();

        // Card 2: Guest CPU / Memory / /persist
        LinearLayout guestCard = UiKit.panel(activity, p);
        guestCard.addView(UiKit.text(activity, "客体 Linux 资源（负载 / 内存 / /persist）", 15, p.FG, true));
        guestSummaryTv = UiKit.mono(activity, "等待采样…", 12, p.MUTED);
        guestCard.addView(guestSummaryTv, UiKit.gapTop(activity, 8));
        body.addView(guestCard, UiKit.gapTop(activity, 12));

        // Card 3: Ports & HTTP Health Summary
        LinearLayout portsCard = UiKit.panel(activity, p);
        portsCard.addView(UiKit.text(activity, "端口映射与健康状态", 15, p.FG, true));
        portsSummaryTv = UiKit.mono(activity, "正在读取…", 12, p.MUTED);
        portsCard.addView(portsSummaryTv, UiKit.gapTop(activity, 8));
        body.addView(portsCard, UiKit.gapTop(activity, 12));

        // Card 4: Docker Container Stats
        LinearLayout contCard = UiKit.panel(activity, p);
        contCard.addView(UiKit.text(activity, "Docker 容器实时资源（CPU / 内存 / 网络 IO / 磁盘 IO）", 15, p.FG, true));
        containersBox = new LinearLayout(activity);
        containersBox.setOrientation(LinearLayout.VERTICAL);
        contCard.addView(containersBox, UiKit.gapTop(activity, 8));
        body.addView(contCard, UiKit.gapTop(activity, 12));

        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        renderServicesCard();
        return page;
    }

    void setActive(boolean isActive) {
        active = isActive;
        ui.removeCallbacks(pollTicker);
        if (active) {
            refreshNow(true);
            if (autoRefresh) ui.postDelayed(pollTicker, ResourceMonitor.MIN_POLL_INTERVAL_MS);
        }
    }

    void refreshNow(boolean force) {
        long now = System.currentTimeMillis();
        if (!monitor.shouldPoll(now, force)) return;
        updateHostAndBatterySummary();
        updatePortsSummary();
        refreshHardwareTelemetryAsync();
        if (!GuestService.canSend()) {
            sessionBootAtMs = 0L;
            lastGuestSnap = null;
            if (guestSummaryTv != null) {
                int allocMem = serviceCb != null ? serviceCb.getAllocatedMemMb() : 512;
                int allocCpus = serviceCb != null ? serviceCb.getAllocatedCpus() : 2;
                guestSummaryTv.setText("Linux 已停机 · 分配规格：" + allocCpus + " 核 / " + allocMem + " MiB"
                        + "\n数据盘容量：" + GuestFiles.formatDiskSize(files.diskSize())
                        + " · 启动后将采集客体 CPU、内存、运行时间与容器资源");
            }
            if (containersBox != null) {
                containersBox.removeAllViews();
                containersBox.addView(UiKit.text(activity, "（Linux 未启动）", 12, p.MUTED, false));
            }
            renderServicesCard();
            bg.execute(() -> {
                recordSample(false, -1.0, -1.0);
                ui.post(this::refreshTrendUi);
            });
            return;
        }
        if (sessionBootAtMs == 0L) sessionBootAtMs = System.currentTimeMillis();
        if (polling) return;
        polling = true;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            try {
                PtyClient.ExecResult res = PtyClient.exec(tok, ResourceMonitor.GUEST_SNAPSHOT_CMD, 10_000, null);
                ResourceMonitor.GuestSnapshot snap = ResourceMonitor.parseGuestSnapshot(
                        res.output, System.currentTimeMillis());
                lastGuestSnap = snap;
                recordSample(true, snap.memPercent, parseLoad1m(snap.loadAvg));
                ui.post(() -> {
                    renderGuestSnapshot(snap);
                    renderServicesCard();
                    refreshTrendUi();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (guestSummaryTv != null) guestSummaryTv.setText("客体资源采样失败：" + e.getMessage());
                    renderServicesCard();
                });
            } finally {
                polling = false;
            }
        });
    }

    private void runAllHealthChecks() {
        Toast.makeText(activity, "正在执行 UML / Docker / Debian 只读健康检查…", Toast.LENGTH_SHORT).show();
        bg.execute(() -> {
            lastDebianSnap = EnvironmentHub.probeDebian(false, null, false, EnvironmentHub.DEFAULT_RUNNER, System.currentTimeMillis());
            ui.post(() -> {
                refreshNow(true);
                renderServicesCard();
                Toast.makeText(activity, "健康检查完成", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void renderServicesCard() {
        if (servicesBox == null) return;
        servicesBox.removeAllViews();
        List<ResourceMonitor.ServiceStatus> list = ResourceMonitor.evaluateServices(
                GuestService.running, GuestService.ready, GuestService.ptyReady,
                lastGuestSnap, lastDebianSnap, System.currentTimeMillis());
        for (ResourceMonitor.ServiceStatus st : list) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
            row.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, 50), UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.text(activity, st.name, 13, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            int badgeFg = st.state == ResourceMonitor.ServiceState.RUNNING ? p.ACCENT
                    : (st.state == ResourceMonitor.ServiceState.DEGRADED ? p.WARN : p.MUTED);
            top.addView(UiKit.badge(activity, st.state.label, badgeFg, UiKit.withAlpha(badgeFg, 35)));
            row.addView(top);

            row.addView(UiKit.mono(activity, st.detail, 11, p.MUTED), UiKit.gapTop(activity, 4));

            LinearLayout btns = new LinearLayout(activity);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            if ("uml".equals(st.id)) {
                Button startB = UiKit.button(activity, p, "启动", UiKit.BtnStyle.PRIMARY, true);
                startB.setEnabled(!GuestService.running && !GuestService.starting);
                startB.setOnClickListener(v -> { if (serviceCb != null) serviceCb.startUml(); });
                btns.addView(startB, UiKit.gapEnd(activity, 6));

                Button stopB = UiKit.button(activity, p, "停止", UiKit.BtnStyle.DANGER, true);
                stopB.setEnabled(GuestService.running && !GuestService.stopping);
                stopB.setOnClickListener(v -> { if (serviceCb != null) serviceCb.stopUml(); });
                btns.addView(stopB, UiKit.gapEnd(activity, 6));

                Button restartB = UiKit.button(activity, p, "重启", UiKit.BtnStyle.SECONDARY, true);
                restartB.setEnabled(GuestService.running && !GuestService.stopping);
                restartB.setOnClickListener(v -> { if (serviceCb != null) serviceCb.restartUml(); });
                btns.addView(restartB, UiKit.gapEnd(activity, 6));

                Button hcB = UiKit.button(activity, p, "健康检查", UiKit.BtnStyle.SECONDARY, true);
                hcB.setOnClickListener(v -> refreshNow(true));
                btns.addView(hcB);
            } else if ("docker".equals(st.id)) {
                Button restartDoc = UiKit.button(activity, p, "重启 Docker 服务", UiKit.BtnStyle.SECONDARY, true);
                restartDoc.setEnabled(GuestService.canSend());
                restartDoc.setOnClickListener(v -> runDockerServiceAction("rc-service docker restart || (pkill dockerd; sleep 1; dockerd >/dev/null 2>&1 &)"));
                btns.addView(restartDoc, UiKit.gapEnd(activity, 6));

                Button hcDoc = UiKit.button(activity, p, "健康检查", UiKit.BtnStyle.SECONDARY, true);
                hcDoc.setOnClickListener(v -> refreshNow(true));
                btns.addView(hcDoc, UiKit.gapEnd(activity, 6));

                Button openCont = UiKit.button(activity, p, "管理容器", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                openCont.setOnClickListener(v -> { if (serviceCb != null) serviceCb.openContainersTab(); });
                btns.addView(openCont);
            } else {
                Button hcDeb = UiKit.button(activity, p, "只读健康检查", UiKit.BtnStyle.SECONDARY, true);
                hcDeb.setOnClickListener(v -> bg.execute(() -> {
                    lastDebianSnap = EnvironmentHub.probeDebian(false, null, false, EnvironmentHub.DEFAULT_RUNNER, System.currentTimeMillis());
                    ui.post(() -> {
                        renderServicesCard();
                        Toast.makeText(activity, "Debian 状态：" + lastDebianSnap.state.label, Toast.LENGTH_SHORT).show();
                    });
                }));
                btns.addView(hcDeb);
            }
            row.addView(btns, UiKit.gapTop(activity, 6));
            servicesBox.addView(row, UiKit.gapTop(activity, 6));
        }
    }

    private void runDockerServiceAction(String cmd) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        Toast.makeText(activity, "正在执行 Docker 服务操作…", Toast.LENGTH_SHORT).show();
        bg.execute(() -> {
            try {
                PtyClient.exec(tok, cmd, 15_000, null);
                ui.postDelayed(() -> refreshNow(true), 1500);
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(activity, "操作失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void refreshHardwareTelemetryAsync() {
        bg.execute(() -> {
            // 1. Multi-source CPU platform identification (strictly read-only, preserves raw fields)
            Map<String, String> props = new LinkedHashMap<>();
            props.put("ro.board.platform", getProp("ro.board.platform"));
            props.put("ro.soc.model", getProp("ro.soc.model"));
            props.put("ro.hardware", getProp("ro.hardware"));
            props.put("Build.HARDWARE", Build.HARDWARE);
            props.put("Build.BOARD", Build.BOARD);
            String cpuinfo = readTextFile("/proc/cpuinfo", 16384);
            ResourceMonitor.CpuPlatformReport cpuRep = ResourceMonitor.analyzeCpuPlatform(props, cpuinfo);

            // 2. Per-core frequencies & host loadavg
            int cores = Runtime.getRuntime().availableProcessors();
            List<Long> freqs = new ArrayList<>();
            for (int i = 0; i < Math.min(cores, 16); i++) {
                String f = readTextFile("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq", 64).trim();
                if (f.isEmpty()) f = readTextFile("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq", 64).trim();
                try { if (!f.isEmpty()) freqs.add(Long.parseLong(f)); } catch (NumberFormatException ignored) {}
            }
            String freqSummary = ResourceMonitor.formatCpuFreqsKhz(freqs);
            String hostLoad = readTextFile("/proc/loadavg", 128).trim();
            if (hostLoad.isEmpty()) hostLoad = "受 SELinux 限制不可读";

            // 3. GPU read-only properties
            String gpuEgl = getProp("ro.hardware.egl");
            String gpuGl = getProp("ro.opengles.version");
            String gpuStr = (gpuEgl.isEmpty() ? "未暴露 EGL 名" : gpuEgl)
                    + (gpuGl.isEmpty() ? "" : (" · OpenGL ES " + gpuGl));

            // 4. Readable thermal zones
            StringBuilder rawZones = new StringBuilder();
            File tDir = new File("/sys/class/thermal");
            File[] zones = tDir.listFiles();
            if (zones != null) {
                Arrays.sort(zones, Comparator.comparing(File::getName));
                int count = 0;
                for (File z : zones) {
                    if (!z.getName().startsWith("thermal_zone") || count >= 16) continue;
                    String type = readTextFile(new File(z, "type").getAbsolutePath(), 64).trim();
                    String temp = readTextFile(new File(z, "temp").getAbsolutePath(), 64).trim();
                    if (!temp.isEmpty()) {
                        rawZones.append(z.getName()).append('|').append(type).append('|').append(temp).append('\n');
                        count++;
                    }
                }
            }
            List<ResourceMonitor.ThermalReading> thermals = ResourceMonitor.parseThermalZones(rawZones.toString());

            // 5. Network IPv4 addresses
            List<String> ips = collectActiveIps();

            // 6. Debian read-only probe (first time only unless explicitly refreshed)
            if (lastDebianSnap == null) {
                lastDebianSnap = EnvironmentHub.probeDebian(false, null, false, EnvironmentHub.DEFAULT_RUNNER, System.currentTimeMillis());
            }

            final String finalHostLoad = hostLoad;
            final String finalGpu = gpuStr;
            ui.post(() -> {
                renderCpuEvidence(cpuRep, cores, freqSummary, finalHostLoad, finalGpu);
                renderThermalAndNetwork(thermals, ips);
                renderServicesCard();
            });
        });
    }

    private void renderCpuEvidence(ResourceMonitor.CpuPlatformReport rep, int runtimeCores,
                                   String freqSummary, String hostLoad, String gpuStr) {
        if (cpuEvidenceTv == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("结论：").append(rep.summary).append("\n");
        sb.append("核心数：").append(runtimeCores).append(" 核（/proc/cpuinfo 报告 ")
          .append(rep.reportedCores > 0 ? rep.reportedCores : runtimeCores).append(" 核）")
          .append(" · 频率：").append(freqSummary).append("\n");
        sb.append("宿主负载：").append(hostLoad).append(" · GPU：").append(gpuStr).append("\n");
        sb.append("原始识别依据（保留原值，不猜测芯片型号）：");
        for (ResourceMonitor.CpuEvidence ev : rep.evidences) {
            sb.append("\n  [").append(ev.confidence.label).append("] ")
              .append(ev.source).append(" = ").append(ev.rawValue)
              .append("（").append(ev.note).append("）");
        }
        cpuEvidenceTv.setText(sb.toString());
        cpuEvidenceTv.setTextColor(rep.hasConflict ? p.WARN : p.FG);
    }

    private void renderThermalAndNetwork(List<ResourceMonitor.ThermalReading> thermals, List<String> ips) {
        if (thermalNetTv == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("电池温度：").append(lastBatTempC >= 0 ? String.format(Locale.US, "%.1f°C", lastBatTempC) : "不可读");
        if (thermals.isEmpty()) {
            sb.append("\n其他温度传感器：受 SELinux 权限限制不可直读（仅电池温度可读）");
        } else {
            sb.append("\n可读温度传感器（").append(thermals.size()).append(" 路）：");
            for (int i = 0; i < Math.min(8, thermals.size()); i++) {
                ResourceMonitor.ThermalReading tr = thermals.get(i);
                sb.append(i == 0 ? "\n  " : "  |  ")
                  .append(tr.type).append(": ").append(String.format(Locale.US, "%.1f°C", tr.tempC));
            }
        }
        sb.append("\n本机网络接口：").append(ips.isEmpty() ? "未检测到活跃 IPv4（离线）" : String.join(" / ", ips));
        sb.append("\nUML 网络模式：").append(GuestService.running
                ? (GuestService.sessionOnline ? "统一联网已开启" : "离线模式（仅本机回环）")
                : "UML 未启动");
        thermalNetTv.setText(sb.toString());
    }

    private void updateHostAndBatterySummary() {
        if (deviceSummaryTv == null) return;
        String batStr = "不可读";
        try {
            Intent bat = activity.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int temp10 = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                int plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                int voltageMv = bat.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                int pct = scale > 0 && level >= 0 ? (level * 100 / scale) : -1;
                boolean charging = plugged != 0;
                double tempC = temp10 >= 0 ? (temp10 / 10.0) : -1.0;
                double watts = -1.0;
                try {
                    BatteryManager bm = (BatteryManager) activity.getSystemService(Context.BATTERY_SERVICE);
                    if (bm != null && voltageMv > 0) {
                        int currUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                        if (currUa != Integer.MIN_VALUE && currUa != 0) {
                            watts = Math.abs(currUa) / 1_000_000.0 * (voltageMv / 1000.0);
                            if (watts > 30.0) watts = -1.0;
                        }
                    }
                } catch (RuntimeException ignored) { }
                lastBatPct = pct;
                lastBatTempC = tempC;
                lastCharging = charging;
                lastPowerWatts = watts;
                batStr = (pct >= 0 ? (pct + "%") : "?")
                        + (tempC >= 0 ? String.format(Locale.US, " · %.1f°C", tempC) : "")
                        + (charging ? "（插电充电）" : "（电池供电）")
                        + (watts >= 0 ? String.format(Locale.US, " · %.2fW", watts) : "");
            }
        } catch (RuntimeException ignored) { }

        // Android Memory & Storage
        String androidMem = "不可读";
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long totalMb = mi.totalMem / (1024L * 1024L);
                long availMb = mi.availMem / (1024L * 1024L);
                androidMem = "可用 " + availMb + " MiB / 总计 " + totalMb + " MiB";
            }
        } catch (RuntimeException ignored) { }

        long totalStorage = files.home.getTotalSpace();
        long freeStorage = files.home.getUsableSpace();
        String kernelVer = System.getProperty("os.version", "未知");
        String sysUptime = ResourceMonitor.formatUptime(SystemClock.elapsedRealtime());
        String linuxUptime = !GuestService.running ? "未运行"
                : (lastGuestSnap != null && lastGuestSnap.uptimeSec > 0
                    ? ResourceMonitor.formatUptime(lastGuestSnap.uptimeSec * 1000L)
                    : (sessionBootAtMs > 0 ? ResourceMonitor.formatUptime(System.currentTimeMillis() - sessionBootAtMs) : "启动中"));
        int allocMem = serviceCb != null ? serviceCb.getAllocatedMemMb() : 512;
        int allocCpus = serviceCb != null ? serviceCb.getAllocatedCpus() : 2;
        long bootMs = GuestService.lastBootDurationMs;
        String bootStr = bootMs > 0 ? String.format(Locale.US, "%.1fs", bootMs / 1000.0) : "尚未记录";

        StringBuilder sb = new StringBuilder();
        sb.append("设备与系统：").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
          .append("（").append(Build.DEVICE).append("） · Android ").append(Build.VERSION.RELEASE)
          .append(" (API ").append(Build.VERSION.SDK_INT).append(") · 内核 ").append(kernelVer).append("\n");
        sb.append("Android 内存：").append(androidMem)
          .append(" · Linux 分配：").append(allocCpus).append(" 核 / ").append(allocMem).append(" MiB\n");
        sb.append("存储容量：可用 ").append(GuestFiles.formatDiskSize(freeStorage))
          .append(" / 总计 ").append(GuestFiles.formatDiskSize(totalStorage))
          .append(" · UML 数据盘 ").append(GuestFiles.formatDiskSize(files.diskSize())).append("\n");
        sb.append("电池状态：").append(batStr).append("\n");
        sb.append("系统运行时长：").append(sysUptime)
          .append(" · Linux 实例运行时长：").append(linuxUptime)
          .append("（最近启动 ").append(bootStr).append("）");
        deviceSummaryTv.setText(sb.toString());
    }

    private static String getProp(String key) {
        try {
            java.lang.Process p = new ProcessBuilder("/system/bin/getprop", key).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line = br.readLine();
                p.waitFor();
                return line == null ? "" : line.trim();
            }
        } catch (Exception e) {
            return "";
        }
    }

    private static String readTextFile(String path, int maxBytes) {
        File f = new File(path);
        if (!f.canRead()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[maxBytes];
            int n = fis.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static List<String> collectActiveIps() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        out.add(nif.getName() + ":" + addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    private void recordSample(boolean running, double memPct, double load1m) {
        try {
            long now = System.currentTimeMillis();
            long upSec = (running && sessionBootAtMs > 0L) ? Math.max(1L, (now - sessionBootAtMs) / 1000L) : 0L;
            stability.append(new StabilityTracker.Point(
                    now, running, lastCharging, lastBatPct, lastBatTempC, lastPowerWatts, memPct, load1m, upSec));
        } catch (Exception ignored) { }
    }

    private static double parseLoad1m(String loadAvg) {
        if (loadAvg == null || loadAvg.trim().isEmpty()) return -1.0;
        String first = loadAvg.trim().split("\\s+")[0];
        try { return Double.parseDouble(first); } catch (NumberFormatException e) { return -1.0; }
    }

    private void refreshTrendUi() {
        bg.execute(() -> {
            List<StabilityTracker.Point> pts = stability.load();
            StabilityTracker.Summary sum = StabilityTracker.summarize(pts);
            ui.post(() -> {
                if (trendChart != null) trendChart.setPoints(pts);
                if (powerBucketTv != null) {
                    StringBuilder sb = new StringBuilder();
                    sb.append("耐力阶段：").append(sum.enduranceTier)
                      .append(" · 历史样本：").append(pts.size()).append("/").append(StabilityTracker.MAX_POINTS)
                      .append("\n").append(StabilityTracker.formatBucketLine("电池供电运行", sum.batteryRunning))
                      .append("\n").append(StabilityTracker.formatBucketLine("插电充电运行", sum.chargingRunning))
                      .append("\n").append(StabilityTracker.formatBucketLine("停机基线", sum.idle));
                    powerBucketTv.setText(sb.toString());
                }
            });
        });
    }

    private void updatePortsSummary() {
        if (portsSummaryTv == null) return;
        List<PortForwardStore.Mapping> rules = portStore.list();
        StringBuilder sb = new StringBuilder();
        sb.append("保留控制通道：127.0.0.1:39489 → :18089（")
          .append(GuestService.ptyReady ? "PTY 就绪" : "未就绪").append("）");
        for (PortForwardStore.Mapping r : rules) {
            boolean activeRule = PortForwardStore.isActiveInCurrentBoot(r);
            sb.append("\n").append(r.bindAddress()).append(":").append(r.hostPort)
              .append(" → :").append(r.guestPort)
              .append(" [").append(r.label).append("] · ")
              .append(!GuestService.running ? "已停机" : (activeRule ? "生效中" : "待重启生效"));
        }
        portsSummaryTv.setText(sb.toString());
    }

    private void renderGuestSnapshot(ResourceMonitor.GuestSnapshot snap) {
        if (guestSummaryTv != null) {
            String ts = android.text.format.DateFormat.format("HH:mm:ss", snap.collectedAtMs).toString();
            int allocMem = serviceCb != null ? serviceCb.getAllocatedMemMb() : 512;
            guestSummaryTv.setText("客体 CPU 负载 (1m/5m/15m)：" + snap.loadAvg
                    + "\n客体内存：已用 " + ResourceMonitor.formatMemMb(snap.memUsedKb)
                    + " / 实测 " + ResourceMonitor.formatMemMb(snap.memTotalKb)
                    + " (" + snap.memPercent + "%，实例分配 " + allocMem + " MiB)"
                    + "\n/persist 持久盘：" + snap.persistLine
                    + "\n客体运行时长：" + ResourceMonitor.formatUptime(snap.uptimeSec * 1000L)
                    + " · 采样时间：" + ts);
        }
        if (containersBox != null) {
            containersBox.removeAllViews();
            if (snap.containers.isEmpty()) {
                containersBox.addView(UiKit.text(activity, "当前无运行中的容器", 12, p.MUTED, false));
                return;
            }
            for (ResourceMonitor.ContainerStat cs : snap.containers) {
                TextView row = UiKit.mono(activity,
                        cs.name + "  |  CPU " + cs.cpu + "  |  MEM " + cs.mem
                                + "\n    NET " + cs.netIo + "  |  BLOCK " + cs.blockIo,
                        12, p.FG);
                containersBox.addView(row, UiKit.gapTop(activity, 6));
            }
        }
    }
}
