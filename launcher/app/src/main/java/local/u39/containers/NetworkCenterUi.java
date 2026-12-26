package local.u39.containers;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * 2.6 Network Center UI controller (dedicated sidebar tab "网络"):
 * - Service Access Hub with 3-tier port chain (Android -> Linux UML -> Docker Container)
 * - Auto port allocation, conflict detection, release, HTTP health probe, LAN off by default
 * - Docker networks list, inspect & inter-container subnet view
 * - DNS / proxy / registry mirror diagnostics & /proc/net/dev RX/TX traffic stats
 */
final class NetworkCenterUi {
    interface Host {
        PortForwardStore activePortStore();
        void onToggleEngine();
        void onOpenNetworkSettings();
    }

    private final Context ctx;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private int activeSubTab = 0; // 0=服务与端口, 1=Docker网络, 2=诊断与流量
    private Button subPortsBtn;
    private Button subDockerNetBtn;
    private Button subDiagBtn;
    private View portsPane;
    private View dockerNetPane;
    private View diagPane;

    private TextView lanBannerTv;
    private LinearLayout homeGwSlot;
    private LinearLayout remoteAdbSlot;
    private LinearLayout portsList;
    private LinearLayout dockerNetList;
    private LinearLayout trafficList;
    private TextView diagOutputTv;
    private Button dnsBtn, proxyBtn, mirrorBtn, trafficBtn;
    private final Runnable homeGwListener;
    private final Runnable remoteAdbListener;

