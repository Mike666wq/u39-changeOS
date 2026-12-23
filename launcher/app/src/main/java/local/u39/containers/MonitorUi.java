package local.u39.containers;

import android.app.Activity;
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
 * 5.2 Streamlined Hardware & Service Details (embedded under unified Monitor tab):
 * - Removes 4 duplicate plain-text cards already visualized on the main Monitor Dashboard
 *   (host RAM/storage/battery text, guest load/mem text, ports text, container text).
 * - Keeps & visually upgrades the 4 unique modules:
 *   1) Unified Service Management (UML / Docker / Debian) with status badges & actions
 *   2) Thermal Sensors (colored horizontal bars) & Network Interface chips
 *   3) Long-Running Trend Chart & Charge/Discharge Power Bucket cards
 *   4) Hardware Fingerprint grid & Multi-Source CPU Platform Evidence badges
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
    private LinearLayout thermalBarsBox;
    private LinearLayout netChipsBox;
    private LinearLayout hardwareGridBox;
    private LinearLayout cpuEvidenceBox;
    private LinearLayout powerBucketsBox;
    private TextView trendMetaTv;
    private TrendChartView trendChart;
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
        titleBox.addView(UiKit.text(activity, "硬件与服务详情", 18, p.FG, true));
        titleBox.addView(UiKit.text(activity, "大盘之外的独有控制与证据：服务启停 · 温度色条 · 功耗分桶 · 平台指纹", 11, p.MUTED, false), UiKit.gapTop(activity, 2));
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

        // Card 1: Unified Service Management (UML / Docker / Debian)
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

        // Card 2: Thermal Sensors (colored bars) & Network Chips
        LinearLayout tnCard = UiKit.panel(activity, p);
        tnCard.addView(UiKit.text(activity, "温度传感器与网络接口", 15, p.FG, true));
        thermalBarsBox = new LinearLayout(activity);
        thermalBarsBox.setOrientation(LinearLayout.VERTICAL);
        tnCard.addView(thermalBarsBox, UiKit.gapTop(activity, 8));
        tnCard.addView(UiKit.divider(activity, p, false), UiKit.gapTop(activity, 10));
        netChipsBox = new LinearLayout(activity);
        netChipsBox.setOrientation(LinearLayout.HORIZONTAL);
        netChipsBox.setGravity(Gravity.CENTER_VERTICAL);
        tnCard.addView(netChipsBox, UiKit.gapTop(activity, 8));
        body.addView(tnCard, UiKit.gapTop(activity, 12));

        // Card 3: Long-Running Trend Chart & Charge/Discharge Power Bucket Cards
        LinearLayout trendCard = UiKit.panel(activity, p);
        LinearLayout trendHeader = new LinearLayout(activity);
        trendHeader.setOrientation(LinearLayout.HORIZONTAL);
        trendHeader.setGravity(Gravity.CENTER_VERTICAL);
        trendHeader.addView(UiKit.text(activity, "长期运行历史趋势与功耗分桶", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        trendMetaTv = UiKit.text(activity, "加载中…", 11, p.MUTED, false);
        trendHeader.addView(trendMetaTv, UiKit.gapEnd(activity, 10));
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
        powerBucketsBox = new LinearLayout(activity);
        powerBucketsBox.setOrientation(LinearLayout.VERTICAL);
        trendCard.addView(powerBucketsBox, UiKit.gapTop(activity, 8));
        body.addView(trendCard, UiKit.gapTop(activity, 12));
        refreshTrendUi();

        // Card 4: Hardware Fingerprint Grid & CPU Platform Multi-Source Evidence
        LinearLayout cpuCard = UiKit.panel(activity, p);
        cpuCard.addView(UiKit.text(activity, "硬件指纹与 CPU 平台多源证据", 15, p.FG, true));
        hardwareGridBox = new LinearLayout(activity);
        hardwareGridBox.setOrientation(LinearLayout.VERTICAL);
        cpuCard.addView(hardwareGridBox, UiKit.gapTop(activity, 8));
        cpuCard.addView(UiKit.divider(activity, p, false), UiKit.gapTop(activity, 10));
        cpuCard.addView(UiKit.text(activity, "原始识别依据（保留原值，不猜测芯片型号）", 12, p.MUTED, true), UiKit.gapTop(activity, 8));
        cpuEvidenceBox = new LinearLayout(activity);
        cpuEvidenceBox.setOrientation(LinearLayout.VERTICAL);
        cpuCard.addView(cpuEvidenceBox, UiKit.gapTop(activity, 6));
        body.addView(cpuCard, UiKit.gapTop(activity, 12));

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
        updateBatteryTelemetry();
        refreshHardwareTelemetryAsync();
        if (!GuestService.canSend()) {
            sessionBootAtMs = 0L;
            lastGuestSnap = null;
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
                    renderServicesCard();
                    refreshTrendUi();
                });
            } catch (Exception e) {
                ui.post(this::renderServicesCard);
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
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
            int badgeFg = st.state == ResourceMonitor.ServiceState.RUNNING ? p.ACCENT
                    : (st.state == ResourceMonitor.ServiceState.DEGRADED ? p.WARN : p.MUTED);
            row.setBackground(UiKit.roundBg(UiKit.withAlpha(badgeFg, p.dark ? 18 : 10),
                    UiKit.dp(activity, 8), UiKit.withAlpha(badgeFg, 70), UiKit.dp(activity, 1)));

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.text(activity, st.name, 14, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(UiKit.badge(activity, st.state.label, badgeFg, UiKit.withAlpha(badgeFg, 35)));
            row.addView(top);

            if (!st.detail.isEmpty()) {
                row.addView(UiKit.text(activity, st.detail, 11, p.MUTED, false), UiKit.gapTop(activity, 3));
            }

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
            row.addView(btns, UiKit.gapTop(activity, 8));
            servicesBox.addView(row, UiKit.gapTop(activity, 8));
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
            Map<String, String> props = new LinkedHashMap<>();
            props.put("ro.board.platform", getProp("ro.board.platform"));
            props.put("ro.soc.model", getProp("ro.soc.model"));
            props.put("ro.hardware", getProp("ro.hardware"));
            props.put("Build.HARDWARE", Build.HARDWARE);
            props.put("Build.BOARD", Build.BOARD);
            String cpuinfo = readTextFile("/proc/cpuinfo", 16384);
            ResourceMonitor.CpuPlatformReport cpuRep = ResourceMonitor.analyzeCpuPlatform(props, cpuinfo);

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

            String gpuEgl = getProp("ro.hardware.egl");
            String gpuGl = getProp("ro.opengles.version");
            String gpuStr = (gpuEgl.isEmpty() ? "未暴露 EGL 名" : gpuEgl)
                    + (gpuGl.isEmpty() ? "" : (" · OpenGL ES " + gpuGl));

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
            List<String> ips = collectActiveIps();

            if (lastDebianSnap == null) {
                lastDebianSnap = EnvironmentHub.probeDebian(false, null, false, EnvironmentHub.DEFAULT_RUNNER, System.currentTimeMillis());
            }

            final String finalHostLoad = hostLoad;
            final String finalGpu = gpuStr;
            ui.post(() -> {
                renderThermalBars(thermals);
                renderNetworkChips(ips);
                renderHardwareGridAndEvidence(cpuRep, cores, freqSummary, finalHostLoad, finalGpu);
                renderServicesCard();
            });
        });
    }

    private void renderThermalBars(List<ResourceMonitor.ThermalReading> thermals) {
        if (thermalBarsBox == null) return;
        thermalBarsBox.removeAllViews();
        if (lastBatTempC >= 0) {
            thermalBarsBox.addView(buildThermalBarRow("电池温度", lastBatTempC));
        } else {
            thermalBarsBox.addView(UiKit.text(activity, "电池温度：不可读", 12, p.MUTED, false));
        }
        if (thermals.isEmpty()) {
            thermalBarsBox.addView(UiKit.text(activity, "其他热区传感器：受 SELinux 限制不可直读", 11, p.MUTED, false),
                    UiKit.gapTop(activity, 4));
        } else {
            for (int i = 0; i < Math.min(6, thermals.size()); i++) {
                ResourceMonitor.ThermalReading tr = thermals.get(i);
                thermalBarsBox.addView(buildThermalBarRow(tr.type, tr.tempC), UiKit.gapTop(activity, 6));
            }
        }
    }

    private View buildThermalBarRow(String label, double tempC) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(activity, label, 12, p.FG, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        int color = tempC >= 65.0 ? p.ERROR : (tempC >= 45.0 ? p.WARN : p.ACCENT);
        head.addView(UiKit.text(activity, String.format(Locale.US, "%.1f°C", tempC), 12, color, true));
        row.addView(head);

        // Horizontal progress track (0..90°C)
        FrameLayout track = new FrameLayout(activity);
        track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, 120), UiKit.dp(activity, 4), 0, 0));
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 7));
        trackLp.topMargin = UiKit.dp(activity, 3);
        View fill = new View(activity);
        fill.setBackground(UiKit.roundBg(color, UiKit.dp(activity, 4), 0, 0));
        float frac = (float) Math.max(0.05, Math.min(1.0, tempC / 90.0));
        LinearLayout barInner = new LinearLayout(activity);
        barInner.setOrientation(LinearLayout.HORIZONTAL);
        barInner.addView(fill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, frac));
        barInner.addView(new View(activity), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(0.001f, 1f - frac)));
        track.addView(barInner, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        row.addView(track, trackLp);
        return row;
    }

    private void renderNetworkChips(List<String> ips) {
        if (netChipsBox == null) return;
        netChipsBox.removeAllViews();
        int modeColor = !GuestService.running ? p.MUTED : (GuestService.sessionOnline ? p.ACCENT : p.WARN);
        String modeLabel = !GuestService.running ? "UML 未启动"
                : (GuestService.sessionOnline ? "统一联网" : "离线回环");
        netChipsBox.addView(UiKit.badge(activity, modeLabel, modeColor, UiKit.withAlpha(modeColor, 32)),
                UiKit.gapEnd(activity, 8));
        if (ips.isEmpty()) {
            netChipsBox.addView(UiKit.badge(activity, "无活跃 IPv4", p.MUTED, UiKit.withAlpha(p.EDGE, 80)));
        } else {
            for (int i = 0; i < Math.min(3, ips.size()); i++) {
                netChipsBox.addView(UiKit.badge(activity, ips.get(i), p.FG, UiKit.withAlpha(p.EDGE, 90)),
                        UiKit.gapEnd(activity, 6));
            }
        }
    }

    private void renderHardwareGridAndEvidence(ResourceMonitor.CpuPlatformReport rep, int runtimeCores,
                                               String freqSummary, String hostLoad, String gpuStr) {
        if (hardwareGridBox != null) {
            hardwareGridBox.removeAllViews();
            String kernelVer = System.getProperty("os.version", "未知");
            String sysUptime = ResourceMonitor.formatUptime(SystemClock.elapsedRealtime());
            String linuxUptime = !GuestService.running ? "未运行"
                    : (lastGuestSnap != null && lastGuestSnap.uptimeSec > 0
                        ? ResourceMonitor.formatUptime(lastGuestSnap.uptimeSec * 1000L)
                        : (sessionBootAtMs > 0 ? ResourceMonitor.formatUptime(System.currentTimeMillis() - sessionBootAtMs) : "启动中"));
            int allocMem = serviceCb != null ? serviceCb.getAllocatedMemMb() : 512;
            int allocCpus = serviceCb != null ? serviceCb.getAllocatedCpus() : 2;
            long bootMs = GuestService.lastBootDurationMs;
            String bootStr = bootMs > 0 ? String.format(Locale.US, "%.1fs", bootMs / 1000.0) : "未记录";

            hardwareGridBox.addView(buildKvRow(
                    "设备与系统", Build.MANUFACTURER + " " + Build.MODEL + " (Android " + Build.VERSION.RELEASE + ")",
                    "内核版本", kernelVer));
            hardwareGridBox.addView(buildKvRow(
                    "CPU 结论", rep.summary,
                    "核心与频率", runtimeCores + " 核 · " + freqSummary), UiKit.gapTop(activity, 6));
            hardwareGridBox.addView(buildKvRow(
                    "GPU / EGL", gpuStr,
                    "宿主负载", hostLoad), UiKit.gapTop(activity, 6));
            hardwareGridBox.addView(buildKvRow(
                    "UML 分配规格", allocCpus + " vCPU / " + allocMem + " MiB (启动 " + bootStr + ")",
                    "运行时长", "宿主 " + sysUptime + " · UML " + linuxUptime), UiKit.gapTop(activity, 6));
        }

        if (cpuEvidenceBox != null) {
            cpuEvidenceBox.removeAllViews();
            for (ResourceMonitor.CpuEvidence ev : rep.evidences) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 6), UiKit.dp(activity, 10), UiKit.dp(activity, 6));
                row.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 45 : 30), UiKit.dp(activity, 6), 0, 0));

                int cColor = ev.confidence == ResourceMonitor.Confidence.HIGH ? p.ACCENT
                        : (ev.confidence == ResourceMonitor.Confidence.MEDIUM ? p.WARN : p.MUTED);
                row.addView(UiKit.badge(activity, ev.confidence.label, cColor, UiKit.withAlpha(cColor, 32)),
                        UiKit.gapEnd(activity, 8));
                LinearLayout info = new LinearLayout(activity);
                info.setOrientation(LinearLayout.VERTICAL);
                info.addView(UiKit.text(activity, ev.source + " = " + ev.rawValue, 12, p.FG, true));
                info.addView(UiKit.text(activity, ev.note, 10, p.MUTED, false));
                row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                cpuEvidenceBox.addView(row, UiKit.gapTop(activity, 4));
            }
        }
    }

    private View buildKvRow(String k1, String v1, String k2, String v2) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(buildKvTile(k1, v1), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(new View(activity), new LinearLayout.LayoutParams(UiKit.dp(activity, 8), 1));
        row.addView(buildKvTile(k2, v2), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private View buildKvTile(String k, String v) {
        LinearLayout tile = new LinearLayout(activity);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        tile.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 45 : 28), UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        tile.addView(UiKit.text(activity, k, 10, p.MUTED, false));
        tile.addView(UiKit.text(activity, v == null || v.isEmpty() ? "-" : v, 12, p.FG, true), UiKit.gapTop(activity, 2));
        return tile;
    }

    private void updateBatteryTelemetry() {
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
            }
        } catch (RuntimeException ignored) { }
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
                if (trendMetaTv != null) {
                    trendMetaTv.setText(sum.enduranceTier + " · " + pts.size() + "/" + StabilityTracker.MAX_POINTS + " 样本");
                }
                if (powerBucketsBox != null) {
                    powerBucketsBox.removeAllViews();
                    powerBucketsBox.addView(buildBucketCard("电池供电运行", sum.batteryRunning, p.WARN));
                    powerBucketsBox.addView(buildBucketCard("插电充电运行", sum.chargingRunning, p.ACCENT), UiKit.gapTop(activity, 6));
                    powerBucketsBox.addView(buildBucketCard("停机基线", sum.idle, p.MUTED), UiKit.gapTop(activity, 6));
                }
            });
        });
    }

    private View buildBucketCard(String label, StabilityTracker.BucketStats b, int accent) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 10), UiKit.dp(activity, 7));
        row.setBackground(UiKit.roundBg(UiKit.withAlpha(accent, p.dark ? 20 : 12),
                UiKit.dp(activity, 6), UiKit.withAlpha(accent, 65), UiKit.dp(activity, 1)));
        row.addView(UiKit.badge(activity, label, accent, UiKit.withAlpha(accent, 30)),
                UiKit.gapEnd(activity, 10));
        row.addView(UiKit.text(activity, StabilityTracker.formatBucketLine("", b).replaceFirst("^[:：\\s]+", ""), 11, p.FG, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }
}
