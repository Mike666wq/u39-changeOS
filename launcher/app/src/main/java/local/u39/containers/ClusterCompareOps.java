package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * v9.2.0 Pure-Java Cluster Resource Comparison Model & Sorter (zero Android dependencies).
 * Feeds ClusterCompareDrawer and host JVM regression tests.
 */
final class ClusterCompareOps {
    private ClusterCompareOps() { }

    enum SortKey {
        DEFAULT("综合"),
        CPU("按 CPU"),
        MEM("按内存"),
        DISK("按磁盘"),
        LATENCY("按延迟");

        final String label;
        SortKey(String label) { this.label = label; }
    }

    static final class CompareRow {
        final Arm64BuildWorkflow.BuildNode node;
        final ClusterStateStore.NetworkScope scope;
        final boolean online;
        final String statusLabel;
        final long latencyMs;
        final double cpuPct;
        final int memPct;
        final int diskPct;
        final long netRxBps;
        final long netTxBps;
        final boolean hasNetRate;
        final long diskReadBps;
        final long diskWriteBps;
        final boolean hasDiskIoRate;
        final double tempC;
        final int gpuUtilPct;
        final boolean hasGpu;
        final int runningContainers;
        final int totalContainers;
        final int failedServices;
        final boolean hasTelemetry;

        CompareRow(Arm64BuildWorkflow.BuildNode node,
                   ClusterStateStore.NetworkScope scope,
                   boolean online,
                   String statusLabel,
                   long latencyMs,
                   double cpuPct,
                   int memPct,
                   int diskPct,
                   long netRxBps,
                   long netTxBps,
                   boolean hasNetRate,
                   long diskReadBps,
                   long diskWriteBps,
                   boolean hasDiskIoRate,
                   double tempC,
                   int gpuUtilPct,
                   boolean hasGpu,
                   int runningContainers,
                   int totalContainers,
                   int failedServices,
                   boolean hasTelemetry) {
            this.node = node;
            this.scope = scope;
            this.online = online;
            this.statusLabel = statusLabel == null ? "" : statusLabel;
            this.latencyMs = latencyMs;
            this.cpuPct = cpuPct;
            this.memPct = memPct;
            this.diskPct = diskPct;
            this.netRxBps = netRxBps;
            this.netTxBps = netTxBps;
            this.hasNetRate = hasNetRate;
            this.diskReadBps = diskReadBps;
            this.diskWriteBps = diskWriteBps;
            this.hasDiskIoRate = hasDiskIoRate;
            this.tempC = tempC;
            this.gpuUtilPct = gpuUtilPct;
            this.hasGpu = hasGpu;
            this.runningContainers = runningContainers;
            this.totalContainers = totalContainers;
            this.failedServices = failedServices;
            this.hasTelemetry = hasTelemetry;
        }
    }

