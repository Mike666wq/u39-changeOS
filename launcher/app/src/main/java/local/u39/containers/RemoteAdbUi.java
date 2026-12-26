package local.u39.containers;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;

/**
 * v11.4.0 Remote Wireless ADB Control Card & Config Dialog.
 * Pairs with RemoteAdbManager to expose loopback-only SSH reverse tunnel (-R 127.0.0.1:remotePort)
 * for secure cross-network ADB debugging, plus local :5555 Root toggle and copyable commands.
 */
final class RemoteAdbUi {
    private RemoteAdbUi() { }

    static View buildCard(Context ctx, ThemePalette p, Handler ui, Runnable onChanged) {
        RemoteAdbManager mgr = RemoteAdbManager.shared();
        RemoteAdbStore.Config cfg = mgr.config();
        boolean adbdOn = mgr.isAdbdListening();
        boolean tunnelOn = mgr.isTunnelActive();
        boolean starting = mgr.isStarting();
        int propPort = mgr.adbdPortProp();
        String lanIp = mgr.lanIp();
        Arm64BuildWorkflow.BuildNode relay = tunnelOn && mgr.activeRelayNode() != null
                ? mgr.activeRelayNode() : mgr.resolvedRelayNode();
        String relayLabel = relay != null ? relay.name : "未配置";

        LinearLayout card = UiKit.panel(ctx, p);

        // Header
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(ctx, "远程无线 ADB", 15, p.FG, true));
        titleCol.addView(UiKit.text(ctx,
                "本机 :" + cfg.adbPort + " ← SSH -R → " + relayLabel + ":" + cfg.remoteBindPort,
                10, p.MUTED, false));
        top.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        int aCol = adbdOn ? p.SUCCESS : p.MUTED;
        top.addView(UiKit.badge(ctx, adbdOn ? ("本机 :" + cfg.adbPort + " 已开") : ("本机 :" + cfg.adbPort + " 未开"),
                aCol, UiKit.withAlpha(aCol, 28)), UiKit.gapEnd(ctx, 6));

        int tCol = tunnelOn ? p.SUCCESS : (starting ? p.WARN : p.MUTED);
        String tLbl = tunnelOn ? "远端隧道 运行中" : (starting ? "建立中…" : "远端隧道 未启动");
        top.addView(UiKit.badge(ctx, tLbl, tCol, UiKit.withAlpha(tCol, 28)));
        card.addView(top);

        // 2x2 status tiles
        LinearLayout r1 = new LinearLayout(ctx);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.addView(statusTile(ctx, p, "本机 ADB TCP",
                adbdOn ? (":" + cfg.adbPort + " 已监听") : "未开启",
                "prop: " + (propPort > 0 ? propPort : "未设"),
                adbdOn ? p.SUCCESS : p.MUTED), tileLp(ctx, true));
        r1.addView(statusTile(ctx, p, "加密反向隧道",
                tunnelOn ? ("127.0.0.1:" + cfg.remoteBindPort) : "待启动",
                "中转：" + relayLabel,
                tunnelOn ? p.SUCCESS : p.MUTED), tileLp(ctx, false));
        card.addView(r1, UiKit.gapTop(ctx, 10));

        LinearLayout r2 = new LinearLayout(ctx);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(statusTile(ctx, p, "同网直连入口",
                lanIp.isEmpty() ? "无局域网 IP" : (lanIp + ":" + cfg.adbPort),
                "同热点 / 同 Wi-Fi 直连",
                lanIp.isEmpty() ? p.MUTED : p.INFO), tileLp(ctx, true));
        r2.addView(statusTile(ctx, p, "安全边界",
                "仅 127.0.0.1 绑定",
                "公网零暴露 · 用完即关",
                p.INFO), tileLp(ctx, false));
        card.addView(r2, UiKit.gapTop(ctx, 6));

