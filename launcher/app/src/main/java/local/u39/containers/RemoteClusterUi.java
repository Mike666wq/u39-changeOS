package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * v9.0.0 Top-Level Server Cluster UI Controller (LAN + Public Linux Hosts):
 * - Backed by shared ClusterStateStore (100-sample StatusHistory, NetworkScope classification,
 *   PUBLIC >= 10s adaptive polling, zero bare-TCP spam on SSH ports).
 * - In-place flicker-free NodeCardHolder updates with live 52dp CPU sparkline, temp badge,
 *   Disk I/O R/W, Net RX/TX, and exact failed systemd unit warning banners.
 * - Detail drawer extracted to ClusterDetailDrawer; Host Ops / Containers / Compose / Tunnels /
 *   Snippets drawers extracted to ClusterOpsDrawer.
 */
final class RemoteClusterUi {

    interface Host {
        GuestFiles activeFiles();
        PortForwardStore activePortStore();
        InspectorDrawer drawer();
        SshCredentialVault sshCredentialVault();
        ClusterStateStore clusterStateStore();
        Arm64BuildWorkflow.BuildNode activeClusterNode();
        void onSelectClusterNode(String nodeId);
        void onOpenNodeFiles(String nodeId);
        void onOpenNodeContainers(String nodeId);
        String detectLanIp();
        void onToggleEngine();
        void onOpenSshSession(String title, String sshCmd);
        void onOpenNativeSsh(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd);
        void onOpenBuildForNode(String nodeId);
        void onOpenRegistryTab();
        void toast(String msg);
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    private TextView topoTv, topoBadgeTv;
    private Button scanBtn, addNodeBtn, batchBtn, keyBtn, autoRefBtn, pollPolicyBtn, probeAllBtn, backLocalBtn;
    private LinearLayout tagFilterBar, nodesContainer;
    private final Map<String, NodeCardHolder> cardHolders = new LinkedHashMap<>();
    private List<String> renderedOrder = new ArrayList<>();
    private TextView emptyFilterTv;

    private ClusterDetailDrawer detailDrawerInstance;
    private ClusterOpsDrawer opsDrawerInstance;
    private ClusterCompareDrawer compareDrawerInstance;

    private String activeTagFilter = ""; // "" = 全部, "__ONLINE__" = 仅在线, "__PUBLIC__" = 公网, "__LAN__" = 内网, else tag
    private int autoRefreshSec = 5; // 5 -> 3 -> 10 -> 0 (关); PUBLIC nodes auto-throttle >= 10s
    private ClusterStateStore.PollPolicy pollPolicy = ClusterStateStore.PollPolicy.ACTIVE_ONLY; // 默认仅刷新当前目标
    private boolean pageActive = false;

    private final Runnable autoRefreshTick = new Runnable() {
        @Override public void run() {
            if (!pageActive || autoRefreshSec <= 0) return;
            ClusterStateStore st = store();
            SshCredentialVault vault = host.sshCredentialVault();
            NodeExtrasStore extrasStore = nodeExtrasStore();
            String activeId = host.activeClusterNode().id;
            long now = System.currentTimeMillis();
            for (Arm64BuildWorkflow.BuildNode n : remoteNodes()) {
                ClusterStateStore.NetworkScope scope = ClusterStateStore.classifyHost(n.host);
                NodeExtrasStore.NodeExtras ex = extrasStore.get(n.id);
                if (!ClusterStateStore.isEligibleForAutoPoll(pollPolicy, n.id, activeId, scope, ex.autoPoll)) {
                    continue;
                }
                if (!st.shouldAutoPoll(n.id, scope, autoRefreshSec, now)) continue;
                ClusterNodeState.NodeRuntime rt = st.getRuntime(n.id);
                if (rt != null && (rt.connState == ClusterNodeState.ConnState.AUTH_REQUIRED
                        || rt.errorKind == ClusterNodeState.ErrorKind.AUTH_REQUIRED
                        || rt.errorKind == ClusterNodeState.ErrorKind.AUTH_FAILED)) {
                    continue;
                }
                boolean isKey = SshKeyVault.resolveAuthMode(n) == SshKeyVault.AuthMode.KEYPAIR;
                boolean alreadyUp = NativeSshManager.shared().isConnected(n.id) || (rt != null && rt.isOnline());
                boolean hasSaved = vault != null && vault.hasSavedPassword(n.id);
                if ((isKey || alreadyUp || hasSaved) && st.tryLimiter().canTry(n.id, ClusterNodeState.DEFAULT_MAX_RETRIES)) {
                    probeSingleNode(n, true);
                }
            }
            ui.postDelayed(this, 3_000L);
        }
    };

    RemoteClusterUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
    }

    private ClusterStateStore store() {
        return host.clusterStateStore();
    }

    private Arm64BuildWorkflow.NodeStore nodeStore() {
        return new Arm64BuildWorkflow.NodeStore(host.activeFiles().home);
    }

    private SnippetStore snippetStore() {
        return new SnippetStore(host.activeFiles().home);
    }

    private NodeExtrasStore nodeExtrasStore() {
        return new NodeExtrasStore(host.activeFiles().home);
    }

    private SshTunnelStore sshTunnelStore() {
        return new SshTunnelStore(host.activeFiles().home);
    }

    private ClusterOpsDrawer opsDrawer() {
        if (opsDrawerInstance == null) {
            opsDrawerInstance = new ClusterOpsDrawer(activity, p, bg, ui, new ClusterOpsDrawer.Callbacks() {
                @Override public InspectorDrawer drawer() { return host.drawer(); }
                @Override public ClusterStateStore store() { return host.clusterStateStore(); }
                @Override public Arm64BuildWorkflow.NodeStore nodeStore() { return RemoteClusterUi.this.nodeStore(); }
                @Override public SnippetStore snippetStore() { return RemoteClusterUi.this.snippetStore(); }
                @Override public SshTunnelStore sshTunnelStore() { return RemoteClusterUi.this.sshTunnelStore(); }
                @Override public void ensureAuthenticated(Arm64BuildWorkflow.BuildNode node, Runnable onOk) { ensureNodeAuthenticated(node, onOk); }
                @Override public void onOpenNativeSsh(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd) { host.onOpenNativeSsh(node, title, initialCmd); }
                @Override public void copyText(String label, String text, String okMsg) { RemoteClusterUi.this.copyText(label, text, okMsg); }
                @Override public void toast(String msg) { host.toast(msg); }
            });
        }
        return opsDrawerInstance;
    }

    private ClusterDetailDrawer detailDrawer() {
        if (detailDrawerInstance == null) {
            detailDrawerInstance = new ClusterDetailDrawer(activity, p, bg, ui, new ClusterDetailDrawer.Callbacks() {
                @Override public InspectorDrawer drawer() { return host.drawer(); }
                @Override public ClusterStateStore store() { return host.clusterStateStore(); }
                @Override public NodeExtrasStore extrasStore() { return RemoteClusterUi.this.nodeExtrasStore(); }
                @Override public void ensureAuthenticated(Arm64BuildWorkflow.BuildNode node, Runnable onOk) { ensureNodeAuthenticated(node, onOk); }
                @Override public void onOpenSsh(Arm64BuildWorkflow.BuildNode node) { ensureNodeAuthenticated(node, () -> host.onOpenNativeSsh(node, "SSH: " + node.name, "")); }
                @Override public void onOpenTmux(Arm64BuildWorkflow.BuildNode node) { openNodeTmux(node); }
                @Override public void onOpenContainers(Arm64BuildWorkflow.BuildNode node) { opsDrawer().showRemoteContainersDrawer(node); }
                @Override public void onOpenHostOps(Arm64BuildWorkflow.BuildNode node, int initialTab, String initialSvcFilter) { opsDrawer().showRemoteHostOpsDrawer(node, initialTab, initialSvcFilter); }
                @Override public void onOpenSnippets(Arm64BuildWorkflow.BuildNode node) { opsDrawer().showSnippetsAndBatchDrawer(node); }
                @Override public void onOpenFiles(String nodeId) { host.onOpenNodeFiles(nodeId); }
                @Override public void onTriggerWol(Arm64BuildWorkflow.BuildNode node, NodeExtrasStore.NodeExtras extras) { triggerWolWake(node, extras); }
                @Override public void onEditNode(Arm64BuildWorkflow.BuildNode node) { showNodeEditorDialog(node, ""); }
                @Override public void onShowPowerDialog(Arm64BuildWorkflow.BuildNode node) { showPowerControlDialog(node); }
                @Override public void onProbeNode(Arm64BuildWorkflow.BuildNode node) { probeSingleNode(node, false); }
                @Override public void onSilentProbeNode(Arm64BuildWorkflow.BuildNode node) { probeSingleNode(nOrEmpty(node), true); }
                @Override public void onServiceLogs(Arm64BuildWorkflow.BuildNode node, String unit) {
                    String rawLogs = ServerOpsToolbox.rawServiceLogsScript(unit, 80);
                    bg.execute(() -> {
                        PtyClient.ExecResult lr = NativeSshManager.shared().exec(node, rawLogs, 15000, null);
                        ui.post(() -> opsDrawer().showTextDrawer("jctl:" + unit, "journalctl · " + unit, node.name,
                                lr.output == null || lr.output.trim().isEmpty() ? "(无日志输出)" : lr.output));
                    });
                }
                @Override public void onServiceRestart(Arm64BuildWorkflow.BuildNode node, String unit, Runnable afterOk) { opsDrawer().runServiceAction(node, "restart", unit, afterOk); }
                @Override public void onServiceResetFailed(Arm64BuildWorkflow.BuildNode node, String unit, Runnable afterOk) { opsDrawer().runServiceResetFailed(node, unit, afterOk); }
            });
        }
        return detailDrawerInstance;
    }

    private ClusterCompareDrawer compareDrawer() {
        if (compareDrawerInstance == null) {
            compareDrawerInstance = new ClusterCompareDrawer(activity, p, ui, new ClusterCompareDrawer.Callbacks() {
                @Override public InspectorDrawer drawer() { return host.drawer(); }
                @Override public ClusterStateStore store() { return host.clusterStateStore(); }
                @Override public List<Arm64BuildWorkflow.BuildNode> remoteNodes() { return RemoteClusterUi.this.remoteNodes(); }
                @Override public Arm64BuildWorkflow.BuildNode activeNode() { return host.activeClusterNode(); }
                @Override public void onOpenDetail(Arm64BuildWorkflow.BuildNode node) { detailDrawer().show(node); }
                @Override public void onProbeAll() { probeAllNodes(); }
            });
        }
        return compareDrawerInstance;
    }

    private void openNodeTmux(Arm64BuildWorkflow.BuildNode n) {
        if (n == null) return;
        String tmuxCmd = ServerOpsToolbox.rawTmuxAttachOrCreateScript(ServerOpsToolbox.DEFAULT_TMUX_SESSION);
        ensureNodeAuthenticated(n, () -> host.onOpenNativeSsh(n, "TMUX: " + n.name, tmuxCmd));
    }

    private static Arm64BuildWorkflow.BuildNode nOrEmpty(Arm64BuildWorkflow.BuildNode n) {
        return n;
    }

    private String findNodeName(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return "";
        for (Arm64BuildWorkflow.BuildNode rn : remoteNodes()) {
            if (nodeId.equals(rn.id)) return rn.name;
        }
        return "";
    }

    private List<Arm64BuildWorkflow.BuildNode> remoteNodes() {
        List<Arm64BuildWorkflow.BuildNode> out = new ArrayList<>();
        for (Arm64BuildWorkflow.BuildNode n : nodeStore().listNodes()) {
            if (!n.isLocal()) out.add(n);
        }
        return out;
    }

    void probeNodeById(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return;
        for (Arm64BuildWorkflow.BuildNode n : remoteNodes()) {
            if (nodeId.equals(n.id)) {
                store().tryLimiter().reset(n.id);
                probeSingleNode(n, false);
                return;
            }
        }
    }

    void silentProbeNodeById(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return;
        for (Arm64BuildWorkflow.BuildNode n : remoteNodes()) {
            if (nodeId.equals(n.id)) {
                probeSingleNode(n, true);
                return;
            }
        }
    }

