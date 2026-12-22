package local.u39.containers;

import android.app.Activity;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 1.6 Read-Only Resource Monitor Dashboard.
 * - Rate-limited (min 5s), background-executed, toggleable, and automatically paused
 *   when leaving the Monitor tab or backgrounding the Activity.
 */
final class MonitorUi {
    private final Activity activity;
    private final ThemePalette p;
    private final GuestFiles files;
    private final PortForwardStore portStore;
    private final ExecutorService bg;
    private final Handler ui;
    private final ResourceMonitor monitor = new ResourceMonitor();

    private TextView deviceSummaryTv;
    private TextView guestSummaryTv;
    private TextView portsSummaryTv;
    private LinearLayout containersBox;
    private Switch autoRefreshSwitch;
    private boolean active;
    private boolean autoRefresh = true;
    private volatile boolean polling;

    private final Runnable pollTicker = new Runnable() {
        @Override public void run() {
            if (!active || !autoRefresh) return;
            refreshNow(false);
            ui.postDelayed(this, ResourceMonitor.MIN_POLL_INTERVAL_MS);
        }
    };

    MonitorUi(Activity activity, ThemePalette p, GuestFiles files, PortForwardStore portStore,
              ExecutorService bg, Handler ui) {
        this.activity = activity;
        this.p = p;
        this.files = files;
        this.portStore = portStore;
        this.bg = bg;
        this.ui = ui;
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 14), UiKit.dp(activity, 20), UiKit.dp(activity, 12));
        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(UiKit.text(activity, "资源监控", 18, p.FG, true));
        titleBox.addView(UiKit.text(activity, "只读限频采样（≥5s），切出页面或关闭开关后立即停止轮询", 11, p.MUTED, false), UiKit.gapTop(activity, 2));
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
        body.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 14), UiKit.dp(activity, 20), UiKit.dp(activity, 24));

        // Card 1: Tablet Battery, Boot Duration & Recent Error
        LinearLayout devCard = UiKit.panel(activity, p);
        devCard.addView(UiKit.text(activity, "平板硬件与虚拟机状态", 15, p.FG, true));
        deviceSummaryTv = UiKit.mono(activity, "正在读取…", 12, p.MUTED);
        devCard.addView(deviceSummaryTv, UiKit.gapTop(activity, 8));
        body.addView(devCard);

        // Card 2: Guest CPU / Memory / /persist
        LinearLayout guestCard = UiKit.panel(activity, p);
        guestCard.addView(UiKit.text(activity, "客体 Linux 资源（CPU / 内存 / /persist）", 15, p.FG, true));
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
        if (!GuestService.canSend()) {
            if (guestSummaryTv != null) {
                guestSummaryTv.setText("Linux 已停机 · 数据盘容量：" + GuestFiles.formatDiskSize(files.diskSize())
                        + " · 启动后将采集客体 CPU、内存与容器资源");
            }
            if (containersBox != null) {
                containersBox.removeAllViews();
                containersBox.addView(UiKit.text(activity, "（Linux 未启动）", 12, p.MUTED, false));
            }
            return;
        }
        if (polling) return;
        polling = true;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            try {
                PtyClient.ExecResult res = PtyClient.exec(tok, ResourceMonitor.GUEST_SNAPSHOT_CMD, 10_000, null);
                ResourceMonitor.GuestSnapshot snap = ResourceMonitor.parseGuestSnapshot(
                        res.output, System.currentTimeMillis());
                ui.post(() -> renderGuestSnapshot(snap));
            } catch (Exception e) {
                ui.post(() -> {
                    if (guestSummaryTv != null) guestSummaryTv.setText("客体资源采样失败：" + e.getMessage());
                });
            } finally {
                polling = false;
            }
        });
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
                int pct = scale > 0 && level >= 0 ? (level * 100 / scale) : -1;
                batStr = (pct >= 0 ? (pct + "%") : "?")
                        + (temp10 >= 0 ? String.format(Locale.US, " · %.1f°C", temp10 / 10.0) : "");
            }
        } catch (RuntimeException ignored) { }

        long bootMs = GuestService.lastBootDurationMs;
        String bootStr = bootMs > 0 ? String.format(Locale.US, "%.1fs", bootMs / 1000.0) : "尚未记录";
        RecoveryManager.State st = new RecoveryManager(files.home, files.instanceDir).loadState();
        StringBuilder sb = new StringBuilder();
        sb.append("电池电量与温度：").append(batStr)
          .append(" · 宿主可用存储：").append(GuestFiles.formatDiskSize(files.home.getUsableSpace()))
          .append("\nLinux 状态：").append(GuestService.status)
          .append(" · 最近启动耗时：").append(bootStr)
          .append("\n上次退出：").append(RecoveryManager.reasonLabel(st.lastReason))
          .append(" · 最后事件：").append(st.lastEvent.isEmpty() ? "无" : st.lastEvent);
        deviceSummaryTv.setText(sb.toString());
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
            guestSummaryTv.setText("客体 CPU 负载 (1m/5m/15m)：" + snap.loadAvg
                    + "\n客体内存：" + ResourceMonitor.formatMemMb(snap.memUsedKb)
                    + " / " + ResourceMonitor.formatMemMb(snap.memTotalKb)
                    + " (" + snap.memPercent + "%)"
                    + "\n/persist 持久盘：" + snap.persistLine
                    + "\n采样时间：" + ts);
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
