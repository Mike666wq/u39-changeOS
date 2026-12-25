package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * v7.1.0 Modular UI Controller for:
 * 1) Local OCI Registry (registry:2, loopback 127.0.0.1:5000 + optional LAN :39505)
 * 2) Multi-node ARM64 Source Build Studio (local UML builder + extensible LAN Linux SSH nodes)
 */
final class BuildRegistryUi {

    interface Host {
        InstanceContext activeContext();
        GuestFiles activeFiles();
        PortForwardStore activePortStore();
        InspectorDrawer drawer();
        String detectLanIp();
        void onToggleEngine();
        void onImportTemplateToCompose(String name, String yaml, String envContent);
        void onRunContainer(String imageRef, String mount, String port);
        void onPullImage(String imageRef);
        void onOpenInTerminal(String cmd);
        void onOpenSshSession(String title, String sshCmd);
        void onRefreshImages();
        void toast(String msg);
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;

    // Registry pane widgets
    private TextView regStatusTv, regLanTv, regBadgeTv;
    private Button regRefreshBtn, regDeployBtn, regLanToggleBtn, regGuideBtn, regGcBtn;
    private LinearLayout regListBox;
    private LocalRegistryClient.CatalogResult lastCatalog;

    // Build studio pane widgets
    private LinearLayout nodesListBox, historyListBox, localEngineRow, localActionRow, remoteActionRow;
    private TextView nodeHintTv, targetPreviewTv, memAdviceTv, lanWarnTv;
    private EditText repoUrlEt, branchEt, ctxEt, dockerfileEt, targetRepoEt, targetTagEt, buildArgsEt;
    private CheckBox limitConcCb, cleanupSrcCb, pruneCacheCb;
    private Button probeNodeBtn, initBuilderBtn, deployBuilderBtn, cloneReviewBtn, buildPushBtn, remoteLaunchBtn;
    private Arm64BuildWorkflow.BuildEngine selectedEngine = Arm64BuildWorkflow.BuildEngine.AUTO;
    private String selectedNodeId = Arm64BuildWorkflow.LOCAL_NODE_ID;
    private boolean targetRepoManuallyEdited = false;
    private boolean programmaticRepoEdit = false;

    BuildRegistryUi(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Host host) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
    }

    private Arm64BuildWorkflow.NodeStore nodeStore() {
        return new Arm64BuildWorkflow.NodeStore(host.activeFiles().home);
    }

    private Arm64BuildWorkflow.HistoryStore historyStore() {
        return new Arm64BuildWorkflow.HistoryStore(host.activeFiles().home);
    }

    private Arm64BuildWorkflow.BuildNode selectedNode() {
        return nodeStore().findById(selectedNodeId);
    }

    // =========================================================================
    // SUB-TAB 4: LOCAL PRIVATE REGISTRY (registry:2)
    // =========================================================================