    NetworkCenterUi(Context ctx, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.ctx = ctx;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
        this.homeGwListener = () -> ui.post(this::refreshHomeGatewayCard);
        this.remoteAdbListener = () -> ui.post(this::refreshRemoteAdbCard);
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(UiKit.headerBg(p));
        header.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 12));

        LinearLayout titleBox = new LinearLayout(ctx);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(UiKit.text(ctx, "网络中心与服务访问", 17, p.FG, true));
        titleBox.addView(UiKit.text(ctx, "三级端口链路（Android → UML → 容器）、Docker 网络与连通性诊断", 12, p.MUTED, false));
        header.addView(titleBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        subPortsBtn = UiKit.button(ctx, p, "服务与端口", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        subPortsBtn.setOnClickListener(v -> switchSubTab(0));
        header.addView(subPortsBtn, UiKit.gapEnd(ctx, 6));

        subDockerNetBtn = UiKit.button(ctx, p, "Docker 网络", UiKit.BtnStyle.SECONDARY, true);
        subDockerNetBtn.setOnClickListener(v -> switchSubTab(1));
        header.addView(subDockerNetBtn, UiKit.gapEnd(ctx, 6));

        subDiagBtn = UiKit.button(ctx, p, "诊断与流量", UiKit.BtnStyle.SECONDARY, true);
        subDiagBtn.setOnClickListener(v -> switchSubTab(2));
        header.addView(subDiagBtn, UiKit.gapEnd(ctx, 8));

        Button addPortBtn = UiKit.button(ctx, p, "+ 分配端口", UiKit.BtnStyle.PRIMARY, true);
        addPortBtn.setOnClickListener(v -> showAllocatePortDialog());
        header.addView(addPortBtn, UiKit.gapEnd(ctx, 6));

        Button refBtn = UiKit.button(ctx, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        refBtn.setOnClickListener(v -> refreshCurrentSubTab());
        header.addView(refBtn);

        page.addView(header);
        page.addView(UiKit.divider(ctx, p, false));

        // LAN security banner
        LinearLayout banner = new LinearLayout(ctx);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackgroundColor(UiKit.withAlpha(p.INFO, p.dark ? 28 : 18));
        banner.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 7), UiKit.dp(ctx, 16), UiKit.dp(ctx, 7));
        lanBannerTv = UiKit.text(ctx, "局域网访问默认关闭（所有新端口默认仅监听 127.0.0.1 本机）", 12, p.FG, false);
        banner.addView(lanBannerTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button netCfgBtn = UiKit.button(ctx, p, "联网/代理设置", UiKit.BtnStyle.SECONDARY, true);
        netCfgBtn.setOnClickListener(v -> host.onOpenNetworkSettings());
        banner.addView(netCfgBtn);
        page.addView(banner);
        page.addView(UiKit.divider(ctx, p, false));

        FrameLayout body = new FrameLayout(ctx);

        // Sub-tab 0: Services & 3-tier Ports
        ScrollView portsScroll = new ScrollView(ctx);
        portsList = new LinearLayout(ctx);
        portsList.setOrientation(LinearLayout.VERTICAL);
        portsList.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 14));
        portsScroll.addView(portsList);
        portsPane = portsScroll;
        body.addView(portsPane);

        // Sub-tab 1: Docker Networks
        ScrollView netScroll = new ScrollView(ctx);
        dockerNetList = new LinearLayout(ctx);
        dockerNetList.setOrientation(LinearLayout.VERTICAL);
        dockerNetList.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 14));
        netScroll.addView(dockerNetList);
        dockerNetPane = netScroll;
        dockerNetPane.setVisibility(View.GONE);
        body.addView(dockerNetPane);

        // Sub-tab 2: Diagnostics & Traffic
        ScrollView diagScroll = new ScrollView(ctx);
        LinearLayout diagBox = new LinearLayout(ctx);
        diagBox.setOrientation(LinearLayout.VERTICAL);
        diagBox.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 14));

        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        dnsBtn = UiKit.button(ctx, p, "DNS 测试", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        dnsBtn.setOnClickListener(v -> runGuestDiagnostic("DNS 解析测试", NetworkDiagnostics.buildDnsTestCommand("registry-1.docker.io")));
        actionRow.addView(dnsBtn, UiKit.gapEnd(ctx, 8));

        proxyBtn = UiKit.button(ctx, p, "代理检查", UiKit.BtnStyle.SECONDARY, true);
        proxyBtn.setOnClickListener(v -> runGuestDiagnostic("代理与 Daemon 配置", NetworkDiagnostics.buildProxyTestCommand()));
        actionRow.addView(proxyBtn, UiKit.gapEnd(ctx, 8));

        mirrorBtn = UiKit.button(ctx, p, "镜像源测试", UiKit.BtnStyle.SECONDARY, true);
        mirrorBtn.setOnClickListener(v -> runGuestDiagnostic("镜像源连通性测试", NetworkDiagnostics.buildMirrorTestCommand()));
        actionRow.addView(mirrorBtn, UiKit.gapEnd(ctx, 8));

        trafficBtn = UiKit.button(ctx, p, "刷新流量统计", UiKit.BtnStyle.SECONDARY, true);
        trafficBtn.setOnClickListener(v -> refreshTrafficStats());
        actionRow.addView(trafficBtn);
        diagBox.addView(actionRow, gapBottom(10));
        syncEngineState();

        diagBox.addView(UiKit.text(ctx, "Linux 客体网络流量统计（/proc/net/dev）", 13, p.FG, true), gapBottom(6));
        trafficList = new LinearLayout(ctx);
        trafficList.setOrientation(LinearLayout.VERTICAL);
        diagBox.addView(trafficList, gapBottom(12));

        diagBox.addView(UiKit.text(ctx, "诊断输出", 13, p.FG, true), gapBottom(6));
        diagOutputTv = UiKit.mono(ctx, "点击上方按钮执行 DNS、代理或镜像源连通性检查。", 12, p.terminalText);
        diagOutputTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        diagOutputTv.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 10));
        diagOutputTv.setTextIsSelectable(true);
        diagBox.addView(diagOutputTv);

        diagScroll.addView(diagBox);
        diagPane = diagScroll;
        diagPane.setVisibility(View.GONE);
        body.addView(diagPane);

        page.addView(body, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                HomeGatewayManager.shared().addListener(homeGwListener);
                RemoteAdbManager.shared().addListener(remoteAdbListener);
                RemoteAdbManager.shared().refreshStatusAsync();
                refreshHomeGatewayCard();
                refreshRemoteAdbCard();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                HomeGatewayManager.shared().removeListener(homeGwListener);
                RemoteAdbManager.shared().removeListener(remoteAdbListener);
            }
        });
        return page;
    }

    private void refreshHomeGatewayCard() {
        if (homeGwSlot == null) return;
        homeGwSlot.removeAllViews();
        homeGwSlot.addView(HomeGatewayUi.buildCard(ctx, p, ui, this::refreshHomeGatewayCard));
    }

    private void refreshRemoteAdbCard() {
        if (remoteAdbSlot == null) return;
        remoteAdbSlot.removeAllViews();
        remoteAdbSlot.addView(RemoteAdbUi.buildCard(ctx, p, ui, this::refreshRemoteAdbCard));
    }

    void switchSubTab(int sub) {
        activeSubTab = sub;
        portsPane.setVisibility(sub == 0 ? View.VISIBLE : View.GONE);
        dockerNetPane.setVisibility(sub == 1 ? View.VISIBLE : View.GONE);
        diagPane.setVisibility(sub == 2 ? View.VISIBLE : View.GONE);
        styleTab(subPortsBtn, sub == 0);
        styleTab(subDockerNetBtn, sub == 1);
        styleTab(subDiagBtn, sub == 2);
        refreshCurrentSubTab();
    }

    private void styleTab(Button b, boolean active) {
        if (b == null) return;
        b.setTextColor(active ? p.ACCENT : p.FG);
        b.setBackground(UiKit.roundBg(active ? UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 22) : p.CARD,
                UiKit.dp(ctx, 7), active ? p.ACCENT : p.EDGE, UiKit.dp(ctx, 1)));
    }

    void syncEngineState() {
        boolean vmReady = GuestService.canSend();
        UiKit.setBtnEnabled(dnsBtn, vmReady);
        UiKit.setBtnEnabled(proxyBtn, vmReady);
        UiKit.setBtnEnabled(mirrorBtn, vmReady);
        UiKit.setBtnEnabled(trafficBtn, vmReady);
    }

    void refreshCurrentSubTab() {
        syncEngineState();
        if (activeSubTab == 0) refreshPortsAndServices();
        else if (activeSubTab == 1) refreshDockerNetworks();
        else refreshTrafficStats();
    }

    void refreshPortsAndServices() {
        PortForwardStore store = host.activePortStore();
        List<PortForwardStore.Mapping> mappings = store.list();
        final String lanIp = NetworkDiagnostics.detectLanIpv4();
        int lanCount = 0;
        for (PortForwardStore.Mapping m : mappings) if (m.lanExposed && m.enabled) lanCount++;
        if (lanBannerTv != null) {
            String ipHint = lanIp.isEmpty() ? "" : (" · 本机局域网 IP：" + lanIp);
            if (lanCount == 0) {
                lanBannerTv.setText("局域网访问默认关闭：当前 " + mappings.size() + " 条规则全部仅监听 127.0.0.1 本机" + ipHint);
            } else {
                lanBannerTv.setText("注意：当前有 " + lanCount + " 条端口显式开启了局域网访问（0.0.0.0），其余仅本机" + ipHint);
            }
        }
        if (!GuestService.canSend()) {
            renderThreeTierRows(NetworkDiagnostics.buildThreeTierRows(mappings, Collections.emptyList()), false, lanIp);
            return;
        }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok,
                    "docker ps -a --format '{{.Names}}\t{{.State}}\t{{.Ports}}' 2>/dev/null", 8000, null);
            List<NetworkDiagnostics.ContainerPortBinding> bindings = NetworkDiagnostics.parseContainerPorts(r.output);
            List<NetworkDiagnostics.ThreeTierPortRow> rows = NetworkDiagnostics.buildThreeTierRows(mappings, bindings);
            ui.post(() -> renderThreeTierRows(rows, true, lanIp));
        });
    }

    private void renderThreeTierRows(List<NetworkDiagnostics.ThreeTierPortRow> rows, boolean vmRunning, String lanIp) {
        portsList.removeAllViews();
        // v11.0.0 Native Home Gateway card (EasyTier 2.6.4 + Mint Mihomo)
        homeGwSlot = new LinearLayout(ctx);
        homeGwSlot.setOrientation(LinearLayout.VERTICAL);
        refreshHomeGatewayCard();
        portsList.addView(homeGwSlot, UiKit.gapBottom(ctx, 10));
        // v11.4.0 Remote Wireless ADB card (loopback-only SSH reverse tunnel)
        remoteAdbSlot = new LinearLayout(ctx);
        remoteAdbSlot.setOrientation(LinearLayout.VERTICAL);
        refreshRemoteAdbCard();
        portsList.addView(remoteAdbSlot, UiKit.gapBottom(ctx, 10));
        // Legend card with visual 3-hop flow pills
        LinearLayout legend = makeCard();
        legend.addView(UiKit.text(ctx, "三级端口转发链路", 13, p.FG, true));
        LinearLayout legendChain = new LinearLayout(ctx);
        legendChain.setOrientation(LinearLayout.HORIZONTAL);
        legendChain.setGravity(Gravity.CENTER_VERTICAL);
        legendChain.addView(UiKit.badge(ctx, "Android 宿主机 :H", p.INFO, UiKit.withAlpha(p.INFO, 30)));
        legendChain.addView(UiKit.text(ctx, "  →  ", 12, p.MUTED, true));
        legendChain.addView(UiKit.badge(ctx, "Linux UML :G", p.ACCENT, UiKit.withAlpha(p.ACCENT, 30)));
        legendChain.addView(UiKit.text(ctx, "  →  ", 12, p.MUTED, true));
        legendChain.addView(UiKit.badge(ctx, "Docker 容器 :C", p.WARN, UiKit.withAlpha(p.WARN, 30)));
        legend.addView(legendChain, UiKit.gapTop(ctx, 6));
        legend.addView(UiKit.text(ctx, "系统保留：Android 39489 → UML 18089（PTY 控制通道，不可占用）", 11, p.MUTED, false), UiKit.gapTop(ctx, 6));
        portsList.addView(legend, gapBottom(10));

        for (NetworkDiagnostics.ThreeTierPortRow row : rows) {
            PortForwardStore.Mapping m = row.mapping;
            String statusText = PortForwardStore.runtimeStatus(m, vmRunning);
            boolean activeNow = vmRunning && PortForwardStore.isActiveInCurrentBoot(m);
            LinearLayout card = makeCard();
            if (activeNow) {
                card.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 14 : 8),
                        UiKit.dp(ctx, 10), UiKit.withAlpha(p.ACCENT, 80), UiKit.dp(ctx, 1)));
            }

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.text(ctx, m.label, 14, p.FG, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            top.addView(UiKit.badge(ctx, statusText, activeNow ? p.ACCENT : p.WARN,
                    UiKit.withAlpha(activeNow ? p.ACCENT : p.WARN, 35)), UiKit.gapEnd(ctx, 6));
            top.addView(UiKit.badge(ctx, m.lanExposed ? "局域网 0.0.0.0" : "仅本机",
                    m.lanExposed ? p.WARN : p.INFO,
                    UiKit.withAlpha(m.lanExposed ? p.WARN : p.INFO, 35)));
            card.addView(top);

            // Visual 3-hop node strip
            LinearLayout hopRow = new LinearLayout(ctx);
            hopRow.setOrientation(LinearLayout.HORIZONTAL);
            hopRow.setGravity(Gravity.CENTER_VERTICAL);
            hopRow.addView(UiKit.badge(ctx, "Android " + m.bindAddress() + ":" + m.hostPort, p.INFO, UiKit.withAlpha(p.INFO, 26)));
            hopRow.addView(UiKit.text(ctx, " → ", 12, p.MUTED, true));
            hopRow.addView(UiKit.badge(ctx, "UML :" + m.guestPort, p.ACCENT, UiKit.withAlpha(p.ACCENT, 26)));
            hopRow.addView(UiKit.text(ctx, " → ", 12, p.MUTED, true));
            boolean hasContainer = row.containerName != null && !row.containerName.isEmpty();
            String targetNode = hasContainer
                    ? (row.containerName + (row.containerPort != null && !row.containerPort.isEmpty() ? " :" + row.containerPort : ""))
                    : "未绑定容器";
            int targetColor = hasContainer ? p.WARN : p.MUTED;
            hopRow.addView(UiKit.badge(ctx, targetNode, targetColor, UiKit.withAlpha(targetColor, 26)));
            card.addView(hopRow, UiKit.gapTop(ctx, 8));

            final String lanUrl = (m.lanExposed && !lanIp.isEmpty())
                    ? NetworkDiagnostics.buildLanUrl(lanIp, m.hostPort, m.httpPath) : "";
            String entryText = "本机入口：127.0.0.1:" + m.hostPort + m.httpPath
                    + (lanUrl.isEmpty() ? "" : ("  ·  局域网：" + lanUrl))
                    + (m.projectId.isEmpty() ? "" : "  ·  项目：" + m.projectId);
            TextView probeTv = UiKit.text(ctx, entryText, 11, p.MUTED, false);
            card.addView(probeTv, UiKit.gapTop(ctx, 6));

            LinearLayout btns = new LinearLayout(ctx);
            btns.setOrientation(LinearLayout.HORIZONTAL);

            final String svcUrl = "http" + "://127.0.0.1:" + m.hostPort + m.httpPath;
            Button openBtn = UiKit.button(ctx, p, "浏览器打开", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            UiKit.setBtnEnabled(openBtn, vmRunning);
            openBtn.setOnClickListener(v -> {
                try {
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(svcUrl)));
                } catch (Exception e) {
                    Toast.makeText(ctx, "无法打开浏览器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
            btns.addView(openBtn, UiKit.gapEnd(ctx, 6));

            Button copyBtn = UiKit.button(ctx, p, lanUrl.isEmpty() ? "复制地址" : "复制局域网", UiKit.BtnStyle.SECONDARY, true);
            copyBtn.setOnClickListener(v -> {
                String target = lanUrl.isEmpty() ? svcUrl : lanUrl;
                android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("u39-svc-url", target));
                Toast.makeText(ctx, "已复制 " + target, Toast.LENGTH_SHORT).show();
            });
            btns.addView(copyBtn, UiKit.gapEnd(ctx, 6));

            if (!lanUrl.isEmpty()) {
                Button qrBtn = UiKit.button(ctx, p, "扫码访问", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                qrBtn.setOnClickListener(v -> showQrDialog(ctx, p, m.label + " · 局域网访问", lanUrl));
                btns.addView(qrBtn, UiKit.gapEnd(ctx, 6));
            }

            Button lanToggleBtn = UiKit.button(ctx, p, m.lanExposed ? "改仅本机" : "开放局域网", UiKit.BtnStyle.SECONDARY, true);
            lanToggleBtn.setOnClickListener(v -> {
                boolean nextLan = !m.lanExposed;
                String msg = nextLan
                        ? ("将端口 :" + m.hostPort + " 从 127.0.0.1 改为 0.0.0.0，允许同一 Wi-Fi 局域网内其他设备访问。\n\n注意：修改将在重启 Linux 虚拟机后生效。")
                        : ("将端口 :" + m.hostPort + " 收紧为仅本机回环 127.0.0.1，不再对局域网开放。\n\n注意：修改将在重启 Linux 虚拟机后生效。");
                new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle(nextLan ? "显式开放局域网访问？" : "收紧为仅本机访问？")
                        .setMessage(msg)
                        .setPositiveButton("确认修改", (d, w) -> {
                            try {
                                host.activePortStore().setLanExposed(m.hostPort, nextLan);
                                Toast.makeText(ctx, "已更新端口 :" + m.hostPort + " 绑定策略（重启 Linux 后生效）", Toast.LENGTH_LONG).show();
                                refreshPortsAndServices();
                            } catch (IOException e) {
                                Toast.makeText(ctx, "更新失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                            }
                        }).setNegativeButton("取消", null).show();
            });
            btns.addView(lanToggleBtn, UiKit.gapEnd(ctx, 6));

            Button probeBtn = UiKit.button(ctx, p, "HTTP 健康检查", UiKit.BtnStyle.SECONDARY, true);
            UiKit.setBtnEnabled(probeBtn, vmRunning);
            probeBtn.setOnClickListener(v -> {
                probeTv.setText("正在探测 127.0.0.1:" + m.hostPort + m.httpPath + " …");
                bg.execute(() -> {
                    PortForwardStore.ProbeResult pr = PortForwardStore.probeEndpoint(m, 3000);
                    ui.post(() -> {
                        probeTv.setText("健康检查：" + pr.summary + "  ·  入口 127.0.0.1:" + m.hostPort + m.httpPath);
                        probeTv.setTextColor(pr.healthy ? p.ACCENT : (pr.tcpOpen ? p.WARN : p.ERROR));
                    });
                });
            });
            btns.addView(probeBtn, UiKit.gapEnd(ctx, 6));

            if (m.hostPort != PortForwardStore.DEFAULT_HOST_WEB) {
                Button delBtn = UiKit.button(ctx, p, "释放端口", UiKit.BtnStyle.DANGER, true);
                delBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle("释放端口 " + m.hostPort + "？")
                        .setMessage("将移除规则「" + m.label + "」(" + m.hostPort + " → " + m.guestPort + ")，重启 Linux 后停止转发。")
                        .setPositiveButton("释放", (d, w) -> {
                            try {
                                host.activePortStore().removeByHostPort(m.hostPort);
                                Toast.makeText(ctx, "已释放端口 " + m.hostPort, Toast.LENGTH_SHORT).show();
                                refreshPortsAndServices();
                            } catch (IOException e) {
                                Toast.makeText(ctx, "释放失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                            }
                        }).setNegativeButton("取消", null).show());
                btns.addView(delBtn);
            }
            android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.addView(btns);
            card.addView(hsv, UiKit.gapTop(ctx, 8));
            portsList.addView(card, gapBottom(8));
        }
    }

    /** v6.2 Renders a crisp native QR code dialog for LAN service URLs without third-party libraries. */
    static void showQrDialog(Context ctx, ThemePalette p, String title, String url) {
        try {
            boolean[][] matrix = QrCodeEncoder.encode(url);
            int mSize = matrix.length;
            int quiet = 4;
            int scale = 10;
            int imgPx = (mSize + quiet * 2) * scale;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    imgPx, imgPx, android.graphics.Bitmap.Config.ARGB_8888);
            bmp.eraseColor(0xFFFFFFFF);
            for (int r = 0; r < mSize; r++) {
                for (int c = 0; c < mSize; c++) {
                    if (!matrix[r][c]) continue;
                    int x0 = (c + quiet) * scale;
                    int y0 = (r + quiet) * scale;
                    for (int dy = 0; dy < scale; dy++) {
                        for (int dx = 0; dx < scale; dx++) {
                            bmp.setPixel(x0 + dx, y0 + dy, 0xFF0D1117);
                        }
                    }
                }
            }
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 14), UiKit.dp(ctx, 18), UiKit.dp(ctx, 10));

            android.widget.ImageView iv = new android.widget.ImageView(ctx);
            iv.setImageBitmap(bmp);
            int viewDp = UiKit.dp(ctx, 220);
            box.addView(iv, new LinearLayout.LayoutParams(viewDp, viewDp));
            box.addView(UiKit.mono(ctx, url, 12, p.ACCENT), UiKit.gapTop(ctx, 10));
            box.addView(UiKit.text(ctx, "请确保扫码设备与本平板处于同一 Wi-Fi 局域网", 11, p.MUTED, false), UiKit.gapTop(ctx, 4));

            new AlertDialog.Builder(ctx, p.dialogTheme)
                    .setTitle(title)
                    .setView(box)
                    .setPositiveButton("复制地址", (d, w) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("u39-lan-url", url));
                        Toast.makeText(ctx, "已复制 " + url, Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Exception e) {
            Toast.makeText(ctx, "生成二维码失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showAllocatePortDialog() {
        PortForwardStore store = host.activePortStore();
        int[] pair = store.suggestNextPair();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 10), UiKit.dp(ctx, 18), UiKit.dp(ctx, 6));

        box.addView(UiKit.text(ctx, "服务名称", 12, p.FG, true));
        EditText labelEt = UiKit.input(ctx, p, "例如 Memos / Uptime Kuma", true);
        box.addView(labelEt, UiKit.gapTop(ctx, 4));

        box.addView(UiKit.text(ctx, "Android 本机端口（已自动分配空闲端口）", 12, p.FG, true), UiKit.gapTop(ctx, 8));
        EditText hostEt = UiKit.input(ctx, p, String.valueOf(pair[0]), true);
        hostEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        hostEt.setText(String.valueOf(pair[0]));
        box.addView(hostEt, UiKit.gapTop(ctx, 4));

        box.addView(UiKit.text(ctx, "Linux UML 客体端口（对应容器 -p <客体端口>:<容器端口>）", 12, p.FG, true), UiKit.gapTop(ctx, 8));
        EditText guestEt = UiKit.input(ctx, p, String.valueOf(pair[1]), true);
        guestEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        guestEt.setText(String.valueOf(pair[1]));
        box.addView(guestEt, UiKit.gapTop(ctx, 4));

        box.addView(UiKit.text(ctx, "HTTP 入口路径（默认 /）", 12, p.FG, true), UiKit.gapTop(ctx, 8));
        EditText pathEt = UiKit.input(ctx, p, "/", true);
        pathEt.setText("/");
        box.addView(pathEt, UiKit.gapTop(ctx, 4));

        CheckBox lanCb = new CheckBox(ctx);
        lanCb.setText("显式开放局域网访问（0.0.0.0，默认关闭以保障安全）");
        lanCb.setTextColor(p.WARN);
        lanCb.setChecked(false);
        box.addView(lanCb, UiKit.gapTop(ctx, 8));

        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("分配动态端口映射")
                .setView(box)
                .setPositiveButton("保存规则", (d, w) -> {
                    try {
                        int hp = Integer.parseInt(hostEt.getText().toString().trim());
                        int gp = Integer.parseInt(guestEt.getText().toString().trim());
                        String lbl = labelEt.getText().toString().trim();
                        if (lbl.isEmpty()) lbl = "服务 " + hp;
                        String err = store.addOrUpdate(hp, gp, lbl, "", pathEt.getText().toString().trim(), lanCb.isChecked());
                        if (err != null) {
                            Toast.makeText(ctx, err, Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(ctx, "已添加端口映射 " + hp + " → " + gp + "（重启 Linux 后生效）", Toast.LENGTH_LONG).show();
                            refreshPortsAndServices();
                        }
                    } catch (Exception e) {
                        Toast.makeText(ctx, "端口格式错误：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshDockerNetworks() {
        dockerNetList.removeAllViews();
        if (!GuestService.canSend()) {
            dockerNetList.addView(UiKit.emptyState(ctx, p, "Docker 引擎未启动",
                    "启动 Linux 虚拟机后可查看 Docker 网络列表、子网与容器间通信拓扑。", "启动引擎", v -> host.onToggleEngine()));
            return;
        }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok,
                    "docker network ls --format '{{.ID}}\t{{.Name}}\t{{.Driver}}\t{{.Scope}}' 2>&1", 8000, null);
            List<NetworkDiagnostics.DockerNetwork> nets = NetworkDiagnostics.parseDockerNetworks(r.output);
            ui.post(() -> renderDockerNetworks(nets, r.output));
        });
    }

    private void renderDockerNetworks(List<NetworkDiagnostics.DockerNetwork> nets, String raw) {
        dockerNetList.removeAllViews();
        if (nets.isEmpty()) {
            dockerNetList.addView(UiKit.text(ctx, "未获取到 Docker 网络：\n" + raw, 12, p.MUTED, false));
            return;
        }
        for (NetworkDiagnostics.DockerNetwork n : nets) {
            LinearLayout card = makeCard();
            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.mono(ctx, n.name, 14, p.FG),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(UiKit.badge(ctx, n.driver, p.INFO, UiKit.withAlpha(p.INFO, 35)), UiKit.gapEnd(ctx, 6));
            top.addView(UiKit.badge(ctx, n.scope, p.MUTED, UiKit.withAlpha(p.EDGE, 50)));
            card.addView(top);
            card.addView(UiKit.mono(ctx, "ID: " + n.id, 11, p.MUTED), UiKit.gapTop(ctx, 4));

            LinearLayout btns = new LinearLayout(ctx);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            Button inspBtn = UiKit.button(ctx, p, "网络详情 / 容器通信", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            inspBtn.setOnClickListener(v -> inspectDockerNetwork(n.name));
            btns.addView(inspBtn);
            card.addView(btns, UiKit.gapTop(ctx, 8));
            dockerNetList.addView(card, gapBottom(8));
        }
    }

    private void inspectDockerNetwork(String netName) {
        if (!GuestService.canSend()) return;
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            String cmd = "docker network inspect " + DockerClient.shQuote(netName)
                    + " --format '名称: {{.Name}}\n驱动: {{.Driver}}\n作用域: {{.Scope}}\n"
                    + "子网: {{range .IPAM.Config}}{{.Subnet}} (网关 {{.Gateway}}) {{end}}\n"
                    + "已接入容器:\n{{range $id, $c := .Containers}}  - {{$c.Name}} ({{$c.IPv4Address}})\n{{end}}' 2>&1";
            PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 8000, null);
            ui.post(() -> {
                TextView tv = UiKit.mono(ctx, r.output == null || r.output.trim().isEmpty() ? "(无输出)" : r.output.trim(), 12, p.FG);
                tv.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 12), UiKit.dp(ctx, 18), UiKit.dp(ctx, 12));
                tv.setTextIsSelectable(true);
                new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle("Docker 网络详情：" + netName)
                        .setView(tv)
                        .setPositiveButton("关闭", null)
                        .show();
            });
        });
    }

    private void refreshTrafficStats() {
        trafficList.removeAllViews();
        if (!GuestService.canSend()) {
            trafficList.addView(UiKit.text(ctx, "Linux 虚拟机未运行，启动后可查看 /proc/net/dev 实时流量统计。", 12, p.MUTED, false));
            return;
        }
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, "cat /proc/net/dev 2>/dev/null", 6000, null);
            List<NetworkDiagnostics.NetInterfaceStats> stats = NetworkDiagnostics.parseProcNetDev(r.output);
            ui.post(() -> {
                trafficList.removeAllViews();
                if (stats.isEmpty()) {
                    trafficList.addView(UiKit.text(ctx, "暂无网卡流量数据", 12, p.MUTED, false));
                    return;
                }
                for (NetworkDiagnostics.NetInterfaceStats s : stats) {
                    LinearLayout card = makeCard();
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.addView(UiKit.mono(ctx, s.iface, 13, p.ACCENT),
                            new LinearLayout.LayoutParams(UiKit.dp(ctx, 110), LinearLayout.LayoutParams.WRAP_CONTENT));
                    row.addView(UiKit.mono(ctx,
                            "RX " + NetworkDiagnostics.formatBytes(s.rxBytes) + " (" + s.rxPackets + " pkts)  |  "
                                    + "TX " + NetworkDiagnostics.formatBytes(s.txBytes) + " (" + s.txPackets + " pkts)",
                            12, p.FG), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    card.addView(row);
                    trafficList.addView(card, gapBottom(6));
                }
            });
        });
    }

    private void runGuestDiagnostic(String title, String cmd) {
        if (!GuestService.canSend()) {
            Toast.makeText(ctx, "请先启动 Linux 虚拟机", Toast.LENGTH_SHORT).show();
            return;
        }
        diagOutputTv.setText("正在执行 " + title + " …");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 15000, null);
            String text = "[" + title + "] (exit=" + r.exitCode + ")\n"
                    + (r.output == null || r.output.trim().isEmpty() ? "(无输出)" : r.output.trim());
            ui.post(() -> diagOutputTv.setText(text));
        });
    }

    private LinearLayout makeCard() {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 10), p.EDGE, UiKit.dp(ctx, 1)));
        c.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12));
        return c;
    }

    private LinearLayout.LayoutParams gapBottom(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(ctx, dp);
        return lp;
    }
}
