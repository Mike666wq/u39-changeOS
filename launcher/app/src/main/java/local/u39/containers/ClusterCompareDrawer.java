package local.u39.containers;

import android.app.Activity;
import android.os.Handler;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;

/**
 * v9.2.0 Side-by-Side Cluster Resource Comparison Drawer.
 * - Sorts all managed servers by 综合 / 按 CPU / 按内存 / 按磁盘 / 按延迟.
 * - Subscribes to ClusterStateStore for live in-place updates while open, cleanly unsubscribing on close.
 */
final class ClusterCompareDrawer {
    interface Callbacks {
        InspectorDrawer drawer();
        ClusterStateStore store();
        List<Arm64BuildWorkflow.BuildNode> remoteNodes();
        Arm64BuildWorkflow.BuildNode activeNode();
        void onOpenDetail(Arm64BuildWorkflow.BuildNode node);
        void onProbeAll();
    }

    private final Activity activity;
    private final ThemePalette p;
    private final Handler ui;
    private final Callbacks cb;

    ClusterCompareDrawer(Activity activity, ThemePalette p, Handler ui, Callbacks cb) {
        this.activity = activity;
        this.p = p;
        this.ui = ui;
        this.cb = cb;
    }

    void show() {
        InspectorDrawer drawer = cb.drawer();
        if (drawer == null) return;
        final ClusterStateStore store = cb.store();
        final String targetId = "cluster_compare";
        final ClusterCompareOps.SortKey[] activeSort = {ClusterCompareOps.SortKey.DEFAULT};
        final long[] sessionTokRef = {0L};

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 16));

        TextView summaryTv = UiKit.mono(activity, "", 11, p.FG);
        summaryTv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(activity, 8), p.EDGE, UiKit.dp(activity, 1)));
        summaryTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        box.addView(summaryTv);

        LinearLayout sortRow = new LinearLayout(activity);
        sortRow.setOrientation(LinearLayout.HORIZONTAL);
        sortRow.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(UiKit.scrollableRow(activity, sortRow), UiKit.gapTop(activity, 10));

        LinearLayout rowsBox = new LinearLayout(activity);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(rowsBox, UiKit.gapTop(activity, 10));

        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            List<ClusterCompareOps.CompareRow> rows = ClusterCompareOps.buildRows(
                    cb.remoteNodes(), store, activeSort[0]);
            summaryTv.setText(ClusterCompareOps.summaryLine(rows));

            sortRow.removeAllViews();
            for (ClusterCompareOps.SortKey sk : ClusterCompareOps.SortKey.values()) {
                boolean selected = sk == activeSort[0];
                Button chip = UiKit.button(activity, p, sk.label,
                        selected ? UiKit.BtnStyle.PRIMARY : UiKit.BtnStyle.SECONDARY, true);
                chip.setOnClickListener(v -> {
                    activeSort[0] = sk;
                    renderRef[0].run();
                });
                sortRow.addView(chip, UiKit.gapEnd(activity, 6));
            }

            rowsBox.removeAllViews();
            if (rows.isEmpty()) {
                rowsBox.addView(UiKit.text(activity, "暂无纳管服务器，请先在「服务器集群」扫描或添加节点。",
                        12, p.MUTED, false));
                return;
            }
            Arm64BuildWorkflow.BuildNode active = cb.activeNode();
            String activeId = active != null ? active.id : "";
            for (ClusterCompareOps.CompareRow r : rows) {
                boolean isCur = r.node.id.equals(activeId);
                LinearLayout card = new LinearLayout(activity);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(activity, 10),
                        isCur ? p.ACCENT : p.EDGE, UiKit.dp(activity, isCur ? 2 : 1)));
                card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

                // Row 1: Name + badges
                LinearLayout top = new LinearLayout(activity);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                int dotCol = r.online ? p.SUCCESS : p.MUTED;
                top.addView(UiKit.dot(activity, dotCol, 8, 8));
                TextView nameTv = UiKit.text(activity, r.node.name, 13, p.FG, true);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                nlp.setMarginStart(UiKit.dp(activity, 6));
                top.addView(nameTv, nlp);
                if (isCur) {
                    top.addView(UiKit.badge(activity, "当前", p.ACCENT, UiKit.withAlpha(p.ACCENT, 28)),
                            UiKit.gapEnd(activity, 4));
                }
                int scCol = r.scope == ClusterStateStore.NetworkScope.PUBLIC ? p.INFO : p.SUCCESS;
                top.addView(UiKit.badge(activity, r.scope.label, scCol, UiKit.withAlpha(scCol, 24)),
                        UiKit.gapEnd(activity, 4));
                String statusTxt = r.online
                        ? (r.latencyMs >= 0 ? ("在线 · " + r.latencyMs + "ms") : "在线")
                        : r.statusLabel;
                int stCol = r.online ? p.SUCCESS : p.WARN;
                top.addView(UiKit.badge(activity, statusTxt, stCol, UiKit.withAlpha(stCol, 24)));
                card.addView(top);

                if (r.hasTelemetry) {
                    // Row 2: 3 compact side-by-side progress bars
                    LinearLayout bars = new LinearLayout(activity);
                    bars.setOrientation(LinearLayout.HORIZONTAL);
                    String cpuTxt = r.cpuPct >= 0.0 ? String.format(Locale.US, "%.1f%%", r.cpuPct) : "--";
                    int cpuPctBar = r.cpuPct > 0.0 && r.cpuPct < 1.0 ? 1 : (int) Math.max(0, Math.round(r.cpuPct));
                    bars.addView(miniBar("CPU", cpuTxt, cpuPctBar), miniBarLp(true));
                    bars.addView(miniBar("内存", r.memPct >= 0 ? (r.memPct + "%") : "--", Math.max(0, r.memPct)), miniBarLp(true));
                    bars.addView(miniBar("磁盘", r.diskPct >= 0 ? (r.diskPct + "%") : "--", Math.max(0, r.diskPct)), miniBarLp(false));
                    card.addView(bars, UiKit.gapTop(activity, 8));

                    // Row 3: Mono dense metrics line
                    StringBuilder msb = new StringBuilder();
                    msb.append("↓").append(r.hasNetRate ? ClusterNodeState.RichTelemetry.formatBytesPerSec(r.netRxBps) : "--")
                            .append(" ↑").append(r.hasNetRate ? ClusterNodeState.RichTelemetry.formatBytesPerSec(r.netTxBps) : "--");
                    if (r.hasDiskIoRate) {
                        msb.append(" · IO ").append(ClusterNodeState.RichTelemetry.formatBytesPerSec(r.diskReadBps))
                                .append('/').append(ClusterNodeState.RichTelemetry.formatBytesPerSec(r.diskWriteBps));
                    }
                    if (!Double.isNaN(r.tempC)) {
                        msb.append(" · ").append(String.format(Locale.US, "%.0f°C", r.tempC));
                    }
                    if (r.hasGpu) {
                        msb.append(" · GPU ").append(r.gpuUtilPct).append('%');
                    }
                    msb.append(" · 容器 ").append(r.runningContainers).append('/').append(r.totalContainers);
                    if (r.failedServices > 0) {
                        msb.append(" · 异常 ").append(r.failedServices);
                    }
                    TextView metaTv = UiKit.mono(activity, msb.toString(), 10,
                            r.failedServices > 0 ? p.ERROR : p.MUTED);
                    card.addView(metaTv, UiKit.gapTop(activity, 6));
                } else {
                    card.addView(UiKit.mono(activity,
                            r.node.sshUser + "@" + r.node.host + ":" + r.node.sshPort + " · 尚未采集遥测",
                            10, p.MUTED), UiKit.gapTop(activity, 6));
                }

                card.setOnClickListener(v -> cb.onOpenDetail(r.node));
                rowsBox.addView(card, UiKit.gapBottom(activity, 8));
            }
        };

        renderRef[0].run();

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button refreshAllBtn = UiKit.button(activity, p, "刷新全部", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        refreshAllBtn.setOnClickListener(v -> cb.onProbeAll());
        Button closeBtn = UiKit.button(activity, p, "关闭", UiKit.BtnStyle.SECONDARY, true);
        closeBtn.setOnClickListener(v -> drawer.close());
        footer.addView(refreshAllBtn, UiKit.gapEnd(activity, 8));
        footer.addView(closeBtn);

        final Runnable storeListener = () -> ui.post(() -> {
            if (drawer.isSessionActive(sessionTokRef[0], targetId)) {
                renderRef[0].run();
            }
        });

        sessionTokRef[0] = drawer.open(
                targetId,
                "集群资源对比",
                "实时横向对比所有纳管服务器",
                box,
                footer,
                true,
                () -> store.removeListener(storeListener));
        store.addListener(storeListener);
    }

    private LinearLayout.LayoutParams miniBarLp(boolean gapEnd) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (gapEnd) lp.setMarginEnd(UiKit.dp(activity, 8));
        return lp;
    }

    private View miniBar(String label, String valText, int pct) {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout lr = new LinearLayout(activity);
        lr.setOrientation(LinearLayout.HORIZONTAL);
        lr.addView(UiKit.text(activity, label, 10, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        int color = pct >= 85 ? p.ERROR : (pct >= 70 ? p.WARN : p.SUCCESS);
        lr.addView(UiKit.mono(activity, valText, 10, color));
        col.addView(lr);

        LinearLayout track = new LinearLayout(activity);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, 140), UiKit.dp(activity, 3), 0, 0));
        View fill = new View(activity);
        fill.setBackground(UiKit.roundBg(color, UiKit.dp(activity, 3), 0, 0));
        int clamped = Math.max(0, Math.min(100, pct));
        track.addView(fill, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 4), clamped));
        if (clamped < 100) {
            track.addView(new View(activity), new LinearLayout.LayoutParams(0, UiKit.dp(activity, 4), 100 - clamped));
        }
        col.addView(track, UiKit.gapTop(activity, 3));
        return col;
    }
}