    static List<CompareRow> buildRows(List<Arm64BuildWorkflow.BuildNode> remotes,
                                      ClusterStateStore store,
                                      SortKey sortKey) {
        if (remotes == null || remotes.isEmpty()) return Collections.emptyList();
        SortKey key = sortKey == null ? SortKey.DEFAULT : sortKey;
        List<CompareRow> rows = new ArrayList<>();
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            if (n == null || n.isLocal()) continue;
            ClusterStateStore.NetworkScope scope = ClusterStateStore.classifyHost(n.host);
            ClusterNodeState.NodeRuntime rt = store != null ? store.getRuntime(n.id) : null;
            ClusterNodeState.RichTelemetry tel = rt != null ? rt.telemetry : null;
            boolean online = rt != null && rt.isOnline();
            String status = rt != null ? rt.connState.label : "未连接";
            long lat = rt != null ? rt.tcpLatencyMs : -1L;
            boolean hasTel = tel != null;
            double cpu = (tel != null && tel.cpuUsagePctPrecise >= 0.0) ? tel.cpuUsagePctPrecise : -1.0;
            int mem = (tel != null && tel.memTotalMb > 0) ? tel.memPct() : -1;
            int disk = (tel != null && tel.diskPct >= 0) ? tel.diskPct : -1;
            long rx = tel != null && tel.hasNetRate ? tel.netRxBps : 0L;
            long tx = tel != null && tel.hasNetRate ? tel.netTxBps : 0L;
            long dr = tel != null && tel.hasDiskIoRate ? tel.diskReadBps : 0L;
            long dw = tel != null && tel.hasDiskIoRate ? tel.diskWriteBps : 0L;
            double temp = tel != null ? tel.tempCelsius : Double.NaN;
            boolean gpu = tel != null && tel.hasGpu();
            int gpuUtil = gpu ? tel.gpuUtilPct() : -1;
            int runC = tel != null ? tel.runningContainers : 0;
            int totC = tel != null ? tel.totalContainers : 0;
            int failS = tel != null ? tel.failedServices : 0;
            rows.add(new CompareRow(n, scope, online, status, lat, cpu, mem, disk,
                    rx, tx, tel != null && tel.hasNetRate,
                    dr, dw, tel != null && tel.hasDiskIoRate,
                    temp, gpuUtil, gpu, runC, totC, failS, hasTel));
        }
        rows.sort((a, b) -> compareRows(a, b, key));
        return rows;
    }

    private static int compareRows(CompareRow a, CompareRow b, SortKey key) {
        switch (key) {
            case CPU: {
                int rankA = (a.online && a.hasTelemetry && a.cpuPct >= 0.0) ? 0 : (a.online ? 1 : 2);
                int rankB = (b.online && b.hasTelemetry && b.cpuPct >= 0.0) ? 0 : (b.online ? 1 : 2);
                if (rankA != rankB) return Integer.compare(rankA, rankB);
                if (rankA == 0) {
                    int c = Double.compare(b.cpuPct, a.cpuPct);
                    if (c != 0) return c;
                }
                return compareNames(a, b);
            }
            case MEM: {
                int rankA = (a.online && a.hasTelemetry && a.memPct >= 0) ? 0 : (a.online ? 1 : 2);
                int rankB = (b.online && b.hasTelemetry && b.memPct >= 0) ? 0 : (b.online ? 1 : 2);
                if (rankA != rankB) return Integer.compare(rankA, rankB);
                if (rankA == 0) {
                    int c = Integer.compare(b.memPct, a.memPct);
                    if (c != 0) return c;
                }
                return compareNames(a, b);
            }
            case DISK: {
                int rankA = (a.online && a.hasTelemetry && a.diskPct >= 0) ? 0 : (a.online ? 1 : 2);
                int rankB = (b.online && b.hasTelemetry && b.diskPct >= 0) ? 0 : (b.online ? 1 : 2);
                if (rankA != rankB) return Integer.compare(rankA, rankB);
                if (rankA == 0) {
                    int c = Integer.compare(b.diskPct, a.diskPct);
                    if (c != 0) return c;
                }
                return compareNames(a, b);
            }
            case LATENCY: {
                int rankA = (a.online && a.latencyMs >= 0L) ? 0 : (a.online ? 1 : 2);
                int rankB = (b.online && b.latencyMs >= 0L) ? 0 : (b.online ? 1 : 2);
                if (rankA != rankB) return Integer.compare(rankA, rankB);
                if (rankA == 0) {
                    int c = Long.compare(a.latencyMs, b.latencyMs);
                    if (c != 0) return c;
                }
                return compareNames(a, b);
            }
            case DEFAULT:
            default: {
                if (a.online != b.online) return a.online ? -1 : 1;
                int f = Integer.compare(b.failedServices, a.failedServices);
                if (f != 0) return f;
                double ca = a.cpuPct >= 0.0 ? a.cpuPct : -1.0;
                double cb = b.cpuPct >= 0.0 ? b.cpuPct : -1.0;
                int c = Double.compare(cb, ca);
                if (c != 0) return c;
                return compareNames(a, b);
            }
        }
    }

    private static int compareNames(CompareRow a, CompareRow b) {
        String na = a.node.name == null ? "" : a.node.name;
        String nb = b.node.name == null ? "" : b.node.name;
        return na.compareToIgnoreCase(nb);
    }

    static String summaryLine(List<CompareRow> rows) {
        if (rows == null || rows.isEmpty()) return "暂无纳管服务器";
        int total = rows.size();
        int online = 0;
        int runC = 0;
        int totC = 0;
        int failed = 0;
        CompareRow maxCpuRow = null;
        for (CompareRow r : rows) {
            if (r.online) {
                online++;
                if (r.hasTelemetry && r.cpuPct >= 0.0) {
                    if (maxCpuRow == null || r.cpuPct > maxCpuRow.cpuPct) maxCpuRow = r;
                }
            }
            if (r.hasTelemetry) {
                runC += r.runningContainers;
                totC += r.totalContainers;
                failed += r.failedServices;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("在线 ").append(online).append('/').append(total);
        sb.append(" · 容器 ").append(runC).append('/').append(totC);
        if (failed > 0) sb.append(" · 异常单元 ").append(failed);
        if (maxCpuRow != null) {
            sb.append(" · 最高 CPU: ").append(maxCpuRow.node.name)
                    .append(' ').append(String.format(Locale.US, "%.1f%%", maxCpuRow.cpuPct));
        }
        return sb.toString();
    }
}