    View buildRegistryPane() {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 24));

        LinearLayout statusCard = UiKit.panel(activity, p);
        statusCard.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(activity, "本地私有镜像仓库（registry:2）", 15, p.FG, true));
        regStatusTv = UiKit.mono(activity, "127.0.0.1:5000 · 待探测", 11, p.MUTED);
        titleCol.addView(regStatusTv, UiKit.gapTop(activity, 2));
        titleRow.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        regBadgeTv = UiKit.badge(activity, "仅本机", p.INFO, UiKit.withAlpha(p.INFO, 30));
        titleRow.addView(regBadgeTv);
        statusCard.addView(titleRow);

        regLanTv = UiKit.text(activity, "", 11, p.MUTED, false);
        statusCard.addView(regLanTv, UiKit.gapTop(activity, 6));

        LinearLayout actRow = new LinearLayout(activity);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER_VERTICAL);

        regRefreshBtn = UiKit.button(activity, p, "刷新仓库", UiKit.BtnStyle.PRIMARY, true);
        regRefreshBtn.setOnClickListener(v -> refreshRegistry());
        actRow.addView(regRefreshBtn, UiKit.gapEnd(activity, 6));

        regDeployBtn = UiKit.button(activity, p, "部署仓库模板", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        regDeployBtn.setOnClickListener(v -> deployRegistryTemplate());
        actRow.addView(regDeployBtn, UiKit.gapEnd(activity, 6));

        regLanToggleBtn = UiKit.button(activity, p, "开放局域网", UiKit.BtnStyle.SECONDARY, true);
        regLanToggleBtn.setOnClickListener(v -> toggleRegistryLanExposure());
        actRow.addView(regLanToggleBtn, UiKit.gapEnd(activity, 6));

        regGuideBtn = UiKit.button(activity, p, "局域网接入指引", UiKit.BtnStyle.SECONDARY, true);
        regGuideBtn.setOnClickListener(v -> showLanGuideDrawer());
        actRow.addView(regGuideBtn, UiKit.gapEnd(activity, 6));

        regGcBtn = UiKit.button(activity, p, "垃圾回收 GC", UiKit.BtnStyle.SECONDARY, true);
        regGcBtn.setOnClickListener(v -> confirmRunGc());
        actRow.addView(regGcBtn);

        statusCard.addView(UiKit.scrollableRow(activity, actRow), UiKit.gapTop(activity, 10));
        root.addView(statusCard);

        regListBox = new LinearLayout(activity);
        regListBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(regListBox, UiKit.gapTop(activity, 12));

        scroll.addView(root);
        updateRegistryLanStatus();
        renderRegistryCatalog();
        return scroll;
    }

    private void updateRegistryLanStatus() {
        PortForwardStore store = host.activePortStore();
        PortForwardStore.Mapping mapping = LocalRegistryClient.findRegistryMapping(store);
        String lanIp = safeLanIp();
        int hostPort = mapping != null ? mapping.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        boolean lanExposed = mapping != null && mapping.lanExposed;
        if (regBadgeTv != null) {
            regBadgeTv.setText(lanExposed ? "局域网可推拉" : "仅本机");
            int col = lanExposed ? p.WARN : p.INFO;
            regBadgeTv.setTextColor(col);
            regBadgeTv.setBackground(UiKit.roundBg(UiKit.withAlpha(col, 32), UiKit.dp(activity, 6), 0, 0));
        }
        if (regLanToggleBtn != null) {
            regLanToggleBtn.setText(lanExposed ? "改仅本机" : "开放局域网");
        }
        if (regLanTv != null) {
            if (mapping == null) {
                regLanTv.setText("局域网端口映射：尚未登记（点击「开放局域网」自动登记 :" + hostPort + " → 5000；平板内部始终使用 127.0.0.1:5000）");
            } else {
                String rt = PortForwardStore.runtimeStatus(mapping, GuestService.canSend());
                regLanTv.setText("端口转发：" + mapping.bindAddress() + ":" + mapping.hostPort + " → 客体 :5000（" + rt
                        + "） · 局域网地址：" + lanIp + ":" + mapping.hostPort);
            }
        }
    }

    void refreshRegistry() {
        updateRegistryLanStatus();
        if (!GuestService.canSend()) {
            lastCatalog = null;
            if (regStatusTv != null) regStatusTv.setText("127.0.0.1:5000 · Linux 未启动");
            renderRegistryCatalog();
            return;
        }
        if (regStatusTv != null) regStatusTv.setText("127.0.0.1:5000 · 正在查询…");
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok,
                    LocalRegistryClient.buildCatalogProbeCommand(LocalRegistryClient.DEFAULT_GUEST_PORT), 15000, null);
            LocalRegistryClient.CatalogResult res = LocalRegistryClient.parseProbeOutput(
                    r.output, LocalRegistryClient.LOCAL_ENDPOINT);
            ui.post(() -> {
                lastCatalog = res;
                if (regStatusTv != null) {
                    if (res.reachable) {
                        regStatusTv.setText("127.0.0.1:5000 · 在线（" + res.repos.size() + " 个仓库）");
                        regStatusTv.setTextColor(p.SUCCESS);
                    } else {
                        regStatusTv.setText("127.0.0.1:5000 · 未就绪");
                        regStatusTv.setTextColor(p.WARN);
                    }
                }
                renderRegistryCatalog();
            });
        });
    }

    private void renderRegistryCatalog() {
        if (regListBox == null) return;
        regListBox.removeAllViews();
        if (!GuestService.canSend()) {
            regListBox.addView(UiKit.emptyState(activity, p, "Linux 虚拟机未启动",
                    "启动 Linux 后可浏览私有镜像仓库、拉取/运行自编镜像并执行垃圾回收。",
                    "启动 Linux", v -> host.onToggleEngine()));
            return;
        }
        if (lastCatalog == null) {
            regListBox.addView(UiKit.text(activity, "点击「刷新仓库」查询 127.0.0.1:5000 中的镜像列表。", 12, p.MUTED, false));
            return;
        }
        if (!lastCatalog.reachable) {
            regListBox.addView(UiKit.emptyState(activity, p, "私有仓库尚未启动",
                    lastCatalog.error + "\n提示：点击下方按钮导入 registry:2 模板并在编排页部署。",
                    "部署仓库模板", v -> deployRegistryTemplate()));
            return;
        }
        if (lastCatalog.repos.isEmpty()) {
            regListBox.addView(UiKit.emptyState(activity, p, "仓库已在线，暂无镜像",
                    "可切换到「源码构建」编译 ARM64 镜像并自动推送至 127.0.0.1:5000，或从局域网 Linux 节点推送。",
                    "查看局域网接入指引", v -> showLanGuideDrawer()));
            return;
        }
        for (LocalRegistryClient.RepoTags rt : lastCatalog.repos) {
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));
            card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

            card.addView(UiKit.mono(activity, rt.repository, 13, p.FG));
            if (rt.tags.isEmpty()) {
                card.addView(UiKit.text(activity, "（无可用标签，可运行 GC 清理残留层）", 11, p.MUTED, false), UiKit.gapTop(activity, 4));
            } else {
                for (String tag : rt.tags) {
                    String ref = LocalRegistryClient.LOCAL_ENDPOINT + "/" + rt.repository + ":" + tag;
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                    row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 8), UiKit.dp(activity, 8));

                    LinearLayout info = new LinearLayout(activity);
                    info.setOrientation(LinearLayout.VERTICAL);
                    info.addView(UiKit.mono(activity, ":" + tag, 12, p.ACCENT));
                    info.addView(UiKit.mono(activity, ref, 10, p.MUTED));
                    row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    Button pullBtn = UiKit.button(activity, p, "拉取", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                    pullBtn.setOnClickListener(v -> host.onPullImage(ref));
                    row.addView(pullBtn, UiKit.gapEnd(activity, 4));

                    Button runBtn = UiKit.button(activity, p, "▶ 运行", UiKit.BtnStyle.PRIMARY, true);
                    runBtn.setOnClickListener(v -> host.onRunContainer(ref, "", ""));
                    row.addView(runBtn, UiKit.gapEnd(activity, 4));

                    Button copyBtn = UiKit.button(activity, p, "复制", UiKit.BtnStyle.SECONDARY, true);
                    copyBtn.setOnClickListener(v -> copyText("u39-reg-ref", ref, "已复制镜像地址：" + ref));
                    row.addView(copyBtn, UiKit.gapEnd(activity, 4));

                    Button delBtn = UiKit.button(activity, p, "删", UiKit.BtnStyle.DANGER, true);
                    delBtn.setOnClickListener(v -> confirmDeleteTag(rt.repository, tag));
                    row.addView(delBtn);

                    card.addView(row, UiKit.gapTop(activity, 6));
                }
            }
            regListBox.addView(card, UiKit.gapTop(activity, 8));
        }
    }

    private void deployRegistryTemplate() {
        host.onImportTemplateToCompose(
                "本地容器镜像仓库 (Registry v2)",
                LocalRegistryClient.buildRegistryComposeYaml(),
                "# 本地私有镜像仓库配置\nREGISTRY_PORT=5000\nREGISTRY_STORAGE_DELETE_ENABLED=true\n");
    }

    private void toggleRegistryLanExposure() {
        PortForwardStore store = host.activePortStore();
        PortForwardStore.Mapping existing = LocalRegistryClient.findRegistryMapping(store);
        boolean currentlyLan = existing != null && existing.lanExposed;
        if (!currentlyLan) {
            int port = existing != null ? existing.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
            String lanIp = safeLanIp();
            new AlertDialog.Builder(activity, p.dialogTheme)
                    .setTitle("开放私有仓库到局域网？")
                    .setMessage("将在 0.0.0.0:" + port + " 映射客体 :5000（局域网地址 " + lanIp + ":" + port + "）。\n\n"
                            + "安全提示：registry:2 默认为明文 HTTP 无鉴权模式，仅建议在可信家庭/办公局域网开启，使用完毕可随时切回「仅本机」。\n"
                            + "修改端口绑定需重启 Linux 虚拟机后生效。")
                    .setPositiveButton("确认开放", (d, w) -> applyRegistryLanToggle(true))
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            applyRegistryLanToggle(false);
        }
    }

    private void applyRegistryLanToggle(boolean lanExposed) {
        try {
            PortForwardStore.Mapping m = LocalRegistryClient.ensureRegistryPortMapping(host.activePortStore(), lanExposed);
            updateRegistryLanStatus();
            updateBuildPreview();
            String msg = lanExposed
                    ? ("已开放局域网 :" + m.hostPort + " → :5000" + (GuestService.canSend() ? "（重启 Linux 后生效）" : ""))
                    : ("已切回仅本机 127.0.0.1:" + m.hostPort + (GuestService.canSend() ? "（重启 Linux 后生效）" : ""));
            host.toast(msg);
        } catch (IOException ex) {
            host.toast("更新仓库端口转发失败：" + ex.getMessage());
        }
    }

    private void showLanGuideDrawer() {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        PortForwardStore.Mapping m = LocalRegistryClient.findRegistryMapping(host.activePortStore());
        int port = m != null ? m.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String lanIp = safeLanIp();
        String snippet = LocalRegistryClient.buildLanDaemonJsonSnippet(lanIp, port);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        box.addView(UiKit.text(activity, "在局域网其他 Linux/PC 机器推送 ARM64 镜像至本平板：", 12, p.FG, true));
        if (m == null || !m.lanExposed) {
            box.addView(UiKit.text(activity, "⚠ 当前私有仓库尚未开放局域网监听，请先点击「开放局域网」并重启 Linux 虚拟机。", 11, p.WARN, true),
                    UiKit.gapTop(activity, 6));
        }
        TextView tv = UiKit.mono(activity, snippet, 11, p.terminalText);
        tv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        tv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        tv.setTextIsSelectable(true);
        box.addView(tv, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button copyBtn = UiKit.button(activity, p, "复制配置与命令", UiKit.BtnStyle.PRIMARY, true);
        copyBtn.setOnClickListener(v -> copyText("u39-reg-lan", snippet, "已复制局域网接入配置"));
        footer.addView(copyBtn, UiKit.gapEnd(activity, 8));
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);

        drawer.open("registry_lan_guide", "局域网镜像仓库接入指引", lanIp + ":" + port + " → :5000", box, footer, true, null);
    }

    private void confirmDeleteTag(String repo, String tag) {
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("删除镜像标签？")
                .setMessage("将按 Digest 从私有仓库删除 " + repo + ":" + tag + "。\n删除后需点击「垃圾回收 GC」才能真正释放磁盘空间。")
                .setPositiveButton("删除", (d, w) -> {
                    String tok = GuestService.sessionToken;
                    String cmd = LocalRegistryClient.buildDeleteTagCommand(
                            LocalRegistryClient.DEFAULT_GUEST_PORT, repo, tag);
                    bg.execute(() -> {
                        PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 15000, null);
                        ui.post(() -> {
                            host.toast(r.exitCode == 0 ? ("已删除 " + repo + ":" + tag) : ("删除失败：" + r.output));
                            refreshRegistry();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmRunGc() {
        if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("执行仓库垃圾回收（GC）？")
                .setMessage("将扫描并清理无引用镜像层以释放 /persist/registry 空间。请勿在推送镜像期间执行。")
                .setPositiveButton("立即回收", (d, w) -> {
                    String tok = GuestService.sessionToken;
                    String cmd = LocalRegistryClient.buildGarbageCollectCommand(LocalRegistryClient.CONTAINER_NAME);
                    host.toast("正在执行仓库垃圾回收…");
                    bg.execute(() -> {
                        PtyClient.ExecResult r = PtyClient.exec(tok, cmd, 60000, null);
                        ui.post(() -> showTextDrawer("registry_gc", "仓库垃圾回收结果",
                                r.exitCode == 0 ? "GC 完成" : "GC 返回码 " + r.exitCode,
                                r.output == null || r.output.isEmpty() ? "(无输出)" : r.output));
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // SUB-TAB 5: ARM64 SOURCE BUILD STUDIO (LOCAL UML + LAN LINUX NODES)
    // =========================================================================

    View buildStudioPane() {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 24));

        // 1. Node Pool Card
        LinearLayout nodeCard = UiKit.panel(activity, p);
        nodeCard.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        LinearLayout nh = new LinearLayout(activity);
        nh.setOrientation(LinearLayout.HORIZONTAL);
        nh.setGravity(Gravity.CENTER_VERTICAL);
        nh.addView(UiKit.text(activity, "构建节点池（本机 UML + 局域网 Linux）", 14, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button addNodeBtn = UiKit.button(activity, p, "+ 添加局域网 Linux 节点", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        addNodeBtn.setOnClickListener(v -> showAddNodeDialog(null));
        nh.addView(addNodeBtn);
        nodeCard.addView(nh);

        nodeHintTv = UiKit.text(activity, "中小型项目可直接用本机 UML 构建；大型 Rust/C++/前端项目建议选择局域网 Linux 节点跨架构编译并推回平板仓库。", 11, p.MUTED, false);
        nodeCard.addView(nodeHintTv, UiKit.gapTop(activity, 4));

        nodesListBox = new LinearLayout(activity);
        nodesListBox.setOrientation(LinearLayout.VERTICAL);
        nodeCard.addView(nodesListBox, UiKit.gapTop(activity, 8));

        LinearLayout nodeActRow = new LinearLayout(activity);
        nodeActRow.setOrientation(LinearLayout.HORIZONTAL);
        probeNodeBtn = UiKit.button(activity, p, "探测当前节点", UiKit.BtnStyle.SECONDARY, true);
        probeNodeBtn.setOnClickListener(v -> probeSelectedNode());
        nodeActRow.addView(probeNodeBtn, UiKit.gapEnd(activity, 6));

        initBuilderBtn = UiKit.button(activity, p, "初始化本机编译环境", UiKit.BtnStyle.SECONDARY, true);
        initBuilderBtn.setOnClickListener(v -> initLocalBuilderEnv());
        nodeActRow.addView(initBuilderBtn, UiKit.gapEnd(activity, 6));

        deployBuilderBtn = UiKit.button(activity, p, "部署 Builder 模板", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        deployBuilderBtn.setOnClickListener(v -> deployBuilderTemplate());
        nodeActRow.addView(deployBuilderBtn);

        nodeCard.addView(UiKit.scrollableRow(activity, nodeActRow), UiKit.gapTop(activity, 8));
        root.addView(nodeCard);

        // 2. Build Workflow Form Card
        LinearLayout formCard = UiKit.panel(activity, p);
        formCard.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        formCard.addView(UiKit.text(activity, "ARM64 源码构建工作流", 14, p.FG, true));
        formCard.addView(UiKit.text(activity, "安全策略：仅在你明确点击操作后才拉取源码并执行构建，绝不自动构建未知仓库。", 11, p.MUTED, false),
                UiKit.gapTop(activity, 3));

        memAdviceTv = UiKit.text(activity, "", 11, p.WARN, false);
        memAdviceTv.setVisibility(View.GONE);
        formCard.addView(memAdviceTv, UiKit.gapTop(activity, 6));

        formCard.addView(UiKit.text(activity, "GitHub 仓库 / Git 地址（支持 owner/repo、https://、git@）", 12, p.FG, true), UiKit.gapTop(activity, 8));
        repoUrlEt = UiKit.input(activity, p, "例如 https://github.com/owner/repo 或 owner/repo", true);
        formCard.addView(repoUrlEt, UiKit.gapTop(activity, 4));

        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout colBranch = new LinearLayout(activity);
        colBranch.setOrientation(LinearLayout.VERTICAL);
        colBranch.addView(UiKit.text(activity, "分支 / Tag（可选）", 11, p.MUTED, true));
        branchEt = UiKit.input(activity, p, "留空使用默认分支", true);
        colBranch.addView(branchEt, UiKit.gapTop(activity, 3));
        row1.addView(colBranch, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout colCtx = new LinearLayout(activity);
        colCtx.setOrientation(LinearLayout.VERTICAL);
        colCtx.addView(UiKit.text(activity, "构建上下文", 11, p.MUTED, true));
        ctxEt = UiKit.input(activity, p, ".", true);
        ctxEt.setText(".");
        colCtx.addView(ctxEt, UiKit.gapTop(activity, 3));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f);
        cLp.setMarginStart(UiKit.dp(activity, 8));
        row1.addView(colCtx, cLp);
        formCard.addView(row1, UiKit.gapTop(activity, 8));

        formCard.addView(UiKit.text(activity, "Dockerfile 相对路径", 11, p.MUTED, true), UiKit.gapTop(activity, 8));
        dockerfileEt = UiKit.input(activity, p, "Dockerfile", true);
        dockerfileEt.setText("Dockerfile");
        formCard.addView(dockerfileEt, UiKit.gapTop(activity, 3));

        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout colTarget = new LinearLayout(activity);
        colTarget.setOrientation(LinearLayout.VERTICAL);
        colTarget.addView(UiKit.text(activity, "目标镜像名（owner/repo）", 11, p.MUTED, true));
        targetRepoEt = UiKit.input(activity, p, "例如 myorg/myapp", true);
        colTarget.addView(targetRepoEt, UiKit.gapTop(activity, 3));
        row2.addView(colTarget, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout colTag = new LinearLayout(activity);
        colTag.setOrientation(LinearLayout.VERTICAL);
        colTag.addView(UiKit.text(activity, "标签", 11, p.MUTED, true));
        targetTagEt = UiKit.input(activity, p, "arm64", true);
        targetTagEt.setText("arm64");
        colTag.addView(targetTagEt, UiKit.gapTop(activity, 3));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.55f);
        tLp.setMarginStart(UiKit.dp(activity, 8));
        row2.addView(colTag, tLp);
        formCard.addView(row2, UiKit.gapTop(activity, 8));

        formCard.addView(UiKit.text(activity, "额外 --build-arg（可选，每行 KEY=VALUE）", 11, p.MUTED, true), UiKit.gapTop(activity, 8));
        buildArgsEt = UiKit.input(activity, p, "APP_VERSION=1.0", true);
        buildArgsEt.setSingleLine(false);
        buildArgsEt.setMinLines(2);
        formCard.addView(buildArgsEt, UiKit.gapTop(activity, 3));

        localEngineRow = new LinearLayout(activity);
        localEngineRow.setOrientation(LinearLayout.VERTICAL);
        localEngineRow.addView(UiKit.text(activity, "本机 UML 构建引擎（Docker 失败自动尝试 DOCKER_BUILDKIT=0）", 11, p.MUTED, true));
        View engSeg = UiKit.segmentedControl(activity, p, new String[]{"自动", "Docker", "Podman"}, 0, idx -> {
            selectedEngine = idx == 1 ? Arm64BuildWorkflow.BuildEngine.DOCKER
                    : (idx == 2 ? Arm64BuildWorkflow.BuildEngine.PODMAN : Arm64BuildWorkflow.BuildEngine.AUTO);
        });
        localEngineRow.addView(engSeg, UiKit.gapTop(activity, 4));
        formCard.addView(localEngineRow, UiKit.gapTop(activity, 8));

        limitConcCb = new CheckBox(activity);
        limitConcCb.setText("限制并发防 OOM（注入 GOMAXPROCS=2 / NODE_OPTIONS）");
        limitConcCb.setTextColor(p.FG);
        limitConcCb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        limitConcCb.setChecked(true);
        formCard.addView(limitConcCb, UiKit.gapTop(activity, 8));

        cleanupSrcCb = new CheckBox(activity);
        cleanupSrcCb.setText("构建完成后清理临时源码目录");
        cleanupSrcCb.setTextColor(p.FG);
        cleanupSrcCb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cleanupSrcCb.setChecked(true);
        formCard.addView(cleanupSrcCb);

        pruneCacheCb = new CheckBox(activity);
        pruneCacheCb.setText("构建完成后清理 Docker 构建缓存（节省数据盘空间）");
        pruneCacheCb.setTextColor(p.FG);
        pruneCacheCb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pruneCacheCb.setChecked(false);
        formCard.addView(pruneCacheCb);

        targetPreviewTv = UiKit.mono(activity, "", 11, p.ACCENT);
        targetPreviewTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        targetPreviewTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        formCard.addView(targetPreviewTv, UiKit.gapTop(activity, 8));

        lanWarnTv = UiKit.text(activity, "", 11, p.WARN, true);
        lanWarnTv.setVisibility(View.GONE);
        formCard.addView(lanWarnTv, UiKit.gapTop(activity, 4));

        localActionRow = new LinearLayout(activity);
        localActionRow.setOrientation(LinearLayout.HORIZONTAL);
        cloneReviewBtn = UiKit.button(activity, p, "1. 拉取并审阅 Dockerfile", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        cloneReviewBtn.setOnClickListener(v -> runStage1CloneAndReview());
        localActionRow.addView(cloneReviewBtn, UiKit.gapEnd(activity, 8));

        buildPushBtn = UiKit.button(activity, p, "2. 开始构建并推送", UiKit.BtnStyle.PRIMARY, true);
        buildPushBtn.setOnClickListener(v -> runStage2BuildAndPush());
        localActionRow.addView(buildPushBtn);
        formCard.addView(UiKit.scrollableRow(activity, localActionRow), UiKit.gapTop(activity, 10));

        remoteActionRow = new LinearLayout(activity);
        remoteActionRow.setOrientation(LinearLayout.HORIZONTAL);
        remoteLaunchBtn = UiKit.button(activity, p, "预览 / 启动远端构建", UiKit.BtnStyle.PRIMARY, true);
        remoteLaunchBtn.setOnClickListener(v -> showRemoteBuildDrawer());
        remoteActionRow.addView(remoteLaunchBtn);
        remoteActionRow.setVisibility(View.GONE);
        formCard.addView(remoteActionRow, UiKit.gapTop(activity, 10));

        root.addView(formCard, UiKit.gapTop(activity, 12));

        // 3. Build History Card
        LinearLayout histCard = UiKit.panel(activity, p);
        histCard.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        histCard.addView(UiKit.text(activity, "最近构建记录", 14, p.FG, true));
        historyListBox = new LinearLayout(activity);
        historyListBox.setOrientation(LinearLayout.VERTICAL);
        histCard.addView(historyListBox, UiKit.gapTop(activity, 8));
        root.addView(histCard, UiKit.gapTop(activity, 12));

        // Text watchers for live preview
        repoUrlEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (!targetRepoManuallyEdited) {
                    String derived = Arm64BuildWorkflow.deriveDefaultRepoName(s.toString());
                    if (!derived.isEmpty()) {
                        programmaticRepoEdit = true;
                        targetRepoEt.setText(derived);
                        programmaticRepoEdit = false;
                    }
                }
                updateBuildPreview();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        targetRepoEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (!programmaticRepoEdit) targetRepoManuallyEdited = !s.toString().trim().isEmpty();
                updateBuildPreview();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        targetTagEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { updateBuildPreview(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        scroll.addView(root);
        renderNodes();
        renderHistory();
        updateBuildPreview();
        syncEngineState();
        return scroll;
    }

    void selectNodeById(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return;
        selectedNodeId = nodeId.trim();
        renderNodes();
        syncEngineState();
    }

    void prefillBuildFromGitHub(String owner, String repo, String dockerfilePath) {
        if (repoUrlEt == null) return;
        String url = (owner == null || owner.trim().isEmpty())
                ? repo
                : ("https://github.com/" + owner.trim() + "/" + repo.trim() + ".git");
        targetRepoManuallyEdited = false;
        repoUrlEt.setText(url);
        if (dockerfileEt != null && dockerfilePath != null && !dockerfilePath.trim().isEmpty()) {
            dockerfileEt.setText(dockerfilePath.trim());
        }
        if (ctxEt != null) ctxEt.setText(".");
        if (targetTagEt != null && targetTagEt.getText().toString().trim().isEmpty()) {
            targetTagEt.setText("arm64");
        }
        updateBuildPreview();
        host.toast("已带入 GitHub 源码信息，请审阅参数后手动开始拉取或构建");
    }

    void syncEngineState() {
        boolean vmReady = GuestService.canSend();
        Arm64BuildWorkflow.BuildNode node = selectedNode();
        boolean isLocal = node.isLocal();
        UiKit.setBtnEnabled(regRefreshBtn, vmReady);
        UiKit.setBtnEnabled(regGcBtn, vmReady);
        UiKit.setBtnEnabled(initBuilderBtn, vmReady);
        UiKit.setBtnEnabled(cloneReviewBtn, vmReady && isLocal);
        UiKit.setBtnEnabled(buildPushBtn, vmReady && isLocal);
        UiKit.setBtnEnabled(probeNodeBtn, isLocal ? vmReady : true);
        if (localEngineRow != null) localEngineRow.setVisibility(isLocal ? View.VISIBLE : View.GONE);
        if (localActionRow != null) localActionRow.setVisibility(isLocal ? View.VISIBLE : View.GONE);
        if (remoteActionRow != null) remoteActionRow.setVisibility(isLocal ? View.GONE : View.VISIBLE);
        if (initBuilderBtn != null) initBuilderBtn.setVisibility(isLocal ? View.VISIBLE : View.GONE);
        if (deployBuilderBtn != null) deployBuilderBtn.setVisibility(isLocal ? View.VISIBLE : View.GONE);
        updateRegistryLanStatus();
        updateBuildPreview();
    }

    private void renderNodes() {
        if (nodesListBox == null) return;
        nodesListBox.removeAllViews();
        List<Arm64BuildWorkflow.BuildNode> nodes = nodeStore().listNodes();
        boolean stillPresent = false;
        for (Arm64BuildWorkflow.BuildNode n : nodes) {
            if (n.id.equals(selectedNodeId)) { stillPresent = true; break; }
        }
        if (!stillPresent) selectedNodeId = Arm64BuildWorkflow.LOCAL_NODE_ID;

        for (Arm64BuildWorkflow.BuildNode n : nodes) {
            boolean sel = n.id.equals(selectedNodeId);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
            row.setBackground(UiKit.roundBg(
                    sel ? UiKit.withAlpha(p.ACCENT, p.dark ? 36 : 24) : p.BG,
                    UiKit.dp(activity, 10), sel ? p.ACCENT : p.EDGE, UiKit.dp(activity, 1)));

            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout tr = new LinearLayout(activity);
            tr.setOrientation(LinearLayout.HORIZONTAL);
            tr.setGravity(Gravity.CENTER_VERTICAL);
            tr.addView(UiKit.text(activity, n.name, 13, sel ? p.ACCENT : p.FG, true), UiKit.gapEnd(activity, 6));
            tr.addView(UiKit.badge(activity, n.isLocal() ? "本机" : "SSH 远端",
                    n.isLocal() ? p.SUCCESS : p.INFO,
                    UiKit.withAlpha(n.isLocal() ? p.SUCCESS : p.INFO, 30)));
            col.addView(tr);
            String desc = n.isLocal()
                    ? n.notes
                    : (n.sshUser + "@" + n.host + ":" + n.sshPort + " · " + n.archHint
                            + (n.supportsBuildx ? " · buildx" : "") + (n.notes.isEmpty() ? "" : " · " + n.notes));
            col.addView(UiKit.mono(activity, desc, 10, p.MUTED), UiKit.gapTop(activity, 3));
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (!n.isLocal()) {
                Button editBtn = UiKit.button(activity, p, "编辑", UiKit.BtnStyle.SECONDARY, true);
                editBtn.setOnClickListener(v -> showAddNodeDialog(n));
                row.addView(editBtn, UiKit.gapEnd(activity, 4));
                Button delBtn = UiKit.button(activity, p, "删", UiKit.BtnStyle.DANGER, true);
                delBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, p.dialogTheme)
                        .setTitle("移除构建节点「" + n.name + "」？")
                        .setPositiveButton("移除", (d, w) -> {
                            try {
                                nodeStore().deleteRemoteNode(n.id);
                                if (n.id.equals(selectedNodeId)) selectedNodeId = Arm64BuildWorkflow.LOCAL_NODE_ID;
                                renderNodes();
                                syncEngineState();
                            } catch (IOException ex) { host.toast("移除失败：" + ex.getMessage()); }
                        }).setNegativeButton("取消", null).show());
                row.addView(delBtn);
            }
            row.setOnClickListener(v -> {
                selectedNodeId = n.id;
                renderNodes();
                syncEngineState();
            });
            nodesListBox.addView(row, UiKit.gapTop(activity, 6));
        }
    }

    private void showAddNodeDialog(Arm64BuildWorkflow.BuildNode existing) {
        ScrollView sv = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 12), UiKit.dp(activity, 18), UiKit.dp(activity, 12));

        EditText nameEt = UiKit.input(activity, p, "节点名称（如 客厅 Ubuntu 主机）", false);
        EditText hostEt = UiKit.input(activity, p, "局域网 IP / 主机名（如 192.168.1.50）", true);
        EditText portEt = UiKit.input(activity, p, "SSH 端口（默认 22）", true);
        EditText userEt = UiKit.input(activity, p, "SSH 用户名（如 ubuntu）", true);
        EditText keyEt = UiKit.input(activity, p, "SSH 私钥路径（可选，如 ~/.ssh/id_ed25519）", true);
        EditText archEt = UiKit.input(activity, p, "架构提示（x86_64 / arm64 / unknown）", true);
        EditText workEt = UiKit.input(activity, p, "远端工作目录（默认 ~/u39-builds）", true);
        EditText notesEt = UiKit.input(activity, p, "备注（可选）", false);
        CheckBox buildxCb = new CheckBox(activity);
        buildxCb.setText("已安装 docker buildx（支持 x86_64 跨编 ARM64）");
        buildxCb.setTextColor(p.FG);
        buildxCb.setChecked(existing == null || existing.supportsBuildx);

        if (existing != null) {
            nameEt.setText(existing.name);
            hostEt.setText(existing.host);
            portEt.setText(String.valueOf(existing.sshPort));
            userEt.setText(existing.sshUser);
            keyEt.setText(existing.sshKeyPath);
            archEt.setText(existing.archHint);
            workEt.setText(existing.remoteWorkDir);
            notesEt.setText(existing.notes);
        } else {
            portEt.setText("22");
            workEt.setText("~/u39-builds");
            archEt.setText("x86_64");
        }

        box.addView(UiKit.text(activity, "安全提示：不保存明文 SSH 密码，请在终端中配合 SSH 密钥登录。", 11, p.MUTED, false));
        box.addView(nameEt, UiKit.gapTop(activity, 8));
        box.addView(hostEt, UiKit.gapTop(activity, 6));
        box.addView(portEt, UiKit.gapTop(activity, 6));
        box.addView(userEt, UiKit.gapTop(activity, 6));
        box.addView(keyEt, UiKit.gapTop(activity, 6));
        box.addView(archEt, UiKit.gapTop(activity, 6));
        box.addView(workEt, UiKit.gapTop(activity, 6));
        box.addView(notesEt, UiKit.gapTop(activity, 6));
        box.addView(buildxCb, UiKit.gapTop(activity, 6));
        sv.addView(box);

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(existing == null ? "添加局域网 Linux 构建节点" : "编辑构建节点")
                .setView(sv)
                .setPositiveButton("保存", (d, w) -> {
                    int port = 22;
                    try { port = Integer.parseInt(portEt.getText().toString().trim()); } catch (NumberFormatException ignored) {}
                    try {
                        Arm64BuildWorkflow.BuildNode saved = nodeStore().saveRemoteNode(
                                existing != null ? existing.id : null,
                                nameEt.getText().toString(),
                                hostEt.getText().toString(),
                                port,
                                userEt.getText().toString(),
                                keyEt.getText().toString(),
                                archEt.getText().toString(),
                                buildxCb.isChecked(),
                                workEt.getText().toString(),
                                notesEt.getText().toString());
                        selectedNodeId = saved.id;
                        renderNodes();
                        syncEngineState();
                        host.toast("已保存节点「" + saved.name + "」");
                    } catch (IOException ex) {
                        host.toast("保存失败：" + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateBuildPreview() {
        if (targetPreviewTv == null) return;
        Arm64BuildWorkflow.BuildNode node = selectedNode();
        PortForwardStore.Mapping regMap = LocalRegistryClient.findRegistryMapping(host.activePortStore());
        int hostPort = regMap != null ? regMap.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String endpoint = node.isLocal()
                ? LocalRegistryClient.LOCAL_ENDPOINT
                : (safeLanIp() + ":" + hostPort);

        String repo = targetRepoEt != null ? LocalRegistryClient.sanitizeRepoName(targetRepoEt.getText().toString()) : "";
        String tag = targetTagEt != null ? LocalRegistryClient.sanitizeTag(targetTagEt.getText().toString()) : "arm64";
        String targetText = (repo.isEmpty() || tag.isEmpty())
                ? (endpoint + "/<owner/repo>:" + (tag.isEmpty() ? "arm64" : tag))
                : (endpoint + "/" + repo + ":" + tag);
        targetPreviewTv.setText("执行节点：" + node.name + "\n目标镜像：" + targetText);

        if (memAdviceTv != null) {
            int memMb = host.activeContext().memMb;
            if (node.isLocal() && memMb < 1024) {
                memAdviceTv.setText("内存提示：当前本机 UML 内存为 " + memMb + " MiB。构建 Go/Node/Python 轻量项目前建议在「设置」调至 1024 MiB；大型项目请改用局域网 Linux 节点。");
                memAdviceTv.setVisibility(View.VISIBLE);
            } else {
                memAdviceTv.setVisibility(View.GONE);
            }
        }
        if (lanWarnTv != null) {
            if (!node.isLocal() && (regMap == null || !regMap.lanExposed)) {
                lanWarnTv.setText("⚠ 当前私有仓库未开放局域网监听（" + endpoint + "），远端节点可能无法推送。请先到「私有仓库」点击「开放局域网」并重启 Linux。");
                lanWarnTv.setVisibility(View.VISIBLE);
            } else {
                lanWarnTv.setVisibility(View.GONE);
            }
        }
    }

    private Arm64BuildWorkflow.BuildSpec collectBuildSpec() {
        Arm64BuildWorkflow.BuildNode node = selectedNode();
        PortForwardStore.Mapping regMap = LocalRegistryClient.findRegistryMapping(host.activePortStore());
        int hostPort = regMap != null ? regMap.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String endpoint = node.isLocal()
                ? LocalRegistryClient.LOCAL_ENDPOINT
                : (safeLanIp() + ":" + hostPort);
        String rawRepo = repoUrlEt != null ? repoUrlEt.getText().toString() : "";
        String url = Arm64BuildWorkflow.normalizeGitRepoUrl(rawRepo);
        if (url.isEmpty()) throw new IllegalArgumentException("请输入有效的 Git 仓库地址（如 owner/repo 或 https://github.com/owner/repo）");
        String targetRepo = targetRepoEt != null ? targetRepoEt.getText().toString().trim() : "";
        if (targetRepo.isEmpty()) targetRepo = Arm64BuildWorkflow.deriveDefaultRepoName(url);
        String cleanRepo = LocalRegistryClient.sanitizeRepoName(targetRepo);
        if (cleanRepo.isEmpty()) throw new IllegalArgumentException("目标镜像名格式无效（仅限小写字母/数字/._-/）");
        String tag = LocalRegistryClient.sanitizeTag(targetTagEt != null ? targetTagEt.getText().toString() : "arm64");
        if (tag.isEmpty()) throw new IllegalArgumentException("目标标签格式无效");
        String ctx = Arm64BuildWorkflow.sanitizeRelativePath(ctxEt != null ? ctxEt.getText().toString() : ".", ".");
        if (ctx.isEmpty()) throw new IllegalArgumentException("构建上下文路径无效（不允许 .. 或绝对路径）");
        String df = Arm64BuildWorkflow.sanitizeRelativePath(dockerfileEt != null ? dockerfileEt.getText().toString() : "Dockerfile", "Dockerfile");
        if (df.isEmpty()) throw new IllegalArgumentException("Dockerfile 路径无效（不允许 .. 或绝对路径）");
        String branch = branchEt != null ? branchEt.getText().toString().trim() : "";
        if (!branch.isEmpty() && Arm64BuildWorkflow.sanitizeBranch(branch).isEmpty()) {
            throw new IllegalArgumentException("分支/Tag 名称包含非法字符");
        }
        List<String> args = Arm64BuildWorkflow.sanitizeBuildArgs(buildArgsEt != null ? buildArgsEt.getText().toString() : "");
        return new Arm64BuildWorkflow.BuildSpec(
                url, branch, ctx, df, cleanRepo, tag, endpoint, selectedEngine, args,
                limitConcCb == null || limitConcCb.isChecked(),
                cleanupSrcCb == null || cleanupSrcCb.isChecked(),
                pruneCacheCb != null && pruneCacheCb.isChecked());
    }

    private void initLocalBuilderEnv() {
        if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
        String tok = GuestService.sessionToken;
        host.toast("正在初始化 /persist/builder 与 u39-build.sh …");
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, Arm64BuildWorkflow.buildInitBuilderEnvCommand(), 15000, null);
            ui.post(() -> showTextDrawer("builder_init", "本机编译环境初始化",
                    Arm64BuildWorkflow.BUILDER_ROOT,
                    r.exitCode == 0 ? ("初始化完成：\n" + r.output + "\n\nCLI 用法：\n" + Arm64BuildWorkflow.SCRIPT_PATH + " <repo_url> <target_repo> [tag]")
                            : ("初始化失败：" + r.output)));
        });
    }

    private void deployBuilderTemplate() {
        host.onImportTemplateToCompose(
                "ARM64 源码编译环境 (Builder)",
                Arm64BuildWorkflow.buildBuilderComposeYaml(),
                "# 编译环境容器配置\nTZ=Asia/Shanghai\nBUILDER_EXTRA_PKGS=git curl bash jq ca-certificates\n");
    }

    private void probeSelectedNode() {
        Arm64BuildWorkflow.BuildNode node = selectedNode();
        PortForwardStore.Mapping regMap = LocalRegistryClient.findRegistryMapping(host.activePortStore());
        int hostPort = regMap != null ? regMap.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        if (!node.isLocal()) {
            String cmd = Arm64BuildWorkflow.buildRemoteNodeProbeCommand(node, safeLanIp(), hostPort);
            host.onOpenSshSession("探测: " + node.name, cmd);
            return;
        }
        if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
        String tok = GuestService.sessionToken;
        host.toast("正在探测本机 UML 构建能力…");
        bg.execute(() -> {
            PtyClient.ExecResult r = PtyClient.exec(tok, Arm64BuildWorkflow.buildLocalNodeProbeCommand(), 15000, null);
            ui.post(() -> showTextDrawer("probe_local", "节点能力探测 · 平板本机 UML", "local-uml",
                    r.output == null || r.output.isEmpty() ? "(无输出)" : r.output));
        });
    }

    // =========================================================================
    // STAGE 1: CLONE + DOCKERFILE ARM64 AUDIT + 64 KiB SAFE INLINE EDITOR
    // =========================================================================

    private void runStage1CloneAndReview() {
        if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
        final Arm64BuildWorkflow.BuildSpec spec;
        try {
            spec = collectBuildSpec();
        } catch (IllegalArgumentException ex) {
            host.toast(ex.getMessage());
            return;
        }
        String slug = Arm64BuildWorkflow.deriveSourceSlug(spec.targetRepo);
        String guestDfPath = Arm64BuildWorkflow.resolveGuestDockerfilePath(slug, spec.contextDir, spec.dockerfilePath);
        String tok = GuestService.sessionToken;
        host.toast("正在拉取源码并读取 Dockerfile…");
        bg.execute(() -> {
            PtyClient.ExecResult cloneRes = PtyClient.exec(tok, Arm64BuildWorkflow.buildLocalCloneCommand(spec), 120000, null);
            if (cloneRes.exitCode != 0) {
                ui.post(() -> showTextDrawer("clone_err", "拉取源码失败", spec.repoUrl,
                        "退出码：" + cloneRes.exitCode + "\n" + cloneRes.output));
                return;
            }
            FileGuard.FileReadResult readRes = DockerClient.readFileSafe(tok, guestDfPath);
            ui.post(() -> openDockerfileReviewDrawer(spec, guestDfPath, readRes));
        });
    }

    private void openDockerfileReviewDrawer(Arm64BuildWorkflow.BuildSpec spec,
                                            String guestDfPath,
                                            FileGuard.FileReadResult readRes) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        boolean editable = readRes != null && readRes.status == FileGuard.ReadStatus.OK;
        String content = readRes != null && readRes.content != null ? readRes.content : "";
        Arm64BuildWorkflow.DockerfileAudit audit = Arm64BuildWorkflow.auditDockerfile(content);

        if (readRes != null && readRes.status != FileGuard.ReadStatus.OK) {
            box.addView(UiKit.text(activity, "读取 Dockerfile 状态：" + readRes.status.name() + "\n" + readRes.errorMessage,
                    12, p.ERROR, true));
        }
        if (audit.hasWarnings) {
            StringBuilder wb = new StringBuilder("ARM64 静态审计提醒：\n");
            for (String w : audit.warnings) wb.append("• ").append(w).append('\n');
            TextView warnTv = UiKit.text(activity, wb.toString().trim(), 11, p.WARN, false);
            warnTv.setBackground(UiKit.roundBg(UiKit.withAlpha(p.WARN, 26), UiKit.dp(activity, 8), p.WARN, UiKit.dp(activity, 1)));
            warnTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
            box.addView(warnTv, UiKit.gapTop(activity, 6));
        } else if (editable) {
            box.addView(UiKit.text(activity, "✓ 未发现明显的硬编码 amd64 / 重型编译风险。", 11, p.SUCCESS, true),
                    UiKit.gapTop(activity, 6));
        }

        box.addView(UiKit.text(activity, editable ? "可直接修正 Dockerfile（64 KiB 安全护栏）" : "仅只读查看（无法编辑）", 12, p.FG, true),
                UiKit.gapTop(activity, 10));
        EditText ed = new EditText(activity);
        ed.setTypeface(Typeface.MONOSPACE);
        ed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        ed.setTextColor(p.terminalText);
        ed.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        ed.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        ed.setGravity(Gravity.TOP | Gravity.START);
        ed.setHorizontallyScrolling(true);
        ed.setMinLines(12);
        ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ed.setText(content);
        ed.setEnabled(editable);
        box.addView(ed, UiKit.gapTop(activity, 6));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button saveOnlyBtn = UiKit.button(activity, p, "仅保存", UiKit.BtnStyle.SECONDARY, true);
        Button saveBuildBtn = UiKit.button(activity, p, "保存并开始构建推送", UiKit.BtnStyle.PRIMARY, true);
        UiKit.setBtnEnabled(saveOnlyBtn, editable);
        UiKit.setBtnEnabled(saveBuildBtn, editable);

        saveOnlyBtn.setOnClickListener(v -> saveDockerfileAndOptionallyBuild(guestDfPath, ed.getText().toString(), readRes, spec, false));
        saveBuildBtn.setOnClickListener(v -> saveDockerfileAndOptionallyBuild(guestDfPath, ed.getText().toString(), readRes, spec, true));
        footer.addView(saveOnlyBtn, UiKit.gapEnd(activity, 8));
        footer.addView(saveBuildBtn);

        drawer.open("dockerfile:" + guestDfPath, "审阅 Dockerfile", guestDfPath, box, footer, true, null);
    }

    private void saveDockerfileAndOptionallyBuild(String guestDfPath, String newText,
                                                  FileGuard.FileReadResult orig,
                                                  Arm64BuildWorkflow.BuildSpec spec,
                                                  boolean startBuild) {
        String tok = GuestService.sessionToken;
        bg.execute(() -> {
            FileGuard.FileWriteResult wr = DockerClient.writeFileSafe(
                    tok, guestDfPath, newText, orig.actualSize, orig.mtimeSec, false);
            ui.post(() -> {
                if (wr.status != FileGuard.WriteStatus.OK) {
                    host.toast("保存 Dockerfile 失败：" + wr.message);
                    return;
                }
                host.toast("Dockerfile 已原子保存");
                if (startBuild) {
                    executeLocalBuildDrawer(spec);
                }
            });
        });
    }

    // =========================================================================
    // STAGE 2: STREAMING BUILD & PUSH (LOCAL UML) + REMOTE SSH LAUNCH
    // =========================================================================

    private void runStage2BuildAndPush() {
        if (!GuestService.canSend()) { host.toast("请先启动 Linux 虚拟机"); return; }
        final Arm64BuildWorkflow.BuildSpec spec;
        try {
            spec = collectBuildSpec();
        } catch (IllegalArgumentException ex) {
            host.toast(ex.getMessage());
            return;
        }
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("确认开始本机 ARM64 构建？")
                .setMessage("仓库：" + spec.repoUrl + "\n"
                        + "目标：" + spec.registryEndpoint + "/" + spec.targetRepo + ":" + spec.targetTag + "\n"
                        + "引擎：" + spec.engine.name() + "（若 BuildKit 不可用将自动回退 DOCKER_BUILDKIT=0）")
                .setPositiveButton("开始构建并推送", (d, w) -> executeLocalBuildDrawer(spec))
                .setNegativeButton("取消", null)
                .show();
    }

    private void executeLocalBuildDrawer(Arm64BuildWorkflow.BuildSpec spec) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) return;
        String targetRef = LocalRegistryClient.buildImageRef(spec.registryEndpoint, spec.targetRepo, spec.targetTag);
        String cmd = Arm64BuildWorkflow.buildLocalBuildAndPushCommand(spec);
        String targetId = "build_log:" + targetRef;

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 10));

        TextView statusTv = UiKit.text(activity, "正在构建并推送至 " + targetRef + " …", 12, p.ACCENT, true);
        root.addView(statusTv);

        ScrollView logScroll = new ScrollView(activity);
        logScroll.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        TextView logTv = UiKit.mono(activity, "$ " + targetRef + "\n", 10, p.terminalText);
        logTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        logTv.setTextIsSelectable(true);
        logScroll.addView(logTv);
        root.addView(logScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button copyBtn = UiKit.button(activity, p, "复制日志", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> copyText("u39-build-log", logTv.getText().toString(), "已复制构建日志"));
        footer.addView(copyBtn, UiKit.gapEnd(activity, 6));
        Button termBtn = UiKit.button(activity, p, "切到终端", UiKit.BtnStyle.SECONDARY, true);
        termBtn.setOnClickListener(v -> { drawer.close(); host.onOpenInTerminal(cmd); });
        footer.addView(termBtn, UiKit.gapEnd(activity, 6));
        Button regBtn = UiKit.button(activity, p, "刷新仓库", UiKit.BtnStyle.PRIMARY, true);
        regBtn.setOnClickListener(v -> { drawer.close(); refreshRegistry(); });
        footer.addView(regBtn);

        final long sessionToken = drawer.open(targetId, "ARM64 构建日志", targetRef, root, footer, false, null);
        final StringBuilder fullLog = new StringBuilder();
        String tok = GuestService.sessionToken;

        bg.execute(() -> {
            PtyClient.ExecResult res = PtyClient.exec(tok, cmd, 1800000, line -> {
                if (fullLog.length() < 98304) fullLog.append(line).append('\n');
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionToken, targetId)) return;
                    logTv.append(line + "\n");
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                });
            });
            boolean ok = res.exitCode == 0;
            String summary = ok ? "构建并推送成功"
                    : ((res.exitCode == 137 || res.exitCode == 139)
                            ? ("内存/运行时受限 (rc=" + res.exitCode + ")，建议改用局域网 Linux 节点构建")
                            : ("失败 (rc=" + res.exitCode + ")"));
            try {
                historyStore().record(new Arm64BuildWorkflow.BuildRecord(
                        System.currentTimeMillis(), Arm64BuildWorkflow.LOCAL_NODE_ID,
                        "平板本机 UML (ARM64)", spec.repoUrl, targetRef, ok, summary));
            } catch (IOException ignored) { }

            ui.post(() -> {
                renderHistory();
                if (ok) {
                    host.onRefreshImages();
                    refreshRegistry();
                }
                if (!drawer.isSessionActive(sessionToken, targetId)) return;
                if (ok) {
                    statusTv.setText("✓ 构建并推送成功：" + targetRef);
                    statusTv.setTextColor(p.SUCCESS);
                } else {
                    String extra = (res.exitCode == 137 || res.exitCode == 139)
                            ? "（平板 UML 内存/V8 受限，建议在「远程集群」纳管局域网 Linux 节点跨机编译）"
                            : "";
                    statusTv.setText("✕ 构建失败（退出码 " + res.exitCode + "）" + extra);
                    statusTv.setTextColor(p.ERROR);
                }
                if (fullLog.length() == 0 && res.output != null && !res.output.isEmpty()) {
                    logTv.append(res.output + "\n");
                }
            });
        });
    }

    private void showRemoteBuildDrawer() {
        final Arm64BuildWorkflow.BuildNode node = selectedNode();
        final Arm64BuildWorkflow.BuildSpec spec;
        try {
            spec = collectBuildSpec();
        } catch (IllegalArgumentException ex) {
            host.toast(ex.getMessage());
            return;
        }
        PortForwardStore.Mapping regMap = LocalRegistryClient.findRegistryMapping(host.activePortStore());
        int hostPort = regMap != null ? regMap.hostPort : LocalRegistryClient.DEFAULT_HOST_PORT;
        String lanIp = safeLanIp();
        String script = Arm64BuildWorkflow.buildRemoteBuildScript(node, spec, lanIp, hostPort);
        String sshCmd = Arm64BuildWorkflow.buildRemoteSshLaunchCommand(node, spec, lanIp, hostPort);
        String targetRef = lanIp + ":" + hostPort + "/" + spec.targetRepo + ":" + spec.targetTag;

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        box.addView(UiKit.text(activity, "远端节点：" + node.name + "（" + node.sshUser + "@" + node.host + ":" + node.sshPort + "）", 12, p.FG, true));
        box.addView(UiKit.text(activity, "将使用 SSH 传输以下脚本，在远端编译 ARM64 并推送至平板仓库 " + targetRef, 11, p.MUTED, false),
                UiKit.gapTop(activity, 4));
        if (regMap == null || !regMap.lanExposed) {
            box.addView(UiKit.text(activity, "⚠ 平板私有仓库尚未开放局域网端口 :" + hostPort + "，远端推送前请先在「私有仓库」开启并重启 Linux。", 11, p.WARN, true),
                    UiKit.gapTop(activity, 6));
        }

        TextView tv = UiKit.mono(activity, script, 10, p.terminalText);
        tv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        tv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        tv.setTextIsSelectable(true);
        box.addView(tv, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button copyBtn = UiKit.button(activity, p, "复制构建脚本", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> copyText("u39-remote-build", script, "已复制远端构建脚本"));
        footer.addView(copyBtn, UiKit.gapEnd(activity, 8));
        Button launchBtn = UiKit.button(activity, p, "在终端通过 SSH 启动", UiKit.BtnStyle.PRIMARY, true);
        launchBtn.setOnClickListener(v -> {
            try {
                historyStore().record(new Arm64BuildWorkflow.BuildRecord(
                        System.currentTimeMillis(), node.id, node.name, spec.repoUrl, targetRef, true, "已移交 SSH 终端执行"));
                renderHistory();
            } catch (IOException ignored) { }
            host.drawer().close();
            host.onOpenSshSession("构建: " + node.name, sshCmd);
        });
        footer.addView(launchBtn);

        host.drawer().open("remote_build:" + node.id, "远端 Linux ARM64 构建", targetRef, box, footer, true, null);
    }

    private void renderHistory() {
        if (historyListBox == null) return;
        historyListBox.removeAllViews();
        List<Arm64BuildWorkflow.BuildRecord> list = historyStore().listRecent();
        if (list.isEmpty()) {
            historyListBox.addView(UiKit.text(activity, "暂无构建记录", 12, p.MUTED, false));
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        int cap = Math.min(list.size(), 10);
        for (int i = 0; i < cap; i++) {
            Arm64BuildWorkflow.BuildRecord rec = list.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
            row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 8), UiKit.dp(activity, 8));

            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(UiKit.mono(activity, rec.targetRef, 11, p.FG));
            String ts = rec.timestampMs > 0 ? fmt.format(new Date(rec.timestampMs)) : "";
            col.addView(UiKit.text(activity, ts + " · " + rec.nodeName + " · " + rec.summary,
                    10, rec.success ? p.SUCCESS : p.ERROR, false), UiKit.gapTop(activity, 2));
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button refillBtn = UiKit.button(activity, p, "回填", UiKit.BtnStyle.SECONDARY, true);
            refillBtn.setOnClickListener(v -> {
                if (repoUrlEt != null) {
                    targetRepoManuallyEdited = false;
                    repoUrlEt.setText(rec.repoUrl);
                }
            });
            row.addView(refillBtn, UiKit.gapEnd(activity, 4));

            Button runBtn = UiKit.button(activity, p, "▶ 运行", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            runBtn.setOnClickListener(v -> host.onRunContainer(rec.targetRef, "", ""));
            row.addView(runBtn);

            historyListBox.addView(row, UiKit.gapTop(activity, 6));
        }
    }

    // =========================================================================
    // HELPERS
    // =========================================================================

    private void showTextDrawer(String targetId, String title, String subtitle, String body) {
        InspectorDrawer drawer = host.drawer();
        if (drawer == null) { host.toast(title); return; }
        TextView tv = UiKit.mono(activity, body, 11, p.terminalText);
        tv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        tv.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        tv.setTextIsSelectable(true);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        box.addView(tv);
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button copyBtn = UiKit.button(activity, p, "复制内容", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> copyText("u39-bld-txt", body, "已复制内容"));
        footer.addView(copyBtn, UiKit.gapEnd(activity, 8));
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.PRIMARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(closeBtn);
        drawer.open(targetId, title, subtitle, box, footer, true, null);
    }

    private String safeLanIp() {
        String ip = host.detectLanIp();
        if (ip == null || ip.trim().isEmpty() || "127.0.0.1".equals(ip.trim())) {
            return "<平板局域网IP>";
        }
        return ip.trim();
    }

    private void copyText(String label, String text, String okMsg) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            host.toast(okMsg);
        }
    }
}
