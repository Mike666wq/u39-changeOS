package local.u39.containers;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * v9.1.0 Modern macOS / ServerBox-style Cluster Target Switcher Drawer.
 * Replaces the crude AlertDialog.setItems list with:
 * - Scope filter chips (全部 | 本机 | 内网 | 公网) & live keyword search
 * - Rich interactive cards with live status dot, scope/temp/GPU/manual badges, latency,
 *   CPU/Mem/Disk/TCP/container summary, failed systemd warning & ✓ 当前目标 highlight
 * - Per-node 1-tap inline 刷新 without closing the drawer
 * - Sticky footer: 刷新全部 / 打开服务器集群 → / 关闭
 */
final class ClusterTargetSwitcherDrawer {

    interface Callbacks {
        InspectorDrawer drawer();
        File homeDir();
        ClusterStateStore store();
        Arm64BuildWorkflow.BuildNode activeNode();
        InstanceContext activeInstance();
        void onSelectNode(String nodeId);
        void onProbeNode(String nodeId);
        void onProbeAll();
        void onOpenClusterPage();
    }

    private ClusterTargetSwitcherDrawer() { }

    static void show(Activity activity, ThemePalette p, Callbacks cb) {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;

        final String targetId = "cluster_switcher";
        final String[] scopeFilter = {"ALL"}; // ALL | LOCAL | LAN | PUBLIC

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(UiKit.scrollableRow(activity, chipRow));

        EditText searchEt = UiKit.input(activity, p, "搜索节点名 / IP / 备注…", false);
        box.addView(searchEt, UiKit.gapTop(activity, 8));

        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(listBox, UiKit.gapTop(activity, 10));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshAllBtn = UiKit.button(activity, p, "刷新全部", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        Button manageBtn = UiKit.button(activity, p, "服务器集群 →", UiKit.BtnStyle.PRIMARY, true);
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        footer.addView(refreshAllBtn, UiKit.gapEnd(activity, 6));
        footer.addView(manageBtn, UiKit.gapEnd(activity, 6));
        footer.addView(closeBtn);

        Arm64BuildWorkflow.BuildNode initActive = cb.activeNode();
        String subtitle = "当前：" + initActive.name + (initActive.isLocal() ? "（本机）" : (" · " + initActive.host));
        final long sessionTok = drawer.open(targetId, "切换集群目标节点", subtitle, box, footer, true, null);

        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            if (!drawer.isSessionActive(sessionTok, targetId)) return;
            List<Arm64BuildWorkflow.BuildNode> allNodes = new Arm64BuildWorkflow.NodeStore(cb.homeDir()).listNodes();
            Arm64BuildWorkflow.BuildNode current = cb.activeNode();
            ClusterStateStore store = cb.store();
            NodeExtrasStore extrasStore = new NodeExtrasStore(cb.homeDir());

            int cntAll = allNodes.size(), cntLocal = 0, cntLan = 0, cntPub = 0;
            for (Arm64BuildWorkflow.BuildNode n : allNodes) {
                ClusterStateStore.NetworkScope sc = n.isLocal()
                        ? ClusterStateStore.NetworkScope.LOCAL : ClusterStateStore.classifyHost(n.host);
                if (sc == ClusterStateStore.NetworkScope.LOCAL) cntLocal++;
                else if (sc == ClusterStateStore.NetworkScope.LAN) cntLan++;
                else cntPub++;
            }

            chipRow.removeAllViews();
            String[][] defs = {
                    {"全部 (" + cntAll + ")", "ALL"},
                    {"本机 (" + cntLocal + ")", "LOCAL"},
                    {"内网 (" + cntLan + ")", "LAN"},
                    {"公网 (" + cntPub + ")", "PUBLIC"}
            };
            for (String[] def : defs) {
                final String val = def[1];
                boolean sel = val.equals(scopeFilter[0]);
                Button b = UiKit.button(activity, p, def[0],
                        sel ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
                b.setOnClickListener(v -> {
                    scopeFilter[0] = val;
                    renderRef[0].run();
                });
                chipRow.addView(b, UiKit.gapEnd(activity, 6));
            }

            String kw = searchEt.getText().toString().trim().toLowerCase(Locale.ROOT);
            List<Arm64BuildWorkflow.BuildNode> sorted = new ArrayList<>(allNodes);
            Collections.sort(sorted, (a, b) -> {
                boolean ac = a.id.equals(current.id), bc = b.id.equals(current.id);
                if (ac != bc) return ac ? -1 : 1;
                if (a.isLocal() != b.isLocal()) return a.isLocal() ? -1 : 1;
                ClusterNodeState.NodeRuntime ar = store.getRuntime(a.id);
                ClusterNodeState.NodeRuntime br = store.getRuntime(b.id);
                boolean ao = ar != null && ar.isOnline();
                boolean bo = br != null && br.isOnline();
                if (ao != bo) return ao ? -1 : 1;
                return a.name.compareToIgnoreCase(b.name);
            });

            listBox.removeAllViews();
            int shown = 0;
            for (Arm64BuildWorkflow.BuildNode n : sorted) {
                ClusterStateStore.NetworkScope scope = n.isLocal()
                        ? ClusterStateStore.NetworkScope.LOCAL : ClusterStateStore.classifyHost(n.host);
                if ("LOCAL".equals(scopeFilter[0]) && scope != ClusterStateStore.NetworkScope.LOCAL) continue;
                if ("LAN".equals(scopeFilter[0]) && scope != ClusterStateStore.NetworkScope.LAN) continue;
                if ("PUBLIC".equals(scopeFilter[0]) && scope != ClusterStateStore.NetworkScope.PUBLIC) continue;
                if (!kw.isEmpty()) {
                    String hay = (n.name + " " + n.host + " " + n.sshUser + " " + n.notes).toLowerCase(Locale.ROOT);
                    if (!hay.contains(kw)) continue;
                }
                shown++;
                boolean isCur = n.id.equals(current.id);
                listBox.addView(buildNodeCard(activity, p, drawer, cb, n, scope, isCur, store, extrasStore),
                        UiKit.gapBottom(activity, 8));
            }
            if (shown == 0) {
                listBox.addView(UiKit.text(activity, "没有匹配的集群节点。", 12, p.MUTED, false));
            }
        };

        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { renderRef[0].run(); }
        });