        if (!mgr.lastError().isEmpty()) {
            LinearLayout errBox = new LinearLayout(ctx);
            errBox.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
            errBox.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ERROR, 26),
                    UiKit.dp(ctx, 8), UiKit.withAlpha(p.ERROR, 90), UiKit.dp(ctx, 1)));
            errBox.addView(UiKit.text(ctx, "⚠ " + mgr.lastError(), 10, p.ERROR, true));
            card.addView(errBox, UiKit.gapTop(ctx, 8));
        }

        // Command preview when tunnel is active or local :5555 is listening
        String sshFwdCmd = RemoteAdbStore.buildSshLocalForwardCmd(relay, cfg.remoteBindPort);
        String adbRemCmd = RemoteAdbStore.buildAdbConnectRemoteCmd(cfg.remoteBindPort);
        if (tunnelOn || adbdOn) {
            LinearLayout cmdBox = new LinearLayout(ctx);
            cmdBox.setOrientation(LinearLayout.VERTICAL);
            cmdBox.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
            cmdBox.setBackground(UiKit.roundBg(p.dark ? UiKit.withAlpha(p.BG, 200) : p.CARD,
                    UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
            cmdBox.addView(UiKit.text(ctx, tunnelOn ? "电脑端连接命令（加密反向隧道）" : "启动隧道后在电脑端执行",
                    9, p.MUTED, true));
            TextView c1 = UiKit.mono(ctx, sshFwdCmd + "\n" + adbRemCmd, 9, p.FG);
            c1.setTextIsSelectable(true);
            cmdBox.addView(c1, UiKit.gapTop(ctx, 3));
            card.addView(cmdBox, UiKit.gapTop(ctx, 8));
        }

        // Actions row
        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(LinearLayout.HORIZONTAL);

        Button mainBtn = UiKit.button(ctx, p,
                tunnelOn ? "停止远程隧道" : (starting ? "建立中…" : "一键启动远程 ADB"),
                tunnelOn ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.PRIMARY, true);
        UiKit.setBtnEnabled(mainBtn, !starting);
        mainBtn.setOnClickListener(v -> {
            if (tunnelOn) {
                new AlertDialog.Builder(ctx, p.dialogTheme)
                        .setTitle("停止远程无线 ADB")
                        .setMessage("选择是否同时关闭本机 adbd :" + cfg.adbPort + " 监听。")
                        .setPositiveButton("仅停隧道", (d, w) -> mgr.stopRemoteAdbAsync(false, () -> ui.post(() -> {
                            Toast.makeText(ctx, "已停止远程 ADB 隧道（保留本机 :" + cfg.adbPort + "）", Toast.LENGTH_SHORT).show();
                            if (onChanged != null) onChanged.run();
                        })))
                        .setNeutralButton("停隧道并关 :" + cfg.adbPort, (d, w) -> mgr.stopRemoteAdbAsync(true, () -> ui.post(() -> {
                            Toast.makeText(ctx, "已停止隧道并请求关闭 :" + cfg.adbPort, Toast.LENGTH_SHORT).show();
                            if (onChanged != null) onChanged.run();
                        })))
                        .setNegativeButton("取消", null)
                        .show();
            } else {
                mgr.startRemoteAdbAsync(() -> ui.post(() -> {
                    if (mgr.isTunnelActive()) {
                        Toast.makeText(ctx, "远程无线 ADB 隧道已建立", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(ctx, "启动失败: " + mgr.lastError(), Toast.LENGTH_LONG).show();
                    }
                    if (onChanged != null) onChanged.run();
                }));
            }
        });
        acts.addView(mainBtn, UiKit.gapEnd(ctx, 6));

        Button rootToggleBtn = UiKit.button(ctx, p,
                adbdOn ? ("关闭 :" + cfg.adbPort) : ("开启 :" + cfg.adbPort),
                adbdOn ? UiKit.BtnStyle.SECONDARY : UiKit.BtnStyle.ACCENT_OUTLINE, true);
        rootToggleBtn.setOnClickListener(v -> {
            boolean wantEnable = !adbdOn;
            new AlertDialog.Builder(ctx, p.dialogTheme)
                    .setTitle(wantEnable ? ("开启本机 ADB :" + cfg.adbPort) : ("关闭本机 ADB :" + cfg.adbPort))
                    .setMessage(wantEnable
                            ? "将经宿主 Root 执行：setprop service.adb.tcp.port " + cfg.adbPort + " && stop adbd && start adbd"
                            : "将停止反向隧道（若已开启），并经宿主 Root 关闭本机 ADB TCP 监听。")
                    .setPositiveButton(wantEnable ? "确认开启" : "确认关闭", (d, w) ->
                            mgr.toggleAdbdViaRootAsync(wantEnable, () -> ui.post(() -> {
                                if (!mgr.lastError().isEmpty()) {
                                    Toast.makeText(ctx, mgr.lastError(), Toast.LENGTH_LONG).show();
                                } else {
                                    Toast.makeText(ctx, wantEnable ? "已开启 :" + cfg.adbPort : "已关闭 :" + cfg.adbPort,
                                            Toast.LENGTH_SHORT).show();
                                }
                                if (onChanged != null) onChanged.run();
                            })))
                    .setNegativeButton("取消", null)
                    .show();
        });
        acts.addView(rootToggleBtn, UiKit.gapEnd(ctx, 6));

        Button copyRemoteBtn = UiKit.button(ctx, p, "复制远程命令", UiKit.BtnStyle.SECONDARY, true);
        copyRemoteBtn.setOnClickListener(v -> {
            String cmd = RemoteAdbStore.buildCombinedRemoteCmd(relay, cfg.remoteBindPort);
            copy(ctx, "u39-remote-adb", cmd);
            Toast.makeText(ctx, "已复制远程 ADB 连接命令", Toast.LENGTH_SHORT).show();
        });
        acts.addView(copyRemoteBtn, UiKit.gapEnd(ctx, 6));

        Button copyLanBtn = UiKit.button(ctx, p, "复制同网命令", UiKit.BtnStyle.SECONDARY, true);
        copyLanBtn.setOnClickListener(v -> {
            String cmd = RemoteAdbStore.buildAdbConnectLanCmd(lanIp, cfg.adbPort);
            if (cmd.isEmpty()) {
                Toast.makeText(ctx, "未检测到局域网 IP", Toast.LENGTH_SHORT).show();
                return;
            }
            copy(ctx, "u39-lan-adb", cmd);
            Toast.makeText(ctx, "已复制: " + cmd, Toast.LENGTH_SHORT).show();
        });
        acts.addView(copyLanBtn, UiKit.gapEnd(ctx, 6));

        Button cfgBtn = UiKit.button(ctx, p, "配置", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        cfgBtn.setOnClickListener(v -> showConfigDialog(ctx, p, ui, onChanged));
        acts.addView(cfgBtn);

        card.addView(UiKit.scrollableRow(ctx, acts), UiKit.gapTop(ctx, 10));
        return card;
    }

    static void showConfigDialog(Context ctx, ThemePalette p, Handler ui, Runnable onSaved) {
        RemoteAdbManager mgr = RemoteAdbManager.shared();
        RemoteAdbStore.Config cfg = mgr.config();
        List<Arm64BuildWorkflow.BuildNode> remotes = mgr.listRemoteNodes();

        ScrollView sv = new ScrollView(ctx);
        sv.setBackgroundColor(p.BG);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 14), UiKit.dp(ctx, 16), UiKit.dp(ctx, 14));

        body.addView(UiKit.text(ctx, "选择 SSH 中转节点（自动回环绑定 127.0.0.1）", 12, p.FG, true));
        final String[] selectedNodeId = new String[]{cfg.relayNodeId};

        int count = remotes.size() + 1;
        final String[] optIds = new String[count];
        final LinearLayout[] optCards = new LinearLayout[count];
        final TextView[] optDots = new TextView[count];

        Runnable syncCards = () -> {
            for (int i = 0; i < count; i++) {
                boolean active = optIds[i].equals(selectedNodeId[0]);
                optCards[i].setBackground(UiKit.roundBg(
                        active ? UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 18) : p.CARD,
                        UiKit.dp(ctx, 10),
                        active ? p.ACCENT : p.EDGE,
                        active ? UiKit.dp(ctx, 2) : UiKit.dp(ctx, 1)));
                optDots[i].setText(active ? "●" : "○");
                optDots[i].setTextColor(active ? p.ACCENT : p.MUTED);
            }
        };

        for (int i = 0; i < count; i++) {
            final String id = i == 0 ? "" : remotes.get(i - 1).id;
            final String title;
            final String sub;
            final String badgeTxt;
            final int badgeCol;
            if (i == 0) {
                Arm64BuildWorkflow.BuildNode auto = mgr.resolveRelayNode(new RemoteAdbStore.Config(
                        cfg.adbPort, "", cfg.remoteBindPort, cfg.autoEnableAdbd));
                title = "自动选择（公网节点优先）";
                sub = auto != null ? ("当前将使用：" + auto.name + " (" + auto.host + ")") : "请先在集群添加 SSH 节点";
                badgeTxt = "推荐";
                badgeCol = p.SUCCESS;
            } else {
                Arm64BuildWorkflow.BuildNode n = remotes.get(i - 1);
                boolean pub = ClusterStateStore.classifyHost(n.host) == ClusterStateStore.NetworkScope.PUBLIC;
                title = n.name;
                sub = n.sshUser + "@" + n.host + ":" + n.sshPort;
                badgeTxt = pub ? "公网" : "内网";
                badgeCol = pub ? p.INFO : p.WARN;
            }
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 9), UiKit.dp(ctx, 12), UiKit.dp(ctx, 9));
            TextView dot = UiKit.text(ctx, "○", 14, p.MUTED, true);
            dot.setPadding(0, 0, UiKit.dp(ctx, 10), 0);
            card.addView(dot);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout tr = new LinearLayout(ctx);
            tr.setOrientation(LinearLayout.HORIZONTAL);
            tr.setGravity(Gravity.CENTER_VERTICAL);
            tr.addView(UiKit.text(ctx, title, 12, p.FG, true), UiKit.gapEnd(ctx, 6));
            tr.addView(UiKit.badge(ctx, badgeTxt, badgeCol, UiKit.withAlpha(badgeCol, 28)));
            col.addView(tr);
            col.addView(UiKit.mono(ctx, sub, 9, p.MUTED), UiKit.gapTop(ctx, 2));
            card.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            card.setOnClickListener(v -> {
                selectedNodeId[0] = id;
                syncCards.run();
            });
            optIds[i] = id;
            optCards[i] = card;
            optDots[i] = dot;
            body.addView(card, UiKit.gapTop(ctx, 6));
        }
        syncCards.run();

        LinearLayout pPanel = UiKit.panel(ctx, p);
        pPanel.addView(UiKit.text(ctx, "远端监听端口（绑定在服务器 127.0.0.1）", 10, p.MUTED, true));
        EditText etRemotePort = UiKit.input(ctx, p, "15555", true);
        etRemotePort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etRemotePort.setText(String.valueOf(cfg.remoteBindPort));
        pPanel.addView(etRemotePort, UiKit.gapTop(ctx, 4));

        pPanel.addView(UiKit.text(ctx, "本机 ADB TCP 端口", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        EditText etAdbPort = UiKit.input(ctx, p, "5555", true);
        etAdbPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etAdbPort.setText(String.valueOf(cfg.adbPort));
        pPanel.addView(etAdbPort, UiKit.gapTop(ctx, 4));

        CheckBox cbAuto = new CheckBox(ctx);
        cbAuto.setText("启动隧道时若本机端口未开，自动经 Root 开启");
        cbAuto.setTextColor(p.FG);
        cbAuto.setTextSize(11);
        cbAuto.setChecked(cfg.autoEnableAdbd);
        pPanel.addView(cbAuto, UiKit.gapTop(ctx, 8));
        body.addView(pPanel, UiKit.gapTop(ctx, 12));

        sv.addView(body);
        new AlertDialog.Builder(ctx, p.dialogTheme)
                .setTitle("远程无线 ADB 配置")
                .setView(sv)
                .setPositiveButton("保存配置", (d, w) -> {
                    try {
                        RemoteAdbStore.Config next = new RemoteAdbStore.Config(
                                parsePort(etAdbPort.getText().toString(), RemoteAdbStore.DEFAULT_ADB_PORT),
                                selectedNodeId[0],
                                parsePort(etRemotePort.getText().toString(), RemoteAdbStore.DEFAULT_REMOTE_BIND_PORT),
                                cbAuto.isChecked());
                        mgr.saveConfig(next);
                        if (mgr.isTunnelActive()) {
                            Toast.makeText(ctx, "配置已保存，正在重启远程 ADB 隧道…", Toast.LENGTH_SHORT).show();
                            mgr.restartTunnelIfActiveAsync(() -> ui.post(() -> {
                                Toast.makeText(ctx, mgr.isTunnelActive()
                                        ? "远程 ADB 隧道已重启"
                                        : ("重启失败: " + mgr.lastError()), Toast.LENGTH_LONG).show();
                                if (onSaved != null) onSaved.run();
                            }));
                        } else {
                            Toast.makeText(ctx, "远程无线 ADB 配置已保存", Toast.LENGTH_SHORT).show();
                            if (onSaved != null) onSaved.run();
                        }
                    } catch (Exception e) {
                        Toast.makeText(ctx, "保存失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static LinearLayout.LayoutParams tileLp(Context ctx, boolean startCol) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (startCol) lp.setMarginEnd(UiKit.dp(ctx, 6));
        return lp;
    }

    private static View statusTile(Context ctx, ThemePalette p, String label, String value,
                                   String sub, int valueColor) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
        box.setBackground(UiKit.roundBg(p.dark ? UiKit.withAlpha(p.BG, 180) : p.CARD,
                UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        box.addView(UiKit.text(ctx, label, 9, p.MUTED, true));
        TextView valTv = UiKit.text(ctx, value, 12, valueColor, true);
        valTv.setSingleLine(true);
        valTv.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(valTv, UiKit.gapTop(ctx, 2));
        TextView subTv = UiKit.mono(ctx, sub, 8, p.MUTED);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(subTv, UiKit.gapTop(ctx, 1));
        return box;
    }

    private static int parsePort(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static void copy(Context ctx, String label, String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }
}
