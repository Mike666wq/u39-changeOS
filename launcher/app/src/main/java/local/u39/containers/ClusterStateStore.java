package local.u39.containers;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * v9.0.0 Pure-Java Shared Cluster State Store, NetworkScope Classifier & 100-Sample StatusHistory.
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 * - Auto-classifies hosts as LOCAL / LAN / PUBLIC to drive adaptive timeouts (5s vs 10s),
 *   background polling throttling (PUBLIC >= 10s), and scope-accurate error messages.
 * - Holds per-node 100-sample rolling ring buffers (ServerBox StatusHistory parity) so Overview,
 *   cluster cards, and Server Detail Drawer share live metrics and trends cleanly.
 */
final class ClusterStateStore {
    static final int HISTORY_CAPACITY = 100;
    static final int LAN_CONNECT_TIMEOUT_MS = 5_000;
    static final int PUBLIC_CONNECT_TIMEOUT_MS = 10_000;
    static final int MIN_PUBLIC_REFRESH_SEC = 10;

    enum NetworkScope {
        LOCAL("本机"),
        LAN("内网"),
        PUBLIC("公网");

        final String label;
        NetworkScope(String label) { this.label = label; }
    }

    enum PollPolicy {
        ACTIVE_ONLY("仅当前目标"),
        LAN_ONLY("仅内网"),
        ALL("全部节点");

        final String label;
        PollPolicy(String label) { this.label = label; }

        PollPolicy next() {
            PollPolicy[] v = values();
            return v[(ordinal() + 1) % v.length];
        }
    }

    static boolean isEligibleForAutoPoll(PollPolicy policy,
                                         String nodeId,
                                         String activeTargetNodeId,
                                         NetworkScope scope,
                                         boolean nodeAutoPollEnabled) {
        if (!nodeAutoPollEnabled || policy == null) return false;
        switch (policy) {
            case ACTIVE_ONLY:
                return nodeId != null && nodeId.equals(activeTargetNodeId);
            case LAN_ONLY:
                return scope == NetworkScope.LAN;
            case ALL:
                return true;
            default:
                return false;
        }
    }