        Runnable listener = () -> activity.runOnUiThread(renderRef[0]);
        cb.store().addListener(listener);

        refreshAllBtn.setOnClickListener(v -> cb.onProbeAll());
        manageBtn.setOnClickListener(v -> {
            cb.store().removeListener(listener);
            drawer.close();
            cb.onOpenClusterPage();
        });
        closeBtn.setOnClickListener(v -> {
            cb.store().removeListener(listener);
            drawer.close();
        });
        renderRef[0].run();
    }

    private static View buildNodeCard(Activity activity,
                                      ThemePalette p,
                                      InspectorDrawer drawer,
                                      Callbacks cb,
                                      Arm64BuildWorkflow.BuildNode n,
                                      ClusterStateStore.NetworkScope scope,
                                      boolean isCur,
                                      ClusterStateStore store,
                                      NodeExtrasStore extrasStore) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        card.setBackground(isCur
                ? UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 28 : 16),
                        UiKit.dp(activity, 10), p.ACCENT, UiKit.dp(activity, 2))
                : UiKit.roundBg(p.BG, UiKit.dp(activity, 10), p.EDGE, UiKit.dp(activity, 1)));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        int dotCol;
        String statusText;
        String metaLine;
        String subLine;
        String warnLine = "";
        boolean autoPoll = true;
        String tempText = "";
        int tempCol = p.INFO;
        String gpuText = "";

        if (n.isLocal()) {
            boolean running = GuestService.ready && GuestService.running && !GuestService.stopping;
            dotCol = running ? p.SUCCESS : p.MUTED;
            statusText = running ? "运行中" : (GuestService.starting || GuestService.stopping ? "切换中" : "已关机");
            InstanceContext ctx = cb.activeInstance();
            subLine = "ARM64 UML · 127.0.0.1:" + ctx.webPort;
            metaLine = ctx.cpus + " 核 · " + ctx.memMb + " MiB · 无需 SSH";
        } else {
            ClusterNodeState.NodeRuntime rt = store.getRuntime(n.id);
            ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
            ClusterNodeState.ConnState cs = rt != null ? rt.connState : ClusterNodeState.ConnState.DISCONNECTED;
            NodeExtrasStore.NodeExtras ex = extrasStore.get(n.id);
            autoPoll = ex.autoPoll;
            switch (cs) {
                case FINISHED:
                case CONNECTED: dotCol = p.SUCCESS; break;
                case CONNECTING:
                case LOADING: dotCol = p.INFO; break;
                case AUTH_REQUIRED: dotCol = p.WARN; break;
                case FAILED: dotCol = p.ERROR; break;
                default: dotCol = p.MUTED; break;
            }
            statusText = (cs == ClusterNodeState.ConnState.FINISHED && rt != null && rt.tcpLatencyMs >= 0)
                    ? ("在线 " + rt.tcpLatencyMs + "ms") : cs.label;
            subLine = n.sshUser + "@" + n.host + ":" + n.sshPort;
            if (tel != null) {
                tempText = tel.formatTemp();
                tempCol = tel.tempCelsius >= 80 ? p.ERROR : (tel.tempCelsius >= 65 ? p.WARN : p.INFO);
                if (tel.hasGpu()) gpuText = "GPU " + tel.gpuUtilPct() + "%";
                StringBuilder msb = new StringBuilder();
                msb.append("CPU ").append(tel.formatCpuPct())
                        .append(" · 内存 ").append(tel.memPct()).append("%")
                        .append(" · 磁盘 ").append(tel.diskPct).append("%");
                if (tel.hasTcpStats) msb.append(" · TCP ").append(tel.tcpEstab);
                msb.append(" · 容器 ").append(tel.runningContainers).append("/").append(tel.totalContainers);
                metaLine = msb.toString();
                if (tel.failedServices > 0) {
                    warnLine = "⚠ 异常 systemd (" + tel.failedServices + ")"
                            + (tel.failedUnitNames.isEmpty() ? "" : (": " + RemoteClusterUi.joinStrings(tel.failedUnitNames, ", ")));
                }
            } else if (rt != null && !rt.errorMessage.isEmpty()) {
                metaLine = rt.errorMessage;
            } else {
                metaLine = "尚未采样（点击右侧「刷新」或直接切换）";
            }
        }

        top.addView(UiKit.dot(activity, dotCol, 8, 7));
        TextView titleTv = UiKit.text(activity, n.isLocal() ? "平板本机 UML" : n.name, 14, isCur ? p.ACCENT : p.FG, true);
        top.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (isCur) {
            top.addView(UiKit.badge(activity, "✓ 当前目标", p.ACCENT, UiKit.withAlpha(p.ACCENT, 34)),
                    UiKit.gapEnd(activity, 5));
        }
        int scCol = scope == ClusterStateStore.NetworkScope.PUBLIC ? p.INFO
                : (scope == ClusterStateStore.NetworkScope.LAN ? p.SUCCESS : p.MUTED);
        top.addView(UiKit.badge(activity, scope.label, scCol, UiKit.withAlpha(scCol, 28)),
                UiKit.gapEnd(activity, 5));
        if (!autoPoll) {
            top.addView(UiKit.badge(activity, "手动", p.MUTED, UiKit.withAlpha(p.MUTED, 28)),
                    UiKit.gapEnd(activity, 5));
        }
        if (!tempText.isEmpty()) {
            top.addView(UiKit.badge(activity, tempText, tempCol, UiKit.withAlpha(tempCol, 26)),
                    UiKit.gapEnd(activity, 5));
        }
        top.addView(UiKit.badge(activity, statusText, dotCol, UiKit.withAlpha(dotCol, 28)));
        card.addView(top);

        LinearLayout mid = new LinearLayout(activity);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        mid.addView(UiKit.mono(activity, subLine, 10, p.MUTED),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (!gpuText.isEmpty()) {
            mid.addView(UiKit.badge(activity, gpuText, p.ACCENT, UiKit.withAlpha(p.ACCENT, 26)),
                    UiKit.gapEnd(activity, 5));
        }
        card.addView(mid, UiKit.gapTop(activity, 3));

        LinearLayout bot = new LinearLayout(activity);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setGravity(Gravity.CENTER_VERTICAL);
        bot.addView(UiKit.mono(activity, metaLine, 10, p.FG),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (!n.isLocal()) {
            Button refBtn = UiKit.button(activity, p, "刷新", UiKit.BtnStyle.SECONDARY, true);
            refBtn.setOnClickListener(v -> cb.onProbeNode(n.id));
            bot.addView(refBtn);
        }
        card.addView(bot, UiKit.gapTop(activity, 5));

        if (!warnLine.isEmpty()) {
            card.addView(UiKit.text(activity, warnLine, 10, p.ERROR, true), UiKit.gapTop(activity, 3));
        }

        card.setOnClickListener(v -> {
            drawer.close();
            if (!isCur) cb.onSelectNode(n.id);
        });
        return card;
    }
}