    View buildPage() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(UiKit.headerBg(p));
        header.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 14), UiKit.dp(activity, 20), UiKit.dp(activity, 10));

        header.addView(UiKit.text(activity, "服务器集群", 17, p.FG, true));
        header.addView(UiKit.text(activity,
                "统一纳管内网与公网 Linux 主机：自适应超时与轮询、实时趋势曲线、逐核 CPU、SSH 终端与批量运维",
                12, p.MUTED, false), UiKit.gapTop(activity, 2));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        scanBtn = UiKit.button(activity, p, "扫描局域网", UiKit.BtnStyle.PRIMARY, true);
        scanBtn.setOnClickListener(v -> showLanScanDrawer());
        actions.addView(scanBtn, UiKit.gapEnd(activity, 6));

        addNodeBtn = UiKit.button(activity, p, "+ 添加节点", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        addNodeBtn.setOnClickListener(v -> showNodeEditorDialog(null, ""));
        actions.addView(addNodeBtn, UiKit.gapEnd(activity, 6));

        batchBtn = UiKit.button(activity, p, "脚本与批量", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        batchBtn.setOnClickListener(v -> opsDrawer().showSnippetsAndBatchDrawer(null));
        actions.addView(batchBtn, UiKit.gapEnd(activity, 6));

        Button compareBtn = UiKit.button(activity, p, "集群对比", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        compareBtn.setOnClickListener(v -> compareDrawer().show());
        actions.addView(compareBtn, UiKit.gapEnd(activity, 6));

        keyBtn = UiKit.button(activity, p, "SSH 密钥库", UiKit.BtnStyle.SECONDARY, true);
        keyBtn.setOnClickListener(v -> showSshKeyVaultDrawer());
        actions.addView(keyBtn, UiKit.gapEnd(activity, 6));

        autoRefBtn = UiKit.button(activity, p, "自动刷新: 5s", UiKit.BtnStyle.SECONDARY, true);
        syncAutoRefreshButton();
        autoRefBtn.setOnClickListener(v -> toggleAutoRefresh());
        actions.addView(autoRefBtn, UiKit.gapEnd(activity, 6));

        pollPolicyBtn = UiKit.button(activity, p, "范围: " + pollPolicy.label, UiKit.BtnStyle.SECONDARY, true);
        syncPollPolicyButton();
        pollPolicyBtn.setOnClickListener(v -> cyclePollPolicy());
        actions.addView(pollPolicyBtn, UiKit.gapEnd(activity, 6));

        probeAllBtn = UiKit.button(activity, p, "刷新全部", UiKit.BtnStyle.SECONDARY, true);
        probeAllBtn.setOnClickListener(v -> probeAllNodes());
        actions.addView(probeAllBtn);

        header.addView(UiKit.scrollableRow(activity, actions), UiKit.gapTop(activity, 10));
        page.addView(header);
        page.addView(UiKit.divider(activity, p, false));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 24));

        LinearLayout topoCard = UiKit.panel(activity, p);
        topoCard.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        LinearLayout tr = new LinearLayout(activity);
        tr.setOrientation(LinearLayout.HORIZONTAL);
        tr.setGravity(Gravity.CENTER_VERTICAL);
        tr.addView(UiKit.text(activity, "集群总览与当前控制台目标", 13, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        topoBadgeTv = UiKit.badge(activity, "本机 UML", p.INFO, UiKit.withAlpha(p.INFO, 30));
        tr.addView(topoBadgeTv);
        topoCard.addView(tr);

        topoTv = UiKit.mono(activity, "", 11, p.MUTED);
        topoCard.addView(topoTv, UiKit.gapTop(activity, 6));

        LinearLayout topoActs = new LinearLayout(activity);
        topoActs.setOrientation(LinearLayout.HORIZONTAL);
        backLocalBtn = UiKit.button(activity, p, "切回本机 UML", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        backLocalBtn.setOnClickListener(v -> host.onSelectClusterNode(Arm64BuildWorkflow.LOCAL_NODE_ID));
        topoActs.addView(backLocalBtn, UiKit.gapEnd(activity, 8));
        Button openCurContBtn = UiKit.button(activity, p, "打开当前目标容器 →", UiKit.BtnStyle.PRIMARY, true);
        openCurContBtn.setOnClickListener(v -> host.onOpenNodeContainers(host.activeClusterNode().id));
        topoActs.addView(openCurContBtn, UiKit.gapEnd(activity, 8));
        Button keyJumpBtn = UiKit.button(activity, p, "管理 SSH 密钥库", UiKit.BtnStyle.SECONDARY, true);
        keyJumpBtn.setOnClickListener(v -> showSshKeyVaultDrawer());
        topoActs.addView(keyJumpBtn);
        topoCard.addView(UiKit.scrollableRow(activity, topoActs), UiKit.gapTop(activity, 8));
        body.addView(topoCard);

        tagFilterBar = new LinearLayout(activity);
        tagFilterBar.setOrientation(LinearLayout.HORIZONTAL);
        tagFilterBar.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(UiKit.scrollableRow(activity, tagFilterBar), UiKit.gapTop(activity, 10));

        nodesContainer = new LinearLayout(activity);
        nodesContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(nodesContainer, UiKit.gapTop(activity, 8));

        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        refreshAll();
        return page;
    }

    void syncEngineState() {
        updateTopologyBanner();
        UiKit.setBtnEnabled(keyBtn, true);
        UiKit.setBtnEnabled(batchBtn, true);
    }

    void refreshAll() {
        updateTopologyBanner();
        renderNodes();
    }

    private void updateTopologyBanner() {
        if (topoTv == null) return;
        String lanIp = safeLanIp();
        Arm64BuildWorkflow.BuildNode active = host.activeClusterNode();
        boolean remote = ClusterContext.isRemote(active);
        List<Arm64BuildWorkflow.BuildNode> remotes = remoteNodes();
        int pubCnt = 0, lanCnt = 0;
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            if (ClusterStateStore.classifyHost(n.host) == ClusterStateStore.NetworkScope.PUBLIC) pubCnt++;
            else lanCnt++;
        }
        if (topoBadgeTv != null) {
            topoBadgeTv.setText(remote ? ("受管: " + active.name) : "本机 UML");
            int col = remote ? p.ACCENT : p.SUCCESS;
            topoBadgeTv.setTextColor(col);
            topoBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(col, 30), UiKit.dp(activity, 6), 0, 0));
        }
        if (backLocalBtn != null) backLocalBtn.setVisibility(remote ? View.VISIBLE : View.GONE);
        topoTv.setText("当前控制台目标: " + active.name
                + (remote ? (" (" + active.sshUser + "@" + active.host + ":" + active.sshPort + ")") : " (127.0.0.1)")
                + "\n平板 LAN IP: " + lanIp + " · 已纳管: " + remotes.size() + " 台（内网 " + lanCnt + " · 公网 " + pubCnt + "）"
                + "\n自动轮询范围: " + pollPolicy.label + "（默认仅刷新当前目标；离开页面或后台自动暂停；公网 ≥10s 限频）。");
    }

    void setActive(boolean active) {
        pageActive = active;
        ui.removeCallbacks(autoRefreshTick);
        if (active && autoRefreshSec > 0) {
            ui.post(autoRefreshTick);
        }
    }

    private void syncAutoRefreshButton() {
        if (autoRefBtn == null) return;
        autoRefBtn.setText(autoRefreshSec > 0 ? ("自动刷新: " + autoRefreshSec + "s") : "自动刷新: 关");
        autoRefBtn.setTextColor(autoRefreshSec > 0 ? p.SUCCESS : p.FG);
    }

    private void syncPollPolicyButton() {
        if (pollPolicyBtn == null) return;
        pollPolicyBtn.setText("范围: " + pollPolicy.label);
        pollPolicyBtn.setTextColor(pollPolicy == ClusterStateStore.PollPolicy.ACTIVE_ONLY ? p.INFO
                : (pollPolicy == ClusterStateStore.PollPolicy.LAN_ONLY ? p.SUCCESS : p.WARN));
    }

    private void cyclePollPolicy() {
        pollPolicy = pollPolicy.next();
        syncPollPolicyButton();
        ui.removeCallbacks(autoRefreshTick);
        String desc;
        if (pollPolicy == ClusterStateStore.PollPolicy.ACTIVE_ONLY) desc = "仅自动刷新当前目标节点（切走后其他节点零请求）";
        else if (pollPolicy == ClusterStateStore.PollPolicy.LAN_ONLY) desc = "仅自动刷新内网节点（公网主机仅手动刷新）";
        else desc = "刷新全部未暂停节点（公网节点自动 ≥10s 限频）";
        host.toast("轮询范围：" + pollPolicy.label + " — " + desc);
        if (pageActive && autoRefreshSec > 0) ui.post(autoRefreshTick);
    }

    private void toggleAutoRefresh() {
        if (autoRefreshSec == 5) autoRefreshSec = 3;
        else if (autoRefreshSec == 3) autoRefreshSec = 10;
        else if (autoRefreshSec == 10) autoRefreshSec = 0;
        else autoRefreshSec = 5;
        ui.removeCallbacks(autoRefreshTick);
        syncAutoRefreshButton();
        if (autoRefreshSec > 0) {
            host.toast("已开启自动刷新 " + autoRefreshSec + "s（公网节点自动 ≥10s 限频）");
            if (pageActive) ui.post(autoRefreshTick);
        } else {
            host.toast("已关闭自动刷新");
        }
    }

    private void renderTagFilterBar(List<Arm64BuildWorkflow.BuildNode> remotes) {
        if (tagFilterBar == null) return;
        tagFilterBar.removeAllViews();
        Set<String> tags = new LinkedHashSet<>();
        int onlineCnt = 0, pubCnt = 0, lanCnt = 0;
        ClusterStateStore st = store();
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            tags.addAll(ClusterNodeState.extractTags(n.notes));
            ClusterNodeState.NodeRuntime rt = st.getRuntime(n.id);
            if (rt != null && rt.isOnline()) onlineCnt++;
            if (ClusterStateStore.classifyHost(n.host) == ClusterStateStore.NetworkScope.PUBLIC) pubCnt++;
            else lanCnt++;
        }
        addFilterChip("全部 (" + remotes.size() + ")", "");
        addFilterChip("仅在线 (" + onlineCnt + ")", "__ONLINE__");
        if (lanCnt > 0) addFilterChip("内网 (" + lanCnt + ")", "__LAN__");
        if (pubCnt > 0) addFilterChip("公网 (" + pubCnt + ")", "__PUBLIC__");
        for (String tag : tags) {
            addFilterChip("#" + tag, tag);
        }
    }

    private void addFilterChip(String label, String value) {
        boolean sel = value.equals(activeTagFilter);
        Button b = UiKit.button(activity, p, label, sel ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
        b.setOnClickListener(v -> {
            activeTagFilter = value;
            renderNodes();
        });
        tagFilterBar.addView(b, UiKit.gapEnd(activity, 6));
    }

    private void renderNodes() {
        if (nodesContainer == null) return;
        List<Arm64BuildWorkflow.BuildNode> remotes = remoteNodes();
        renderTagFilterBar(remotes);
        if (remotes.isEmpty()) {
            cardHolders.clear();
            renderedOrder.clear();
            nodesContainer.removeAllViews();
            LinearLayout empty = UiKit.emptyState(activity, p, "尚未纳管远程 Linux 服务器",
                    "接入内网或公网 Ubuntu、Debian、NAS 或云服务器：\n"
                            + "• 全局切换受管目标：统一管理任意节点的容器、Compose、镜像与文件\n"
                            + "• 全维度主机遥测：CPU/内存/磁盘/IO/网速/端口/容器/安全与 100 点趋势曲线\n"
                            + "• 支持局域网 /24 自动扫描（无需启动平板 UML 虚拟机）",
                    "扫描局域网 SSH 主机", v -> showLanScanDrawer());
            Button addAlt = UiKit.button(activity, p, "+ 新建 SSH 会话", UiKit.BtnStyle.SECONDARY, true);
            addAlt.setOnClickListener(v -> showNodeEditorDialog(null, ""));
            empty.addView(addAlt, UiKit.gapTop(activity, 8));
            nodesContainer.addView(empty);
            return;
        }

        List<Arm64BuildWorkflow.BuildNode> filtered = new ArrayList<>();
        List<String> newOrder = new ArrayList<>();
        ClusterStateStore st = store();
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            ClusterStateStore.NetworkScope sc = ClusterStateStore.classifyHost(n.host);
            if ("__ONLINE__".equals(activeTagFilter)) {
                ClusterNodeState.NodeRuntime rt = st.getRuntime(n.id);
                if (rt == null || !rt.isOnline()) continue;
            } else if ("__LAN__".equals(activeTagFilter)) {
                if (sc != ClusterStateStore.NetworkScope.LAN) continue;
            } else if ("__PUBLIC__".equals(activeTagFilter)) {
                if (sc != ClusterStateStore.NetworkScope.PUBLIC) continue;
            } else if (!activeTagFilter.isEmpty()) {
                if (!ClusterNodeState.extractTags(n.notes).contains(activeTagFilter)) continue;
            }
            filtered.add(n);
            newOrder.add(n.id);
        }

        if (filtered.isEmpty()) {
            cardHolders.clear();
            renderedOrder.clear();
            nodesContainer.removeAllViews();
            emptyFilterTv = UiKit.text(activity, "当前筛选条件下暂无匹配节点。", 12, p.MUTED, false);
            nodesContainer.addView(emptyFilterTv);
            return;
        }

        // In-place flicker-free update when visible node order is unchanged!
        if (newOrder.equals(renderedOrder)) {
            for (Arm64BuildWorkflow.BuildNode n : filtered) {
                NodeCardHolder h = cardHolders.get(n.id);
                if (h != null) updateNodeCardHolder(h, n);
            }
            return;
        }

        renderedOrder = newOrder;
        nodesContainer.removeAllViews();
        Map<String, NodeCardHolder> nextHolders = new LinkedHashMap<>();
        for (Arm64BuildWorkflow.BuildNode n : filtered) {
            NodeCardHolder h = cardHolders.get(n.id);
            if (h == null) h = createNodeCardHolder(n);
            nextHolders.put(n.id, h);
            updateNodeCardHolder(h, n);
            nodesContainer.addView(h.card, UiKit.gapBottom(activity, 10));
        }
        cardHolders.clear();
        cardHolders.putAll(nextHolders);
    }

    private static final class MetricBarHolder {
        final LinearLayout root;
        final TextView valTv;
        final View fill;
        final View rest;
        MetricBarHolder(LinearLayout root, TextView valTv, View fill, View rest) {
            this.root = root; this.valTv = valTv; this.fill = fill; this.rest = rest;
        }
    }

    private static final class NodeCardHolder {
        Arm64BuildWorkflow.BuildNode node;
        LinearLayout card, metBox, errBox, errActs;
        View dot;
        TextView nameTv, addrTv, curBadge, scopeBadge, manualBadge, gpuBadge, tempBadge, authBadge, statusBadge;
        MetricBarHolder cpuBar, memBar, diskBar;
        LiveTrendView cpuSpark;
        TextView summaryTv, warnTv, errTv;
        Button targetBtn, errPrimaryBtn, errSecondaryBtn;
    }

    private MetricBarHolder createMetricBarHolder(String label) {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout lr = new LinearLayout(activity);
        lr.setOrientation(LinearLayout.HORIZONTAL);
        lr.addView(UiKit.text(activity, label, 10, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView valTv = UiKit.mono(activity, "--", 10, p.MUTED);
        lr.addView(valTv);
        col.addView(lr);

        LinearLayout track = new LinearLayout(activity);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, 140), UiKit.dp(activity, 3), 0, 0));
        View fill = new View(activity);
        View rest = new View(activity);
        track.addView(fill, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 5), 0f));
        track.addView(rest, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 5), 100f));
        col.addView(track, UiKit.gapTop(activity, 4));
        return new MetricBarHolder(col, valTv, fill, rest);
    }

    private void updateMetricBar(MetricBarHolder h, String valueText, int pct) {
        int clamped = Math.max(0, Math.min(100, pct));
        int color = clamped >= 85 ? p.ERROR : (clamped >= 70 ? p.WARN : p.SUCCESS);
        h.valTv.setText(valueText);
        h.valTv.setTextColor(color);
        h.fill.setBackground(UiKit.roundBg(color, UiKit.dp(activity, 3), 0, 0));
        LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) h.fill.getLayoutParams();
        LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) h.rest.getLayoutParams();
        flp.weight = clamped;
        rlp.weight = 100 - clamped;
        h.fill.setLayoutParams(flp);
        h.rest.setLayoutParams(rlp);
    }

    private NodeCardHolder createNodeCardHolder(Arm64BuildWorkflow.BuildNode initial) {
        NodeCardHolder h = new NodeCardHolder();
        h.node = initial;
        h.card = UiKit.panel(activity, p);
        h.card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        h.dot = UiKit.dot(activity, p.MUTED, 9, 8);
        top.addView(h.dot);

        LinearLayout nameCol = new LinearLayout(activity);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        h.nameTv = UiKit.text(activity, initial.name, 15, p.FG, true);
        h.addrTv = UiKit.mono(activity, "", 11, p.MUTED);
        nameCol.addView(h.nameTv);
        nameCol.addView(h.addrTv, UiKit.gapTop(activity, 2));
        top.addView(nameCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        h.curBadge = UiKit.badge(activity, "当前受管", p.ACCENT, UiKit.withAlpha(p.ACCENT, 34));
        top.addView(h.curBadge, UiKit.gapEnd(activity, 5));
        h.scopeBadge = UiKit.badge(activity, "内网", p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 26));
        top.addView(h.scopeBadge, UiKit.gapEnd(activity, 5));
        h.manualBadge = UiKit.badge(activity, "手动", p.MUTED, UiKit.withAlpha(p.MUTED, 28));
        top.addView(h.manualBadge, UiKit.gapEnd(activity, 5));
        h.gpuBadge = UiKit.badge(activity, "", p.ACCENT, UiKit.withAlpha(p.ACCENT, 26));
        top.addView(h.gpuBadge, UiKit.gapEnd(activity, 5));
        h.tempBadge = UiKit.badge(activity, "", p.INFO, UiKit.withAlpha(p.INFO, 26));
        top.addView(h.tempBadge, UiKit.gapEnd(activity, 5));
        h.authBadge = UiKit.badge(activity, "密码", p.MUTED, UiKit.withAlpha(p.MUTED, 28));
        top.addView(h.authBadge, UiKit.gapEnd(activity, 5));
        h.statusBadge = UiKit.badge(activity, "已断开", p.MUTED, UiKit.withAlpha(p.MUTED, 28));
        top.addView(h.statusBadge);
        top.setOnClickListener(v -> detailDrawer().show(h.node));
        h.card.addView(top);

        // Live metrics + sparkline box
        h.metBox = new LinearLayout(activity);
        h.metBox.setOrientation(LinearLayout.VERTICAL);
        h.metBox.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        h.metBox.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));

        LinearLayout barRow = new LinearLayout(activity);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        h.cpuBar = createMetricBarHolder("CPU");
        h.memBar = createMetricBarHolder("内存");
        h.diskBar = createMetricBarHolder("磁盘");
        barRow.addView(h.cpuBar.root, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        barRow.addView(new View(activity), new LinearLayout.LayoutParams(UiKit.dp(activity, 10), 1));
        barRow.addView(h.memBar.root, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        barRow.addView(new View(activity), new LinearLayout.LayoutParams(UiKit.dp(activity, 10), 1));
        barRow.addView(h.diskBar.root, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        h.metBox.addView(barRow);

        h.cpuSpark = new LiveTrendView(activity, p, "CPU 趋势", "%", p.ACCENT, 0f, 100f);
        h.cpuSpark.setHeightDp(50);
        h.metBox.addView(h.cpuSpark, UiKit.gapTop(activity, 6));

        h.summaryTv = UiKit.mono(activity, "", 10, p.MUTED);
        h.metBox.addView(h.summaryTv, UiKit.gapTop(activity, 4));
        h.metBox.setOnClickListener(v -> detailDrawer().show(h.node));

        h.warnTv = UiKit.text(activity, "", 10, p.ERROR, true);
        h.warnTv.setPadding(0, UiKit.dp(activity, 4), 0, UiKit.dp(activity, 2));
        h.warnTv.setOnClickListener(v -> ensureNodeAuthenticated(h.node, () -> opsDrawer().showRemoteHostOpsDrawer(h.node, 0, "FAILED")));
        h.metBox.addView(h.warnTv, UiKit.gapTop(activity, 3));
        h.card.addView(h.metBox, UiKit.gapTop(activity, 8));

        // Error box (only visible when AUTH_REQUIRED or FAILED)
        h.errBox = new LinearLayout(activity);
        h.errBox.setOrientation(LinearLayout.VERTICAL);
        h.errBox.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        h.errTv = UiKit.text(activity, "", 11, p.ERROR, false);
        h.errBox.addView(h.errTv);
        h.errActs = new LinearLayout(activity);
        h.errActs.setOrientation(LinearLayout.HORIZONTAL);
        h.errPrimaryBtn = UiKit.button(activity, p, "重试连接", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        h.errSecondaryBtn = UiKit.button(activity, p, "可选：绑定密钥", UiKit.BtnStyle.SECONDARY, true);
        h.errActs.addView(h.errPrimaryBtn, UiKit.gapEnd(activity, 6));
        h.errActs.addView(h.errSecondaryBtn);
        h.errBox.addView(UiKit.scrollableRow(activity, h.errActs), UiKit.gapTop(activity, 6));
        h.card.addView(h.errBox, UiKit.gapTop(activity, 8));

        // Actions row
        LinearLayout acts = new LinearLayout(activity);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        h.targetBtn = UiKit.button(activity, p, "设为当前目标", UiKit.BtnStyle.PRIMARY, true);
        h.targetBtn.setOnClickListener(v -> {
            if (h.node.id.equals(host.activeClusterNode().id)) host.onOpenNodeContainers(h.node.id);
            else host.onSelectClusterNode(h.node.id);
        });
        acts.addView(h.targetBtn, UiKit.gapEnd(activity, 6));

        Button sshBtn = UiKit.button(activity, p, "SSH 终端", UiKit.BtnStyle.SECONDARY, true);
        sshBtn.setOnClickListener(v -> ensureNodeAuthenticated(h.node, () -> host.onOpenNativeSsh(h.node, "SSH: " + h.node.name, "")));
        acts.addView(sshBtn, UiKit.gapEnd(activity, 6));

        Button opsBtn = UiKit.button(activity, p, "服务 / 进程", UiKit.BtnStyle.SECONDARY, true);
        opsBtn.setOnClickListener(v -> ensureNodeAuthenticated(h.node, () -> opsDrawer().showRemoteHostOpsDrawer(h.node, 0, "ALL")));
        acts.addView(opsBtn, UiKit.gapEnd(activity, 6));

        Button filesBtn = UiKit.button(activity, p, "远程文件", UiKit.BtnStyle.SECONDARY, true);
        filesBtn.setOnClickListener(v -> host.onOpenNodeFiles(h.node.id));
        acts.addView(filesBtn, UiKit.gapEnd(activity, 6));

        Button tunBtn = UiKit.button(activity, p, "端口隧道", UiKit.BtnStyle.SECONDARY, true);
        tunBtn.setOnClickListener(v -> opsDrawer().showTunnelManagerDrawer(h.node));
        acts.addView(tunBtn, UiKit.gapEnd(activity, 6));

        Button moreBtn = UiKit.button(activity, p, "⋮", UiKit.BtnStyle.SECONDARY, true);
        moreBtn.setMinWidth(UiKit.dp(activity, 36));
        moreBtn.setMinimumWidth(UiKit.dp(activity, 36));
        moreBtn.setOnClickListener(v -> showNodeMenu(h.node));
        acts.addView(moreBtn);

        h.card.addView(UiKit.scrollableRow(activity, acts), UiKit.gapTop(activity, 10));
        return h;
    }

    private void updateNodeCardHolder(NodeCardHolder h, Arm64BuildWorkflow.BuildNode n) {
        h.node = n;
        boolean isCurrent = n.id.equals(host.activeClusterNode().id);
        ClusterStateStore st = store();
        ClusterNodeState.NodeRuntime rt = st.getRuntime(n.id);
        ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
        ClusterNodeState.ConnState cs = rt != null ? rt.connState : ClusterNodeState.ConnState.DISCONNECTED;
        ClusterStateStore.NetworkScope scope = ClusterStateStore.classifyHost(n.host);

        h.card.setBackground(isCurrent
                ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 16 : 8), UiKit.dp(activity, 12), p.ACCENT, UiKit.dp(activity, 2))
                : UiKit.roundBg(p.CARD, UiKit.dp(activity, 12), p.EDGE, UiKit.dp(activity, 1)));

        int dotColor;
        switch (cs) {
            case FINISHED:
            case CONNECTED: dotColor = p.SUCCESS; break;
            case CONNECTING:
            case LOADING: dotColor = p.INFO; break;
            case AUTH_REQUIRED: dotColor = p.WARN; break;
            case FAILED: dotColor = p.ERROR; break;
            default: dotColor = p.MUTED; break;
        }
        h.dot.setBackground(UiKit.roundBg(dotColor, UiKit.dp(activity, 9), 0, 0));
        h.nameTv.setText(n.name);
        h.nameTv.setTextColor(isCurrent ? p.ACCENT : p.FG);
        h.addrTv.setText(n.sshUser + "@" + n.host + ":" + n.sshPort + (n.notes.isEmpty() ? "" : (" · " + n.notes)));

        h.curBadge.setVisibility(isCurrent ? View.VISIBLE : View.GONE);
        int scCol = scope == ClusterStateStore.NetworkScope.PUBLIC ? p.INFO : p.SUCCESS;
        h.scopeBadge.setText(scope.label);
        h.scopeBadge.setTextColor(scCol);
        h.scopeBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(scCol, 26), UiKit.dp(activity, 6), 0, 0));

        NodeExtrasStore.NodeExtras ex = nodeExtrasStore().get(n.id);
        h.manualBadge.setVisibility(ex.autoPoll ? View.GONE : View.VISIBLE);

        if (tel != null && tel.hasGpu()) {
            h.gpuBadge.setVisibility(View.VISIBLE);
            h.gpuBadge.setText("GPU " + tel.gpuUtilPct() + "%");
        } else {
            h.gpuBadge.setVisibility(View.GONE);
        }

        if (tel != null && !tel.formatTemp().isEmpty()) {
            h.tempBadge.setVisibility(View.VISIBLE);
            int tCol = tel.tempCelsius >= 80 ? p.ERROR : (tel.tempCelsius >= 65 ? p.WARN : p.INFO);
            h.tempBadge.setText(tel.formatTemp());
            h.tempBadge.setTextColor(tCol);
            h.tempBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(tCol, 26), UiKit.dp(activity, 6), 0, 0));
        } else {
            h.tempBadge.setVisibility(View.GONE);
        }

        SshKeyVault.AuthMode authMode = SshKeyVault.resolveAuthMode(n);
        SshCredentialVault vault = host.sshCredentialVault();
        boolean hasSavedPwd = vault != null && vault.hasSavedPassword(n.id);
        String authText = authMode == SshKeyVault.AuthMode.KEYPAIR
                ? ("密钥: " + SshKeyVault.keyAliasFromPath(n.sshKeyPath))
                : (hasSavedPwd ? "密码 (已保存)" : "密码");
        int authCol = authMode == SshKeyVault.AuthMode.KEYPAIR ? p.SUCCESS : (hasSavedPwd ? p.INFO : p.MUTED);
        h.authBadge.setText(authText);
        h.authBadge.setTextColor(authCol);
        h.authBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(authCol, 26), UiKit.dp(activity, 6), 0, 0));

        String statusText = (cs == ClusterNodeState.ConnState.FINISHED && rt != null && rt.tcpLatencyMs >= 0)
                ? ("在线 " + rt.tcpLatencyMs + "ms") : cs.label;
        h.statusBadge.setText(statusText);
        h.statusBadge.setTextColor(dotColor);
        h.statusBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(dotColor, 30), UiKit.dp(activity, 6), 0, 0));

        boolean showMetrics = tel != null && (cs == ClusterNodeState.ConnState.FINISHED || cs == ClusterNodeState.ConnState.LOADING);
        h.metBox.setVisibility(showMetrics ? View.VISIBLE : View.GONE);
        if (showMetrics) {
            int cpuBarPct = (tel.cpuUsagePctPrecise > 0.0 && tel.cpuUsagePctPrecise < 1.0)
                    ? 1 : Math.max(0, tel.cpuUsagePct);
            updateMetricBar(h.cpuBar, tel.formatCpuPct(), cpuBarPct);
            updateMetricBar(h.memBar, tel.memPct() + "% · " + tel.memUsedMb + "M", tel.memPct());
            updateMetricBar(h.diskBar, tel.diskPct + "%", tel.diskPct);
            h.cpuSpark.setSamples(st.history(n.id).values(ClusterStateStore.StatusHistory.Series.CPU));

            String netSummary = tel.hasNetRate
                    ? ("↓" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netRxBps)
                            + " ↑" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.netTxBps))
                    : "↓-- ↑--";
            String ioSummary = tel.hasDiskIoRate
                    ? (" · IO R" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskReadBps)
                            + "/W" + ClusterNodeState.RichTelemetry.formatBytesPerSec(tel.diskWriteBps))
                    : "";
            String freqStr = tel.formatCpuFreq().isEmpty() ? "" : (" · " + tel.formatCpuFreq());
            String tcpStr = tel.hasTcpStats ? (" · TCP " + tel.tcpEstab) : "";
            h.summaryTv.setText(tel.osName + freqStr + " · 负载 " + tel.load1m + "/" + tel.load5m + "/" + tel.load15m
                    + " · 运行 " + tel.uptimeHuman + tcpStr + " · " + netSummary + ioSummary
                    + " · 容器 " + tel.runningContainers + "/" + tel.totalContainers);
            if (tel.failedServices > 0) {
                h.warnTv.setVisibility(View.VISIBLE);
                h.warnTv.setText(tel.failedUnitNames.isEmpty()
                        ? ("⚠ 检测到 " + tel.failedServices + " 个异常 systemd 单元（点击查看/处理）")
                        : ("⚠ 异常 systemd (" + tel.failedServices + "): " + joinStrings(tel.failedUnitNames, ", ") + "（点击查看/处理）"));
            } else {
                h.warnTv.setVisibility(View.GONE);
            }
        }

        boolean showErr = rt != null && (cs == ClusterNodeState.ConnState.AUTH_REQUIRED || cs == ClusterNodeState.ConnState.FAILED);
        h.errBox.setVisibility(showErr ? View.VISIBLE : View.GONE);
        if (showErr) {
            boolean isAuth = cs == ClusterNodeState.ConnState.AUTH_REQUIRED;
            h.errBox.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8),
                    UiKit.withAlpha(isAuth ? p.WARN : p.ERROR, 110), UiKit.dp(activity, 1)));
            h.errTv.setText(rt.errorMessage.isEmpty() ? cs.label : rt.errorMessage);
            h.errTv.setTextColor(isAuth ? p.WARN : p.ERROR);
            if (isAuth) {
                h.errPrimaryBtn.setText("输入密码解锁");
                h.errPrimaryBtn.setOnClickListener(v -> showPasswordLoginDialog(n, "", () -> probeSingleNode(n, false)));
                h.errSecondaryBtn.setVisibility(View.VISIBLE);
                h.errSecondaryBtn.setOnClickListener(v -> showSelectKeyToAuthorizeDialog(n));
            } else {
                h.errPrimaryBtn.setText("重试连接");
                h.errPrimaryBtn.setOnClickListener(v -> {
                    st.tryLimiter().reset(n.id);
                    bg.execute(() -> {
                        NativeSshManager.shared().disconnect(n.id);
                        ui.post(() -> probeSingleNode(n, false));
                    });
                });
                h.errSecondaryBtn.setVisibility(View.GONE);
            }
        }

        h.targetBtn.setText(isCurrent ? "管理容器 →" : "设为当前目标");
    }

    private void showNodeMenu(Arm64BuildWorkflow.BuildNode n) {
        NodeExtrasStore.NodeExtras extras = nodeExtrasStore().get(n.id);
        SshCredentialVault vault = host.sshCredentialVault();
        boolean hasSavedPwd = vault != null && vault.hasSavedPassword(n.id);
        List<String> menuItems = new ArrayList<>();
        menuItems.add("刷新主机遥测");
        menuItems.add("打开 Tmux 持久终端");
        menuItems.add(extras.autoPoll ? "暂停该节点自动刷新（仅手动）" : "恢复该节点自动刷新");
        menuItems.add("远程容器抽屉");
        menuItems.add("远程部署 Compose");
        if (extras.hasWol()) menuItems.add("WoL 远程唤醒");
        menuItems.add("电源管理 (重启/休眠/关机)");
        menuItems.add("可选：配置免密密钥授权…");
        if (hasSavedPwd) menuItems.add("清除已保存密码");
        menuItems.add("清除主机指纹 (known_hosts)");
        menuItems.add("断开已复用 SSH 会话");
        menuItems.add("按需：在此构建 ARM64 镜像…");
        menuItems.add("编辑节点");
        menuItems.add("移除节点");
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("节点操作 · " + n.name)
                .setItems(menuItems.toArray(new String[0]), (d, which) -> {
                    String picked = menuItems.get(which);
                    if ("刷新主机遥测".equals(picked)) ensureNodeAuthenticated(n, () -> probeSingleNode(n, false));
                    else if ("打开 Tmux 持久终端".equals(picked)) openNodeTmux(n);
                    else if ("暂停该节点自动刷新（仅手动）".equals(picked) || "恢复该节点自动刷新".equals(picked)) {
                        boolean nextVal = !extras.autoPoll;
                        try {
                            nodeExtrasStore().setAutoPoll(n.id, nextVal);
                            host.toast(nextVal ? ("已恢复 " + n.name + " 自动刷新") : ("已将 " + n.name + " 设为仅手动刷新"));
                            renderNodes();
                        } catch (IOException ex) {
                            host.toast("保存失败：" + ex.getMessage());
                        }
                    } else if ("远程容器抽屉".equals(picked)) ensureNodeAuthenticated(n, () -> opsDrawer().showRemoteContainersDrawer(n));
                    else if ("远程部署 Compose".equals(picked)) ensureNodeAuthenticated(n, () -> opsDrawer().showRemoteComposeDrawer(n));
                    else if ("WoL 远程唤醒".equals(picked)) triggerWolWake(n, extras);
                    else if ("电源管理 (重启/休眠/关机)".equals(picked)) ensureNodeAuthenticated(n, () -> showPowerControlDialog(n));
                    else if ("可选：配置免密密钥授权…".equals(picked)) showSelectKeyToAuthorizeDialog(n);
                    else if ("清除已保存密码".equals(picked)) {
                        if (vault != null) vault.clearPassword(n.id);
                        host.toast("已清除 " + n.name + " 的加密保存密码");
                        renderNodes();
                    } else if ("清除主机指纹 (known_hosts)".equals(picked)) {
                        bg.execute(() -> {
                            NativeSshManager.shared().disconnect(n.id);
                            boolean cleared = NativeSshManager.shared().clearHostKey(n.host, n.sshPort);
                            store().tryLimiter().reset(n.id);
                            ui.post(() -> host.toast(cleared
                                    ? ("已清除 " + n.host + ":" + n.sshPort + " 的主机指纹")
                                    : ("未在 known_hosts 中找到 " + n.host + ":" + n.sshPort)));
                        });
                    } else if ("断开已复用 SSH 会话".equals(picked)) closeNodeControlMaster(n);
                    else if ("按需：在此构建 ARM64 镜像…".equals(picked)) host.onOpenBuildForNode(n.id);
                    else if ("编辑节点".equals(picked)) showNodeEditorDialog(n, "");
                    else if ("移除节点".equals(picked)) confirmDeleteNode(n);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteNode(Arm64BuildWorkflow.BuildNode n) {
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("移除远程节点「" + n.name + "」？")
                .setMessage("仅移除平板端保存的连接记录与已保存凭据，不会影响远端主机上的容器或文件。")
                .setPositiveButton("移除", (d, w) -> {
                    try {
                        boolean wasActive = n.id.equals(host.activeClusterNode().id);
                        SshCredentialVault vault = host.sshCredentialVault();
                        if (vault != null) vault.clearPassword(n.id);
                        closeNodeControlMaster(n);
                        nodeStore().deleteRemoteNode(n.id);
                        nodeExtrasStore().delete(n.id);
                        nodeExtrasStore().clearJumpReferencesTo(n.id);
                        sshTunnelStore().deleteForNode(n.id);
                        store().removeNode(n.id);
                        if (wasActive) host.onSelectClusterNode(Arm64BuildWorkflow.LOCAL_NODE_ID);
                        else renderNodes();
                    } catch (IOException ex) {
                        host.toast("移除失败：" + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void probeAllNodesFromExternal() {
        probeAllNodes();
    }

    void openCompareDrawer() {
        compareDrawer().show();
    }

    void openNodeDetailById(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return;
        for (Arm64BuildWorkflow.BuildNode n : remoteNodes()) {
            if (nodeId.equalsIgnoreCase(n.id) || nodeId.equalsIgnoreCase(n.name)) {
                detailDrawer().show(n);
                return;
            }
        }
    }

    private void probeAllNodes() {
        List<Arm64BuildWorkflow.BuildNode> remotes = remoteNodes();
        if (remotes.isEmpty()) {
            host.toast("暂无远程节点，请先扫描或添加节点");
            return;
        }
        host.toast("正在并发刷新 " + remotes.size() + " 个节点状态…");
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            store().tryLimiter().reset(n.id);
            probeSingleNode(n, false);
        }
    }

    private void probeSingleNode(Arm64BuildWorkflow.BuildNode n) {
        probeSingleNode(n, false);
    }

    private void probeSingleNode(Arm64BuildWorkflow.BuildNode n, boolean silentBackground) {
        ClusterStateStore st = store();
        if (!st.tryStartProbe(n.id)) return;
        st.markPolled(n.id, System.currentTimeMillis());
        ClusterNodeState.NodeRuntime prevRt = st.getRuntime(n.id);
        ClusterNodeState.RichTelemetry prevTel = prevRt != null ? prevRt.telemetry : null;
        if (!silentBackground || prevTel == null) {
            st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                    ClusterNodeState.ConnState.CONNECTING, ClusterNodeState.ErrorKind.NONE, "",
                    prevRt != null ? prevRt.tcpLatencyMs : -1L, prevRt != null ? prevRt.lastAuthVerifiedMs : 0L, prevTel));
            ui.post(this::renderNodes);
        }

        final boolean needShortDelta = (prevTel == null || prevTel.rawCpuTotal <= 0L);
        bg.execute(() -> {
            try {
                // v9.0.0: NO bare TCP probe (avoids triggering fail2ban/MaxStartups on public hosts!)
                boolean wasConnected = NativeSshManager.shared().isConnected(n.id);
                long latencyMs = prevRt != null ? prevRt.tcpLatencyMs : -1L;
                if (!wasConnected) {
                    NativeSshManager.ConnectResult cr = NativeSshManager.shared().connect(n, null);
                    if (!cr.ok) {
                        if (cr.authRequired || cr.authFailed) {
                            st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                                    ClusterNodeState.ConnState.AUTH_REQUIRED,
                                    cr.authFailed ? ClusterNodeState.ErrorKind.AUTH_FAILED : ClusterNodeState.ErrorKind.AUTH_REQUIRED,
                                    cr.message, -1L, 0L, prevTel));
                        } else {
                            st.tryLimiter().inc(n.id);
                            st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                                    ClusterNodeState.ConnState.FAILED, ClusterNodeState.ErrorKind.NETWORK_ERROR,
                                    cr.message, -1L, 0L, prevTel));
                        }
                        ui.post(this::renderNodes);
                        return;
                    }
                    latencyMs = cr.handshakeMs;
                }
                if (!silentBackground || prevTel == null) {
                    st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                            ClusterNodeState.ConnState.LOADING, ClusterNodeState.ErrorKind.NONE, "",
                            latencyMs, System.currentTimeMillis(), prevTel));
                    ui.post(this::renderNodes);
                }

                long execStart = System.currentTimeMillis();
                PtyClient.ExecResult r = NativeSshManager.shared().exec(
                        n, ClusterNodeState.buildRawRichTelemetryScript(needShortDelta), 15000, null);
                long execElapsed = Math.max(1L, System.currentTimeMillis() - execStart - (needShortDelta ? 350L : 0L));
                if (wasConnected || latencyMs <= 0L) latencyMs = execElapsed;

                long now = System.currentTimeMillis();
                ClusterNodeState.RichTelemetry parsed = ClusterNodeState.parseRichTelemetry(r.output, prevTel, now);
                if (parsed != null) {
                    st.tryLimiter().reset(n.id);
                    st.recordTelemetry(n.id, parsed);
                    st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                            ClusterNodeState.ConnState.FINISHED, ClusterNodeState.ErrorKind.NONE, "",
                            latencyMs, now, parsed));
                } else {
                    ClusterNodeState.ErrorKind ek = ClusterNodeState.classifyError(r.exitCode, r.output);
                    if (ek == ClusterNodeState.ErrorKind.AUTH_REQUIRED || ek == ClusterNodeState.ErrorKind.AUTH_FAILED) {
                        st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                                ClusterNodeState.ConnState.AUTH_REQUIRED, ek,
                                ClusterNodeState.friendlyError(ek, r.output), latencyMs, 0L, prevTel));
                    } else {
                        st.tryLimiter().inc(n.id);
                        st.putRuntime(n.id, new ClusterNodeState.NodeRuntime(
                                ClusterNodeState.ConnState.FAILED, ek,
                                ClusterNodeState.friendlyError(ek, r.output), latencyMs, 0L, prevTel));
                    }
                }
                ui.post(this::renderNodes);
            } finally {
                st.finishProbe(n.id);
            }
        });
    }

    private void showLanScanDrawer() {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        String lanIp = host.detectLanIp();
        String prefix = LanClusterManager.deriveLanPrefix(lanIp);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        if (prefix.isEmpty()) {
            box.addView(UiKit.text(activity, "未检测到局域网私网 IPv4（当前：" + (lanIp == null ? "无" : lanIp) + "），请先连接 Wi-Fi。", 12, p.WARN, true));
            drawer.open("lan_scan", "局域网 SSH 主机扫描", "需要连接 Wi-Fi", box, null, true, null);
            return;
        }

        TextView statusTv = UiKit.text(activity, "正在从 Android 宿主扫描 " + prefix + "1–254 的 SSH (22 端口)…", 12, p.ACCENT, true);
        box.addView(statusTv);
        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(listBox, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button rescanBtn = UiKit.button(activity, p, "重新扫描", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(rescanBtn, UiKit.gapEnd(activity, 8));
        footer.addView(closeBtn);

        final String targetId = "lan_scan";
        final long sessionToken = drawer.open(targetId, "局域网 SSH 主机扫描", prefix + "0/24 :22", box, footer, true, null);

        Runnable doScan = () -> {
            statusTv.setText("正在扫描 " + prefix + "1–254 的 22 端口…（无需启动 UML）");
            statusTv.setTextColor(p.ACCENT);
            listBox.removeAllViews();
            bg.execute(() -> {
                List<LanClusterManager.DiscoveredHost> found = LanClusterManager.scanLanSshHosts(lanIp, 22, 450, bg);
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionToken, targetId)) return;
                    if (found.isEmpty()) {
                        statusTv.setText("扫描完成：未发现开放 22 端口的主机。");
                        statusTv.setTextColor(p.MUTED);
                        listBox.addView(UiKit.text(activity, "提示：若目标主机使用非 22 端口（如 2222）或未开启 sshd，可点击「+ 添加节点」手动录入。", 11, p.MUTED, false));
                        return;
                    }
                    statusTv.setText("扫描完成：发现 " + found.size() + " 台开放 SSH (22) 的主机");
                    statusTv.setTextColor(p.SUCCESS);
                    for (LanClusterManager.DiscoveredHost h : found) {
                        LinearLayout row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
                        LinearLayout col = new LinearLayout(activity);
                        col.setOrientation(LinearLayout.VERTICAL);
                        col.addView(UiKit.mono(activity, h.ip + ":" + h.port, 13, p.FG));
                        String sub = "延迟 " + h.latencyMs + "ms" + (h.hostname.isEmpty() ? "" : " · " + h.hostname);
                        col.addView(UiKit.text(activity, sub, 11, p.MUTED, false), UiKit.gapTop(activity, 2));
                        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        Button adoptBtn = UiKit.button(activity, p, "纳管此主机", UiKit.BtnStyle.PRIMARY, true);
                        adoptBtn.setOnClickListener(v -> {
                            drawer.close();
                            showNodeEditorDialog(null, h.ip);
                        });
                        row.addView(adoptBtn);
                        listBox.addView(row, UiKit.gapBottom(activity, 6));
                    }
                });
            });
        };
        rescanBtn.setOnClickListener(v -> doScan.run());
        doScan.run();
    }

    // =========================================================================
    // v8.0.0 SERVERBOX-CLASS NATIVE SSH AUTH GATE & PASSWORD LOGIN DIALOG
    // =========================================================================

    void ensureNodeAuthenticated(Arm64BuildWorkflow.BuildNode node, Runnable onAuthenticated) {
        if (node == null || node.isLocal()) {
            if (onAuthenticated != null) onAuthenticated.run();
            return;
        }
        // Fast path: live in-process JSch session already connected (0ms)
        if (NativeSshManager.shared().isConnected(node.id)) {
            if (onAuthenticated != null) onAuthenticated.run();
            return;
        }
        SshCredentialVault vault = host.sshCredentialVault();
        boolean isKeyMode = SshKeyVault.resolveAuthMode(node) == SshKeyVault.AuthMode.KEYPAIR;
        boolean hasAnyPwd = vault != null && vault.hasAnyPassword(node.id);
        if (!isKeyMode && !hasAnyPwd) {
            showPasswordLoginDialog(node, "", onAuthenticated);
            return;
        }
        bg.execute(() -> {
            NativeSshManager.ConnectResult res = NativeSshManager.shared().connect(node, null);
            ui.post(() -> {
                if (res.ok) {
                    ClusterNodeState.NodeRuntime cur = store().getRuntime(node.id);
                    store().putRuntime(node.id, new ClusterNodeState.NodeRuntime(
                            ClusterNodeState.ConnState.CONNECTED, ClusterNodeState.ErrorKind.NONE, "",
                            res.handshakeMs, System.currentTimeMillis(),
                            cur != null ? cur.telemetry : null));
                    store().tryLimiter().reset(node.id);
                    renderNodes();
                    if (onAuthenticated != null) onAuthenticated.run();
                } else if (res.authRequired || res.authFailed) {
                    showPasswordLoginDialog(node, res.message, onAuthenticated);
                } else {
                    host.toast(res.message);
                }
            });
        });
    }

    private void showPasswordLoginDialog(Arm64BuildWorkflow.BuildNode node, String errorHint, Runnable onAuthenticated) {
        SshCredentialVault vault = host.sshCredentialVault();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 6));

        box.addView(UiKit.mono(activity, node.sshUser + "@" + node.host + ":" + node.sshPort, 12, p.ACCENT));
        if (errorHint != null && !errorHint.isEmpty()) {
            TextView errTv = UiKit.text(activity, errorHint, 11, p.ERROR, true);
            box.addView(errTv, UiKit.gapTop(activity, 6));
        }

        LinearLayout pwdRow = new LinearLayout(activity);
        pwdRow.setOrientation(LinearLayout.HORIZONTAL);
        pwdRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText pwdEt = UiKit.input(activity, p, "输入 SSH 登录密码", true);
        pwdEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pwdRow.addView(pwdEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button toggleBtn = UiKit.button(activity, p, "显示", UiKit.BtnStyle.SECONDARY, true);
        final boolean[] visible = {false};
        toggleBtn.setOnClickListener(v -> {
            visible[0] = !visible[0];
            pwdEt.setInputType(visible[0]
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            pwdEt.setSelection(pwdEt.getText().length());
            toggleBtn.setText(visible[0] ? "隐藏" : "显示");
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(UiKit.dp(activity, 6));
        pwdRow.addView(toggleBtn, tlp);
        box.addView(pwdRow, UiKit.gapTop(activity, 10));

        CheckBox rememberCb = new CheckBox(activity);
        rememberCb.setText("记住密码（Android Keystore 硬件加密保存）");
        rememberCb.setTextColor(p.FG);
        rememberCb.setChecked(vault != null && vault.hasSavedPassword(node.id));
        box.addView(rememberCb, UiKit.gapTop(activity, 8));

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("SSH 密码验证 · " + node.name)
                .setView(box)
                .setPositiveButton("连接", (d, w) -> {
                    int len = pwdEt.getText().length();
                    if (len == 0) {
                        showPasswordLoginDialog(node, "密码不能为空", onAuthenticated);
                        return;
                    }
                    char[] entered = new char[len];
                    pwdEt.getText().getChars(0, len, entered, 0);
                    pwdEt.getText().clear();
                    boolean persist = rememberCb.isChecked();
                    host.toast("正在直连验证 " + node.name + " …");
                    bg.execute(() -> {
                        NativeSshManager.ConnectResult res = NativeSshManager.shared().connect(node, entered);
                        boolean saveFailed = false;
                        String saveErr = "";
                        if (res.ok && vault != null) {
                            if (persist) {
                                boolean savedOk = vault.savePersistentPassword(node.id, entered);
                                if (!savedOk) {
                                    saveFailed = true;
                                    saveErr = vault.lastError();
                                }
                            } else {
                                vault.putSessionPassword(node.id, entered);
                            }
                        }
                        java.util.Arrays.fill(entered, '\0');
                        final boolean sf = saveFailed;
                        final String se = saveErr;
                        ui.post(() -> {
                            if (res.ok) {
                                ClusterNodeState.NodeRuntime cur = store().getRuntime(node.id);
                                store().putRuntime(node.id, new ClusterNodeState.NodeRuntime(
                                        ClusterNodeState.ConnState.CONNECTED, ClusterNodeState.ErrorKind.NONE, "",
                                        res.handshakeMs, System.currentTimeMillis(),
                                        cur != null ? cur.telemetry : null));
                                store().tryLimiter().reset(node.id);
                                if (sf) {
                                    host.toast("✓ 已连接 (" + res.handshakeMs + "ms)，但保存密码失败：" + se);
                                } else {
                                    host.toast("✓ 已直连 " + node.name + " (" + res.handshakeMs + "ms)"
                                            + (persist ? " · 密码已加密保存" : ""));
                                }
                                renderNodes();
                                if (onAuthenticated != null) onAuthenticated.run();
                            } else {
                                showPasswordLoginDialog(node, res.message, onAuthenticated);
                            }
                        });
                    });
                })
                .setNeutralButton("改用密钥…", (d, w) -> showSelectKeyToAuthorizeDialog(node))
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // DRAWER: CONSENT-GATED SSH KEYPAIR VAULT (READ-ONLY ON OPEN, 1:N REUSE)
    // =========================================================================

    private void closeNodeControlMaster(Arm64BuildWorkflow.BuildNode node) {
        bg.execute(() -> {
            NativeSshManager.shared().disconnect(node.id);
            ClusterNodeState.NodeRuntime cur = store().getRuntime(node.id);
            store().putRuntime(node.id, new ClusterNodeState.NodeRuntime(
                    ClusterNodeState.ConnState.DISCONNECTED, ClusterNodeState.ErrorKind.NONE, "",
                    cur != null ? cur.tcpLatencyMs : -1L, 0L, cur != null ? cur.telemetry : null));
            ui.post(() -> {
                host.toast("已断开 " + node.name + " 的 SSH 会话");
                renderNodes();
            });
        });
    }

    private void showSelectKeyToAuthorizeDialog(Arm64BuildWorkflow.BuildNode node) {
        host.toast("正在只读扫描 SSH 密钥库…");
        bg.execute(() -> {
            List<SshKeyVault.KeyInfo> keys = NativeSshManager.shared().listManagedKeys();
            ui.post(() -> {
                if (keys.isEmpty()) {
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("当前无持久化 SSH 密钥")
                            .setMessage("系统不会自动生成公私钥。你可以继续使用默认密码登录，或前往「SSH 密钥库」在明确同意后创建/导入一套可复用的密钥对。")
                            .setPositiveButton("打开 SSH 密钥库", (d, w) -> showSshKeyVaultDrawer())
                            .setNegativeButton("继续密码登录", null)
                            .show();
                    return;
                }
                String[] labels = new String[keys.size()];
                for (int i = 0; i < keys.size(); i++) {
                    SshKeyVault.KeyInfo k = keys.get(i);
                    labels[i] = k.alias + " (" + k.keyType + ") " + (k.fingerprint.isEmpty() ? "" : k.fingerprint);
                }
                new AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle("选择已有密钥授权到 · " + node.name)
                        .setItems(labels, (d, which) -> authorizeKeyToNodeAndOfferBind(node, keys.get(which)))
                        .setNeutralButton("管理密钥库…", (d, w) -> showSshKeyVaultDrawer())
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void authorizeKeyToNodeAndOfferBind(Arm64BuildWorkflow.BuildNode node, SshKeyVault.KeyInfo key) {
        if (!key.hasPublicKey) {
            host.toast("密钥 " + key.alias + " 缺少 .pub 公钥文件，无法授权");
            return;
        }
        ensureNodeAuthenticated(node, () -> {
            host.toast("正在将已有密钥「" + key.alias + "」安装到 " + node.name + " …");
            bg.execute(() -> {
                PtyClient.ExecResult r = NativeSshManager.shared().installManagedPublicKey(node, key.alias);
                boolean ok = r.exitCode == 0 && r.output != null && r.output.contains("U39_PUBKEY_INSTALLED|");
                ui.post(() -> {
                    if (!ok) {
                        host.toast("安装公钥失败：" + (r.output == null ? "" : r.output));
                        return;
                    }
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("✓ 公钥已授权到 " + node.name)
                            .setMessage("已将复用密钥「" + key.alias + "」写入远端 ~/.ssh/authorized_keys。\n是否将该节点认证方式切换为使用此密钥（以后免输入密码）？")
                            .setPositiveButton("绑定此密钥", (d, w) -> {
                                try {
                                    nodeStore().saveRemoteNode(node.id, node.name, node.host, node.sshPort,
                                            node.sshUser, key.privatePath, node.archHint, node.supportsBuildx,
                                            node.remoteWorkDir, node.notes);
                                    refreshAll();
                                    host.toast("已将 " + node.name + " 切换为密钥「" + key.alias + "」");
                                } catch (IOException ex) {
                                    host.toast("绑定节点失败：" + ex.getMessage());
                                }
                            })
                            .setNegativeButton("暂不切换", null)
                            .show();
                });
            });
        });
    }

    private void showSshKeyVaultDrawer() {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        LinearLayout policyCard = new LinearLayout(activity);
        policyCard.setOrientation(LinearLayout.VERTICAL);
        policyCard.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        policyCard.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        policyCard.addView(UiKit.text(activity, "密钥管理原则（只读查看 · 需同意后保存）", 12, p.FG, true));
        policyCard.addView(UiKit.text(activity,
                "• 默认采用「密码登录」，SSH 密钥仅为可选项。\n"
                        + "• 打开本页面不会自动生成任何密钥。\n"
                        + "• 一套公私钥经你确认保存在宿主安全目录后，无需启动 UML 即可 1:N 复用并随时删除。",
                11, p.MUTED, false), UiKit.gapTop(activity, 3));
        box.addView(policyCard);

        final String keysPathLabel = NativeSshManager.shared().keysDir().getAbsolutePath();
        TextView statusTv = UiKit.text(activity, "正在只读扫描密钥库…", 12, p.ACCENT, true);
        box.addView(statusTv, UiKit.gapTop(activity, 10));

        LinearLayout keysListBox = new LinearLayout(activity);
        keysListBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(keysListBox, UiKit.gapTop(activity, 8));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshBtn = UiKit.button(activity, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
        Button importBtn = UiKit.button(activity, p, "+ 导入私钥", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button genBtn = UiKit.button(activity, p, "+ 生成密钥对", UiKit.BtnStyle.PRIMARY, true);
        footer.addView(refreshBtn, UiKit.gapEnd(activity, 6));
        footer.addView(importBtn, UiKit.gapEnd(activity, 6));
        footer.addView(genBtn);

        final String targetId = "ssh_key_vault";
        final long sessionToken = drawer.open(targetId, "SSH 密钥库（可选）", keysPathLabel, box, footer, true, null);

        final Runnable[] loadRef = new Runnable[1];
        loadRef[0] = () -> {
            statusTv.setText("正在只读扫描密钥库…");
            statusTv.setTextColor(p.ACCENT);
            keysListBox.removeAllViews();
            bg.execute(() -> {
                List<SshKeyVault.KeyInfo> keys = NativeSshManager.shared().listManagedKeys();
                List<Arm64BuildWorkflow.BuildNode> remotes = remoteNodes();
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionToken, targetId)) return;
                    keysListBox.removeAllViews();
                    if (keys.isEmpty()) {
                        statusTv.setText("当前未持久化保存任何 SSH 密钥对（所有节点可直接使用密码登录）");
                        statusTv.setTextColor(p.MUTED);
                        keysListBox.addView(UiKit.emptyState(activity, p, "密钥库为空",
                                "当你希望跨多台 Linux 设备免密复用时，可点击下方按钮经确认后创建或导入一套公私钥。",
                                "+ 生成新密钥对（需确认）", v -> showGenerateKeyDialog(loadRef[0])));
                        return;
                    }
                    statusTv.setText("已持久化保存 " + keys.size() + " 套公私钥对（可多设备复用）");
                    statusTv.setTextColor(p.SUCCESS);
                    for (SshKeyVault.KeyInfo k : keys) {
                        List<String> boundNames = new ArrayList<>();
                        for (Arm64BuildWorkflow.BuildNode rn : remotes) {
                            if (k.privatePath.equals(rn.sshKeyPath.trim())) boundNames.add(rn.name);
                        }
                        LinearLayout card = new LinearLayout(activity);
                        card.setOrientation(LinearLayout.VERTICAL);
                        card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

                        LinearLayout hr = new LinearLayout(activity);
                        hr.setOrientation(LinearLayout.HORIZONTAL);
                        hr.setGravity(Gravity.CENTER_VERTICAL);
                        hr.addView(UiKit.text(activity, k.alias, 14, p.FG, true),
                                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        hr.addView(UiKit.badge(activity, k.keyType.isEmpty() ? "key" : k.keyType,
                                p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(activity, 6));
                        hr.addView(UiKit.badge(activity, boundNames.isEmpty() ? "未绑定设备" : ("已绑定 " + boundNames.size() + " 台"),
                                boundNames.isEmpty() ? p.MUTED : p.SUCCESS,
                                UiKit.withAlpha(boundNames.isEmpty() ? p.MUTED : p.SUCCESS, 28)));
                        card.addView(hr);

                        if (!k.fingerprint.isEmpty()) {
                            card.addView(UiKit.mono(activity, "指纹: " + k.fingerprint, 10, p.MUTED), UiKit.gapTop(activity, 4));
                        }
                        if (!boundNames.isEmpty()) {
                            card.addView(UiKit.text(activity, "绑定节点: " + joinStrings(boundNames, ", "), 11, p.SUCCESS, false),
                                    UiKit.gapTop(activity, 3));
                        }
                        if (k.hasPublicKey && !k.publicKey.isEmpty()) {
                            TextView pubTv = UiKit.mono(activity, k.publicKey, 9, p.terminalText);
                            pubTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 6), p.EDGE, UiKit.dp(activity, 1)));
                            pubTv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
                            pubTv.setTextIsSelectable(true);
                            card.addView(pubTv, UiKit.gapTop(activity, 6));
                        }

                        LinearLayout kacts = new LinearLayout(activity);
                        kacts.setOrientation(LinearLayout.HORIZONTAL);
                        Button authDevBtn = UiKit.button(activity, p, "授权到设备…", UiKit.BtnStyle.PRIMARY, true);
                        authDevBtn.setOnClickListener(v -> showPickDeviceForKeyDialog(k));
                        kacts.addView(authDevBtn, UiKit.gapEnd(activity, 6));

                        Button copyPubBtn = UiKit.button(activity, p, "复制公钥", UiKit.BtnStyle.SECONDARY, true);
                        copyPubBtn.setOnClickListener(v -> copyText("u39-ssh-pub", k.publicKey, "已复制公钥：" + k.alias));
                        UiKit.setBtnEnabled(copyPubBtn, k.hasPublicKey && !k.publicKey.isEmpty());
                        kacts.addView(copyPubBtn, UiKit.gapEnd(activity, 6));

                        Button copyCmdBtn = UiKit.button(activity, p, "复制授权命令", UiKit.BtnStyle.SECONDARY, true);
                        copyCmdBtn.setOnClickListener(v -> copyText("u39-ssh-auth",
                                LanClusterManager.buildAuthorizeKeyOneLiner(k.publicKey), "已复制一键授权命令"));
                        UiKit.setBtnEnabled(copyCmdBtn, k.hasPublicKey && !k.publicKey.isEmpty());
                        kacts.addView(copyCmdBtn, UiKit.gapEnd(activity, 6));

                        Button delBtn = UiKit.button(activity, p, "删除公私钥", UiKit.BtnStyle.DANGER, true);
                        delBtn.setOnClickListener(v -> confirmDeleteKeypair(k, boundNames, loadRef[0]));
                        kacts.addView(delBtn);

                        card.addView(UiKit.scrollableRow(activity, kacts), UiKit.gapTop(activity, 8));
                        keysListBox.addView(card, UiKit.gapBottom(activity, 8));
                    }
                });
            });
        };

        refreshBtn.setOnClickListener(v -> loadRef[0].run());
        importBtn.setOnClickListener(v -> showImportKeyDialog(loadRef[0]));
        genBtn.setOnClickListener(v -> showGenerateKeyDialog(loadRef[0]));
        loadRef[0].run();
    }

    private void showPickDeviceForKeyDialog(SshKeyVault.KeyInfo key) {
        List<Arm64BuildWorkflow.BuildNode> remotes = remoteNodes();
        if (remotes.isEmpty()) {
            host.toast("尚未添加任何远端设备，请先扫描或添加节点");
            return;
        }
        String[] labels = new String[remotes.size()];
        for (int i = 0; i < remotes.size(); i++) {
            Arm64BuildWorkflow.BuildNode rn = remotes.get(i);
            labels[i] = rn.name + " (" + rn.sshUser + "@" + rn.host + ":" + rn.sshPort + ")";
        }
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("将密钥「" + key.alias + "」授权到设备")
                .setItems(labels, (d, which) -> authorizeKeyToNodeAndOfferBind(remotes.get(which), key))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showGenerateKeyDialog(Runnable onChanged) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 6));
        EditText aliasEt = UiKit.input(activity, p, "密钥别名（例如 u39-cluster）", true);
        aliasEt.setText("u39-cluster");
        EditText commentEt = UiKit.input(activity, p, "公钥注释（例如 u39-tablet）", true);
        commentEt.setText("u39-tablet");
        final String[] algoHolder = {"ed25519"};
        UiKit.SegmentedBar algoSeg = UiKit.segmentedControl(activity, p,
                new String[]{"Ed25519（推荐）", "RSA-4096"}, 0,
                idx -> algoHolder[0] = idx == 0 ? "ed25519" : "rsa");
        box.addView(UiKit.text(activity, "一套公私钥可复用授权给多台 Linux 主机。", 11, p.MUTED, false));
        box.addView(aliasEt, UiKit.gapTop(activity, 8));
        box.addView(algoSeg, UiKit.gapTop(activity, 8));
        box.addView(commentEt, UiKit.gapTop(activity, 8));

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("新建可复用 SSH 密钥对")
                .setView(box)
                .setPositiveButton("下一步确认", (d, w) -> {
                    String alias = aliasEt.getText().toString().trim();
                    String comment = commentEt.getText().toString().trim();
                    String cmd;
                    try {
                        cmd = SshKeyVault.buildGenerateKeypairCommand(alias, algoHolder[0], comment, true);
                    } catch (Exception ex) {
                        host.toast("参数无效：" + ex.getMessage());
                        return;
                    }
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("确认持久化保存新公私钥对？")
                            .setMessage("私钥将持久保存于宿主私有目录：\n" + alias + "（仅本应用可读）\n"
                                    + "并生成对应公钥 " + alias + ".pub。\n\n"
                                    + "无需启动 UML 虚拟机即可 1:N 授权到多台设备，随时可彻底删除。")
                            .setPositiveButton("同意并保存", (d2, w2) -> {
                                bg.execute(() -> {
                                    try {
                                        NativeSshManager.shared().generateManagedKeypair(alias, algoHolder[0], comment, true);
                                        ui.post(() -> {
                                            host.toast("✓ 已生成并保存密钥对：" + alias);
                                            if (onChanged != null) onChanged.run();
                                        });
                                    } catch (Exception ex) {
                                        ui.post(() -> host.toast("生成失败：" + ex.getMessage()));
                                    }
                                });
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showImportKeyDialog(Runnable onChanged) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 6));
        EditText aliasEt = UiKit.input(activity, p, "保存别名（例如 my-imported-key）", true);
        EditText pemEt = new EditText(activity);
        pemEt.setHint("粘贴 PEM 私钥（-----BEGIN ... PRIVATE KEY-----）");
        pemEt.setHintTextColor(p.MUTED);
        pemEt.setTextColor(p.terminalText);
        pemEt.setTypeface(Typeface.MONOSPACE);
        pemEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        pemEt.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        pemEt.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        pemEt.setMinLines(6);
        pemEt.setGravity(Gravity.TOP | Gravity.START);
        pemEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(aliasEt);
        box.addView(pemEt, UiKit.gapTop(activity, 8));

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("导入已有 SSH 私钥")
                .setView(box)
                .setPositiveButton("下一步确认", (d, w) -> {
                    String alias = aliasEt.getText().toString().trim();
                    String pem = pemEt.getText().toString();
                    String cmd;
                    try {
                        cmd = SshKeyVault.buildImportKeypairCommand(alias, pem, true);
                    } catch (Exception ex) {
                        host.toast("私钥校验失败：" + ex.getMessage());
                        return;
                    }
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("确认持久化保存导入的私钥？")
                            .setMessage("私钥将写入宿主私有密钥库（" + alias + "）并自动提取公钥 .pub。\n\n你可随时在密钥库中删除。")
                            .setPositiveButton("同意并保存", (d2, w2) -> {
                                bg.execute(() -> {
                                    try {
                                        NativeSshManager.shared().importManagedKeypair(alias, pem, true);
                                        ui.post(() -> {
                                            host.toast("✓ 已导入并保存密钥对：" + alias);
                                            if (onChanged != null) onChanged.run();
                                        });
                                    } catch (Exception ex) {
                                        ui.post(() -> host.toast("导入失败：" + ex.getMessage()));
                                    }
                                });
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteKeypair(SshKeyVault.KeyInfo key, List<String> boundNames, Runnable onChanged) {
        String bindMsg = boundNames.isEmpty()
                ? "当前没有节点绑定此密钥。"
                : ("以下节点将自动解绑并切回「密码登录」模式：\n" + joinStrings(boundNames, ", "));
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("永久删除密钥对「" + key.alias + "」？")
                .setMessage("将同时删除私钥与公钥文件：\n" + key.privatePath + "\n" + key.publicPath + "\n\n" + bindMsg)
                .setPositiveButton("确认删除", (d, w) -> {
                    bg.execute(() -> {
                        boolean ok = NativeSshManager.shared().deleteManagedKeypair(key.alias);
                        try {
                            nodeStore().unbindKeyPath(key.privatePath);
                        } catch (IOException ignored) { }
                        ui.post(() -> {
                            host.toast(ok ? ("已删除密钥对并解绑节点：" + key.alias) : ("删除失败：" + key.alias));
                            renderNodes();
                            if (onChanged != null) onChanged.run();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static String joinStrings(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    // =========================================================================
    // DRAWER: REMOTE DOCKER CONTAINERS & ACTIONS
    // =========================================================================

    private void showNodeEditorDialog(Arm64BuildWorkflow.BuildNode existing, String prefillIp) {
        ScrollView sv = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 12), UiKit.dp(activity, 18), UiKit.dp(activity, 12));

        EditText nameEt = UiKit.input(activity, p, "节点名称（如 客厅 Ubuntu 主机）", false);
        EditText hostEt = UiKit.input(activity, p, "IP 或域名（支持内网与公网）", true);
        EditText portEt = UiKit.input(activity, p, "SSH 端口（默认 22）", true);
        EditText userEt = UiKit.input(activity, p, "SSH 用户名（如 ubuntu / root）", true);
        EditText archEt = UiKit.input(activity, p, "架构（x86_64 / arm64 / unknown）", true);
        EditText workEt = UiKit.input(activity, p, "远端工作目录（默认 ~/u39-builds）", true);
        EditText notesEt = UiKit.input(activity, p, "备注与分组标签（如 #工作站 #Ubuntu）", false);
        CheckBox buildxCb = new CheckBox(activity);
        buildxCb.setText("已安装 docker buildx（支持 x86_64 跨编 ARM64）");
        buildxCb.setTextColor(p.FG);
        buildxCb.setChecked(existing == null || existing.supportsBuildx);

        final boolean initialKeyMode = existing != null && SshKeyVault.resolveAuthMode(existing) == SshKeyVault.AuthMode.KEYPAIR;
        final int[] authChoice = {initialKeyMode ? 1 : 0};
        final String[] selectedKeyPath = {initialKeyMode ? existing.sshKeyPath.trim() : ""};

        SshCredentialVault vault = host.sshCredentialVault();
        boolean existingSavedPwd = existing != null && vault != null && vault.hasSavedPassword(existing.id);

        LinearLayout pwdPanel = new LinearLayout(activity);
        pwdPanel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout pwdRow = new LinearLayout(activity);
        pwdRow.setOrientation(LinearLayout.HORIZONTAL);
        pwdRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText pwdEt = UiKit.input(activity, p,
                existingSavedPwd ? "已加密保存（留空保留，输入则替换）" : "SSH 密码（可留空，连接时弹窗输入）", true);
        pwdEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pwdRow.addView(pwdEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button togglePwdBtn = UiKit.button(activity, p, "显示", UiKit.BtnStyle.SECONDARY, true);
        final boolean[] pwdVis = {false};
        togglePwdBtn.setOnClickListener(v -> {
            pwdVis[0] = !pwdVis[0];
            pwdEt.setInputType(pwdVis[0]
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            pwdEt.setSelection(pwdEt.getText().length());
            togglePwdBtn.setText(pwdVis[0] ? "隐藏" : "显示");
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(UiKit.dp(activity, 6));
        pwdRow.addView(togglePwdBtn, tlp);
        pwdPanel.addView(pwdRow);

        CheckBox rememberCb = new CheckBox(activity);
        rememberCb.setText("记住密码（Android Keystore 硬件加密保存）");
        rememberCb.setTextColor(p.FG);
        rememberCb.setChecked(existingSavedPwd);
        pwdPanel.addView(rememberCb, UiKit.gapTop(activity, 4));

        if (existingSavedPwd) {
            LinearLayout savedRow = new LinearLayout(activity);
            savedRow.setOrientation(LinearLayout.HORIZONTAL);
            savedRow.setGravity(Gravity.CENTER_VERTICAL);
            savedRow.addView(UiKit.text(activity, "✓ 已硬件加密保存密码", 11, p.SUCCESS, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button clearPwdBtn = UiKit.button(activity, p, "清除已存密码", UiKit.BtnStyle.DANGER, true);
            clearPwdBtn.setOnClickListener(v -> {
                vault.clearPassword(existing.id);
                rememberCb.setChecked(false);
                pwdEt.setHint("SSH 密码（可留空，连接时弹窗输入）");
                savedRow.setVisibility(View.GONE);
                host.toast("已清除加密保存的密码");
            });
            savedRow.addView(clearPwdBtn);
            pwdPanel.addView(savedRow, UiKit.gapTop(activity, 4));
        }

        LinearLayout keyPickerWrap = new LinearLayout(activity);
        keyPickerWrap.setOrientation(LinearLayout.HORIZONTAL);
        keyPickerWrap.setGravity(Gravity.CENTER_VERTICAL);
        TextView selectedKeyTv = UiKit.mono(activity,
                selectedKeyPath[0].isEmpty() ? "未选择密钥（请从密钥库选取）" : SshKeyVault.keyAliasFromPath(selectedKeyPath[0]),
                11, selectedKeyPath[0].isEmpty() ? p.WARN : p.SUCCESS);
        keyPickerWrap.addView(selectedKeyTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button pickKeyBtn = UiKit.button(activity, p, "选择密钥…", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        keyPickerWrap.addView(pickKeyBtn);

        Runnable syncAuthUi = () -> {
            boolean useKey = authChoice[0] == 1;
            pwdPanel.setVisibility(useKey ? View.GONE : View.VISIBLE);
            keyPickerWrap.setVisibility(useKey ? View.VISIBLE : View.GONE);
        };
        UiKit.SegmentedBar authSeg = UiKit.segmentedControl(activity, p,
                new String[]{"密码（默认）", "公钥（可选）"}, authChoice[0], idx -> {
                    authChoice[0] = idx;
                    syncAuthUi.run();
                });
        syncAuthUi.run();

        pickKeyBtn.setOnClickListener(v -> {
            bg.execute(() -> {
                List<SshKeyVault.KeyInfo> keys = NativeSshManager.shared().listManagedKeys();
                ui.post(() -> {
                    if (keys.isEmpty()) {
                        new AlertDialog.Builder(activity, p.dialogTheme)
                                .setTitle("密钥库为空")
                                .setMessage("尚未持久化保存任何 SSH 密钥。你可以先用默认密码登录，或到「SSH 密钥库」中经确认创建/导入。")
                                .setPositiveButton("去密钥库", (d2, w2) -> showSshKeyVaultDrawer())
                                .setNegativeButton("取消", null)
                                .show();
                        return;
                    }
                    String[] labels = new String[keys.size()];
                    for (int i = 0; i < keys.size(); i++) {
                        labels[i] = keys.get(i).alias + " (" + keys.get(i).keyType + ")";
                    }
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("选择已有可复用密钥")
                            .setItems(labels, (d2, which) -> {
                                selectedKeyPath[0] = keys.get(which).privatePath;
                                selectedKeyTv.setText("已选: " + keys.get(which).alias);
                                selectedKeyTv.setTextColor(p.SUCCESS);
                            })
                            .setNegativeButton("取消", null)
                            .show();
                });
            });
        });

        if (existing != null) {
            nameEt.setText(existing.name);
            hostEt.setText(existing.host);
            portEt.setText(String.valueOf(existing.sshPort));
            userEt.setText(existing.sshUser);
            archEt.setText(existing.archHint);
            workEt.setText(existing.remoteWorkDir);
            notesEt.setText(existing.notes);
        } else {
            if (prefillIp != null && !prefillIp.isEmpty()) {
                nameEt.setText("Linux-" + prefillIp.substring(prefillIp.lastIndexOf('.') + 1));
                hostEt.setText(prefillIp);
            }
            portEt.setText("22");
            workEt.setText("~/u39-builds");
            archEt.setText("x86_64");
        }

        box.addView(UiKit.text(activity, "连接信息", 12, p.ACCENT, true));
        box.addView(nameEt, UiKit.gapTop(activity, 6));
        box.addView(hostEt, UiKit.gapTop(activity, 6));
        box.addView(portEt, UiKit.gapTop(activity, 6));
        box.addView(UiKit.text(activity, "用户身份验证（默认密码，密钥可选）", 12, p.ACCENT, true), UiKit.gapTop(activity, 12));
        box.addView(userEt, UiKit.gapTop(activity, 6));
        box.addView(authSeg, UiKit.gapTop(activity, 6));
        box.addView(pwdPanel, UiKit.gapTop(activity, 6));
        box.addView(keyPickerWrap, UiKit.gapTop(activity, 6));
        box.addView(UiKit.text(activity, "主机参数（可选）", 12, p.MUTED, true), UiKit.gapTop(activity, 12));
        box.addView(archEt, UiKit.gapTop(activity, 6));
        box.addView(workEt, UiKit.gapTop(activity, 6));
        box.addView(notesEt, UiKit.gapTop(activity, 6));
        box.addView(buildxCb, UiKit.gapTop(activity, 6));

        // v7.6.0 Optional Advanced Routing & Wake-on-LAN
        NodeExtrasStore.NodeExtras curExtras = existing != null
                ? nodeExtrasStore().get(existing.id) : NodeExtrasStore.NodeExtras.empty("");
        final String[] jumpIdHolder = {curExtras.jumpNodeId};
        EditText wolMacEt = UiKit.input(activity, p, "WoL MAC 地址（如 AA:BB:CC:DD:EE:FF，关机唤醒用）", true);
        wolMacEt.setText(curExtras.wolMac);
        EditText alterHostEt = UiKit.input(activity, p, "备用地址 alterHost（如公网断线切换内网 IP，可选）", true);
        alterHostEt.setText(curExtras.alterHost);
        EditText alterPortEt = UiKit.input(activity, p, "备用端口（留空同主端口）", true);
        alterPortEt.setText(curExtras.alterPort > 0 ? String.valueOf(curExtras.alterPort) : "");
        EditText wolBcastEt = UiKit.input(activity, p, "WoL 广播 IP（留空自动按局域网子网推导）", true);
        wolBcastEt.setText(curExtras.wolBroadcastIp);

        LinearLayout jumpRow = new LinearLayout(activity);
        jumpRow.setOrientation(LinearLayout.HORIZONTAL);
        jumpRow.setGravity(Gravity.CENTER_VERTICAL);
        String initJumpName = jumpIdHolder[0].isEmpty() ? "" : findNodeName(jumpIdHolder[0]);
        TextView jumpTv = UiKit.text(activity,
                initJumpName.isEmpty() ? "跳板机：无（直连）" : ("跳板机：" + initJumpName),
                12, initJumpName.isEmpty() ? p.MUTED : p.INFO, !initJumpName.isEmpty());
        jumpRow.addView(jumpTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button pickJumpBtn = UiKit.button(activity, p, "选择跳板机…", UiKit.BtnStyle.SECONDARY, true);
        pickJumpBtn.setOnClickListener(v -> {
            List<Arm64BuildWorkflow.BuildNode> cands = new ArrayList<>();
            for (Arm64BuildWorkflow.BuildNode rn : remoteNodes()) {
                if (existing == null || !existing.id.equals(rn.id)) cands.add(rn);
            }
            String[] labels = new String[cands.size() + 1];
            labels[0] = "无（直连）";
            for (int i = 0; i < cands.size(); i++) {
                Arm64BuildWorkflow.BuildNode c = cands.get(i);
                labels[i + 1] = c.name + " (" + c.sshUser + "@" + c.host + ":" + c.sshPort + ")";
            }
            new AlertDialog.Builder(activity, p.dialogTheme)
                    .setTitle("选择 SSH 跳板机 (ProxyJump)")
                    .setItems(labels, (d2, which) -> {
                        if (which == 0) {
                            jumpIdHolder[0] = "";
                            jumpTv.setText("跳板机：无（直连）");
                            jumpTv.setTextColor(p.MUTED);
                        } else {
                            Arm64BuildWorkflow.BuildNode picked = cands.get(which - 1);
                            jumpIdHolder[0] = picked.id;
                            jumpTv.setText("跳板机：" + picked.name);
                            jumpTv.setTextColor(p.INFO);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
        jumpRow.addView(pickJumpBtn);

        CheckBox autoPollCb = new CheckBox(activity);
        autoPollCb.setText("允许自动轮询该节点（关闭后仅手动刷新）");
        autoPollCb.setTextColor(p.FG);
        autoPollCb.setChecked(curExtras.autoPoll);

        box.addView(UiKit.text(activity, "备用地址、跳板机与唤醒（可选）", 12, p.MUTED, true), UiKit.gapTop(activity, 12));
        box.addView(alterHostEt, UiKit.gapTop(activity, 6));
        box.addView(alterPortEt, UiKit.gapTop(activity, 6));
        box.addView(autoPollCb, UiKit.gapTop(activity, 6));
        box.addView(wolMacEt, UiKit.gapTop(activity, 6));
        box.addView(wolBcastEt, UiKit.gapTop(activity, 6));
        box.addView(jumpRow, UiKit.gapTop(activity, 6));
        sv.addView(box);

        java.util.function.Consumer<Boolean> commitNode = connectAfter -> {
            int port = 22;
            try { port = Integer.parseInt(portEt.getText().toString().trim()); } catch (NumberFormatException ignored) {}
            String keyToSave = (authChoice[0] == 1) ? selectedKeyPath[0] : "";
            int pwdLen = pwdEt.getText().length();
            char[] enteredPwd = null;
            if (pwdLen > 0) {
                enteredPwd = new char[pwdLen];
                pwdEt.getText().getChars(0, pwdLen, enteredPwd, 0);
                pwdEt.getText().clear();
            }
            String rawMac = wolMacEt.getText().toString().trim();
            if (!rawMac.isEmpty() && !NodeExtrasStore.isValidMac(rawMac)) {
                if (enteredPwd != null) java.util.Arrays.fill(enteredPwd, '\0');
                host.toast("WoL MAC 地址格式无效（如 AA:BB:CC:DD:EE:FF）");
                return;
            }
            String rawBcast = wolBcastEt.getText().toString().trim();
            if (!rawBcast.isEmpty() && !NodeExtrasStore.isValidIpv4(rawBcast)) {
                if (enteredPwd != null) java.util.Arrays.fill(enteredPwd, '\0');
                host.toast("WoL 广播地址必须是合法 IPv4（如 192.168.31.255）");
                return;
            }
            try {
                Arm64BuildWorkflow.BuildNode saved = nodeStore().saveRemoteNode(
                        existing != null ? existing.id : null,
                        nameEt.getText().toString(),
                        hostEt.getText().toString(),
                        port,
                        userEt.getText().toString(),
                        keyToSave,
                        archEt.getText().toString(),
                        buildxCb.isChecked(),
                        workEt.getText().toString(),
                        notesEt.getText().toString());
                String rawAltHost = alterHostEt.getText().toString().trim();
                int rawAltPort = 0;
                try {
                    String apStr = alterPortEt.getText().toString().trim();
                    if (!apStr.isEmpty()) rawAltPort = Integer.parseInt(apStr);
                } catch (NumberFormatException ignored) { }
                nodeExtrasStore().save(saved.id, rawMac, rawBcast, jumpIdHolder[0], rawAltHost, rawAltPort, autoPollCb.isChecked());
                if (vault != null && authChoice[0] == 0) {
                    if (enteredPwd != null) {
                        if (rememberCb.isChecked()) {
                            boolean savedOk = vault.savePersistentPassword(saved.id, enteredPwd);
                            if (!savedOk) {
                                host.toast("⚠ 密码保存失败：" + vault.lastError() + "（本次仅内存有效）");
                            } else {
                                host.toast("✓ 密码已硬件加密保存");
                            }
                        } else {
                            vault.putSessionPassword(saved.id, enteredPwd);
                        }
                    } else if (!rememberCb.isChecked() && existingSavedPwd) {
                        vault.clearPassword(saved.id);
                    }
                }
                if (enteredPwd != null) java.util.Arrays.fill(enteredPwd, '\0');
                renderNodes();
                if (connectAfter) {
                    ensureNodeAuthenticated(saved, () -> probeSingleNode(saved));
                }
            } catch (Exception ex) {
                if (enteredPwd != null) java.util.Arrays.fill(enteredPwd, '\0');
                host.toast("保存失败：" + ex.getMessage());
            }
        };

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(existing == null ? "新建 SSH 会话" : "编辑 SSH 会话")
                .setView(sv)
                .setPositiveButton("保存并连接", (d, w) -> commitNode.accept(true))
                .setNeutralButton("仅保存", (d, w) -> commitNode.accept(false))
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // v7.6.0 WAKE-ON-LAN & REMOTE POWER CONTROLS
    // =========================================================================

    private void triggerWolWake(Arm64BuildWorkflow.BuildNode node, NodeExtrasStore.NodeExtras extras) {
        if (extras == null || !extras.hasWol()) {
            host.toast("尚未配置 WoL MAC 地址，请先编辑节点填入网卡 MAC");
            return;
        }
        String bcast = extras.wolBroadcastIp.isEmpty()
                ? NodeExtrasStore.deriveBroadcastIp(node.host) : extras.wolBroadcastIp;
        host.toast("正在发送 WoL 唤醒包 → " + extras.wolMac + " (" + bcast + ")…");
        bg.execute(() -> {
            try {
                NodeExtrasStore.sendWakeOnLan(extras.wolMac, bcast,
                        NodeExtrasStore.DEFAULT_WOL_PORT, NodeExtrasStore.DEFAULT_WOL_REPEATS);
                ui.post(() -> host.toast("✓ 已发送 3 次 WoL 魔术包到 " + extras.wolMac));
            } catch (Exception ex) {
                ui.post(() -> host.toast("WoL 发送失败：" + ex.getMessage()));
            }
        });
    }

    private void showPowerControlDialog(Arm64BuildWorkflow.BuildNode node) {
        ServerOpsToolbox.PowerAction[] actions = ServerOpsToolbox.PowerAction.values();
        String[] labels = new String[actions.length];
        for (int i = 0; i < actions.length; i++) labels[i] = actions[i].label;
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("远程电源控制 · " + node.name)
                .setItems(labels, (d, which) -> {
                    ServerOpsToolbox.PowerAction act = actions[which];
                    new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("确认" + act.label + "「" + node.name + "」？")
                            .setMessage("此操作将立即向 " + node.host + " 发送 " + act.name().toLowerCase(java.util.Locale.ROOT) + " 指令，可能导致当前 SSH 与运行中服务中断。")
                            .setPositiveButton("确认执行", (d2, w2) -> {
                                String rawScript = ServerOpsToolbox.rawPowerScript(act);
                                host.toast("正在向 " + node.name + " 发送「" + act.label + "」指令…");
                                bg.execute(() -> {
                                    PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 12000, null);
                                    ui.post(() -> host.toast(r.exitCode == 0
                                            ? ("已发送：" + act.label + " " + node.name)
                                            : ("指令返回：" + (r.output == null ? "" : r.output.trim()))));
                                });
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // v7.6.0 PERSISTENT SSH PORT FORWARDING MANAGER (-L / -R / -D SOCKS5)
    // =========================================================================

    private String safeLanIp() {
        String ip = host.detectLanIp();
        return (ip == null || ip.trim().isEmpty()) ? "127.0.0.1" : ip.trim();
    }

    private void copyText(String label, String text, String okMsg) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && text != null && !text.isEmpty()) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            host.toast(okMsg);
        }
    }
}