    static NetworkScope classifyHost(String host) {
        if (host == null || host.trim().isEmpty()) return NetworkScope.LOCAL;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);
        }
        if ("localhost".equals(h) || "::1".equals(h) || h.startsWith("127.")) {
            return NetworkScope.LOCAL;
        }
        if (!LanClusterManager.deriveLanPrefix(h).isEmpty()) {
            return NetworkScope.LAN;
        }
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) {
            return NetworkScope.LAN;
        }
        return NetworkScope.PUBLIC;
    }

    static int connectTimeoutMs(NetworkScope scope) {
        return scope == NetworkScope.PUBLIC ? PUBLIC_CONNECT_TIMEOUT_MS : LAN_CONNECT_TIMEOUT_MS;
    }

    static int effectiveAutoRefreshSec(NetworkScope scope, int configuredSec) {
        if (configuredSec <= 0) return 0;
        if (scope == NetworkScope.PUBLIC) return Math.max(MIN_PUBLIC_REFRESH_SEC, configuredSec);
        return configuredSec;
    }

    static String timeoutMessage(NetworkScope scope, int timeoutSec) {
        int sec = Math.max(1, timeoutSec);
        if (scope == NetworkScope.PUBLIC) {
            return "SSH 连接超时（" + sec + "s），请检查公网地址、端口、安全组/防火墙及 sshd 状态";
        }
        if (scope == NetworkScope.LAN) {
            return "SSH 连接超时（" + sec + "s），请确认主机在线、与平板网络互通且防火墙放行";
        }
        return "连接超时（" + sec + "s）";
    }

    static final class StatusHistory {
        enum Series {
            CPU, MEM, DISK, NET_RX_BPS, NET_TX_BPS, DISK_READ_BPS, DISK_WRITE_BPS, TEMP_C, TCP_ESTAB, GPU_UTIL
        }

        private static final int SERIES_COUNT = Series.values().length;
        private final double[][] data = new double[SERIES_COUNT][HISTORY_CAPACITY];
        private int head = 0;
        private int count = 0;

        synchronized void record(ClusterNodeState.RichTelemetry tel) {
            if (tel == null) return;
            data[Series.CPU.ordinal()][head] = tel.cpuUsagePctPrecise >= 0.0 ? tel.cpuUsagePctPrecise : Double.NaN;
            data[Series.MEM.ordinal()][head] = tel.memTotalMb > 0 ? tel.memPct() : Double.NaN;
            data[Series.DISK.ordinal()][head] = tel.diskPct >= 0 ? tel.diskPct : Double.NaN;
            data[Series.NET_RX_BPS.ordinal()][head] = tel.hasNetRate ? tel.netRxBps : Double.NaN;
            data[Series.NET_TX_BPS.ordinal()][head] = tel.hasNetRate ? tel.netTxBps : Double.NaN;
            data[Series.DISK_READ_BPS.ordinal()][head] = tel.hasDiskIoRate ? tel.diskReadBps : Double.NaN;
            data[Series.DISK_WRITE_BPS.ordinal()][head] = tel.hasDiskIoRate ? tel.diskWriteBps : Double.NaN;
            data[Series.TEMP_C.ordinal()][head] = Double.isNaN(tel.tempCelsius) ? Double.NaN : tel.tempCelsius;
            data[Series.TCP_ESTAB.ordinal()][head] = tel.hasTcpStats ? tel.tcpEstab : Double.NaN;
            data[Series.GPU_UTIL.ordinal()][head] = tel.hasGpu() ? tel.gpuUtilPct() : Double.NaN;
            head = (head + 1) % HISTORY_CAPACITY;
            if (count < HISTORY_CAPACITY) count++;
        }

        synchronized int size() {
            return count;
        }

        synchronized double[] values(Series s) {
            if (s == null || count <= 0) return new double[0];
            int idx = s.ordinal();
            double[] out = new double[count];
            for (int i = 0; i < count; i++) {
                int pos = (head - count + i + HISTORY_CAPACITY) % HISTORY_CAPACITY;
                out[i] = data[idx][pos];
            }
            return out;
        }

        synchronized double latest(Series s) {
            if (s == null || count <= 0) return Double.NaN;
            int pos = (head - 1 + HISTORY_CAPACITY) % HISTORY_CAPACITY;
            return data[s.ordinal()][pos];
        }
    }

    private final ConcurrentHashMap<String, ClusterNodeState.NodeRuntime> runtimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, StatusHistory> histories = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> lastPollMs = new ConcurrentHashMap<>();
    private final Set<String> inFlightProbes = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ClusterNodeState.TryLimiter tryLimiter = new ClusterNodeState.TryLimiter();
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    ClusterNodeState.NodeRuntime getRuntime(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return null;
        return runtimes.get(nodeId);
    }

    void putRuntime(String nodeId, ClusterNodeState.NodeRuntime rt) {
        if (nodeId == null || nodeId.isEmpty() || rt == null) return;
        runtimes.put(nodeId, rt);
        notifyListeners();
    }

    void recordTelemetry(String nodeId, ClusterNodeState.RichTelemetry tel) {
        if (nodeId == null || nodeId.isEmpty() || tel == null) return;
        history(nodeId).record(tel);
    }

    StatusHistory history(String nodeId) {
        String key = nodeId == null ? "" : nodeId;
        return histories.computeIfAbsent(key, k -> new StatusHistory());
    }

    ClusterNodeState.TryLimiter tryLimiter() {
        return tryLimiter;
    }

    boolean tryStartProbe(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return false;
        return inFlightProbes.add(nodeId);
    }

    void finishProbe(String nodeId) {
        if (nodeId != null) inFlightProbes.remove(nodeId);
    }

    boolean isProbing(String nodeId) {
        return nodeId != null && inFlightProbes.contains(nodeId);
    }

    boolean shouldAutoPoll(String nodeId, NetworkScope scope, int configuredSec, long nowMs) {
        if (nodeId == null || nodeId.isEmpty()) return false;
        int eff = effectiveAutoRefreshSec(scope, configuredSec);
        if (eff <= 0) return false;
        if (inFlightProbes.contains(nodeId)) return false;
        Long last = lastPollMs.get(nodeId);
        if (last == null || last <= 0L) return true;
        return (nowMs - last) >= (eff * 1000L - 250L);
    }

    void markPolled(String nodeId, long nowMs) {
        if (nodeId != null && !nodeId.isEmpty()) lastPollMs.put(nodeId, nowMs);
    }

    void removeNode(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return;
        runtimes.remove(nodeId);
        histories.remove(nodeId);
        lastPollMs.remove(nodeId);
        inFlightProbes.remove(nodeId);
        tryLimiter.reset(nodeId);
        notifyListeners();
    }

    int onlineCount(List<Arm64BuildWorkflow.BuildNode> remotes) {
        if (remotes == null) return 0;
        int cnt = 0;
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            if (n == null || n.isLocal()) continue;
            ClusterNodeState.NodeRuntime rt = runtimes.get(n.id);
            if (rt != null && rt.isOnline()) cnt++;
        }
        return cnt;
    }

    void addListener(Runnable r) {
        if (r != null) listeners.addIfAbsent(r);
    }

    void removeListener(Runnable r) {
        if (r != null) listeners.remove(r);
    }

    private void notifyListeners() {
        for (Runnable r : listeners) {
            try { r.run(); } catch (Throwable ignored) { }
        }
    }
}
