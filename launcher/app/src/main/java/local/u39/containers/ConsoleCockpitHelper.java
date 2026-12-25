package local.u39.containers;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v10.5.0 Comprehensive Console Cockpit & Detail Drawer UI Builders.
 * Pure Android View factories (no polling/network state) shared by OverviewUi and ClusterDetailDrawer.
 */
final class ConsoleCockpitHelper {
    static final class Segment {
        final String label;
        final float weight;
        final int color;

        Segment(String label, float weight, int color) {
            this.label = label == null ? "" : label;
            this.weight = Math.max(0f, weight);
            this.color = color;
        }
    }

    private ConsoleCockpitHelper() { }

    /** Reusable themed detail drill-down dialog for any KPI, KV tile, sensor, mount, NIC, port, process, or container. */
    static void showMetricDetailDialog(Context ctx, ThemePalette p,
                                       String title, String badgeText, int badgeColor,
                                       String primaryValue, String[][] rows,
                                       String explanation, String copyText,
                                       String actionLabel, Runnable onAction) {
        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(ctx, 18), UiKit.dp(ctx, 14), UiKit.dp(ctx, 18), UiKit.dp(ctx, 12));
        body.setBackgroundColor(p.CARD);

        if ((badgeText != null && !badgeText.isEmpty()) || (primaryValue != null && !primaryValue.isEmpty())) {
            LinearLayout hero = new LinearLayout(ctx);
            hero.setOrientation(LinearLayout.HORIZONTAL);
            hero.setGravity(Gravity.CENTER_VERTICAL);
            if (primaryValue != null && !primaryValue.isEmpty()) {
                TextView pv = UiKit.mono(ctx, primaryValue, 16, p.FG);
                pv.setTextIsSelectable(true);
                hero.addView(pv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            } else {
                hero.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
            }
            if (badgeText != null && !badgeText.isEmpty()) {
                hero.addView(UiKit.badge(ctx, badgeText, badgeColor, UiKit.withAlpha(badgeColor, 28)));
            }
            body.addView(hero);
        }

        if (rows != null && rows.length > 0) {
            LinearLayout kvCard = new LinearLayout(ctx);
            kvCard.setOrientation(LinearLayout.VERTICAL);
            kvCard.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 10), p.EDGE, UiKit.dp(ctx, 1)));
            kvCard.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 8), UiKit.dp(ctx, 12), UiKit.dp(ctx, 8));
            for (int i = 0; i < rows.length; i++) {
                String[] kv = rows[i];
                if (kv == null || kv.length < 2) continue;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.TOP);
                TextView kt = UiKit.text(ctx, kv[0], 11, p.MUTED, false);
                row.addView(kt, new LinearLayout.LayoutParams(UiKit.dp(ctx, 102), LinearLayout.LayoutParams.WRAP_CONTENT));
                TextView vt = UiKit.mono(ctx, kv[1], 11, p.FG);
                vt.setTextIsSelectable(true);
                row.addView(vt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                kvCard.addView(row, i == 0
                        ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        : UiKit.gapTop(ctx, 6));
            }
            body.addView(kvCard, UiKit.gapTop(ctx, 10));
        }

        if (explanation != null && !explanation.isEmpty()) {
            LinearLayout expBox = new LinearLayout(ctx);
            expBox.setOrientation(LinearLayout.VERTICAL);
            expBox.setBackground(UiKit.roundBg(UiKit.withAlpha(p.INFO, p.dark ? 26 : 16),
                    UiKit.dp(ctx, 8), UiKit.withAlpha(p.INFO, 75), UiKit.dp(ctx, 1)));
            expBox.setPadding(UiKit.dp(ctx, 11), UiKit.dp(ctx, 9), UiKit.dp(ctx, 11), UiKit.dp(ctx, 9));
            expBox.addView(UiKit.text(ctx, "指标含义与参考建议", 10, p.INFO, true));
            TextView et = UiKit.text(ctx, explanation, 11, p.FG, false);
            et.setLineSpacing(UiKit.dp(ctx, 2), 1f);
            expBox.addView(et, UiKit.gapTop(ctx, 4));
            body.addView(expBox, UiKit.gapTop(ctx, 10));
        }

        sv.addView(body);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle(title == null ? "指标详情" : title)
                .setView(sv)
                .setNegativeButton("关闭", null);
        if (copyText != null && !copyText.isEmpty()) {
            b.setNeutralButton("复制数值", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39-metric", copyText));
                Toast.makeText(ctx, "已复制：" + (copyText.length() > 48 ? (copyText.substring(0, 48) + "…") : copyText),
                        Toast.LENGTH_SHORT).show();
            });
        }
        if (actionLabel != null && !actionLabel.isEmpty() && onAction != null) {
            b.setPositiveButton(actionLabel, (d, w) -> onAction.run());
        }
        b.show();
    }

    static View buildStackedBar(Context ctx, ThemePalette p, String title, String rightMeta, List<Segment> segments) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(ctx, title, 11, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (rightMeta != null && !rightMeta.isEmpty()) {
            head.addView(UiKit.mono(ctx, rightMeta, 9, p.MUTED));
        }
        head.addView(UiKit.text(ctx, " ›", 11, p.MUTED, false));
        wrap.addView(head);

        float total = 0f;
        if (segments != null) {
            for (Segment s : segments) total += s.weight;
        }
        final float finalTotal = total;
        wrap.setOnClickListener(v -> {
            if (segments == null || segments.isEmpty()) return;
            String[][] rows = new String[segments.size()][2];
            StringBuilder copy = new StringBuilder();
            for (int i = 0; i < segments.size(); i++) {
                Segment s = segments.get(i);
                float pct = finalTotal > 0f ? (s.weight * 100f / finalTotal) : 0f;
                rows[i] = new String[]{s.label, String.format(Locale.US, "%.1f%%", pct)};
                if (copy.length() > 0) copy.append(" · ");
                copy.append(s.label).append(" (").append(String.format(Locale.US, "%.1f%%", pct)).append(')');
            }
            showMetricDetailDialog(ctx, p, title, rightMeta, p.ACCENT,
                    rightMeta != null && !rightMeta.isEmpty() ? rightMeta : title,
                    rows, "展示各组成部分在总量中的占比分布；点击数值可长按选择或直接复制摘要。",
                    copy.toString(), null, null);
        });
        LinearLayout track = new LinearLayout(ctx);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, p.dark ? 110 : 70),
                UiKit.dp(ctx, 4), 0, 0));
        if (total > 0f && segments != null) {
            boolean first = true;
            for (Segment s : segments) {
                if (s.weight <= 0f) continue;
                View seg = new View(ctx);
                seg.setBackgroundColor(s.color);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, UiKit.dp(ctx, 8), s.weight);
                if (!first) slp.setMarginStart(UiKit.dp(ctx, 1));
                first = false;
                track.addView(seg, slp);
            }
        } else {
            track.addView(new View(ctx), new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 8)));
        }
        wrap.addView(track, UiKit.gapTop(ctx, 5));

        if (segments != null && !segments.isEmpty()) {
            LinearLayout legend = new LinearLayout(ctx);
            legend.setOrientation(LinearLayout.HORIZONTAL);
            legend.setGravity(Gravity.CENTER_VERTICAL);
            for (Segment s : segments) {
                LinearLayout item = new LinearLayout(ctx);
                item.setOrientation(LinearLayout.HORIZONTAL);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.addView(UiKit.dot(ctx, s.color, 6, 4));
                item.addView(UiKit.mono(ctx, s.label, 9, p.MUTED));
                legend.addView(item, UiKit.gapEnd(ctx, 8));
            }
            wrap.addView(UiKit.scrollableRow(ctx, legend), UiKit.gapTop(ctx, 4));
        }
        return wrap;
    }

    static View buildCpuMemoryBreakdownCard(Context ctx, ThemePalette p, ClusterNodeState.RichTelemetry tel) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (tel == null) return wrap;

        // 1. CPU breakdown stacked bar
        StringBuilder cpuMeta = new StringBuilder();
        if (!tel.formatCpuFreq().isEmpty()) cpuMeta.append(tel.formatCpuFreq());
        if (!tel.cpuGovernor.isEmpty()) {
            if (cpuMeta.length() > 0) cpuMeta.append(" · ");
            cpuMeta.append(tel.cpuGovernor);
        }
        if (tel.cpuMaxMhz > 0 && tel.cpuMinMhz > 0) {
            if (cpuMeta.length() > 0) cpuMeta.append(" · ");
            cpuMeta.append(tel.cpuMinMhz).append("-").append(tel.cpuMaxMhz).append("MHz");
        }
        if (tel.ctxSwitchesPerSec >= 0L) {
            if (cpuMeta.length() > 0) cpuMeta.append(" · ");
            cpuMeta.append("ctxt ").append(tel.ctxSwitchesPerSec).append("/s");
        }
        if (tel.interruptsPerSec >= 0L) {
            if (cpuMeta.length() > 0) cpuMeta.append(" · ");
            cpuMeta.append("intr ").append(tel.interruptsPerSec).append("/s");
        }

        if (tel.cpuUserPct >= 0.0) {
            double user = Math.max(0.0, tel.cpuUserPct);
            double sys = Math.max(0.0, tel.cpuSysPct);
            double iow = Math.max(0.0, tel.cpuIowaitPct);
            double irq = Math.max(0.0, tel.cpuIrqPct);
            double stl = Math.max(0.0, tel.cpuStealPct);
            double idle = Math.max(0.0, 100.0 - user - sys - iow - irq - stl);
            List<Segment> cpuSegs = new ArrayList<>();
            cpuSegs.add(new Segment(String.format(Locale.US, "User %.1f%%", user), (float) user, p.ACCENT));
            cpuSegs.add(new Segment(String.format(Locale.US, "Sys %.1f%%", sys), (float) sys, p.INFO));
            cpuSegs.add(new Segment(String.format(Locale.US, "IOWait %.1f%%", iow), (float) iow, p.WARN));
            if (irq > 0.05) cpuSegs.add(new Segment(String.format(Locale.US, "IRQ %.1f%%", irq), (float) irq, 0xFFA78BFA));
            if (stl > 0.05) cpuSegs.add(new Segment(String.format(Locale.US, "Steal %.1f%%", stl), (float) stl, p.ERROR));
            cpuSegs.add(new Segment(String.format(Locale.US, "Idle %.1f%%", idle), (float) idle,
                    UiKit.withAlpha(p.EDGE, p.dark ? 110 : 75)));
            wrap.addView(buildStackedBar(ctx, p, "CPU 利用率构成 (" + tel.formatCpuPct() + ")", cpuMeta.toString(), cpuSegs));
        } else {
            wrap.addView(buildSlimProgress(ctx, p, Math.max(0, tel.cpuUsagePct), p.ACCENT));
        }

        // 2. Memory breakdown stacked bar
        if (tel.memTotalMb > 0) {
            int cachePlusBuf = tel.memBuffersMb + tel.memCachedMb;
            int activeUsed = Math.max(0, tel.memUsedMb);
            int avail = Math.max(0, tel.memTotalMb - activeUsed);
            int pureFree = Math.max(0, avail - tel.memBuffersMb - tel.memCachedMb - tel.memSlabMb);
            if (pureFree < 0) pureFree = 0;

            String memMeta = activeUsed + " / " + tel.memTotalMb + " MB (" + tel.memPct() + "%)"
                    + (tel.memDirtyMb > 0 ? (" · Dirty " + tel.memDirtyMb + "M") : "");
            List<Segment> memSegs = new ArrayList<>();
            memSegs.add(new Segment("已用 " + activeUsed + "M", activeUsed, p.SUCCESS));
            if (tel.memBuffersMb > 0) memSegs.add(new Segment("Buffers " + tel.memBuffersMb + "M", tel.memBuffersMb, p.INFO));
            if (tel.memCachedMb > 0) memSegs.add(new Segment("Cached " + tel.memCachedMb + "M", tel.memCachedMb, 0xFF38BDF8));
            if (tel.memSlabMb > 0) memSegs.add(new Segment("Slab " + tel.memSlabMb + "M", tel.memSlabMb, 0xFFA78BFA));
            if (tel.memShmemMb > 0) memSegs.add(new Segment("Shmem " + tel.memShmemMb + "M", tel.memShmemMb, p.WARN));
            int freeBar = cachePlusBuf > 0 ? Math.max(0, tel.memTotalMb - activeUsed - cachePlusBuf) : avail;
            memSegs.add(new Segment("空闲 " + avail + "M", Math.max(0, freeBar),
                    UiKit.withAlpha(p.EDGE, p.dark ? 110 : 75)));
            wrap.addView(buildStackedBar(ctx, p, "内存构成明细", memMeta, memSegs), UiKit.gapTop(ctx, 10));
        }

        // 3. PSI Pressure badges
        if (!tel.psiCpuAvg10.isEmpty() || !tel.psiMemAvg10.isEmpty() || !tel.psiIoAvg10.isEmpty()) {
            LinearLayout psiRow = new LinearLayout(ctx);
            psiRow.setOrientation(LinearLayout.HORIZONTAL);
            psiRow.setGravity(Gravity.CENTER_VERTICAL);
            psiRow.addView(UiKit.text(ctx, "PSI 系统压力 (avg10):", 10, p.MUTED, true), UiKit.gapEnd(ctx, 6));
            addPsiBadge(ctx, p, psiRow, "CPU", tel.psiCpuAvg10);
            addPsiBadge(ctx, p, psiRow, "MEM", tel.psiMemAvg10);
            addPsiBadge(ctx, p, psiRow, "IO", tel.psiIoAvg10);
            wrap.addView(UiKit.scrollableRow(ctx, psiRow), UiKit.gapTop(ctx, 8));
        }

        // 4. Swap & Swap areas
        if (tel.swapTotalMb > 0) {
            int sp = tel.swapPct();
            int sCol = sp >= 85 ? p.ERROR : (sp >= 70 ? p.WARN : p.INFO);
            wrap.addView(UiKit.mono(ctx, "Swap  " + tel.swapUsedMb + " / " + tel.swapTotalMb + " MB (" + sp + "%)",
                    10, sCol), UiKit.gapTop(ctx, 8));
            wrap.addView(buildSlimProgress(ctx, p, sp, sCol), UiKit.gapTop(ctx, 3));
            for (ClusterNodeState.SwapAreaStat sa : tel.swapAreas) {
                wrap.addView(UiKit.mono(ctx, "  ↳ " + sa.path + " (" + sa.type + ") "
                        + sa.usedMb + "/" + sa.totalMb + " MB (" + sa.pct() + "%)", 9, p.MUTED),
                        UiKit.gapTop(ctx, 2));
            }
        }
        return wrap;
    }

    private static void addPsiBadge(Context ctx, ThemePalette p, LinearLayout row, String name, String val) {
        if (val == null || val.isEmpty()) return;
        double d = 0.0;
        try { d = Double.parseDouble(val.trim()); } catch (NumberFormatException ignored) { }
        int col = d >= 20.0 ? p.ERROR : (d >= 5.0 ? p.WARN : p.SUCCESS);
        row.addView(UiKit.badge(ctx, name + " " + val + "%", col, UiKit.withAlpha(col, 24)),
                UiKit.gapEnd(ctx, 5));
    }

    static View buildAboutAndSecurityGrid(Context ctx, ThemePalette p,
                                          ClusterNodeState.RichTelemetry tel,
                                          String endpoint, long latencyMs, boolean compact) {
        if (tel == null) return new View(ctx);
        String freqInfo = tel.formatCpuFreq();
        if (!tel.cpuGovernor.isEmpty()) freqInfo = (freqInfo.isEmpty() ? "" : freqInfo + " · ") + tel.cpuGovernor;
        if (tel.cpuMaxMhz > 0 && tel.cpuMinMhz > 0) freqInfo += " (" + tel.cpuMinMhz + "-" + tel.cpuMaxMhz + "M)";

        String ctxtIntr = (tel.ctxSwitchesPerSec >= 0L ? (tel.ctxSwitchesPerSec + "/s") : "--")
                + " · "
                + (tel.interruptsPerSec >= 0L ? (tel.interruptsPerSec + "/s") : "--");
        String tasksStr = (tel.tasksTotal > 0 ? (tel.tasksRunning + "/" + tel.tasksTotal) : "--")
                + (tel.zombieProcs > 0 ? (" · 僵尸 " + tel.zombieProcs) : "");
        String fdStr = tel.fdMax > 0 ? (tel.fdOpen + " / " + tel.fdMax) : "--";
        String dockerStr = (tel.dockerVersion.isEmpty() || "MISSING".equals(tel.dockerVersion)
                ? "未安装" : ("v" + tel.dockerVersion))
                + " · " + tel.runningContainers + "/" + tel.totalContainers
                + (tel.dockerPaused > 0 ? (" · 暂停" + tel.dockerPaused) : "")
                + (tel.dockerImages > 0 ? (" · 镜像" + tel.dockerImages) : "");
        String svcFw = (tel.activeServices > 0 ? ("运行 " + tel.activeServices) : "Systemd --")
                + " · 异常 " + tel.failedServices
                + (tel.firewallStatus.isEmpty() ? "" : (" · " + tel.firewallStatus));
        String virtCpu = (tel.virtType.isEmpty() ? "未知" : tel.virtType)
                + (tel.cpuBrand.isEmpty() ? "" : (" · " + tel.cpuBrand));
        String connStr = endpoint + (latencyMs > 0 ? (" · " + latencyMs + "ms") : "");

        String[][] kvs = new String[][]{
                {"系统发行版", tel.osName.isEmpty() ? "Linux" : tel.osName},
                {"内核与架构", tel.kernel + " · " + tel.arch},
                {"虚拟化 / CPU", virtCpu},
                {"主频 / 调速器", freqInfo.isEmpty() ? (tel.cpuCores + " 核") : freqInfo},
                {"运行时间", tel.uptimeHuman},
                {"服务器时钟", tel.serverTime.isEmpty() ? "--" : tel.serverTime},
                {"平均负载 (1/5/15)", tel.load1m + " / " + tel.load5m + " / " + tel.load15m},
                {"上下文切换 / 中断", ctxtIntr},
                {"进程 / 僵尸数", tasksStr},
                {"文件句柄 (FD)", fdStr},
                {"根分区 Inode", tel.rootInodePct >= 0 ? (tel.rootInodePct + "%") : "--"},
                {"在线登录用户", String.valueOf(tel.loggedInUsers)},
                {"Docker 状态", dockerStr},
                {"服务与防火墙", svcFw},
                {"连接通道 / 延迟", connStr},
                {"主机名", tel.hostname.isEmpty() ? "--" : tel.hostname}
        };
        return buildKernelMetricsGrid(ctx, p, kvs, compact);
    }

    static View buildKernelMetricsGrid(Context ctx, ThemePalette p, String[][] kvPairs, boolean compact) {
        LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        if (kvPairs == null || kvPairs.length == 0) return grid;
        int cols = compact ? 2 : 4;
        for (int i = 0; i < kvPairs.length; i += cols) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (c < cols - 1) lp.setMarginEnd(UiKit.dp(ctx, 6));
                if (idx < kvPairs.length) {
                    final String k = kvPairs[idx][0];
                    final String val = kvPairs[idx][1];
                    LinearLayout tile = new LinearLayout(ctx);
                    tile.setOrientation(LinearLayout.VERTICAL);
                    tile.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
                    tile.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 7), UiKit.dp(ctx, 9), UiKit.dp(ctx, 7));

                    LinearLayout kRow = new LinearLayout(ctx);
                    kRow.setOrientation(LinearLayout.HORIZONTAL);
                    kRow.setGravity(Gravity.CENTER_VERTICAL);
                    kRow.addView(UiKit.text(ctx, k, 9, p.MUTED, false),
                            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    kRow.addView(UiKit.text(ctx, "›", 10, UiKit.withAlpha(p.MUTED, 150), false));
                    tile.addView(kRow);

                    TextView vtv = UiKit.mono(ctx, val, 10, p.FG);
                    vtv.setSingleLine(true);
                    vtv.setEllipsize(TextUtils.TruncateAt.END);
                    tile.addView(vtv, UiKit.gapTop(ctx, 2));
                    tile.setOnClickListener(v -> {
                        TelemetryGlossary.MetricInfo mi = TelemetryGlossary.explainMetric(k, val);
                        showMetricDetailDialog(ctx, p, mi.title, "点击可复制完整值", p.INFO,
                                val,
                                new String[][]{{"指标项", mi.title}, {"完整数值", val}},
                                mi.meaning + "\n\n" + mi.reference,
                                val, null, null);
                    });
                    row.addView(tile, lp);
                } else {
                    row.addView(new View(ctx), lp);
                }
            }
            grid.addView(row, i == 0
                    ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    : UiKit.gapTop(ctx, 6));
        }
        return grid;
    }

    static View buildSensorsGrid(Context ctx, ThemePalette p,
                                 List<ClusterNodeState.SensorReading> sensors, boolean compact) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (sensors == null || sensors.isEmpty()) return wrap;
        int cols = compact ? 2 : 3;
        for (int i = 0; i < sensors.size(); i += cols) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (c < cols - 1) lp.setMarginEnd(UiKit.dp(ctx, 6));
                if (idx < sensors.size()) {
                    ClusterNodeState.SensorReading sr = sensors.get(idx);
                    TelemetryGlossary.SensorInfo si = TelemetryGlossary.describeSensor(sr.label, sr.chip, sr.tempCelsius);
                    int col = si.severity == 2 ? p.ERROR : (si.severity == 1 ? p.WARN : p.ACCENT);
                    LinearLayout card = new LinearLayout(ctx);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8),
                            si.severity == 2 ? UiKit.withAlpha(p.ERROR, 140) : p.EDGE, UiKit.dp(ctx, 1)));
                    card.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 7), UiKit.dp(ctx, 9), UiKit.dp(ctx, 7));

                    LinearLayout head = new LinearLayout(ctx);
                    head.setOrientation(LinearLayout.HORIZONTAL);
                    head.setGravity(Gravity.CENTER_VERTICAL);
                    TextView ltv = UiKit.text(ctx, si.zhName, 10, p.FG, true);
                    ltv.setSingleLine(true);
                    ltv.setEllipsize(TextUtils.TruncateAt.END);
                    head.addView(ltv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    String tStr = String.format(Locale.US, "%.1f°C", sr.tempCelsius);
                    head.addView(UiKit.badge(ctx, tStr, col, UiKit.withAlpha(col, 28)));
                    card.addView(head);

                    String sub = (!si.chip.isEmpty() && !si.chip.equalsIgnoreCase(si.rawLabel))
                            ? (si.chip + " · " + si.rawLabel)
                            : si.rawLabel;
                    LinearLayout subRow = new LinearLayout(ctx);
                    subRow.setOrientation(LinearLayout.HORIZONTAL);
                    subRow.setGravity(Gravity.CENTER_VERTICAL);
                    TextView stv = UiKit.mono(ctx, sub, 8, p.MUTED);
                    stv.setSingleLine(true);
                    stv.setEllipsize(TextUtils.TruncateAt.END);
                    subRow.addView(stv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    subRow.addView(UiKit.text(ctx, si.statusLabel + " ›", 8, col, false));
                    card.addView(subRow, UiKit.gapTop(ctx, 2));

                    card.addView(buildSlimProgress(ctx, p, (int) Math.round(sr.tempCelsius), col), UiKit.gapTop(ctx, 4));
                    card.setOnClickListener(v -> showMetricDetailDialog(
                            ctx, p,
                            si.zhName, si.statusLabel, col, tStr,
                            new String[][]{
                                    {"中文含义", si.zhName},
                                    {"所属类别", si.category},
                                    {"原始标签", si.rawLabel.isEmpty() ? "--" : si.rawLabel},
                                    {"驱动芯片", si.chip.isEmpty() ? "未上报" : si.chip},
                                    {"当前状态", si.statusLabel + " (" + tStr + ")"},
                                    {"参考阈值", si.normalRange}
                            },
                            si.explanation,
                            si.zhName + " (" + sub + "): " + tStr,
                            null, null));
                    row.addView(card, lp);
                } else {
                    row.addView(new View(ctx), lp);
                }
            }
            wrap.addView(row, i == 0
                    ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    : UiKit.gapTop(ctx, 6));
        }
        return wrap;
    }

    static View buildFilesystemsCard(Context ctx, ThemePalette p,
                                     List<ClusterNodeState.DiskMountStat> disks,
                                     List<ClusterNodeState.BlockDeviceStat> blocks) {
        return buildFilesystemsCard(ctx, p, disks, blocks, null, false);
    }

    static View buildFilesystemsCard(Context ctx, ThemePalette p,
                                     List<ClusterNodeState.DiskMountStat> disks,
                                     List<ClusterNodeState.BlockDeviceStat> blocks,
                                     List<ClusterNodeState.DiskIoStat> ioDevices,
                                     boolean hasIoRate) {
        return buildFilesystemsCard(ctx, p, disks, blocks, ioDevices, hasIoRate, null);
    }

    static View buildFilesystemsCard(Context ctx, ThemePalette p,
                                     List<ClusterNodeState.DiskMountStat> disks,
                                     List<ClusterNodeState.BlockDeviceStat> blocks,
                                     List<ClusterNodeState.DiskIoStat> ioDevices,
                                     boolean hasIoRate,
                                     List<String> readOnlyMounts) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (readOnlyMounts != null && !readOnlyMounts.isEmpty()) {
            TextView warn = UiKit.text(ctx,
                    "⚠ 检测到只读挂载异常: " + TextUtils.join(", ", readOnlyMounts),
                    10, p.ERROR, true);
            warn.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ERROR, 26), UiKit.dp(ctx, 6),
                    UiKit.withAlpha(p.ERROR, 110), UiKit.dp(ctx, 1)));
            warn.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 5), UiKit.dp(ctx, 8), UiKit.dp(ctx, 5));
            wrap.addView(warn, UiKit.gapBottom(ctx, 6));
        }
        if (disks != null && !disks.isEmpty()) {
            for (int i = 0; i < disks.size(); i++) {
                ClusterNodeState.DiskMountStat d = disks.get(i);
                int col = d.usedPct >= 85 ? p.ERROR : (d.usedPct >= 70 ? p.WARN : p.SUCCESS);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
                row.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 7), UiKit.dp(ctx, 9), UiKit.dp(ctx, 7));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                TextView mpTv = UiKit.mono(ctx, d.mountPoint, 11, p.FG);
                mpTv.setSingleLine(true);
                mpTv.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(mpTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                if (!d.fsType.isEmpty()) {
                    top.addView(UiKit.badge(ctx, d.fsType, p.MUTED,
                            UiKit.withAlpha(p.EDGE, p.dark ? 90 : 60)), UiKit.gapEnd(ctx, 4));
                }
                top.addView(UiKit.mono(ctx, d.usedPct + "%", 10, col));
                row.addView(top);

                String meta = d.usedHuman + " / " + d.totalHuman + " · 余 " + d.availHuman
                        + (d.inodePct >= 0 ? (" · Inode " + d.inodePct + "%") : "")
                        + (d.device.isEmpty() ? "" : (" · " + d.device));
                TextView mtv = UiKit.mono(ctx, meta, 9, p.MUTED);
                mtv.setSingleLine(true);
                mtv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(mtv, UiKit.gapTop(ctx, 2));
                row.addView(buildSlimProgress(ctx, p, d.usedPct, col), UiKit.gapTop(ctx, 4));
                final boolean isRo = readOnlyMounts != null && readOnlyMounts.contains(d.mountPoint);
                row.setOnClickListener(v -> showMetricDetailDialog(
                        ctx, p,
                        "挂载分区 " + d.mountPoint,
                        isRo ? "只读异常" : (d.usedPct + "%"),
                        isRo ? p.ERROR : col,
                        d.usedHuman + " / " + d.totalHuman,
                        new String[][]{
                                {"挂载路径", d.mountPoint},
                                {"块设备", d.device.isEmpty() ? "--" : d.device},
                                {"文件系统", d.fsType.isEmpty() ? "--" : d.fsType},
                                {"已用 / 总量", d.usedHuman + " / " + d.totalHuman + " (" + d.usedPct + "%)"},
                                {"可用空间", d.availHuman},
                                {"Inode 使用率", d.inodePct >= 0 ? (d.inodePct + "%") : "--"},
                                {"读写状态", isRo ? "⚠ 只读 (ro)" : "正常读写"}
                        },
                        isRo ? "该文件系统当前以只读（ro）方式挂载，常见于磁盘坏道、异常断电或文件系统保护，建议立即排查 dmesg 与 fsck。"
                                : "空间或 Inode 占用接近 85% 时建议及时清理日志、旧容器镜像或临时文件。",
                        d.mountPoint, null, null));
                wrap.addView(row, i == 0
                        ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        : UiKit.gapTop(ctx, 5));
            }
        }
        if (ioDevices != null && !ioDevices.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "逐盘实时 I/O (/proc/diskstats)", 10, p.ACCENT, true), UiKit.gapTop(ctx, 8));
            int shown = 0;
            for (ClusterNodeState.DiskIoStat io : ioDevices) {
                if (shown++ >= 6) break;
                String rates = hasIoRate
                        ? ("R " + ClusterNodeState.RichTelemetry.formatBytesPerSec(io.readBps)
                                + " · W " + ClusterNodeState.RichTelemetry.formatBytesPerSec(io.writeBps))
                        : "R -- · W --";
                String tot = "累计 R " + ClusterNodeState.RichTelemetry.formatBytesTotal(io.totalReadBytes)
                        + " / W " + ClusterNodeState.RichTelemetry.formatBytesTotal(io.totalWriteBytes);
                String util = io.ioUtilPct >= 0 ? (" · 繁忙 " + io.ioUtilPct + "%") : "";
                TextView tv = UiKit.mono(ctx, io.device + "   " + rates + util + "   (" + tot + ")", 9,
                        io.ioUtilPct >= 85 ? p.ERROR : (io.ioUtilPct >= 60 ? p.WARN : p.FG));
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), 0, 0));
                tv.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 4), UiKit.dp(ctx, 8), UiKit.dp(ctx, 4));
                final String rStr = hasIoRate ? ClusterNodeState.RichTelemetry.formatBytesPerSec(io.readBps) : "--";
                final String wStr = hasIoRate ? ClusterNodeState.RichTelemetry.formatBytesPerSec(io.writeBps) : "--";
                final String uStr = io.ioUtilPct >= 0 ? (io.ioUtilPct + "%") : "--";
                tv.setOnClickListener(v -> showMetricDetailDialog(
                        ctx, p,
                        "磁盘实时 I/O · " + io.device,
                        io.ioUtilPct >= 0 ? ("繁忙 " + uStr) : "累计统计",
                        io.ioUtilPct >= 85 ? p.ERROR : (io.ioUtilPct >= 60 ? p.WARN : p.INFO),
                        "R " + rStr + " · W " + wStr,
                        new String[][]{
                                {"设备名", io.device},
                                {"实时读取", rStr},
                                {"实时写入", wStr},
                                {"I/O 繁忙度", uStr},
                                {"开机累计读", ClusterNodeState.RichTelemetry.formatBytesTotal(io.totalReadBytes)},
                                {"开机累计写", ClusterNodeState.RichTelemetry.formatBytesTotal(io.totalWriteBytes)}
                        },
                        "繁忙度源自 /proc/diskstats 的 io_ticks 增量，表示采样间隔内磁盘处于忙状态的时间占比；持续高于 85% 通常存在 I/O 瓶颈。",
                        io.device + " R=" + rStr + " W=" + wStr + " util=" + uStr,
                        null, null));
                wrap.addView(tv, UiKit.gapTop(ctx, 3));
            }
        }
        if (blocks != null && !blocks.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "块设备明细 (lsblk / sysfs)", 10, p.ACCENT, true), UiKit.gapTop(ctx, 8));
            LinearLayout bRow = new LinearLayout(ctx);
            bRow.setOrientation(LinearLayout.HORIZONTAL);
            bRow.setGravity(Gravity.CENTER_VERTICAL);
            for (ClusterNodeState.BlockDeviceStat bd : blocks) {
                StringBuilder sb = new StringBuilder();
                sb.append(bd.name).append(" · ").append(bd.sizeHuman).append(" · ").append(bd.kind);
                if (!bd.transport.isEmpty()) sb.append(" · ").append(bd.transport);
                if (!bd.fsType.isEmpty()) sb.append(" · ").append(bd.fsType);
                if (!bd.mountPoint.isEmpty()) sb.append(" → ").append(bd.mountPoint);
                if (!bd.model.isEmpty()) sb.append(" (").append(bd.model).append(")");
                TextView badge = UiKit.badge(ctx, sb.toString(), p.INFO, UiKit.withAlpha(p.INFO, 24));
                badge.setOnClickListener(v -> showMetricDetailDialog(
                        ctx, p,
                        "块设备 · " + bd.name, bd.kind, p.INFO, bd.sizeHuman,
                        new String[][]{
                                {"设备名", bd.name},
                                {"容量", bd.sizeHuman},
                                {"类型", bd.kind},
                                {"总线/协议", bd.transport.isEmpty() ? "--" : bd.transport},
                                {"文件系统", bd.fsType.isEmpty() ? "--" : bd.fsType},
                                {"挂载点", bd.mountPoint.isEmpty() ? "未挂载" : bd.mountPoint},
                                {"硬件型号", bd.model.isEmpty() ? "--" : bd.model}
                        },
                        "来源于 lsblk 或 /sys/block，用于识别物理盘、分区及硬件型号。",
                        bd.name, null, null));
                bRow.addView(badge, UiKit.gapEnd(ctx, 5));
            }
            wrap.addView(UiKit.scrollableRow(ctx, bRow), UiKit.gapTop(ctx, 4));
        }
        return wrap;
    }

    static View buildTcpStateBar(Context ctx, ThemePalette p,
                                 int estab, int listen, int tw, int cw, int other) {
        int total = estab + listen + tw + cw + other;
        List<Segment> segs = new ArrayList<>();
        segs.add(new Segment("ESTAB " + estab, estab, p.SUCCESS));
        segs.add(new Segment("LISTEN " + listen, listen, p.INFO));
        segs.add(new Segment("TW " + tw, tw, p.WARN));
        if (cw > 0) segs.add(new Segment("CW " + cw, cw, p.ERROR));
        if (other > 0) segs.add(new Segment("OTHER " + other, other, p.MUTED));
        return buildStackedBar(ctx, p, "TCP 连接状态分布", "总计 " + total, segs);
    }

    static View buildNetworkTcpCard(Context ctx, ThemePalette p, ClusterNodeState.RichTelemetry tel) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (tel == null) return wrap;

        if (!tel.defaultGateway.isEmpty() || !tel.dnsServers.isEmpty()) {
            String meta = "网关: " + (tel.defaultGateway.isEmpty() ? "--" : tel.defaultGateway)
                    + "  ·  DNS: " + (tel.dnsServers.isEmpty() ? "--" : tel.dnsServers);
            TextView tv = UiKit.mono(ctx, meta, 9, p.MUTED);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            wrap.addView(tv, UiKit.gapBottom(ctx, 6));
        }

        if (tel.hasTcpStats) {
            wrap.addView(buildTcpStateBar(ctx, p,
                    tel.tcpEstab, tel.tcpListen, tel.tcpTimeWait, tel.tcpCloseWait, tel.tcpOther));
        }

        if (tel.extra.tcpSynRecv > 0 || tel.extra.hasUdpStats || tel.extra.conntrackMax > 0L) {
            LinearLayout protoRow = new LinearLayout(ctx);
            protoRow.setOrientation(LinearLayout.HORIZONTAL);
            protoRow.setGravity(Gravity.CENTER_VERTICAL);
            if (tel.extra.tcpSynRecv > 0) {
                int sCol = tel.extra.tcpSynRecv >= 32 ? p.ERROR : p.WARN;
                protoRow.addView(UiKit.badge(ctx, "SYN_RECV " + tel.extra.tcpSynRecv, sCol, UiKit.withAlpha(sCol, 28)),
                        UiKit.gapEnd(ctx, 5));
            }
            if (tel.extra.hasUdpStats) {
                protoRow.addView(UiKit.badge(ctx,
                        "UDP 总计 " + tel.extra.udpSockets + " (监听 " + tel.extra.udpListen + ")",
                        p.INFO, UiKit.withAlpha(p.INFO, 24)), UiKit.gapEnd(ctx, 5));
            }
            if (tel.extra.conntrackMax > 0L && tel.extra.conntrackCount >= 0L) {
                int cp = tel.extra.conntrackPct();
                int ctCol = cp >= 85 ? p.ERROR : (cp >= 70 ? p.WARN : p.SUCCESS);
                protoRow.addView(UiKit.badge(ctx,
                        "Conntrack " + tel.extra.conntrackCount + "/" + tel.extra.conntrackMax
                                + (cp >= 0 ? (" (" + cp + "%)") : ""),
                        ctCol, UiKit.withAlpha(ctCol, 24)));
            }
            wrap.addView(UiKit.scrollableRow(ctx, protoRow), UiKit.gapTop(ctx, 6));
        }

        if (!tel.listeningPorts.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "监听 TCP 端口 (" + tel.listeningPorts.size() + ")", 10, p.ACCENT, true),
                    UiKit.gapTop(ctx, 7));
            LinearLayout pRow = new LinearLayout(ctx);
            pRow.setOrientation(LinearLayout.HORIZONTAL);
            for (String lp : tel.listeningPorts) {
                TextView pBadge = UiKit.badge(ctx, ":" + lp, p.INFO, UiKit.withAlpha(p.INFO, 24));
                pBadge.setOnClickListener(v -> {
                    TelemetryGlossary.PortInfo pi = TelemetryGlossary.describePort(lp);
                    showMetricDetailDialog(
                            ctx, p,
                            "监听端口 :" + pi.port, "TCP LISTEN", p.INFO, pi.serviceName,
                            new String[][]{
                                    {"端口号", ":" + pi.port},
                                    {"所属进程", pi.process.isEmpty() ? "未知（可能需更高权限）" : pi.process},
                                    {"常见用途", pi.serviceName}
                            },
                            pi.explanation,
                            pi.port, null, null);
                });
                pRow.addView(pBadge, UiKit.gapEnd(ctx, 4));
            }
            wrap.addView(UiKit.scrollableRow(ctx, pRow), UiKit.gapTop(ctx, 4));
        }

        if (!tel.netIfaces.isEmpty()) {
            int shown = 0;
            for (ClusterNodeState.NetIfaceStat ns : tel.netIfaces) {
                if (shown++ >= 8) break;
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
                row.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 6), UiKit.dp(ctx, 9), UiKit.dp(ctx, 6));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                boolean isUp = ns.operState.isEmpty() || "up".equalsIgnoreCase(ns.operState);
                top.addView(UiKit.dot(ctx, isUp ? p.SUCCESS : p.MUTED, 7, 5));
                top.addView(UiKit.mono(ctx, ns.name, 11, ns.physical ? p.ACCENT : p.FG), UiKit.gapEnd(ctx, 5));
                top.addView(UiKit.badge(ctx, ns.physical ? "物理" : "虚拟",
                        ns.physical ? p.SUCCESS : p.MUTED,
                        UiKit.withAlpha(ns.physical ? p.SUCCESS : p.EDGE, ns.physical ? 26 : 70)),
                        UiKit.gapEnd(ctx, 4));
                if (ns.linkSpeedMbps > 0) {
                    top.addView(UiKit.badge(ctx, ns.linkSpeedMbps + "M", p.INFO,
                            UiKit.withAlpha(p.INFO, 24)), UiKit.gapEnd(ctx, 4));
                }
                if (ns.mtu > 0) {
                    top.addView(UiKit.badge(ctx, "MTU " + ns.mtu, p.MUTED,
                            UiKit.withAlpha(p.EDGE, p.dark ? 80 : 50)), UiKit.gapEnd(ctx, 4));
                }
                long de = ns.totalDropAndErrors();
                if (de > 0) {
                    top.addView(UiKit.badge(ctx, "丢/错 " + de, p.WARN,
                            UiKit.withAlpha(p.WARN, 30)), UiKit.gapEnd(ctx, 4));
                }
                if (!ns.ipAddr.isEmpty()) {
                    TextView ipTv = UiKit.mono(ctx, ns.ipAddr, 9, p.FG);
                    ipTv.setSingleLine(true);
                    ipTv.setEllipsize(TextUtils.TruncateAt.END);
                    top.addView(ipTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                } else {
                    top.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                }
                row.addView(top);

                String rates = tel.hasNetRate
                        ? ("↓ " + ClusterNodeState.RichTelemetry.formatBytesPerSec(ns.rxBps)
                                + "  ↑ " + ClusterNodeState.RichTelemetry.formatBytesPerSec(ns.txBps))
                        : "↓ --  ↑ --";
                String totals = "累计 ↓" + ClusterNodeState.RichTelemetry.formatBytesTotal(ns.rxBytes)
                        + " ↑" + ClusterNodeState.RichTelemetry.formatBytesTotal(ns.txBytes);
                String extraMeta = (!ns.macAddr.isEmpty() ? (" · MAC " + ns.macAddr) : "")
                        + (!ns.ipv6Addr.isEmpty() ? (" · " + ns.ipv6Addr) : "");
                TextView mtv = UiKit.mono(ctx, rates + " · " + totals + extraMeta, 9, p.MUTED);
                mtv.setSingleLine(true);
                mtv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(mtv, UiKit.gapTop(ctx, 2));
                row.setOnClickListener(v -> {
                    String rxS = tel.hasNetRate ? ClusterNodeState.RichTelemetry.formatBytesPerSec(ns.rxBps) : "--";
                    String txS = tel.hasNetRate ? ClusterNodeState.RichTelemetry.formatBytesPerSec(ns.txBps) : "--";
                    showMetricDetailDialog(
                            ctx, p,
                            "网络接口 · " + ns.name,
                            isUp ? "UP" : (ns.operState.isEmpty() ? "DOWN" : ns.operState.toUpperCase(Locale.ROOT)),
                            isUp ? p.SUCCESS : p.MUTED,
                            ns.ipAddr.isEmpty() ? ("↓" + rxS + " ↑" + txS) : ns.ipAddr,
                            new String[][]{
                                    {"接口名称", ns.name + (ns.physical ? " (物理网卡)" : " (虚拟/隧道)")},
                                    {"链路状态", ns.operState.isEmpty() ? "--" : ns.operState},
                                    {"链路速率 / MTU", (ns.linkSpeedMbps > 0 ? (ns.linkSpeedMbps + " Mbps") : "--")
                                            + " / " + (ns.mtu > 0 ? String.valueOf(ns.mtu) : "--")},
                                    {"IPv4 地址", ns.ipAddr.isEmpty() ? "--" : ns.ipAddr},
                                    {"IPv6 地址", ns.ipv6Addr.isEmpty() ? "--" : ns.ipv6Addr},
                                    {"MAC 地址", ns.macAddr.isEmpty() ? "--" : ns.macAddr},
                                    {"实时速率", "↓ " + rxS + " · ↑ " + txS},
                                    {"累计流量", "↓ " + ClusterNodeState.RichTelemetry.formatBytesTotal(ns.rxBytes)
                                            + " · ↑ " + ClusterNodeState.RichTelemetry.formatBytesTotal(ns.txBytes)},
                                    {"丢包 / 错包", "rxDrop " + ns.rxDrops + " / txDrop " + ns.txDrops
                                            + " / rxErr " + ns.rxErrors + " / txErr " + ns.txErrors}
                            },
                            "若丢包/错包计数持续上涨，建议检查网线、无线信号强度或 MTU 设置。",
                            !ns.ipAddr.isEmpty() ? ns.ipAddr : ns.name,
                            null, null);
                });
                wrap.addView(row, UiKit.gapTop(ctx, (shown == 1 && !tel.hasTcpStats && tel.listeningPorts.isEmpty()) ? 0 : 5));
            }
        }
        return wrap;
    }

    static View buildGpuCard(Context ctx, ThemePalette p, ClusterNodeState.GpuStat gpu) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        card.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
        if (gpu == null) return card;

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(ctx, gpu.name, 12, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (gpu.tempC > 0) {
            int col = gpu.tempC >= 80 ? p.ERROR : p.INFO;
            head.addView(UiKit.badge(ctx, String.format(Locale.US, "%.0f°C", gpu.tempC),
                    col, UiKit.withAlpha(col, 26)), UiKit.gapEnd(ctx, 4));
        }
        if (gpu.powerW > 0) {
            head.addView(UiKit.badge(ctx, String.format(Locale.US, "%.1fW", gpu.powerW),
                    p.WARN, UiKit.withAlpha(p.WARN, 26)));
        }
        card.addView(head);

        int uCol = gpu.utilPct >= 85 ? p.ERROR : (gpu.utilPct >= 70 ? p.WARN : p.ACCENT);
        card.addView(UiKit.mono(ctx, "核心利用率  " + gpu.utilPct + "%", 10, uCol), UiKit.gapTop(ctx, 5));
        card.addView(buildSlimProgress(ctx, p, gpu.utilPct, uCol), UiKit.gapTop(ctx, 3));
        if (gpu.memTotalMb > 0) {
            int mp = gpu.memPct();
            int mCol = mp >= 85 ? p.ERROR : (mp >= 70 ? p.WARN : p.SUCCESS);
            card.addView(UiKit.mono(ctx, "显存 VRAM  " + gpu.memUsedMb + " / " + gpu.memTotalMb + " MB (" + mp + "%)",
                    10, mCol), UiKit.gapTop(ctx, 6));
            card.addView(buildSlimProgress(ctx, p, mp, mCol), UiKit.gapTop(ctx, 3));
        }
        card.setOnClickListener(v -> showMetricDetailDialog(
                ctx, p,
                "GPU 显卡监控", gpu.utilPct + "%", uCol, gpu.name,
                new String[][]{
                        {"显卡型号", gpu.name},
                        {"核心利用率", gpu.utilPct + "%"},
                        {"显存 VRAM", gpu.memTotalMb > 0 ? (gpu.memUsedMb + " / " + gpu.memTotalMb + " MB (" + gpu.memPct() + "%)") : "不可读"},
                        {"核心温度", gpu.tempC > 0 ? String.format(Locale.US, "%.1f°C", gpu.tempC) : "--"},
                        {"实时功耗", gpu.powerW > 0 ? String.format(Locale.US, "%.1f W", gpu.powerW) : "--"}
                },
                "NVIDIA 显卡通过 nvidia-smi 采集，AMD/核显通过 sysfs gpu_busy_percent 采集。",
                gpu.name, null, null));
        return card;
    }

    static View buildDualTopProcsCard(Context ctx, ThemePalette p,
                                      List<ClusterNodeState.TopProcStat> cpuProcs,
                                      List<ClusterNodeState.TopProcStat> memProcs,
                                      boolean compact) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);

        LinearLayout cpuCol = new LinearLayout(ctx);
        cpuCol.setOrientation(LinearLayout.VERTICAL);
        cpuCol.addView(UiKit.text(ctx, "Top 5 CPU 进程", 10, p.ACCENT, true));
        cpuCol.addView(buildTopProcsCard(ctx, p, cpuProcs, false), UiKit.gapTop(ctx, 4));

        LinearLayout memCol = new LinearLayout(ctx);
        memCol.setOrientation(LinearLayout.VERTICAL);
        memCol.addView(UiKit.text(ctx, "Top 5 内存进程", 10, p.INFO, true));
        memCol.addView(buildTopProcsCard(ctx, p, memProcs, false), UiKit.gapTop(ctx, 4));

        if (compact) {
            wrap.addView(cpuCol);
            wrap.addView(memCol, UiKit.gapTop(ctx, 10));
        } else {
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp1.setMarginEnd(UiKit.dp(ctx, 8));
            wrap.addView(cpuCol, lp1);
            wrap.addView(memCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        return wrap;
    }

    static View buildTopProcsCard(Context ctx, ThemePalette p,
                                  List<ClusterNodeState.TopProcStat> procs, boolean memoryMode) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (procs == null || procs.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "暂无进程快照", 10, p.MUTED, false));
            return wrap;
        }
        String hdr = memoryMode
                ? String.format(Locale.US, "%-6s %-8s %7s %5s  %s", "PID", "USER", "RSS", "MEM%", "CMD")
                : String.format(Locale.US, "%-6s %-8s %5s %5s  %s", "PID", "USER", "CPU%", "MEM%", "CMD");
        wrap.addView(UiKit.mono(ctx, hdr, 9, p.ACCENT));
        for (ClusterNodeState.TopProcStat pr : procs) {
            String u = pr.user.length() > 8 ? pr.user.substring(0, 8) : pr.user;
            String line = memoryMode
                    ? String.format(Locale.US, "%-6d %-8s %6.1fM %4.1f%%  %s", pr.pid, u, pr.cpuPct, pr.memPct, pr.command)
                    : String.format(Locale.US, "%-6d %-8s %4.1f%% %4.1f%%  %s", pr.pid, u, pr.cpuPct, pr.memPct, pr.command);
            TextView tv = UiKit.mono(ctx, line, 9, p.FG);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), 0, 0));
            tv.setPadding(UiKit.dp(ctx, 7), UiKit.dp(ctx, 4), UiKit.dp(ctx, 7), UiKit.dp(ctx, 4));
            tv.setOnClickListener(v -> showMetricDetailDialog(
                    ctx, p,
                    "进程 · " + pr.command,
                    "PID " + pr.pid,
                    p.ACCENT,
                    pr.command,
                    new String[][]{
                            {"PID", String.valueOf(pr.pid)},
                            {"所属用户", pr.user},
                            {memoryMode ? "常驻内存 RSS" : "CPU 占用",
                                    memoryMode ? String.format(Locale.US, "%.1f MB", pr.cpuPct) : String.format(Locale.US, "%.1f%%", pr.cpuPct)},
                            {"内存占比", String.format(Locale.US, "%.1f%%", pr.memPct)},
                            {"命令名称", pr.command}
                    },
                    "若某进程持续异常占满 CPU 或内存，可在「终端」中使用 top / ps / journalctl 进一步排查。",
                    String.valueOf(pr.pid), null, null));
            wrap.addView(tv, UiKit.gapTop(ctx, 3));
        }
        return wrap;
    }

    static View buildContainersCard(Context ctx, ThemePalette p,
                                    List<ClusterNodeState.ContainerBrief> containers) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (containers == null || containers.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "暂无容器列表快照", 10, p.MUTED, false));
            return wrap;
        }
        for (int i = 0; i < containers.size(); i++) {
            ClusterNodeState.ContainerBrief cb = containers.get(i);
            boolean running = cb.isRunning();
            boolean paused = "paused".equalsIgnoreCase(cb.state);
            int stCol = running ? p.SUCCESS : (paused ? p.WARN : p.MUTED);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
            row.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 6), UiKit.dp(ctx, 9), UiKit.dp(ctx, 6));

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.dot(ctx, stCol, 7, 5));
            TextView ntv = UiKit.mono(ctx, cb.name, 10, p.FG);
            ntv.setSingleLine(true);
            ntv.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(ntv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(UiKit.badge(ctx, cb.status.isEmpty() ? cb.state : cb.status,
                    stCol, UiKit.withAlpha(stCol, 26)));
            row.addView(top);

            String meta = cb.image + (cb.ports.isEmpty() ? "" : (" · " + cb.ports));
            TextView mtv = UiKit.mono(ctx, meta, 9, p.MUTED);
            mtv.setSingleLine(true);
            mtv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(mtv, UiKit.gapTop(ctx, 2));
            row.setOnClickListener(v -> showMetricDetailDialog(
                    ctx, p,
                    "容器 · " + cb.name,
                    cb.status.isEmpty() ? cb.state : cb.status,
                    stCol,
                    cb.name,
                    new String[][]{
                            {"容器名称", cb.name},
                            {"运行状态", cb.state},
                            {"健康/时长", cb.status.isEmpty() ? "--" : cb.status},
                            {"镜像", cb.image},
                            {"端口映射", cb.ports.isEmpty() ? "未映射端口" : cb.ports}
                    },
                    "展示当前节点 Docker 容器的实时健康状态与端口映射详情。",
                    cb.name, null, null));
            wrap.addView(row, i == 0
                    ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    : UiKit.gapTop(ctx, 4));
        }
        return wrap;
    }

    static View buildSecurityAuditCard(Context ctx, ThemePalette p,
                                       ClusterNodeState.RichTelemetry tel, boolean compact) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (tel == null) return wrap;
        ClusterNodeState.TelemetryExtra ex = tel.extra;
        String secFw = (ex.securityModule.isEmpty() ? "未检测到 MAC" : ex.securityModule)
                + (tel.firewallStatus.isEmpty() ? "" : (" · " + tel.firewallStatus));
        String oomStr = ex.oomKills >= 0L ? (ex.oomKills + " 次") : "--";
        String ntpStr = ex.ntpSync.isEmpty() ? "--" : ("yes".equalsIgnoreCase(ex.ntpSync) ? "已同步" : "未同步 (" + ex.ntpSync + ")");
        String rebootStr = ex.rebootRequired ? "⚠ 需要重启内核" : "正常（无需重启）";
        String klimStr = (ex.pidMax > 0 ? ("pid_max " + ex.pidMax) : "--")
                + (ex.somaxconn > 0 ? (" · somaxconn " + ex.somaxconn) : "");
        String swapIoStr = "in " + ex.swapInPages + " / out " + ex.swapOutPages;
        String ctStr = (ex.conntrackMax > 0L && ex.conntrackCount >= 0L)
                ? (ex.conntrackCount + " / " + ex.conntrackMax + " (" + ex.conntrackPct() + "%)")
                : "未启用";

        String[][] kvs = new String[][]{
                {"安全模块 / 防火墙", secFw},
                {"内核 OOM 终止", oomStr},
                {"定时任务 (Timers)", ex.activeTimers + " 个活跃"},
                {"时钟同步 (NTP)", ntpStr},
                {"系统重启状态", rebootStr},
                {"内核限额", klimStr},
                {"Swap 分页页数", swapIoStr},
                {"连接追踪 Conntrack", ctStr}
        };
        wrap.addView(buildKernelMetricsGrid(ctx, p, kvs, compact));

        if (!ex.activeSessions.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "当前登录会话 (" + ex.activeSessions.size() + ")", 10, p.ACCENT, true),
                    UiKit.gapTop(ctx, 8));
            for (String s : ex.activeSessions) {
                TextView tv = UiKit.mono(ctx, s, 9, p.FG);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), 0, 0));
                tv.setPadding(UiKit.dp(ctx, 7), UiKit.dp(ctx, 4), UiKit.dp(ctx, 7), UiKit.dp(ctx, 4));
                wrap.addView(tv, UiKit.gapTop(ctx, 3));
            }
        }
        if (!ex.recentLogins.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "最近登录审计 (" + ex.recentLogins.size() + ")", 10, p.INFO, true),
                    UiKit.gapTop(ctx, 8));
            for (String l : ex.recentLogins) {
                TextView tv = UiKit.mono(ctx, l, 9, p.MUTED);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), 0, 0));
                tv.setPadding(UiKit.dp(ctx, 7), UiKit.dp(ctx, 4), UiKit.dp(ctx, 7), UiKit.dp(ctx, 4));
                wrap.addView(tv, UiKit.gapTop(ctx, 3));
            }
        }
        return wrap;
    }

    static View buildEasyTierMeshCard(Context ctx, ThemePalette p,
                                      List<ClusterNodeState.EasyTierPeer> peers,
                                      String proxyCidrs) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (proxyCidrs != null && !proxyCidrs.trim().isEmpty()) {
            wrap.addView(UiKit.badge(ctx, "宣告子网代理: " + proxyCidrs, p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 24)),
                    UiKit.gapBottom(ctx, 6));
        }
        if (peers == null || peers.isEmpty()) {
            wrap.addView(UiKit.text(ctx, "未检测到 EasyTier 对等节点", 10, p.MUTED, false));
            return wrap;
        }
        for (int i = 0; i < peers.size(); i++) {
            ClusterNodeState.EasyTierPeer ep = peers.get(i);
            int cCol = ep.isLocal() ? p.ACCENT : (ep.isP2p() ? p.SUCCESS : p.WARN);
            String cLbl = ep.isLocal() ? "本机" : (ep.isP2p() ? "P2P 直连" : ("中继 " + ep.cost));

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
            row.setPadding(UiKit.dp(ctx, 9), UiKit.dp(ctx, 6), UiKit.dp(ctx, 9), UiKit.dp(ctx, 6));

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(UiKit.dot(ctx, cCol, 7, 5));
            TextView ht = UiKit.mono(ctx, ep.hostname.isEmpty() ? ep.ipv4 : ep.hostname, 10, p.FG);
            ht.setSingleLine(true);
            ht.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(ht, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(UiKit.badge(ctx, cLbl, cCol, UiKit.withAlpha(cCol, 26)));
            row.addView(top);

            String meta = ep.ipv4
                    + (ep.isLocal() ? "" : (" · " + ep.latencyMs + "ms · 丢包 " + ep.loss))
                    + (ep.tunnel.isEmpty() || "-".equals(ep.tunnel) ? "" : (" · " + ep.tunnel))
                    + (ep.nat.isEmpty() ? "" : (" · " + ep.nat));
            TextView mtv = UiKit.mono(ctx, meta, 9, p.MUTED);
            mtv.setSingleLine(true);
            mtv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(mtv, UiKit.gapTop(ctx, 2));

            row.setOnClickListener(v -> showMetricDetailDialog(
                    ctx, p,
                    "EasyTier 节点 · " + (ep.hostname.isEmpty() ? ep.ipv4 : ep.hostname),
                    cLbl, cCol, ep.ipv4,
                    new String[][]{
                            {"虚拟 IP", ep.ipv4},
                            {"主机名", ep.hostname},
                            {"连接类型", cLbl},
                            {"延迟 / 丢包", ep.isLocal() ? "本机" : (ep.latencyMs + " ms / " + ep.loss)},
                            {"隧道协议", ep.tunnel.isEmpty() ? "--" : ep.tunnel},
                            {"NAT 类型", ep.nat.isEmpty() ? "--" : ep.nat},
                            {"宣告子网", proxyCidrs == null || proxyCidrs.isEmpty() ? "--" : proxyCidrs}
                    },
                    "P2P 直连表示两节点已打洞成功、流量不经过云服务器；中继表示当前受对称 NAT 限制自动经 relay-shouer 转发。",
                    ep.ipv4, null, null));
            wrap.addView(row, i == 0
                    ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    : UiKit.gapTop(ctx, 4));
        }
        return wrap;
    }

    static View buildSlimProgress(Context ctx, ThemePalette p, int pct, int color) {
        int clamped = Math.max(0, Math.min(100, pct));
        LinearLayout track = new LinearLayout(ctx);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(UiKit.roundBg(UiKit.withAlpha(p.EDGE, 120), UiKit.dp(ctx, 3), 0, 0));
        View fill = new View(ctx);
        fill.setBackground(UiKit.roundBg(color, UiKit.dp(ctx, 3), 0, 0));
        track.addView(fill, new LinearLayout.LayoutParams(0, UiKit.dp(ctx, 5), clamped));
        track.addView(new View(ctx), new LinearLayout.LayoutParams(0, UiKit.dp(ctx, 5), Math.max(0, 100 - clamped)));
        return track;
    }
}
