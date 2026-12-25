package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * v9.0.0 Extracted Host Ops & Cluster Operations Drawers:
 * - 5-tab Host Ops Center (Systemd with status filter chips/search/reset-failed, Processes, Crontab, Firewall, Packages)
 * - Remote Docker Containers & Remote Compose Deploy drawers
 * - Persistent SSH Port Forwarding Manager (-L / -R / -D SOCKS5)
 * - Reusable Snippets Library & Multi-Node Concurrent Batch Runner
 */
final class ClusterOpsDrawer {
    interface Callbacks {
        InspectorDrawer drawer();
        ClusterStateStore store();
        Arm64BuildWorkflow.NodeStore nodeStore();
        SnippetStore snippetStore();
        SshTunnelStore sshTunnelStore();
        void ensureAuthenticated(Arm64BuildWorkflow.BuildNode node, Runnable onOk);
        void onOpenNativeSsh(Arm64BuildWorkflow.BuildNode node, String title, String initialCmd);
        void copyText(String label, String text, String okMsg);
        void toast(String msg);
    }

    private final Activity activity;
    private final ThemePalette p;
    private final ExecutorService bg;
    private final Handler ui;
    private final Callbacks cb;

    ClusterOpsDrawer(Activity activity, ThemePalette p, ExecutorService bg, Handler ui, Callbacks cb) {
        this.activity = activity;
        this.p = p;
        this.bg = bg;
        this.ui = ui;
        this.cb = cb;
    }

