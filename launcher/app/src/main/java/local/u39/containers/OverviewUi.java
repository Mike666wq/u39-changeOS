package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 2.9 Tablet-Standalone Overview Dashboard UI.
 * Aggregates active instance, 4 KPI cards, 6 touch-friendly quick actions,
 * actionable health advisories, and installed apps / service port shortcuts.
 */
final class OverviewUi {

    interface Host {
        InstanceContext activeContext();
        GuestFiles activeFiles();
        InstalledAppStore activeAppStore();
        PortForwardStore activePortStore();
        SharedPreferences prefs();
        List<DockerClient.ContainerInfo> cachedContainers();
        List<DockerClient.ImageInfo> cachedImages();
        List<DockerClient.VolumeInfo> cachedVolumes();
        void onToggleEngine();
        void onNavigate(String targetTab);
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private TextView subtitleTv;
    private Button primaryActionBtn;
    private final TextView[] kpiValueTvs = new TextView[4];
    private final TextView[] kpiSubTvs = new TextView[4];
    private LinearLayout advisoriesBox;
    private LinearLayout servicesBox;

    OverviewUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 14), UiKit.dp(activity, 20), UiKit.dp(activity, 12));
        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(UiKit.text(activity, "总览仪表盘", 18, p.FG, true));
        subtitleTv = UiKit.text(activity, "正在汇总实例、容器、存储与稳定性状态…", 11, p.MUTED, false);
        titleBox.addView(subtitleTv, UiKit.gapTop(activity, 2));
        header.addView(titleBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button auditBtn = UiKit.button(activity, p, "全栈自检", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        auditBtn.setOnClickListener(v -> runSelfAuditDialog());
        header.addView(auditBtn, UiKit.gapEnd(activity, 8));

        Button refreshBtn = UiKit.button(activity, p, "刷新总览", UiKit.BtnStyle.SECONDARY, true);
        refreshBtn.setOnClickListener(v -> refresh());
        header.addView(refreshBtn, UiKit.gapEnd(activity, 8));

        primaryActionBtn = UiKit.button(activity, p, "启动 Linux", UiKit.BtnStyle.PRIMARY, true);
        primaryActionBtn.setOnClickListener(v -> host.onToggleEngine());
        header.addView(primaryActionBtn);
        page.addView(header);
        page.addView(UiKit.divider(activity, p, false));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 14), UiKit.dp(activity, 20), UiKit.dp(activity, 24));

        // 1. 4-Card KPI Grid (2 rows x 2 cols for comfortable landscape & portrait touch readability)
        String[] kpiTitles = {"Linux 与健康", "容器与应用", "存储与数据盘", "稳定性与功耗"};
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int idx = rowIdx * 2 + col;
                LinearLayout card = UiKit.panel(activity, p);
                card.addView(UiKit.text(activity, kpiTitles[idx], 12, p.MUTED, true));
                kpiValueTvs[idx] = UiKit.text(activity, "…", 18, p.FG, true);
                card.addView(kpiValueTvs[idx], UiKit.gapTop(activity, 6));
                kpiSubTvs[idx] = UiKit.mono(activity, "正在读取…", 11, p.MUTED);
                card.addView(kpiSubTvs[idx], UiKit.gapTop(activity, 4));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                if (col == 0) lp.setMarginEnd(UiKit.dp(activity, 10));
                row.addView(card, lp);
            }
            body.addView(row, rowIdx == 0 ? new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    : UiKit.gapTop(activity, 10));
        }

        // 2. Quick Actions Card
        LinearLayout qaCard = UiKit.panel(activity, p);
        qaCard.addView(UiKit.text(activity, "平板快捷操作台", 15, p.FG, true));
        qaCard.addView(UiKit.text(activity, "无需连接电脑，一键直达高频部署、终端、网络、文件与备份恢复入口", 11, p.MUTED, false),
                UiKit.gapTop(activity, 2));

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
                btn.setMinimumHeight(UiKit.dp(activity, 46));
                btn.setOnClickListener(v -> host.onNavigate(tab));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (c < 2) blp.setMarginEnd(UiKit.dp(activity, 8));
                aRow.addView(btn, blp);
            }
            qaCard.addView(aRow, UiKit.gapTop(activity, r == 0 ? 10 : 8));
        }
        body.addView(qaCard, UiKit.gapTop(activity, 12));

        // 3. Health Advisories Card
        LinearLayout advCard = UiKit.panel(activity, p);
        advCard.addView(UiKit.text(activity, "平台健康巡检与建议", 15, p.FG, true));
        advisoriesBox = new LinearLayout(activity);
        advisoriesBox.setOrientation(LinearLayout.VERTICAL);
        advCard.addView(advisoriesBox, UiKit.gapTop(activity, 8));
        body.addView(advCard, UiKit.gapTop(activity, 12));

        // 4. Installed Apps & Service Ports Summary Card
        LinearLayout svcCard = UiKit.panel(activity, p);
        svcCard.addView(UiKit.text(activity, "已安装应用与服务端口速览", 15, p.FG, true));
        servicesBox = new LinearLayout(activity);
        servicesBox.setOrientation(LinearLayout.VERTICAL);
        svcCard.addView(servicesBox, UiKit.gapTop(activity, 8));
        body.addView(svcCard, UiKit.gapTop(activity, 12));

        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    void refresh() {
        bg.execute(() -> {
            InstanceContext ctx = host.activeContext();
            GuestFiles f = host.activeFiles();
            InstalledAppStore appStore = host.activeAppStore();
            PortForwardStore pStore = host.activePortStore();
            SharedPreferences prefs = host.prefs();

            OverviewModel.Input in = new OverviewModel.Input();
            in.instanceId = ctx.instanceId;
            in.instanceName = ctx.displayName;
            in.cpus = ctx.cpus;
            in.memMb = ctx.memMb;
            in.webPort = ctx.webPort;
            in.diskBytes = f.diskSize();
            in.hostFreeBytes = f.home.getUsableSpace();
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
            try { in.composeProjects = f.listProjects().size(); } catch (IOException ignored) { }

            List<PortForwardStore.Mapping> ports = pStore.list();
            in.portRules = ports.size();
            int lanCnt = 0;
            for (PortForwardStore.Mapping m : ports) if (m.lanExposed) lanCnt++;
            in.lanExposedPorts = lanCnt;

            StabilityTracker tracker = new StabilityTracker(f.home);
            List<StabilityTracker.Point> pts = tracker.load();
            in.historySamples = pts.size();
            in.stability = StabilityTracker.summarize(pts);
            EnvironmentHub.HostMemorySnapshot hostMem = EnvironmentHub.readHostMemory();
            in.hostMemAvailableMb = hostMem.availableMb();
            in.hostMemTotalMb = hostMem.totalMb();

            OverviewModel.Snapshot snap = OverviewModel.build(in);
            ui.post(() -> render(ctx, snap, apps, ports));
        });
    }

    private void render(InstanceContext ctx, OverviewModel.Snapshot snap,
                        List<InstalledAppStore.AppRecord> apps, List<PortForwardStore.Mapping> ports) {
        if (subtitleTv != null) {
            subtitleTv.setText("当前活跃实例：" + ctx.displayName + " (" + ctx.instanceId + ") · "
                    + ctx.cpus + " 核 / " + ctx.memMb + " MiB · 主端口 :" + ctx.webPort);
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
        if (kpiValueTvs[0] != null) {
            kpiValueTvs[0].setText(snap.engineHeadline);
            kpiSubTvs[0].setText(snap.engineSubline);
            kpiValueTvs[1].setText(snap.workloadHeadline);
            kpiSubTvs[1].setText(snap.workloadSubline);
            kpiValueTvs[2].setText(snap.storageHeadline);
            kpiSubTvs[2].setText(snap.storageSubline);
            kpiValueTvs[3].setText(snap.stabilityHeadline);
            kpiSubTvs[3].setText(snap.stabilitySubline);
        }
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
                    else host.onNavigate(adv.targetTab);
                });
                LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                actLp.setMarginStart(UiKit.dp(activity, 8));
                row.addView(actBtn, actLp);
                advisoriesBox.addView(row, UiKit.gapTop(activity, 6));
            }
        }
        if (servicesBox != null) {
            servicesBox.removeAllViews();
            boolean vmRunning = GuestService.ready && GuestService.running && !GuestService.stopping;
            if (apps.isEmpty()) {
                servicesBox.addView(UiKit.text(activity, "当前实例尚未记录已安装应用（可通过「部署 GitHub 应用」安装）。", 12, p.MUTED, false));
            } else {
                for (InstalledAppStore.AppRecord a : apps) {
                    String line = a.displayName + " [v" + a.configVersion + "] · " + a.imageRef
                            + (a.hostPort > 0 ? (" · 平板:" + a.hostPort + " → 虚拟机:" + a.guestPort + " → 容器:" + a.containerPort) : "");
                    servicesBox.addView(UiKit.mono(activity, line, 12, p.FG), UiKit.gapTop(activity, 4));
                }
            }
            if (!ports.isEmpty()) {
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
                            activity.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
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