    void showRemoteContainersDrawer(Arm64BuildWorkflow.BuildNode node) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        TextView statusTv = UiKit.text(activity, "正在通过 SSH 读取 " + node.name + " 上的容器列表…", 12, p.ACCENT, true);
        box.addView(statusTv);
        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(listBox, UiKit.gapTop(activity, 8));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshBtn = UiKit.button(activity, p, "刷新列表", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(refreshBtn, UiKit.gapEnd(activity, 6));
        footer.addView(closeBtn);

        final String targetId = "remote_conts:" + node.id;
        final long sessionToken = drawer.open(targetId, "远程容器 · " + node.name,
                node.sshUser + "@" + node.host + ":" + node.sshPort, box, footer, true, null);

        final Runnable[] loaderHolder = new Runnable[1];
        loaderHolder[0] = () -> {
            statusTv.setText("正在刷新远程容器…");
            bg.execute(() -> {
                PtyClient.ExecResult r = NativeSshManager.shared().exec(node, LanClusterManager.rawDockerPsScript(), 15000, null);
                List<LanClusterManager.RemoteContainer> list = r.exitCode == 0
                        ? LanClusterManager.parseRemoteContainers(r.output)
                        : new ArrayList<LanClusterManager.RemoteContainer>();
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionToken, targetId)) return;
                    listBox.removeAllViews();
                    if (r.exitCode != 0) {
                        statusTv.setText("读取失败：" + r.output);
                        statusTv.setTextColor(p.ERROR);
                        return;
                    }
                    statusTv.setText("共 " + list.size() + " 个远程容器");
                    statusTv.setTextColor(p.SUCCESS);
                    if (list.isEmpty()) {
                        listBox.addView(UiKit.text(activity, "远端暂无 Docker 容器", 12, p.MUTED, false));
                        return;
                    }
                    for (LanClusterManager.RemoteContainer rc : list) {
                        LinearLayout row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.VERTICAL);
                        row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                        row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                        LinearLayout hr = new LinearLayout(activity);
                        hr.setOrientation(LinearLayout.HORIZONTAL);
                        hr.setGravity(Gravity.CENTER_VERTICAL);
                        hr.addView(UiKit.dot(activity, rc.isRunning() ? p.SUCCESS : p.MUTED, 7, 6));
                        hr.addView(UiKit.text(activity, rc.name, 13, p.FG, true),
                                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        hr.addView(UiKit.badge(activity, rc.state, rc.isRunning() ? p.SUCCESS : p.MUTED,
                                UiKit.withAlpha(rc.isRunning() ? p.SUCCESS : p.MUTED, 28)));
                        row.addView(hr);
                        row.addView(UiKit.mono(activity, rc.image + (rc.ports.isEmpty() ? "" : "\n" + rc.ports), 10, p.MUTED),
                                UiKit.gapTop(activity, 3));

                        LinearLayout btnRow = new LinearLayout(activity);
                        btnRow.setOrientation(LinearLayout.HORIZONTAL);
                        String[][] ops = rc.isRunning()
                                ? new String[][]{{"停止", "stop"}, {"重启", "restart"}, {"日志", "logs"}}
                                : new String[][]{{"启动", "start"}, {"日志", "logs"}};
                        for (String[] op : ops) {
                            Button b = UiKit.button(activity, p, op[0], UiKit.BtnStyle.SECONDARY, true);
                            final String action = op[1];
                            b.setOnClickListener(v -> runRemoteContainerAction(node, rc, action, loaderHolder[0]));
                            btnRow.addView(b, UiKit.gapEnd(activity, 6));
                        }
                        row.addView(UiKit.scrollableRow(activity, btnRow), UiKit.gapTop(activity, 6));
                        listBox.addView(row, UiKit.gapBottom(activity, 6));
                    }
                });
            });
        };
        refreshBtn.setOnClickListener(v -> loaderHolder[0].run());
        loaderHolder[0].run();
    }

    private void runRemoteContainerAction(Arm64BuildWorkflow.BuildNode node,
                                          LanClusterManager.RemoteContainer rc,
                                          String action,
                                          Runnable onDone) {
        String rawCmd = LanClusterManager.rawDockerActionScript(action, rc.id);
        cb.toast("正在对远端 " + rc.name + " 执行 " + action + "…");
        bg.execute(() -> {
            PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawCmd, 30000, null);
            ui.post(() -> {
                if ("logs".equals(action)) {
                    showTextDrawer("rlogs:" + rc.id, "远程日志 · " + rc.name, node.name,
                            r.output == null || r.output.isEmpty() ? "(无日志输出)" : r.output);
                    return;
                }
                cb.toast(r.exitCode == 0 ? ("已完成：" + action + " " + rc.name) : ("失败：" + r.output));
                if (onDone != null) onDone.run();
            });
        });
    }

    // =========================================================================
    // DRAWER: REMOTE COMPOSE DEPLOY
    // =========================================================================

    void showRemoteComposeDrawer(Arm64BuildWorkflow.BuildNode node) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        box.addView(UiKit.text(activity, "Compose 项目名（小写字母/数字/-/_）", 12, p.FG, true));
        EditText projEt = UiKit.input(activity, p, "例如 remote-app", true);
        projEt.setText("remote-app");
        box.addView(projEt, UiKit.gapTop(activity, 4));
        box.addView(UiKit.text(activity, "compose.yml 内容", 12, p.FG, true), UiKit.gapTop(activity, 10));
        EditText yamlEt = new EditText(activity);
        yamlEt.setTypeface(Typeface.MONOSPACE);
        yamlEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        yamlEt.setTextColor(p.terminalText);
        yamlEt.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        yamlEt.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        yamlEt.setGravity(Gravity.TOP | Gravity.START);
        yamlEt.setMinLines(10);
        yamlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        yamlEt.setText("services:\n  web:\n    image: nginx:alpine\n    restart: unless-stopped\n    ports:\n      - \"18080:80\"\n");
        box.addView(yamlEt, UiKit.gapTop(activity, 4));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancelBtn = UiKit.button(activity, p, "取消", UiKit.BtnStyle.SECONDARY, true);
        cancelBtn.setOnClickListener(v -> drawer.close());
        Button deployBtn = UiKit.button(activity, p, "推送并部署到远端", UiKit.BtnStyle.PRIMARY, true);
        deployBtn.setOnClickListener(v -> {
            String rawScript;
            try {
                rawScript = LanClusterManager.rawComposeDeployScript(
                        node, projEt.getText().toString(), yamlEt.getText().toString());
            } catch (IllegalArgumentException ex) {
                cb.toast(ex.getMessage());
                return;
            }
            cb.toast("正在推送 Compose 并部署到 " + node.name + "…");
            bg.execute(() -> {
                PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 120000, null);
                ui.post(() -> showTextDrawer("rcomp:" + node.id,
                        r.exitCode == 0 ? ("远端部署完成 · " + node.name) : ("远端部署失败 · " + node.name),
                        projEt.getText().toString(),
                        r.output == null || r.output.isEmpty() ? "(无输出)" : r.output));
            });
        });
        footer.addView(cancelBtn, UiKit.gapEnd(activity, 8));
        footer.addView(deployBtn);
        drawer.open("rcompose:" + node.id, "远端 Compose 部署", node.name, box, footer, true, null);
    }

    // =========================================================================
    // DIALOGS: NODE EDITOR & SSH PORT TUNNEL
    // =========================================================================

    void showTunnelManagerDrawer(Arm64BuildWorkflow.BuildNode node) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        box.addView(UiKit.text(activity,
                "持久化管理该主机的本地转发 (-L)、远端转发 (-R) 与 SOCKS5 动态代理 (-D)，点击「启动隧道」即可在终端建立通道。",
                11, p.MUTED, false));
        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(listBox, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button addBtn = UiKit.button(activity, p, "+ 新建转发规则", UiKit.BtnStyle.PRIMARY, true);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(addBtn, UiKit.gapEnd(activity, 8));
        footer.addView(closeBtn);

        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            listBox.removeAllViews();
            List<SshTunnelStore.TunnelRule> rules = cb.sshTunnelStore().listForNode(node.id);
            if (rules.isEmpty()) {
                listBox.addView(UiKit.emptyState(activity, p, "暂无保存的端口转发规则",
                        "支持 Local (-L 映射远端服务到平板)、Remote (-R 反向映射) 与 Dynamic (-D SOCKS5 代理)。",
                        "+ 新建转发规则", v -> showTunnelRuleEditorDialog(node, null, renderRef[0])));
                return;
            }
            for (SshTunnelStore.TunnelRule r : rules) {
                LinearLayout card = new LinearLayout(activity);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

                LinearLayout hr = new LinearLayout(activity);
                hr.setOrientation(LinearLayout.HORIZONTAL);
                hr.setGravity(Gravity.CENTER_VERTICAL);
                int tcol = r.type == SshTunnelStore.TunnelType.LOCAL ? p.INFO
                        : (r.type == SshTunnelStore.TunnelType.REMOTE ? p.WARN : p.ACCENT);
                hr.addView(UiKit.badge(activity, r.type.flag + " " + r.type.label, tcol, UiKit.withAlpha(tcol, 28)),
                        UiKit.gapEnd(activity, 6));
                hr.addView(UiKit.text(activity, r.name, 13, p.FG, true),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                boolean running = NativeSshManager.shared().isTunnelActive(r.id);
                int scol = running ? p.SUCCESS : p.MUTED;
                hr.addView(UiKit.badge(activity, running ? "运行中" : "未启动", scol, UiKit.withAlpha(scol, 28)));
                card.addView(hr);

                card.addView(UiKit.mono(activity, r.summarySpec() + (r.note.isEmpty() ? "" : (" · " + r.note)), 11, p.MUTED),
                        UiKit.gapTop(activity, 4));

                LinearLayout racts = new LinearLayout(activity);
                racts.setOrientation(LinearLayout.HORIZONTAL);
                if (running) {
                    Button stopBtn = UiKit.button(activity, p, "停止隧道", UiKit.BtnStyle.DANGER, true);
                    stopBtn.setOnClickListener(v -> {
                        bg.execute(() -> {
                            NativeSshManager.shared().stopTunnel(r.id);
                            ui.post(() -> {
                                cb.toast("已停止隧道：" + r.name);
                                renderRef[0].run();
                            });
                        });
                    });
                    racts.addView(stopBtn, UiKit.gapEnd(activity, 6));
                } else {
                    Button startBtn = UiKit.button(activity, p, "启动隧道", UiKit.BtnStyle.PRIMARY, true);
                    startBtn.setOnClickListener(v -> cb.ensureAuthenticated(node, () -> {
                        cb.toast("正在后台建立原生隧道：" + r.name + " …");
                        bg.execute(() -> {
                            try {
                                NativeSshManager.shared().startTunnel(node, r);
                                ui.post(() -> {
                                    cb.toast("✓ 隧道已启动：" + r.summarySpec());
                                    renderRef[0].run();
                                });
                            } catch (Exception ex) {
                                ui.post(() -> cb.toast("启动隧道失败：" + ex.getMessage()));
                            }
                        });
                    }));
                    racts.addView(startBtn, UiKit.gapEnd(activity, 6));
                }
                Button edBtn = UiKit.button(activity, p, "编辑", UiKit.BtnStyle.SECONDARY, true);
                edBtn.setOnClickListener(v -> showTunnelRuleEditorDialog(node, r, renderRef[0]));
                racts.addView(edBtn, UiKit.gapEnd(activity, 6));
                Button delBtn = UiKit.button(activity, p, "删除", UiKit.BtnStyle.DANGER, true);
                delBtn.setOnClickListener(v -> {
                    try {
                        cb.sshTunnelStore().delete(r.id);
                        renderRef[0].run();
                    } catch (IOException ex) {
                        cb.toast("删除失败：" + ex.getMessage());
                    }
                });
                racts.addView(delBtn);
                card.addView(UiKit.scrollableRow(activity, racts), UiKit.gapTop(activity, 8));
                listBox.addView(card, UiKit.gapBottom(activity, 8));
            }
        };
        addBtn.setOnClickListener(v -> showTunnelRuleEditorDialog(node, null, renderRef[0]));
        renderRef[0].run();
        drawer.open("ssh_tunnels:" + node.id, "SSH 端口转发管理器 · " + node.name,
                node.sshUser + "@" + node.host + ":" + node.sshPort, box, footer, true, null);
    }

    private void showTunnelRuleEditorDialog(Arm64BuildWorkflow.BuildNode node,
                                            SshTunnelStore.TunnelRule existing,
                                            Runnable onSaved) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 6));

        final SshTunnelStore.TunnelType[] typeHolder = {existing != null ? existing.type : SshTunnelStore.TunnelType.LOCAL};
        int initIdx = typeHolder[0] == SshTunnelStore.TunnelType.LOCAL ? 0
                : (typeHolder[0] == SshTunnelStore.TunnelType.REMOTE ? 1 : 2);

        EditText nameEt = UiKit.input(activity, p, "规则名称（如 面板Web / SOCKS代理）", false);
        EditText bindEt = UiKit.input(activity, p, "监听端口（如 18095 或 10808）", true);
        EditText targetHostEt = UiKit.input(activity, p, "目标主机（默认 127.0.0.1）", true);
        EditText targetPortEt = UiKit.input(activity, p, "目标端口（如 3000）", true);
        EditText noteEt = UiKit.input(activity, p, "备注（可选）", false);

        LinearLayout targetWrap = new LinearLayout(activity);
        targetWrap.setOrientation(LinearLayout.VERTICAL);
        targetWrap.addView(targetHostEt);
        targetWrap.addView(targetPortEt, UiKit.gapTop(activity, 6));

        Runnable syncTargetVis = () -> targetWrap.setVisibility(
                typeHolder[0] == SshTunnelStore.TunnelType.DYNAMIC ? View.GONE : View.VISIBLE);

        UiKit.SegmentedBar typeSeg = UiKit.segmentedControl(activity, p,
                new String[]{"本地 -L", "远端 -R", "SOCKS5 -D"}, initIdx, idx -> {
                    typeHolder[0] = idx == 0 ? SshTunnelStore.TunnelType.LOCAL
                            : (idx == 1 ? SshTunnelStore.TunnelType.REMOTE : SshTunnelStore.TunnelType.DYNAMIC);
                    syncTargetVis.run();
                });

        if (existing != null) {
            nameEt.setText(existing.name);
            bindEt.setText(String.valueOf(existing.bindPort));
            targetHostEt.setText(existing.targetHost);
            targetPortEt.setText(existing.targetPort > 0 ? String.valueOf(existing.targetPort) : "");
            noteEt.setText(existing.note);
        } else {
            bindEt.setText("18095");
            targetHostEt.setText("127.0.0.1");
            targetPortEt.setText("3000");
        }
        syncTargetVis.run();

        box.addView(typeSeg);
        box.addView(nameEt, UiKit.gapTop(activity, 8));
        box.addView(bindEt, UiKit.gapTop(activity, 6));
        box.addView(targetWrap, UiKit.gapTop(activity, 6));
        box.addView(noteEt, UiKit.gapTop(activity, 6));

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(existing == null ? "新建端口转发规则" : "编辑端口转发规则")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        int bp = Integer.parseInt(bindEt.getText().toString().trim());
                        int tp = typeHolder[0] == SshTunnelStore.TunnelType.DYNAMIC
                                ? 0 : Integer.parseInt(targetPortEt.getText().toString().trim());
                        cb.sshTunnelStore().save(existing != null ? existing.id : null,
                                node.id, nameEt.getText().toString(), typeHolder[0],
                                bp, targetHostEt.getText().toString(), tp, noteEt.getText().toString());
                        if (onSaved != null) onSaved.run();
                    } catch (Exception ex) {
                        cb.toast("保存失败：" + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showTextDrawer(String targetId, String title, String subtitle, String body) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) { cb.toast(title); return; }
        TextView tv = UiKit.mono(activity, body, 10, p.terminalText);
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
        Button copyBtn = UiKit.button(activity, p, "复制", UiKit.BtnStyle.SECONDARY, true);
        copyBtn.setOnClickListener(v -> cb.copyText("u39-rc-txt", body, "已复制内容"));
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.PRIMARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(copyBtn, UiKit.gapEnd(activity, 6));
        footer.addView(closeBtn);
        drawer.open(targetId, title, subtitle, box, footer, true, null);
    }

    // =========================================================================
    // v7.6.0 DRAWER: 5-TAB HOST OPS CENTER (SYSTEMD / PROC / CRON / FW / PKG)
    // =========================================================================

    void showRemoteHostOpsDrawer(Arm64BuildWorkflow.BuildNode node) {
        showRemoteHostOpsDrawer(node, 0, "ALL");
    }

    void showRemoteHostOpsDrawer(Arm64BuildWorkflow.BuildNode node, int initialTab, String initialSvcFilter) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;

        final int safeInitTab = Math.max(0, Math.min(4, initialTab));
        final String targetId = "host_ops:" + node.id;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        final LinearLayout svcPane = new LinearLayout(activity);
        svcPane.setOrientation(LinearLayout.VERTICAL);
        svcPane.setVisibility(safeInitTab == 0 ? View.VISIBLE : View.GONE);
        final LinearLayout procPane = new LinearLayout(activity);
        procPane.setOrientation(LinearLayout.VERTICAL);
        procPane.setVisibility(safeInitTab == 1 ? View.VISIBLE : View.GONE);
        final LinearLayout cronPane = new LinearLayout(activity);
        cronPane.setOrientation(LinearLayout.VERTICAL);
        cronPane.setVisibility(safeInitTab == 2 ? View.VISIBLE : View.GONE);
        final LinearLayout fwPane = new LinearLayout(activity);
        fwPane.setOrientation(LinearLayout.VERTICAL);
        fwPane.setVisibility(safeInitTab == 3 ? View.VISIBLE : View.GONE);
        final LinearLayout pkgPane = new LinearLayout(activity);
        pkgPane.setOrientation(LinearLayout.VERTICAL);
        pkgPane.setVisibility(safeInitTab == 4 ? View.VISIBLE : View.GONE);

        final int[] activeTab = {safeInitTab};
        final boolean[] loaded = {false, false, false, false, false};
        final Runnable[] tabLoaders = new Runnable[5];

        UiKit.SegmentedBar seg = UiKit.segmentedControl(activity, p,
                new String[]{"Systemd 服务", "进程管理", "定时任务", "防火墙", "软件包更新"}, safeInitTab, idx -> {
                    activeTab[0] = idx;
                    svcPane.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
                    procPane.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
                    cronPane.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
                    fwPane.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);
                    pkgPane.setVisibility(idx == 4 ? View.VISIBLE : View.GONE);
                    if (!loaded[idx] && tabLoaders[idx] != null) tabLoaders[idx].run();
                });
        box.addView(UiKit.scrollableRow(activity, seg));
        box.addView(svcPane, UiKit.gapTop(activity, 10));
        box.addView(procPane, UiKit.gapTop(activity, 10));
        box.addView(cronPane, UiKit.gapTop(activity, 10));
        box.addView(fwPane, UiKit.gapTop(activity, 10));
        box.addView(pkgPane, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshBtn = UiKit.button(activity, p, "刷新当前页", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(refreshBtn, UiKit.gapEnd(activity, 8));
        footer.addView(closeBtn);

        final long sessionTok = drawer.open(targetId, "主机运维中心 · " + node.name,
                node.sshUser + "@" + node.host + ":" + node.sshPort, box, footer, true, null);

        // Tab 0: Systemd Units (filter chips, search, failed-first sort, reset-failed, journalctl)
        final List<LanClusterManager.ServiceInfo> svcCache = new ArrayList<>();
        final String[] svcFilter = {initialSvcFilter == null ? "ALL" : initialSvcFilter};
        final LinearLayout svcChipRow = new LinearLayout(activity);
        svcChipRow.setOrientation(LinearLayout.HORIZONTAL);
        svcChipRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText svcSearchEt = UiKit.input(activity, p, "筛选单元名 / 描述…", false);
        final LinearLayout svcListBox = new LinearLayout(activity);
        svcListBox.setOrientation(LinearLayout.VERTICAL);
        svcPane.addView(UiKit.scrollableRow(activity, svcChipRow));
        svcPane.addView(svcSearchEt, UiKit.gapTop(activity, 6));
        svcPane.addView(svcListBox, UiKit.gapTop(activity, 8));

        final Runnable[] renderSvcsRef = new Runnable[1];
        final Runnable renderSvcs = () -> {
            int cntAll = svcCache.size();
            int cntFailed = 0, cntRun = 0, cntInact = 0;
            for (LanClusterManager.ServiceInfo s : svcCache) {
                if (s.isFailed()) cntFailed++;
                else if (s.isRunning()) cntRun++;
                else cntInact++;
            }
            svcChipRow.removeAllViews();
            String[][] chipDefs = {
                    {"全部 (" + cntAll + ")", "ALL"},
                    {"异常 (" + cntFailed + ")", "FAILED"},
                    {"运行中 (" + cntRun + ")", "RUNNING"},
                    {"已停止 (" + cntInact + ")", "INACTIVE"}
            };
            for (String[] cd : chipDefs) {
                final String val = cd[1];
                boolean sel = val.equals(svcFilter[0]);
                UiKit.BtnStyle st = sel
                        ? ("FAILED".equals(val) ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.PRIMARY)
                        : UiKit.BtnStyle.SECONDARY;
                Button cb = UiKit.button(activity, p, cd[0], st, true);
                cb.setOnClickListener(v -> {
                    svcFilter[0] = val;
                    if (renderSvcsRef[0] != null) renderSvcsRef[0].run();
                });
                svcChipRow.addView(cb, UiKit.gapEnd(activity, 6));
            }

            svcListBox.removeAllViews();
            String kw = svcSearchEt.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            int shown = 0;
            for (LanClusterManager.ServiceInfo s : svcCache) {
                if ("FAILED".equals(svcFilter[0]) && !s.isFailed()) continue;
                if ("RUNNING".equals(svcFilter[0]) && !s.isRunning()) continue;
                if ("INACTIVE".equals(svcFilter[0]) && (s.isFailed() || s.isRunning())) continue;
                if (!kw.isEmpty()) {
                    String hay = (s.unit + " " + s.description + " " + s.activeState + " " + s.subState).toLowerCase(java.util.Locale.ROOT);
                    if (!hay.contains(kw)) continue;
                }
                shown++;
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8),
                        s.isFailed() ? UiKit.withAlpha(p.ERROR, 110) : p.EDGE, UiKit.dp(activity, 1)));

                LinearLayout rtop = new LinearLayout(activity);
                rtop.setOrientation(LinearLayout.HORIZONTAL);
                rtop.setGravity(Gravity.CENTER_VERTICAL);
                int scol = s.isRunning() ? p.SUCCESS : (s.isFailed() ? p.ERROR : p.MUTED);
                rtop.addView(UiKit.badge(activity, s.activeState + "/" + s.subState, scol, UiKit.withAlpha(scol, 30)),
                        UiKit.gapEnd(activity, 6));
                rtop.addView(UiKit.mono(activity, s.unit, 11, s.isFailed() ? p.ERROR : p.FG),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(rtop);
                if (!s.description.isEmpty()) {
                    row.addView(UiKit.text(activity, s.description, 10, p.MUTED, false), UiKit.gapTop(activity, 3));
                }
                LinearLayout sacts = new LinearLayout(activity);
                sacts.setOrientation(LinearLayout.HORIZONTAL);
                Button stBtn = UiKit.button(activity, p, "状态", UiKit.BtnStyle.SECONDARY, true);
                stBtn.setOnClickListener(v -> runServiceAction(node, "status", s.unit, tabLoaders[0]));
                sacts.addView(stBtn, UiKit.gapEnd(activity, 4));
                Button logBtn = UiKit.button(activity, p, "日志", UiKit.BtnStyle.SECONDARY, true);
                logBtn.setOnClickListener(v -> {
                    String rawLogs = ServerOpsToolbox.rawServiceLogsScript(s.unit, 80);
                    bg.execute(() -> {
                        PtyClient.ExecResult lr = NativeSshManager.shared().exec(node, rawLogs, 15000, null);
                        ui.post(() -> showTextDrawer("jctl:" + s.unit, "journalctl · " + s.unit, node.name,
                                lr.output == null || lr.output.trim().isEmpty() ? "(无日志输出)" : lr.output));
                    });
                });
                sacts.addView(logBtn, UiKit.gapEnd(activity, 4));
                Button rsBtn = UiKit.button(activity, p, "重启", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                rsBtn.setOnClickListener(v -> runServiceAction(node, "restart", s.unit, tabLoaders[0]));
                sacts.addView(rsBtn, UiKit.gapEnd(activity, 4));
                if (s.isFailed()) {
                    Button clrBtn = UiKit.button(activity, p, "清除异常", UiKit.BtnStyle.DANGER, true);
                    clrBtn.setOnClickListener(v -> runServiceResetFailed(node, s.unit, tabLoaders[0]));
                    sacts.addView(clrBtn, UiKit.gapEnd(activity, 4));
                }
                Button togBtn = UiKit.button(activity, p, s.isRunning() ? "停止" : "启动",
                        s.isRunning() ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.PRIMARY, true);
                togBtn.setOnClickListener(v -> runServiceAction(node, s.isRunning() ? "stop" : "start", s.unit, tabLoaders[0]));
                sacts.addView(togBtn, UiKit.gapEnd(activity, 4));
                Button enBtn = UiKit.button(activity, p, "自启", UiKit.BtnStyle.SECONDARY, true);
                enBtn.setOnClickListener(v -> runServiceEnableToggle(node, s.unit, true));
                sacts.addView(enBtn, UiKit.gapEnd(activity, 4));
                Button disBtn = UiKit.button(activity, p, "禁用", UiKit.BtnStyle.SECONDARY, true);
                disBtn.setOnClickListener(v -> runServiceEnableToggle(node, s.unit, false));
                sacts.addView(disBtn);
                row.addView(UiKit.scrollableRow(activity, sacts), UiKit.gapTop(activity, 6));
                svcListBox.addView(row, UiKit.gapBottom(activity, 6));
            }
            if (shown == 0) {
                svcListBox.addView(UiKit.text(activity, "当前筛选条件下无匹配 systemd 单元。", 12, p.MUTED, false));
            }
        };
        renderSvcsRef[0] = renderSvcs;
        svcSearchEt.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) { renderSvcsRef[0].run(); }
        });

        tabLoaders[0] = () -> {
            loaded[0] = true;
            svcListBox.removeAllViews();
            svcListBox.addView(UiKit.text(activity, "正在读取 systemd 单元列表…", 12, p.MUTED, false));
            bg.execute(() -> {
                PtyClient.ExecResult sr = NativeSshManager.shared().exec(node, LanClusterManager.rawServicesListScript(), 12000, null);
                List<LanClusterManager.ServiceInfo> svcs = LanClusterManager.sortServicesFailedFirst(
                        LanClusterManager.parseRemoteServices(sr.output));
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionTok, targetId)) return;
                    if (svcs.isEmpty()) {
                        svcCache.clear();
                        svcChipRow.removeAllViews();
                        svcListBox.removeAllViews();
                        String msg = (sr.output != null && sr.output.contains("U39_NO_SYSTEMD"))
                                ? "远端主机未使用 systemd（如 Alpine/BusyBox）。"
                                : ("未读取到服务列表：" + (sr.output == null ? "" : sr.output.trim()));
                        svcListBox.addView(UiKit.text(activity, msg, 12, p.MUTED, false));
                        return;
                    }
                    svcCache.clear();
                    svcCache.addAll(svcs);
                    renderSvcsRef[0].run();
                });
            });
        };

        // Tab 1: Processes with keyword filter + SIGTERM / SIGKILL
        final List<LanClusterManager.ProcessInfo> procCache = new ArrayList<>();
        final EditText procFilterEt = UiKit.input(activity, p, "筛选进程名 / PID / 用户…", false);
        final LinearLayout procListBox = new LinearLayout(activity);
        procListBox.setOrientation(LinearLayout.VERTICAL);
        procPane.addView(procFilterEt);
        procPane.addView(procListBox, UiKit.gapTop(activity, 8));

        final Runnable renderProcs = () -> {
            procListBox.removeAllViews();
            String kw = procFilterEt.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            int shown = 0;
            for (LanClusterManager.ProcessInfo pi : procCache) {
                if (!kw.isEmpty()) {
                    String hay = (pi.pid + " " + pi.user + " " + pi.command).toLowerCase(java.util.Locale.ROOT);
                    if (!hay.contains(kw)) continue;
                }
                shown++;
                LinearLayout pc = new LinearLayout(activity);
                pc.setOrientation(LinearLayout.HORIZONTAL);
                pc.setGravity(Gravity.CENTER_VERTICAL);
                pc.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 8), UiKit.dp(activity, 7));
                pc.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                LinearLayout col = new LinearLayout(activity);
                col.setOrientation(LinearLayout.VERTICAL);
                col.addView(UiKit.mono(activity, pi.command + " (PID " + pi.pid + ")", 11, p.FG));
                col.addView(UiKit.mono(activity, "CPU " + pi.cpuPct + "% · MEM " + pi.memPct + "% · " + pi.user, 10, p.MUTED),
                        UiKit.gapTop(activity, 2));
                pc.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                int pidNum = 0;
                try { pidNum = Integer.parseInt(pi.pid.trim()); } catch (NumberFormatException ignored) { }
                final int safePid = pidNum;
                if (safePid > 1) {
                    Button termBtn = UiKit.button(activity, p, "TERM", UiKit.BtnStyle.SECONDARY, true);
                    termBtn.setOnClickListener(v -> confirmKillProcess(node, safePid, pi.command, false, tabLoaders[1]));
                    pc.addView(termBtn, UiKit.gapEnd(activity, 4));
                    Button killBtn = UiKit.button(activity, p, "KILL", UiKit.BtnStyle.DANGER, true);
                    killBtn.setOnClickListener(v -> confirmKillProcess(node, safePid, pi.command, true, tabLoaders[1]));
                    pc.addView(killBtn);
                } else {
                    pc.addView(UiKit.badge(activity, "受保护", p.WARN, UiKit.withAlpha(p.WARN, 28)));
                }
                procListBox.addView(pc, UiKit.gapBottom(activity, 5));
            }
            if (shown == 0) {
                procListBox.addView(UiKit.text(activity, "无匹配进程", 12, p.MUTED, false));
            }
        };
        procFilterEt.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) { renderProcs.run(); }
        });

        tabLoaders[1] = () -> {
            loaded[1] = true;
            procListBox.removeAllViews();
            procListBox.addView(UiKit.text(activity, "正在采样 Top 40 进程…", 12, p.MUTED, false));
            bg.execute(() -> {
                PtyClient.ExecResult pr = NativeSshManager.shared().exec(node, ServerOpsToolbox.rawTopProcessesScript(), 12000, null);
                List<LanClusterManager.ProcessInfo> procs = LanClusterManager.parseRemoteTopProcesses(pr.output);
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionTok, targetId)) return;
                    procCache.clear();
                    procCache.addAll(procs);
                    renderProcs.run();
                });
            });
        };

        // Tab 2: Crontab Manager
        tabLoaders[2] = () -> {
            loaded[2] = true;
            cronPane.removeAllViews();
            cronPane.addView(UiKit.text(activity, "正在读取用户与系统 Crontab…", 12, p.MUTED, false));
            bg.execute(() -> {
                PtyClient.ExecResult cr = NativeSshManager.shared().exec(node, ServerOpsToolbox.rawReadCrontabScript(), 12000, null);
                ServerOpsToolbox.CrontabSnapshot snap = ServerOpsToolbox.parseCrontabOutput(cr.output);
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionTok, targetId)) return;
                    cronPane.removeAllViews();
                    cronPane.addView(UiKit.text(activity, "当前用户 Crontab（可编辑，留空保存将清空）", 12, p.ACCENT, true));
                    EditText cronEt = new EditText(activity);
                    cronEt.setTypeface(Typeface.MONOSPACE);
                    cronEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    cronEt.setTextColor(p.terminalText);
                    cronEt.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                    cronEt.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                    cronEt.setMinLines(6);
                    cronEt.setGravity(Gravity.TOP | Gravity.START);
                    cronEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                    cronEt.setText(snap.userCrontab);
                    cronPane.addView(cronEt, UiKit.gapTop(activity, 6));

                    Button saveCronBtn = UiKit.button(activity, p, "保存 Crontab", UiKit.BtnStyle.PRIMARY, true);
                    saveCronBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, p.dialogTheme)
                            .setTitle("确认更新 " + node.name + " 的用户 Crontab？")
                            .setMessage("保存后将立即覆盖当前用户的 crontab 任务列表。")
                            .setPositiveButton("确认保存", (d, w) -> {
                                String rawCron;
                                try {
                                    rawCron = ServerOpsToolbox.rawWriteCrontabScript(cronEt.getText().toString());
                                } catch (IllegalArgumentException ex) {
                                    cb.toast(ex.getMessage());
                                    return;
                                }
                                bg.execute(() -> {
                                    PtyClient.ExecResult wr = NativeSshManager.shared().exec(node, rawCron, 15000, null);
                                    boolean ok = wr.exitCode == 0 && wr.output != null && wr.output.contains("U39_CRON_SAVED");
                                    ui.post(() -> cb.toast(ok ? "✓ Crontab 已保存" : ("保存失败：" + wr.output)));
                                });
                            })
                            .setNegativeButton("取消", null)
                            .show());
                    cronPane.addView(saveCronBtn, UiKit.gapTop(activity, 8));

                    cronPane.addView(UiKit.text(activity, "系统级定时任务 (/etc/crontab 与 /etc/cron.d/*，只读)", 12, p.MUTED, true),
                            UiKit.gapTop(activity, 14));
                    String sysTxt = snap.systemEntries.isEmpty() ? "(无系统定时任务或无读取权限)"
                            : RemoteClusterUi.joinStrings(snap.systemEntries, "\n");
                    TextView sysTv = UiKit.mono(activity, sysTxt, 10, p.terminalText);
                    sysTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                    sysTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                    sysTv.setTextIsSelectable(true);
                    cronPane.addView(sysTv, UiKit.gapTop(activity, 6));
                });
            });
        };

        // Tab 3: Firewall Inspector & Quick Port Rule
        tabLoaders[3] = () -> {
            loaded[3] = true;
            fwPane.removeAllViews();
            fwPane.addView(UiKit.text(activity, "正在检测远端防火墙状态 (ufw/firewalld/iptables)…", 12, p.MUTED, false));
            bg.execute(() -> {
                PtyClient.ExecResult fr = NativeSshManager.shared().exec(node, ServerOpsToolbox.rawFirewallStatusScript(), 12000, null);
                ServerOpsToolbox.FirewallStatus fs = ServerOpsToolbox.parseFirewallStatus(fr.output);
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionTok, targetId)) return;
                    fwPane.removeAllViews();
                    LinearLayout fh = new LinearLayout(activity);
                    fh.setOrientation(LinearLayout.HORIZONTAL);
                    fh.setGravity(Gravity.CENTER_VERTICAL);
                    int bcol = fs.active ? p.SUCCESS : p.MUTED;
                    fh.addView(UiKit.badge(activity, fs.backend.toUpperCase(java.util.Locale.ROOT)
                            + (fs.active ? " · 已启用" : " · 未启用"), bcol, UiKit.withAlpha(bcol, 28)), UiKit.gapEnd(activity, 8));
                    if ("ufw".equals(fs.backend) || "firewalld".equals(fs.backend)) {
                        Button ruleBtn = UiKit.button(activity, p, "+ 放行/拒绝端口", UiKit.BtnStyle.PRIMARY, true);
                        ruleBtn.setOnClickListener(v -> showFirewallRuleDialog(node, fs.backend, tabLoaders[3]));
                        fh.addView(ruleBtn);
                    }
                    fwPane.addView(fh);

                    TextView rawTv = UiKit.mono(activity, fs.rawText.isEmpty() ? "(无规则输出)" : fs.rawText, 10, p.terminalText);
                    rawTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                    rawTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                    rawTv.setTextIsSelectable(true);
                    fwPane.addView(rawTv, UiKit.gapTop(activity, 8));
                });
            });
        };

        // Tab 4: Package Updates
        tabLoaders[4] = () -> {
            loaded[4] = true;
            pkgPane.removeAllViews();
            pkgPane.addView(UiKit.text(activity, "正在检测可用软件包更新…", 12, p.MUTED, false));
            bg.execute(() -> {
                PtyClient.ExecResult ur = NativeSshManager.shared().exec(node, ServerOpsToolbox.rawCheckUpdatesScript(), 20000, null);
                ServerOpsToolbox.PackageUpdates pu = ServerOpsToolbox.parseCheckUpdates(ur.output);
                ui.post(() -> {
                    if (!drawer.isSessionActive(sessionTok, targetId)) return;
                    pkgPane.removeAllViews();
                    LinearLayout ph = new LinearLayout(activity);
                    ph.setOrientation(LinearLayout.HORIZONTAL);
                    ph.setGravity(Gravity.CENTER_VERTICAL);
                    ph.addView(UiKit.badge(activity, pu.manager.toUpperCase(java.util.Locale.ROOT),
                            p.INFO, UiKit.withAlpha(p.INFO, 28)), UiKit.gapEnd(activity, 6));
                    int ccol = pu.upgradableCount > 0 ? p.WARN : p.SUCCESS;
                    ph.addView(UiKit.badge(activity, pu.upgradableCount > 0
                            ? ("可更新 " + pu.upgradableCount + " 项") : "已是最新",
                            ccol, UiKit.withAlpha(ccol, 28)));
                    pkgPane.addView(ph);

                    if (!"none".equals(pu.manager)) {
                        Button upgBtn = UiKit.button(activity, p, "在 SSH 终端执行升级", UiKit.BtnStyle.PRIMARY, true);
                        upgBtn.setOnClickListener(v -> {
                            drawer.close();
                            cb.onOpenNativeSsh(node, "升级:" + node.name,
                                    ServerOpsToolbox.rawUpgradeCommand(pu.manager));
                        });
                        pkgPane.addView(upgBtn, UiKit.gapTop(activity, 8));
                    }

                    String listTxt = pu.items.isEmpty()
                            ? (pu.upgradableCount == 0 ? "当前未发现可升级软件包（提示：可先在终端执行 apt update 刷新索引）。" : pu.rawOutput)
                            : RemoteClusterUi.joinStrings(pu.items, "\n");
                    TextView listTv = UiKit.mono(activity, listTxt, 10, p.terminalText);
                    listTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                    listTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                    listTv.setTextIsSelectable(true);
                    pkgPane.addView(listTv, UiKit.gapTop(activity, 8));
                });
            });
        };

        refreshBtn.setOnClickListener(v -> {
            if (tabLoaders[activeTab[0]] != null) tabLoaders[activeTab[0]].run();
        });
        if (tabLoaders[safeInitTab] != null) tabLoaders[safeInitTab].run();
    }

    void runServiceResetFailed(Arm64BuildWorkflow.BuildNode node, String unit, Runnable afterOk) {
        String rawScript = ServerOpsToolbox.rawServiceResetFailedScript(unit);
        cb.toast("正在清除 " + unit + " 的异常标记…");
        bg.execute(() -> {
            PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 15000, null);
            ui.post(() -> {
                if (r.exitCode == 0) {
                    cb.toast("已清除异常：" + unit);
                    if (afterOk != null) afterOk.run();
                } else {
                    showTextDrawer("svc_rf_err:" + unit, "清除异常失败 · " + unit, node.name,
                            r.output == null ? "未知错误" : r.output);
                }
            });
        });
    }

    private void runServiceEnableToggle(Arm64BuildWorkflow.BuildNode node, String unit, boolean enable) {
        String label = enable ? "开启开机自启" : "禁用开机自启";
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(label + " · " + unit + "？")
                .setPositiveButton("确认", (d, w) -> {
                    String rawScript = ServerOpsToolbox.rawServiceEnableScript(unit, enable);
                    bg.execute(() -> {
                        PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 15000, null);
                        ui.post(() -> cb.toast(r.exitCode == 0
                                ? ("已" + label + "：" + unit)
                                : ("失败：" + (r.output == null ? "" : r.output.trim()))));
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmKillProcess(Arm64BuildWorkflow.BuildNode node, int pid, String comm,
                                    boolean force, Runnable afterOk) {
        String sig = force ? "SIGKILL (强制)" : "SIGTERM (优雅)";
        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("结束进程 " + comm + " (PID " + pid + ")？")
                .setMessage("将发送 " + sig + " 信号，请确认不会影响关键系统服务。")
                .setPositiveButton("确认发送", (d, w) -> {
                    String rawScript;
                    try {
                        rawScript = ServerOpsToolbox.rawKillProcessScript(pid, force);
                    } catch (IllegalArgumentException ex) {
                        cb.toast(ex.getMessage());
                        return;
                    }
                    bg.execute(() -> {
                        PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 12000, null);
                        ui.post(() -> {
                            cb.toast(r.exitCode == 0 ? ("已发送 " + sig + " → PID " + pid)
                                    : ("操作失败：" + (r.output == null ? "" : r.output.trim())));
                            if (r.exitCode == 0 && afterOk != null) afterOk.run();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFirewallRuleDialog(Arm64BuildWorkflow.BuildNode node, String backend, Runnable afterOk) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 6));
        final boolean[] allowHolder = {true};
        final String[] protoHolder = {"tcp"};
        box.addView(UiKit.segmentedControl(activity, p, new String[]{"放行端口", "拒绝/移除"}, 0,
                idx -> allowHolder[0] = (idx == 0)));
        EditText portEt = UiKit.input(activity, p, "端口号（1-65535）", true);
        portEt.setText("8080");
        box.addView(portEt, UiKit.gapTop(activity, 8));
        box.addView(UiKit.segmentedControl(activity, p, new String[]{"TCP", "UDP"}, 0,
                idx -> protoHolder[0] = idx == 0 ? "tcp" : "udp"), UiKit.gapTop(activity, 8));

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle("防火墙规则 (" + backend + ") · " + node.name)
                .setView(box)
                .setPositiveButton("确认应用", (d, w) -> {
                    String rawScript;
                    try {
                        int port = Integer.parseInt(portEt.getText().toString().trim());
                        rawScript = ServerOpsToolbox.rawFirewallPortRuleScript(backend, allowHolder[0], port, protoHolder[0]);
                    } catch (Exception ex) {
                        cb.toast("参数无效：" + ex.getMessage());
                        return;
                    }
                    bg.execute(() -> {
                        PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 15000, null);
                        ui.post(() -> {
                            cb.toast(r.exitCode == 0 ? "✓ 防火墙规则已更新" : ("执行失败：" + r.output));
                            if (afterOk != null) afterOk.run();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void runServiceAction(Arm64BuildWorkflow.BuildNode node, String action, String unit, Runnable afterOk) {
        String rawScript = LanClusterManager.rawServiceActionScript(action, unit);
        cb.toast("正在对 " + unit + " 执行 " + action + "…");
        bg.execute(() -> {
            PtyClient.ExecResult r = NativeSshManager.shared().exec(node, rawScript, 15000, null);
            ui.post(() -> {
                if ("status".equals(action)) {
                    showTextDrawer("svc_status:" + unit, "服务状态 · " + unit, node.name,
                            r.output == null || r.output.trim().isEmpty() ? "(无输出)" : r.output);
                } else if (r.exitCode == 0) {
                    cb.toast(unit + " " + action + " 完成");
                    if (afterOk != null) afterOk.run();
                } else {
                    showTextDrawer("svc_err:" + unit, "操作失败 · " + unit, node.name,
                            r.output == null ? "未知错误" : r.output);
                }
            });
        });
    }

    // =========================================================================
    // v7.5.0 DRAWER: REUSABLE SNIPPETS & MULTI-SERVER BATCH RUNNER
    // =========================================================================

    void showSnippetsAndBatchDrawer(Arm64BuildWorkflow.BuildNode preselectNode) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;

        final String targetId = "snippets_batch";
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        final LinearLayout snippetsPane = new LinearLayout(activity);
        snippetsPane.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout batchPane = new LinearLayout(activity);
        batchPane.setOrientation(LinearLayout.VERTICAL);
        batchPane.setVisibility(preselectNode != null ? View.VISIBLE : View.GONE);
        snippetsPane.setVisibility(preselectNode != null ? View.GONE : View.VISIBLE);

        final int[] tabHolder = {preselectNode != null ? 1 : 0};
        final EditText cmdEt = UiKit.input(activity, p, "输入命令或脚本，支持 ${host} ${user} ${name} ${port}", false);
        cmdEt.setTypeface(Typeface.MONOSPACE);
        cmdEt.setMinLines(3);
        cmdEt.setGravity(Gravity.TOP | Gravity.START);
        cmdEt.setText("uptime && free -h | head -n 2");

        final LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button newSnpBtn = UiKit.button(activity, p, "+ 新建脚本", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button runBtn = UiKit.button(activity, p, "并发批量执行", UiKit.BtnStyle.PRIMARY, true);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(newSnpBtn, UiKit.gapEnd(activity, 6));
        footer.addView(runBtn, UiKit.gapEnd(activity, 6));
        footer.addView(closeBtn);

        Runnable syncFooter = () -> {
            newSnpBtn.setVisibility(tabHolder[0] == 0 ? View.VISIBLE : View.GONE);
            runBtn.setVisibility(tabHolder[0] == 1 ? View.VISIBLE : View.GONE);
        };
        syncFooter.run();

        final UiKit.SegmentedBar seg = UiKit.segmentedControl(activity, p,
                new String[]{"脚本库 (Snippets)", "批量执行 (Batch)"}, tabHolder[0], idx -> {
                    tabHolder[0] = idx;
                    snippetsPane.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
                    batchPane.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
                    syncFooter.run();
                });
        box.addView(seg);
        box.addView(snippetsPane, UiKit.gapTop(activity, 10));
        box.addView(batchPane, UiKit.gapTop(activity, 10));

        // Build Batch Pane
        batchPane.addView(UiKit.text(activity, "命令脚本（支持 ${host} ${user} ${name} ${port} 宏变量）：", 11, p.MUTED, false));
        batchPane.addView(cmdEt, UiKit.gapTop(activity, 6));

        List<Arm64BuildWorkflow.BuildNode> allNodes = cb.nodeStore().listNodes();
        final List<CheckBox> nodeCbs = new ArrayList<>();
        LinearLayout selHead = new LinearLayout(activity);
        selHead.setOrientation(LinearLayout.HORIZONTAL);
        selHead.setGravity(Gravity.CENTER_VERTICAL);
        selHead.addView(UiKit.text(activity, "目标节点：", 11, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button selAllBtn = UiKit.button(activity, p, "全选", UiKit.BtnStyle.SECONDARY, true);
        Button selOnlineBtn = UiKit.button(activity, p, "仅在线", UiKit.BtnStyle.SECONDARY, true);
        selHead.addView(selAllBtn, UiKit.gapEnd(activity, 6));
        selHead.addView(selOnlineBtn);
        batchPane.addView(selHead, UiKit.gapTop(activity, 10));

        LinearLayout nodeChecksBox = new LinearLayout(activity);
        nodeChecksBox.setOrientation(LinearLayout.VERTICAL);
        for (Arm64BuildWorkflow.BuildNode n : allNodes) {
            CheckBox cb = new CheckBox(activity);
            ClusterNodeState.NodeRuntime rt = this.cb.store().getRuntime(n.id);
            String st = n.isLocal() ? "本机" : (rt != null && rt.isOnline() ? "在线" : "未连接");
            cb.setText(n.name + " (" + st + ")");
            cb.setTextColor(p.FG);
            boolean checkInit = preselectNode != null ? n.id.equals(preselectNode.id) : (n.isLocal() || (rt != null && rt.isOnline()));
            cb.setChecked(checkInit);
            nodeCbs.add(cb);
            nodeChecksBox.addView(cb);
        }
        batchPane.addView(nodeChecksBox);

        selAllBtn.setOnClickListener(v -> { for (CheckBox cb : nodeCbs) cb.setChecked(true); });
        selOnlineBtn.setOnClickListener(v -> {
            for (int i = 0; i < allNodes.size(); i++) {
                Arm64BuildWorkflow.BuildNode n = allNodes.get(i);
                ClusterNodeState.NodeRuntime rt = cb.store().getRuntime(n.id);
                nodeCbs.get(i).setChecked(n.isLocal() || (rt != null && rt.isOnline()));
            }
        });

        LinearLayout resultsBox = new LinearLayout(activity);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        resultsBox.addView(UiKit.text(activity, "选择脚本与节点后点击底部「并发批量执行」。", 11, p.MUTED, false));
        batchPane.addView(resultsBox, UiKit.gapTop(activity, 10));

        // Populate Snippets Pane
        final Runnable[] renderSnippetsRef = new Runnable[1];
        renderSnippetsRef[0] = () -> {
            snippetsPane.removeAllViews();
            List<SnippetStore.Snippet> items = cb.snippetStore().list();
            if (items.isEmpty()) {
                snippetsPane.addView(UiKit.text(activity, "脚本库为空，点击底部「+ 新建脚本」添加。", 12, p.MUTED, false));
                return;
            }
            for (SnippetStore.Snippet s : items) {
                LinearLayout sc = new LinearLayout(activity);
                sc.setOrientation(LinearLayout.VERTICAL);
                sc.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                sc.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                LinearLayout sh = new LinearLayout(activity);
                sh.setOrientation(LinearLayout.HORIZONTAL);
                sh.setGravity(Gravity.CENTER_VERTICAL);
                sh.addView(UiKit.text(activity, s.name, 13, p.FG, true),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                if (!s.tag.isEmpty()) {
                    sh.addView(UiKit.badge(activity, s.tag, p.INFO, UiKit.withAlpha(p.INFO, 26)));
                }
                sc.addView(sh);
                sc.addView(UiKit.mono(activity, s.script, 10, p.terminalText), UiKit.gapTop(activity, 4));
                if (!s.note.isEmpty()) {
                    sc.addView(UiKit.text(activity, s.note, 10, p.MUTED, false), UiKit.gapTop(activity, 3));
                }
                LinearLayout sacts = new LinearLayout(activity);
                sacts.setOrientation(LinearLayout.HORIZONTAL);
                Button useBtn = UiKit.button(activity, p, "执行 →", UiKit.BtnStyle.PRIMARY, true);
                useBtn.setOnClickListener(v -> {
                    cmdEt.setText(s.script);
                    tabHolder[0] = 1;
                    snippetsPane.setVisibility(View.GONE);
                    batchPane.setVisibility(View.VISIBLE);
                    syncFooter.run();
                });
                sacts.addView(useBtn, UiKit.gapEnd(activity, 6));
                Button edBtn = UiKit.button(activity, p, "编辑", UiKit.BtnStyle.SECONDARY, true);
                edBtn.setOnClickListener(v -> showSnippetEditorDialog(s, renderSnippetsRef[0]));
                sacts.addView(edBtn, UiKit.gapEnd(activity, 6));
                Button delBtn = UiKit.button(activity, p, "删除", UiKit.BtnStyle.DANGER, true);
                delBtn.setOnClickListener(v -> {
                    try {
                        cb.snippetStore().delete(s.id);
                        renderSnippetsRef[0].run();
                    } catch (IOException ex) {
                        cb.toast("删除失败：" + ex.getMessage());
                    }
                });
                sacts.addView(delBtn);
                sc.addView(UiKit.scrollableRow(activity, sacts), UiKit.gapTop(activity, 6));
                snippetsPane.addView(sc, UiKit.gapBottom(activity, 8));
            }
        };
        renderSnippetsRef[0].run();

        newSnpBtn.setOnClickListener(v -> showSnippetEditorDialog(null, renderSnippetsRef[0]));

        final long sessionTok = drawer.open(targetId, "脚本与批量执行", "可复用运维脚本 · 多节点并发", box, footer, true, null);

        runBtn.setOnClickListener(v -> {
            String rawCmd = cmdEt.getText().toString().trim();
            if (rawCmd.isEmpty()) { cb.toast("请输入命令脚本"); return; }
            resultsBox.removeAllViews();
            String tok = GuestService.sessionToken;
            int dispatched = 0;
            for (int i = 0; i < allNodes.size(); i++) {
                if (!nodeCbs.get(i).isChecked()) continue;
                dispatched++;
                Arm64BuildWorkflow.BuildNode node = allNodes.get(i);
                String expanded = SnippetStore.expandMacros(rawCmd, node);
                LinearLayout ncard = new LinearLayout(activity);
                ncard.setOrientation(LinearLayout.VERTICAL);
                ncard.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                ncard.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
                LinearLayout nh = new LinearLayout(activity);
                nh.setOrientation(LinearLayout.HORIZONTAL);
                nh.setGravity(Gravity.CENTER_VERTICAL);
                nh.addView(UiKit.text(activity, node.name + (node.isLocal() ? " (本机)" : (" (" + node.host + ")")), 12, p.FG, true),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                TextView stBadge = UiKit.badge(activity, "执行中…", p.INFO, UiKit.withAlpha(p.INFO, 28));
                nh.addView(stBadge);
                ncard.addView(nh);
                TextView outTv = UiKit.mono(activity, "等待响应…", 10, p.terminalText);
                outTv.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(activity, 6), p.EDGE, UiKit.dp(activity, 1)));
                outTv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
                outTv.setTextIsSelectable(true);
                ncard.addView(outTv, UiKit.gapTop(activity, 6));
                resultsBox.addView(ncard, UiKit.gapBottom(activity, 8));

                final long startMs = System.currentTimeMillis();
                bg.execute(() -> {
                    PtyClient.ExecResult r = ClusterExec.exec(tok, node, expanded, 20000, null);
                    long elapsed = System.currentTimeMillis() - startMs;
                    ui.post(() -> {
                        if (!drawer.isSessionActive(sessionTok, targetId)) return;
                        boolean ok = r.exitCode == 0;
                        int col = ok ? p.SUCCESS : p.ERROR;
                        stBadge.setText((ok ? "OK" : ("ERR " + r.exitCode)) + " · " + elapsed + "ms");
                        stBadge.setTextColor(col);
                        stBadge.setBackground(UiKit.roundBg(UiKit.withAlpha(col, 30), UiKit.dp(activity, 6), 0, 0));
                        outTv.setText(r.output == null || r.output.trim().isEmpty() ? "(无输出)" : r.output.trim());
                    });
                });
            }
            if (dispatched == 0) cb.toast("请至少勾选一个目标节点");
        });
    }

    private void showSnippetEditorDialog(SnippetStore.Snippet existing, Runnable onSaved) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 6));
        EditText nameEt = UiKit.input(activity, p, "脚本名称（如 查看 Nginx 日志）", false);
        EditText tagEt = UiKit.input(activity, p, "分类标签（如 巡检 / 容器 / 网络）", false);
        EditText noteEt = UiKit.input(activity, p, "备注说明（可选）", false);
        EditText scriptEt = UiKit.input(activity, p, "Shell 命令（支持 ${host} ${user} ${name} ${port}）", false);
        scriptEt.setTypeface(Typeface.MONOSPACE);
        scriptEt.setMinLines(4);
        scriptEt.setGravity(Gravity.TOP | Gravity.START);
        if (existing != null) {
            nameEt.setText(existing.name);
            tagEt.setText(existing.tag);
            noteEt.setText(existing.note);
            scriptEt.setText(existing.script);
        }
        box.addView(nameEt);
        box.addView(tagEt, UiKit.gapTop(activity, 6));
        box.addView(noteEt, UiKit.gapTop(activity, 6));
        box.addView(scriptEt, UiKit.gapTop(activity, 6));

        new AlertDialog.Builder(activity, p.dialogTheme)
                .setTitle(existing == null ? "新建运维脚本" : "编辑运维脚本")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        cb.snippetStore().save(existing != null ? existing.id : null,
                                nameEt.getText().toString(), scriptEt.getText().toString(),
                                tagEt.getText().toString(), noteEt.getText().toString());
                        if (onSaved != null) onSaved.run();
                    } catch (IOException ex) {
                        cb.toast("保存失败：" + ex.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
