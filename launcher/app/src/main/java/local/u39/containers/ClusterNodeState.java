package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v7.5.0 Pure-Java ServerBox-Inspired Cluster Node State Machine, TryLimiter & Rich Telemetry Parser.
 * - Explicit ConnState & ErrorKind taxonomy prevent retry storms and power instant 0ms password prompts.
 * - Single-shot rich telemetry command collects OS, Kernel, Uptime, Load 1/5/15, CPU delta%, RAM/Swap,
 *   Disk%, Network RX/TX B/s delta, Docker containers, and failed systemd service counts.
 * - Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class ClusterNodeState {
    static final int DEFAULT_MAX_RETRIES = 3;
    private static final Pattern TAG_PATTERN = Pattern.compile("#([^\\s#,;，；]{1,24})");
    private static final String[] REAL_IFACE_PREFIXES = {"eth", "wlan", "en", "ww", "wl"};

    private ClusterNodeState() { }

    enum ConnState {
        DISCONNECTED("已断开"),
        CONNECTING("连接中…"),
        CONNECTED("已连接"),
        LOADING("采集中…"),
        FINISHED("在线"),
        AUTH_REQUIRED("需认证"),
        FAILED("异常");

        final String label;
        ConnState(String label) { this.label = label; }
    }

    enum ErrorKind {
        NONE,
        AUTH_REQUIRED,
        AUTH_FAILED,
        TIMEOUT,
        NETWORK_ERROR,
        UNKNOWN
    }

    static final class TryLimiter {
        private final Map<String, Integer> counts = new ConcurrentHashMap<>();

        boolean canTry(String nodeId, int maxRetries) {
            if (nodeId == null || nodeId.isEmpty() || maxRetries <= 0) return true;
            Integer cur = counts.get(nodeId);
            return cur == null || cur < maxRetries;
        }

        int inc(String nodeId) {
            if (nodeId == null || nodeId.isEmpty()) return 0;
            Integer cur = counts.get(nodeId);
            int next = (cur == null ? 0 : cur) + 1;
            counts.put(nodeId, next);
            return next;
        }

        void reset(String nodeId) {
            if (nodeId != null && !nodeId.isEmpty()) counts.put(nodeId, 0);
        }

        int attempts(String nodeId) {
            if (nodeId == null || nodeId.isEmpty()) return 0;
            Integer cur = counts.get(nodeId);
            return cur == null ? 0 : cur;
        }
    }

    static final class NetIfaceStat {
        final String name;
        final long rxBytes;
        final long txBytes;
        final long rxBps;
        final long txBps;
        final boolean physical;
        final int linkSpeedMbps;

        NetIfaceStat(String name, long rxBytes, long txBytes, long rxBps, long txBps, boolean physical) {
            this(name, rxBytes, txBytes, rxBps, txBps, physical, 0);
        }

        NetIfaceStat(String name, long rxBytes, long txBytes, long rxBps, long txBps, boolean physical, int linkSpeedMbps) {
            this.name = name == null ? "" : name;
            this.rxBytes = Math.max(0L, rxBytes);
            this.txBytes = Math.max(0L, txBytes);
            this.rxBps = Math.max(0L, rxBps);
            this.txBps = Math.max(0L, txBps);
            this.physical = physical;
            this.linkSpeedMbps = Math.max(0, linkSpeedMbps);
        }
    }

    static final class GpuStat {
        final String name;
        final int utilPct;
        final int memUsedMb;
        final int memTotalMb;
        final double tempC;
        final double powerW;

        GpuStat(String name, int utilPct, int memUsedMb, int memTotalMb, double tempC, double powerW) {
            this.name = name == null ? "" : name;
            this.utilPct = clampPct(utilPct);
            this.memUsedMb = Math.max(0, memUsedMb);
            this.memTotalMb = Math.max(0, memTotalMb);
            this.tempC = tempC;
            this.powerW = Math.max(0.0, powerW);
        }

        int memPct() {
            if (memTotalMb <= 0) return 0;
            return clampPct((int) Math.round(memUsedMb * 100.0 / memTotalMb));
        }
    }

    static final class SwapAreaStat {
        final String path;
        final String type;
        final int usedMb;
        final int totalMb;

        SwapAreaStat(String path, String type, int usedMb, int totalMb) {
            this.path = path == null ? "" : path;
            this.type = type == null ? "" : type;
            this.usedMb = Math.max(0, usedMb);
            this.totalMb = Math.max(0, totalMb);
        }

        int pct() {
            if (totalMb <= 0) return 0;
            return clampPct((int) Math.round(usedMb * 100.0 / totalMb));
        }
    }

    static final class RichTelemetry {
        final String hostname;
        final String osName;
        final String kernel;
        final String arch;
        final String uptimeHuman;
        final int cpuCores;
        final int cpuUsagePct;
        final double cpuUsagePctPrecise;
        final double cpuUserPct;
        final double cpuSysPct;
        final double cpuIowaitPct;
        final String cpuBrand;
        final double[] perCoreCpuPct;
        final String load1m;
        final String load5m;
        final String load15m;
        final int memUsedMb;
        final int memTotalMb;
        final int memBuffersMb;
        final int memCachedMb;
        final int swapUsedMb;
        final int swapTotalMb;
        final String diskSummary;
        final int diskPct;
        final long diskReadBps;
        final long diskWriteBps;
        final boolean hasDiskIoRate;
        final long rawDiskReadBytes;
        final long rawDiskWriteBytes;
        final long netRxBytes;
        final long netTxBytes;
        final long netRxBps;
        final long netTxBps;
        final boolean hasNetRate;
        final List<NetIfaceStat> netIfaces;
        final double tempCelsius;
        final String tempLabel;
        final String dockerVersion;
        final int runningContainers;
        final int totalContainers;
        final int failedServices;
        final List<String> failedUnitNames;
        final int cpuFreqMhz;
        final int tasksRunning;
        final int tasksTotal;
        final long fdOpen;
        final long fdMax;
        final int rootInodePct;
        final int tcpEstab;
        final int tcpListen;
        final int tcpTimeWait;
        final int tcpOther;
        final boolean hasTcpStats;
        final GpuStat gpu;
        final List<SwapAreaStat> swapAreas;
        final long rawCpuTotal;
        final long rawCpuIdle;
        final long rawCpuUser;
        final long rawCpuSys;
        final long rawCpuIowait;
        final Map<String, long[]> rawCoreCpu;
        final Map<String, long[]> rawNetIfaces;
        final long sampledAtMs;

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, long rawCpuTotal, long rawCpuIdle, long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePct >= 0 ? cpuUsagePct : -1.0,
                    -1.0, -1.0, -1.0, "",
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct,
                    netRxBytes, netTxBytes, netRxBps, netTxBps,
                    (netRxBps > 0L || netTxBps > 0L),
                    dockerVersion, runningContainers, totalContainers,
                    failedServices, Collections.emptyList(),
                    rawCpuTotal, rawCpuIdle, 0L, 0L, 0L, sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise,
                    cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, new double[0],
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, 0, 0, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, 0L, 0L, false, 0L, 0L,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, Collections.emptyList(),
                    Double.NaN, "",
                    dockerVersion, runningContainers, totalContainers,
                    failedServices, failedUnitNames,
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait,
                    Collections.emptyMap(), Collections.emptyMap(), sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      long sampledAtMs) {
            this(hostname, osName, kernel, arch, uptimeHuman,
                    cpuCores, cpuUsagePct, cpuUsagePctPrecise, cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCoreCpuPct,
                    load1m, load5m, load15m,
                    memUsedMb, memTotalMb, memBuffersMb, memCachedMb, swapUsedMb, swapTotalMb,
                    diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskReadBytes, rawDiskWriteBytes,
                    netRxBytes, netTxBytes, netRxBps, netTxBps, hasNetRate, netIfaces,
                    tempCelsius, tempLabel, dockerVersion, runningContainers, totalContainers, failedServices, failedUnitNames,
                    0, 0, 0, 0L, 0L, -1, 0, 0, 0, 0, false, null, Collections.emptyList(),
                    rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait,
                    rawCoreCpu, rawNetIfaces, sampledAtMs);
        }

        RichTelemetry(String hostname, String osName, String kernel, String arch, String uptimeHuman,
                      int cpuCores, int cpuUsagePct, double cpuUsagePctPrecise,
                      double cpuUserPct, double cpuSysPct, double cpuIowaitPct, String cpuBrand,
                      double[] perCoreCpuPct,
                      String load1m, String load5m, String load15m,
                      int memUsedMb, int memTotalMb, int memBuffersMb, int memCachedMb,
                      int swapUsedMb, int swapTotalMb,
                      String diskSummary, int diskPct,
                      long diskReadBps, long diskWriteBps, boolean hasDiskIoRate,
                      long rawDiskReadBytes, long rawDiskWriteBytes,
                      long netRxBytes, long netTxBytes, long netRxBps, long netTxBps, boolean hasNetRate,
                      List<NetIfaceStat> netIfaces,
                      double tempCelsius, String tempLabel,
                      String dockerVersion, int runningContainers, int totalContainers,
                      int failedServices, List<String> failedUnitNames,
                      int cpuFreqMhz, int tasksRunning, int tasksTotal,
                      long fdOpen, long fdMax, int rootInodePct,
                      int tcpEstab, int tcpListen, int tcpTimeWait, int tcpOther, boolean hasTcpStats,
                      GpuStat gpu, List<SwapAreaStat> swapAreas,
                      long rawCpuTotal, long rawCpuIdle, long rawCpuUser, long rawCpuSys, long rawCpuIowait,
                      Map<String, long[]> rawCoreCpu, Map<String, long[]> rawNetIfaces,
                      long sampledAtMs) {
            this.hostname = hostname == null ? "" : hostname;
            this.osName = osName == null ? "" : osName;
            this.kernel = kernel == null ? "" : kernel;
            this.arch = arch == null ? "" : arch;
            this.uptimeHuman = uptimeHuman == null ? "" : uptimeHuman;
            this.cpuCores = cpuCores;
            this.cpuUsagePct = cpuUsagePct;
            this.cpuUsagePctPrecise = cpuUsagePctPrecise;
            this.cpuUserPct = cpuUserPct;
            this.cpuSysPct = cpuSysPct;
            this.cpuIowaitPct = cpuIowaitPct;
            this.cpuBrand = cpuBrand == null ? "" : cpuBrand;
            this.perCoreCpuPct = perCoreCpuPct == null ? new double[0] : perCoreCpuPct;
            this.load1m = load1m == null ? "-" : load1m;
            this.load5m = load5m == null ? "-" : load5m;
            this.load15m = load15m == null ? "-" : load15m;
            this.memUsedMb = memUsedMb;
            this.memTotalMb = memTotalMb;
            this.memBuffersMb = Math.max(0, memBuffersMb);
            this.memCachedMb = Math.max(0, memCachedMb);
            this.swapUsedMb = swapUsedMb;
            this.swapTotalMb = swapTotalMb;
            this.diskSummary = diskSummary == null ? "" : diskSummary;
            this.diskPct = diskPct;
            this.diskReadBps = Math.max(0L, diskReadBps);
            this.diskWriteBps = Math.max(0L, diskWriteBps);
            this.hasDiskIoRate = hasDiskIoRate;
            this.rawDiskReadBytes = Math.max(0L, rawDiskReadBytes);
            this.rawDiskWriteBytes = Math.max(0L, rawDiskWriteBytes);
            this.netRxBytes = netRxBytes;
            this.netTxBytes = netTxBytes;
            this.netRxBps = netRxBps;
            this.netTxBps = netTxBps;
            this.hasNetRate = hasNetRate;
            this.netIfaces = netIfaces == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(netIfaces));
            this.tempCelsius = tempCelsius;
            this.tempLabel = tempLabel == null ? "" : tempLabel;
            this.dockerVersion = dockerVersion == null ? "" : dockerVersion;
            this.runningContainers = runningContainers;
            this.totalContainers = totalContainers;
            this.failedServices = failedServices;
            this.failedUnitNames = failedUnitNames == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(failedUnitNames));
            this.cpuFreqMhz = Math.max(0, cpuFreqMhz);
            this.tasksRunning = Math.max(0, tasksRunning);
            this.tasksTotal = Math.max(0, tasksTotal);
            this.fdOpen = Math.max(0L, fdOpen);
            this.fdMax = Math.max(0L, fdMax);
            this.rootInodePct = rootInodePct;
            this.tcpEstab = Math.max(0, tcpEstab);
            this.tcpListen = Math.max(0, tcpListen);
            this.tcpTimeWait = Math.max(0, tcpTimeWait);
            this.tcpOther = Math.max(0, tcpOther);
            this.hasTcpStats = hasTcpStats;
            this.gpu = gpu;
            this.swapAreas = swapAreas == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(swapAreas));
            this.rawCpuTotal = rawCpuTotal;
            this.rawCpuIdle = rawCpuIdle;
            this.rawCpuUser = rawCpuUser;
            this.rawCpuSys = rawCpuSys;
            this.rawCpuIowait = rawCpuIowait;
            this.rawCoreCpu = rawCoreCpu == null ? Collections.emptyMap() : rawCoreCpu;
            this.rawNetIfaces = rawNetIfaces == null ? Collections.emptyMap() : rawNetIfaces;
            this.sampledAtMs = sampledAtMs;
        }

        String formatTemp() {
            if (Double.isNaN(tempCelsius) || tempCelsius <= -40.0 || tempCelsius >= 150.0) return "";
            return String.format(Locale.US, "%.0f°C", tempCelsius);
        }

        boolean hasGpu() {
            return gpu != null;
        }

        int gpuUtilPct() {
            return gpu != null ? gpu.utilPct : -1;
        }

        String formatCpuFreq() {
            if (cpuFreqMhz <= 0) return "";
            if (cpuFreqMhz >= 1000) return String.format(Locale.US, "%.2f GHz", cpuFreqMhz / 1000.0);
            return cpuFreqMhz + " MHz";
        }

        static String formatBytesTotal(long bytes) {
            long v = Math.max(0L, bytes);
            if (v < 1024L) return v + "B";
            if (v < 1024L * 1024L) return String.format(Locale.US, "%.0fK", v / 1024.0);
            if (v < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1fM", v / (1024.0 * 1024.0));
            return String.format(Locale.US, "%.2fG", v / (1024.0 * 1024.0 * 1024.0));
        }

        String formatCpuPct() {
            if (cpuUsagePctPrecise < 0.0) return "--";
            if (cpuUsagePctPrecise > 0.0 && cpuUsagePctPrecise < 10.0) {
                return String.format(Locale.US, "%.1f%%", cpuUsagePctPrecise);
            }
            return String.format(Locale.US, "%.0f%%", cpuUsagePctPrecise);
        }

        int memPct() {
            if (memTotalMb <= 0) return 0;
            return clampPct((int) Math.round(memUsedMb * 100.0 / memTotalMb));
        }

        int swapPct() {
            if (swapTotalMb <= 0) return 0;
            return clampPct((int) Math.round(swapUsedMb * 100.0 / swapTotalMb));
        }

        static String formatBytesPerSec(long bps) {
            long v = Math.max(0L, bps);
            if (v < 1024L) return v + " B/s";
            if (v < 1024L * 1024L) return String.format(Locale.US, "%.0f KB/s", v / 1024.0);
            if (v < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB/s", v / (1024.0 * 1024.0));
            return String.format(Locale.US, "%.2f GB/s", v / (1024.0 * 1024.0 * 1024.0));
        }
    }

    static final class NodeRuntime {
        final ConnState connState;
        final ErrorKind errorKind;
        final String errorMessage;
        final long tcpLatencyMs;
        final long lastAuthVerifiedMs;
        final RichTelemetry telemetry;

        NodeRuntime(ConnState connState, ErrorKind errorKind, String errorMessage,
                    long tcpLatencyMs, long lastAuthVerifiedMs, RichTelemetry telemetry) {
            this.connState = connState == null ? ConnState.DISCONNECTED : connState;
            this.errorKind = errorKind == null ? ErrorKind.NONE : errorKind;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.tcpLatencyMs = tcpLatencyMs;
            this.lastAuthVerifiedMs = lastAuthVerifiedMs;
            this.telemetry = telemetry;
        }

        boolean isOnline() {
            return connState == ConnState.CONNECTED || connState == ConnState.FINISHED || connState == ConnState.LOADING;
        }
    }

    /** Instant 0ms auth prompt decision: avoids waiting ~3s on ssh -O check when no session exists. */
    static boolean shouldPromptPasswordImmediately(Arm64BuildWorkflow.BuildNode node, NodeRuntime rt, boolean hasAnyPassword) {
        if (node == null || node.isLocal()) return false;
        if (SshKeyVault.resolveAuthMode(node) != SshKeyVault.AuthMode.PASSWORD) return false;
        if (hasAnyPassword) return false;
        return rt == null || (rt.connState != ConnState.CONNECTED && rt.connState != ConnState.FINISHED);
    }

    static ErrorKind classifyError(int exitCode, String output) {
        if (exitCode == 0 && output != null && output.contains("U39_RT_OK=1")) return ErrorKind.NONE;
        String lower = output == null ? "" : output.toLowerCase(Locale.ROOT);
        if (lower.contains("permission denied") || lower.contains("publickey") || lower.contains("authentication failed")) {
            return ErrorKind.AUTH_REQUIRED;
        }
        if (lower.contains("timed out") || lower.contains("timeout")) {
            return ErrorKind.TIMEOUT;
        }
        if (lower.contains("connection refused") || lower.contains("no route")
                || lower.contains("name or service not known") || lower.contains("network is unreachable")) {
            return ErrorKind.NETWORK_ERROR;
        }
        return ErrorKind.UNKNOWN;
    }

    static String friendlyError(ErrorKind kind, String rawOutput) {
        switch (kind) {
            case AUTH_REQUIRED:
                return "需要认证：请输入密码建立会话，或前往密钥库绑定免密密钥";
            case AUTH_FAILED:
                return "密码错误或服务器拒绝密码认证，请检查用户名与密码";
            case TIMEOUT:
                return "连接超时：请确认主机在线且防火墙放行 SSH 端口";
            case NETWORK_ERROR:
                return "网络不可达或拒绝连接：请检查 IP、sshd 服务与端口";
            case NONE:
                return "";
            default: {
                String t = rawOutput == null ? "" : rawOutput.trim();
                if (t.isEmpty()) return "未知错误（无输出）";
                return t.length() > 120 ? t.substring(0, 120) : t;
            }
        }
    }

    /** Raw POSIX shell body for ServerBox-style single-shot telemetry (reused by NativeSshManager). */
    static String buildRawRichTelemetryScript() {
        return buildRawRichTelemetryScript(false);
    }

    /**
     * Raw POSIX shell body avoiding mawk scientific-notation overflow on large counters.
     * When withShortDeltaSample is true, sleeps 0.35s for an instant 2-point CPU%/Net speed delta.
     */
    static String buildRawRichTelemetryScript(boolean withShortDeltaSample) {
        StringBuilder sb = new StringBuilder();
        sb.append("echo U39_RT_OK=1; ")
                .append("echo U39_RT_HOST=$(hostname 2>/dev/null || echo unknown); ")
                .append("OSNAME=$(awk -F= '/^PRETTY_NAME=/{gsub(/^\"|\"$/,\"\",$2); print $2}' /etc/os-release 2>/dev/null | head -n 1); ")
                .append("echo U39_RT_OS=${OSNAME:-Linux}; ")
                .append("echo U39_RT_KERNEL=$(uname -r 2>/dev/null || echo unknown); ")
                .append("echo U39_RT_ARCH=$(uname -m 2>/dev/null || echo unknown); ")
                .append("echo U39_RT_UPTIME=$(awk '{print int($1)}' /proc/uptime 2>/dev/null || echo 0); ")
                .append("echo U39_RT_CORES=$(nproc 2>/dev/null || echo 1); ")
                .append("echo U39_RT_LOAD=$(awk '{print $1\" \"$2\" \"$3}' /proc/loadavg 2>/dev/null || echo '- - -'); ")
                .append("CPUB=$(awk -F: '/^(model name|Model|Hardware|Processor)[ \\t]*:/{sub(/^[ \\t]+/,\"\",$2); print $2; exit}' /proc/cpuinfo 2>/dev/null || true); ")
                .append("[ -n \"$CPUB\" ] && echo \"U39_RT_CPUBRAND=$CPUB\"; ")
                .append("awk '/^MemTotal:/{mt=$2} /^MemFree:/{mf=$2} /^MemAvailable:/{ma=$2} /^SwapTotal:/{st=$2} /^SwapFree:/{sf=$2} /^Buffers:/{bf=$2} /^Cached:/{ch=$2} ")
                .append("END{printf \"U39_RT_MEMINFO=%s|%s|%s|%s|%s|%s|%s\\n\", (mt==\"\"?\"0\":mt), (mf==\"\"?\"0\":mf), (ma==\"\"?\"0\":ma), (st==\"\"?\"0\":st), (sf==\"\"?\"0\":sf), (bf==\"\"?\"0\":bf), (ch==\"\"?\"0\":ch)}' /proc/meminfo 2>/dev/null; ")
                .append("echo U39_RT_DISK=$(df -h / 2>/dev/null | awk 'NR==2{print $3\"|\"$2\"|\"$4\"|\"$5}' || echo '0|0|0|0%'); ")
                .append("echo U39_RT_INODE=$(df -iP / 2>/dev/null | awk 'NR==2{print $5}' || echo ''); ")
                .append("CF=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq 2>/dev/null || true); ")
                .append("if [ -n \"$CF\" ]; then echo \"U39_RT_CPUFREQ_KHZ=$CF\"; ")
                .append("else CM=$(awk -F: '/^cpu MHz/{gsub(/ /,\"\",$2); print $2; exit}' /proc/cpuinfo 2>/dev/null || true); ")
                .append("[ -n \"$CM\" ] && echo \"U39_RT_CPUFREQ_MHZ=$CM\"; fi; ")
                .append("echo \"U39_RT_TASKS=$(awk '{print $4}' /proc/loadavg 2>/dev/null || echo '0/0')\"; ")
                .append("echo \"U39_RT_FDS=$(awk '{print $1\"|\"$3}' /proc/sys/fs/file-nr 2>/dev/null || echo '0|0')\"; ")
                .append("cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | awk 'NF>=4 && $4 ~ /^[0-9A-Fa-f]{2}$/ {if($4==\"01\")e++; else if($4==\"0A\")l++; else if($4==\"06\")tw++; else o++} END{printf \"U39_RT_TCP=%d|%d|%d|%d\\n\", e+0, l+0, tw+0, o+0}'; ")
                .append("for d in /sys/class/net/*; do [ -r \"$d/speed\" ] || continue; read -r sp < \"$d/speed\" 2>/dev/null || continue; ")
                .append("[ \"$sp\" -gt 0 ] 2>/dev/null && printf 'U39_RT_NETSPD|%s|%s\\n' \"${d##*/}\" \"$sp\"; done; ")
                .append("awk 'NR>1 {printf \"U39_RT_SWAPDEV|%s|%s|%s|%s\\n\", $1, $2, $3, $4}' /proc/swaps 2>/dev/null | head -n 6; ")
                .append("if command -v nvidia-smi >/dev/null 2>&1; then ")
                .append("nvidia-smi --query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader,nounits 2>/dev/null | head -n 1 | ")
                .append("awk -F', *' 'NF>=5 {printf \"U39_RT_GPU=%s|%s|%s|%s|%s|%s\\n\", $1, $2, $3, $4, $5, ($6==\"\"?\"0\":$6)}'; ")
                .append("else for g in /sys/class/drm/card[0-9]/device/gpu_busy_percent; do [ -r \"$g\" ] || continue; ")
                .append("u=$(cat \"$g\" 2>/dev/null || echo ''); [ -n \"$u\" ] && printf 'U39_RT_GPU=%s|%s|0|0|0|0\\n' \"$(basename \"$(dirname \"$(dirname \"$g\")\")\")\" \"$u\" && break; done; fi; ")
                .append("TMPL=\"\"; TMPV=\"\"; ")
                .append("for h in /sys/class/hwmon/hwmon*/temp*_input; do [ -r \"$h\" ] || continue; ")
                .append("v=$(cat \"$h\" 2>/dev/null || echo ''); [ -n \"$v\" ] || continue; ")
                .append("lb=$(cat \"${h%_input}_label\" 2>/dev/null || cat \"$(dirname \"$h\")/name\" 2>/dev/null || echo 'hwmon'); ")
                .append("TMPL=\"$lb\"; TMPV=\"$v\"; break; done; ")
                .append("if [ -z \"$TMPV\" ]; then for z in /sys/class/thermal/thermal_zone*; do [ -r \"$z/temp\" ] || continue; ")
                .append("v=$(cat \"$z/temp\" 2>/dev/null || echo ''); [ -n \"$v\" ] || continue; ")
                .append("lb=$(cat \"$z/type\" 2>/dev/null || basename \"$z\"); TMPL=\"$lb\"; TMPV=\"$v\"; break; done; fi; ")
                .append("[ -n \"$TMPV\" ] && echo \"U39_RT_TEMP=${TMPL}|${TMPV}\"; ")
                .append("echo \"U39_RT_T0=$(awk '{print $1}' /proc/uptime 2>/dev/null || echo 0)\"; ")
                .append("CPU0=$(grep -m1 '^cpu ' /proc/stat 2>/dev/null || true); [ -n \"$CPU0\" ] && echo \"U39_RT_CPU0=$CPU0\"; ")
                .append("awk '/^cpu[0-9]+ /{print \"U39_RT_CORE0|\" $0}' /proc/stat 2>/dev/null | head -n 32; ")
                .append("awk 'NR>2 {gsub(/:/,\" \",$0); if($1!=\"lo\" && $1!=\"\") printf \"U39_RT_NETIF0|%s|%s|%s\\n\", $1, $2, $10}' /proc/net/dev 2>/dev/null; ")
                .append("awk '$3 ~ /^(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+|mmcblk[0-9]+|hd[a-z]+)$/ {printf \"U39_RT_DISKIO0|%s|%s|%s\\n\", $3, $6, $10}' /proc/diskstats 2>/dev/null; ");
        if (withShortDeltaSample) {
            sb.append("sleep 0.35; ")
                    .append("echo \"U39_RT_T1=$(awk '{print $1}' /proc/uptime 2>/dev/null || echo 0)\"; ")
                    .append("CPU1=$(grep -m1 '^cpu ' /proc/stat 2>/dev/null || true); [ -n \"$CPU1\" ] && echo \"U39_RT_CPU1=$CPU1\"; ")
                    .append("awk '/^cpu[0-9]+ /{print \"U39_RT_CORE1|\" $0}' /proc/stat 2>/dev/null | head -n 32; ")
                    .append("awk 'NR>2 {gsub(/:/,\" \",$0); if($1!=\"lo\" && $1!=\"\") printf \"U39_RT_NETIF1|%s|%s|%s\\n\", $1, $2, $10}' /proc/net/dev 2>/dev/null; ")
                    .append("awk '$3 ~ /^(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+|mmcblk[0-9]+|hd[a-z]+)$/ {printf \"U39_RT_DISKIO1|%s|%s|%s\\n\", $3, $6, $10}' /proc/diskstats 2>/dev/null; ");
        }
        sb.append("echo U39_RT_DOCKER=$(docker --version 2>/dev/null | awk '{print $3}' | tr -d ',' || echo MISSING); ")
                .append("rc=$(docker ps -q 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("tc=$(docker ps -aq 2>/dev/null | wc -l | tr -d ' ' || echo 0); ")
                .append("echo U39_RT_CONTS=${rc}/${tc}; ")
                .append("if command -v systemctl >/dev/null 2>&1; then ")
                .append("FSVCS=$(LC_ALL=C systemctl --failed --plain --no-legend --no-pager 2>/dev/null | awk 'NF>0 {print $1}' || true); ")
                .append("FCNT=$(printf '%s\\n' \"$FSVCS\" | awk 'NF>0{c++} END{printf \"%d\", c+0}'); ")
                .append("FLIST=$(printf '%s\\n' \"$FSVCS\" | awk 'NF>0 && n<10 {if(n>0) printf \",\"; printf \"%s\", $1; n++}'); ")
                .append("echo \"U39_RT_FAILED_SVC=${FCNT:-0}\"; ")
                .append("[ -n \"$FLIST\" ] && echo \"U39_RT_FAILED_UNITS=$FLIST\"; ")
                .append("else echo \"U39_RT_FAILED_SVC=0\"; fi");
        return sb.toString();
    }

    /** ServerBox-style single-shot telemetry command over multiplexed SSH. */
    static String buildRichTelemetryCommand(Arm64BuildWorkflow.BuildNode node) {
        return ClusterContext.wrapExec(node, buildRawRichTelemetryScript());
    }

    static RichTelemetry parseRichTelemetry(String output, RichTelemetry prev, long nowMs) {
        if (output == null || !output.contains("U39_RT_OK=1")) return null;
        String host = "", osName = "Linux", kernel = "", arch = "", diskSummary = "", cpuBrand = "", tempLabel = "";
        String load1 = "-", load5 = "-", load15 = "-", dockerVer = "MISSING";
        long uptimeSec = 0, rawCpuTotal = 0, rawCpuIdle = 0, rawCpuUser = 0, rawCpuSys = 0, rawCpuIowait = 0;
        long netRx = 0, netTx = 0;
        double tempCelsius = Double.NaN;
        boolean hasLegacyNet = false, hasMemInfo = false;
        int cores = 1, memUsed = 0, memTotal = 0, memBuffers = 0, memCached = 0, swapUsed = 0, swapTotal = 0, diskPct = 0;
        int runConts = 0, totConts = 0, failedSvc = 0;
        int cpuFreqMhz = 0, tasksRunning = 0, tasksTotal = 0, rootInodePct = -1;
        long fdOpen = 0L, fdMax = 0L;
        int tcpEstab = 0, tcpListen = 0, tcpTimeWait = 0, tcpOther = 0;
        boolean hasTcpStats = false;
        GpuStat gpu = null;
        List<SwapAreaStat> swapAreas = new ArrayList<>();
        Map<String, Integer> linkSpeeds = new LinkedHashMap<>();
        long[] cpu0 = null, cpu1 = null;
        double t0 = -1.0, t1 = -1.0;
        Map<String, long[]> core0 = new LinkedHashMap<>();
        Map<String, long[]> core1 = new LinkedHashMap<>();
        Map<String, long[]> net0 = new LinkedHashMap<>();
        Map<String, long[]> net1 = new LinkedHashMap<>();
        long[] diskIo0 = null, diskIo1 = null;
        Set<String> failedUnitsSet = new LinkedHashSet<>();

        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String ln = raw.trim();
            if (ln.startsWith("U39_RT_HOST=")) host = ln.substring("U39_RT_HOST=".length()).trim();
            else if (ln.startsWith("U39_RT_OS=")) osName = ln.substring("U39_RT_OS=".length()).trim();
            else if (ln.startsWith("U39_RT_KERNEL=")) kernel = ln.substring("U39_RT_KERNEL=".length()).trim();
            else if (ln.startsWith("U39_RT_ARCH=")) arch = ln.substring("U39_RT_ARCH=".length()).trim();
            else if (ln.startsWith("U39_RT_CPUBRAND=")) cpuBrand = ln.substring("U39_RT_CPUBRAND=".length()).trim();
            else if (ln.startsWith("U39_RT_UPTIME=")) uptimeSec = parseLongSafe(ln.substring("U39_RT_UPTIME=".length()).trim());
            else if (ln.startsWith("U39_RT_T0=")) t0 = parseDoubleSafe(ln.substring("U39_RT_T0=".length()).trim());
            else if (ln.startsWith("U39_RT_T1=")) t1 = parseDoubleSafe(ln.substring("U39_RT_T1=".length()).trim());
            else if (ln.startsWith("U39_RT_CORES=")) cores = Math.max(1, parseIntSafe(ln.substring("U39_RT_CORES=".length()).trim()));
            else if (ln.startsWith("U39_RT_TEMP=")) {
                String[] tp = ln.substring("U39_RT_TEMP=".length()).trim().split("\\|", 2);
                if (tp.length >= 2) {
                    double v = parseDoubleSafe(tp[1]);
                    if (v > 200.0) v = v / 1000.0;
                    if (v > -40.0 && v < 150.0) {
                        tempLabel = tp[0].trim();
                        tempCelsius = v;
                    }
                }
            } else if (ln.startsWith("U39_RT_LOAD=")) {
                String[] lp = ln.substring("U39_RT_LOAD=".length()).trim().split("[ \\t]+");
                if (lp.length >= 1) load1 = lp[0];
                if (lp.length >= 2) load5 = lp[1];
                if (lp.length >= 3) load15 = lp[2];
            } else if (ln.startsWith("U39_RT_CPU0=")) {
                cpu0 = parseProcStatLine(ln.substring("U39_RT_CPU0=".length()).trim());
            } else if (ln.startsWith("U39_RT_CPU1=")) {
                cpu1 = parseProcStatLine(ln.substring("U39_RT_CPU1=".length()).trim());
            } else if (ln.startsWith("U39_RT_CORE0|")) {
                parseCoreStatLine(ln.substring("U39_RT_CORE0|".length()).trim(), core0);
            } else if (ln.startsWith("U39_RT_CORE1|")) {
                parseCoreStatLine(ln.substring("U39_RT_CORE1|".length()).trim(), core1);
            } else if (ln.startsWith("U39_RT_DISKIO0|")) {
                diskIo0 = accumulateDiskIo(ln, diskIo0);
            } else if (ln.startsWith("U39_RT_DISKIO1|")) {
                diskIo1 = accumulateDiskIo(ln, diskIo1);
            } else if (ln.startsWith("U39_RT_CPUSTAT=")) {
                String[] cp = ln.substring("U39_RT_CPUSTAT=".length()).trim().split("[ \\t]+");
                if (cp.length >= 2) {
                    rawCpuTotal = parseLongSafe(cp[0]);
                    rawCpuIdle = parseLongSafe(cp[1]);
                }
            } else if (ln.startsWith("U39_RT_MEMINFO=")) {
                String[] mp = ln.substring("U39_RT_MEMINFO=".length()).trim().split("\\|");
                if (mp.length >= 5) {
                    long mtKb = parseLongSafe(mp[0]);
                    long mfKb = parseLongSafe(mp[1]);
                    long maKb = parseLongSafe(mp[2]);
                    long stKb = parseLongSafe(mp[3]);
                    long sfKb = parseLongSafe(mp[4]);
                    long bfKb = mp.length >= 6 ? parseLongSafe(mp[5]) : 0L;
                    long chKb = mp.length >= 7 ? parseLongSafe(mp[6]) : 0L;
                    if (mtKb > 0L) {
                        hasMemInfo = true;
                        long availKb = maKb > 0L ? maKb : mfKb;
                        memTotal = (int) Math.round(mtKb / 1024.0);
                        memUsed = (int) Math.round(Math.max(0L, mtKb - availKb) / 1024.0);
                        memBuffers = (int) Math.round(Math.max(0L, bfKb) / 1024.0);
                        memCached = (int) Math.round(Math.max(0L, chKb) / 1024.0);
                        swapTotal = (int) Math.round(stKb / 1024.0);
                        swapUsed = (int) Math.round(Math.max(0L, stKb - sfKb) / 1024.0);
                    }
                }
            } else if (ln.startsWith("U39_RT_MEM=") && !hasMemInfo) {
                String[] mp = ln.substring("U39_RT_MEM=".length()).trim().split("/");
                if (mp.length >= 2) { memUsed = parseIntSafe(mp[0]); memTotal = parseIntSafe(mp[1]); }
            } else if (ln.startsWith("U39_RT_SWAP=") && !hasMemInfo) {
                String[] sp = ln.substring("U39_RT_SWAP=".length()).trim().split("/");
                if (sp.length >= 2) { swapUsed = parseIntSafe(sp[0]); swapTotal = parseIntSafe(sp[1]); }
            } else if (ln.startsWith("U39_RT_DISK=")) {
                String[] dp = ln.substring("U39_RT_DISK=".length()).trim().split("\\|");
                if (dp.length >= 4) {
                    diskSummary = dp[0] + "/" + dp[1] + " (余 " + dp[2] + ")";
                    diskPct = clampPct(parseIntSafe(dp[3].replace("%", "").trim()));
                }
            } else if (ln.startsWith("U39_RT_NETIF0|")) {
                parseNetIfLine(ln, net0);
            } else if (ln.startsWith("U39_RT_NETIF1|")) {
                parseNetIfLine(ln, net1);
            } else if (ln.startsWith("U39_RT_NET=")) {
                String[] np = ln.substring("U39_RT_NET=".length()).trim().split("[ \\t]+");
                if (np.length >= 2) {
                    netRx = parseLongSafe(np[0]);
                    netTx = parseLongSafe(np[1]);
                    hasLegacyNet = true;
                }
            } else if (ln.startsWith("U39_RT_DOCKER=")) dockerVer = ln.substring("U39_RT_DOCKER=".length()).trim();
            else if (ln.startsWith("U39_RT_CONTS=")) {
                String[] cp = ln.substring("U39_RT_CONTS=".length()).trim().split("/");
                if (cp.length >= 2) { runConts = parseIntSafe(cp[0]); totConts = parseIntSafe(cp[1]); }
            } else if (ln.startsWith("U39_RT_FAILED_SVC=")) {
                failedSvc = parseIntSafe(ln.substring("U39_RT_FAILED_SVC=".length()).trim());
            } else if (ln.startsWith("U39_RT_FAILED_UNITS=")) {
                String rawUnits = ln.substring("U39_RT_FAILED_UNITS=".length()).trim();
                if (!rawUnits.isEmpty()) {
                    for (String u : rawUnits.split(",")) {
                        String tu = u.trim();
                        if (!tu.isEmpty()) failedUnitsSet.add(tu);
                    }
                }
            } else if (ln.startsWith("U39_RT_CPUFREQ_KHZ=")) {
                long khz = parseLongSafe(ln.substring("U39_RT_CPUFREQ_KHZ=".length()).trim());
                if (khz > 0L) cpuFreqMhz = (int) Math.round(khz / 1000.0);
            } else if (ln.startsWith("U39_RT_CPUFREQ_MHZ=")) {
                double mhz = parseDoubleSafe(ln.substring("U39_RT_CPUFREQ_MHZ=".length()).trim());
                if (mhz > 0.0) cpuFreqMhz = (int) Math.round(mhz);
            } else if (ln.startsWith("U39_RT_TASKS=")) {
                String[] tp = ln.substring("U39_RT_TASKS=".length()).trim().split("/");
                if (tp.length >= 2) {
                    tasksRunning = parseIntSafe(tp[0]);
                    tasksTotal = parseIntSafe(tp[1]);
                }
            } else if (ln.startsWith("U39_RT_FDS=")) {
                String[] fp = ln.substring("U39_RT_FDS=".length()).trim().split("\\|");
                if (fp.length >= 2) {
                    fdOpen = parseLongSafe(fp[0]);
                    fdMax = parseLongSafe(fp[1]);
                }
            } else if (ln.startsWith("U39_RT_INODE=")) {
                String iv = ln.substring("U39_RT_INODE=".length()).replace("%", "").trim();
                if (!iv.isEmpty() && iv.matches("[0-9]+")) rootInodePct = clampPct(parseIntSafe(iv));
            } else if (ln.startsWith("U39_RT_TCP=")) {
                String[] tp = ln.substring("U39_RT_TCP=".length()).trim().split("\\|");
                if (tp.length >= 4) {
                    tcpEstab = parseIntSafe(tp[0]);
                    tcpListen = parseIntSafe(tp[1]);
                    tcpTimeWait = parseIntSafe(tp[2]);
                    tcpOther = parseIntSafe(tp[3]);
                    hasTcpStats = true;
                }
            } else if (ln.startsWith("U39_RT_NETSPD|")) {
                String[] sp = ln.split("\\|", 3);
                if (sp.length >= 3) {
                    int mbps = parseIntSafe(sp[2].trim());
                    if (mbps > 0) linkSpeeds.put(sp[1].trim(), mbps);
                }
            } else if (ln.startsWith("U39_RT_SWAPDEV|")) {
                String[] sp = ln.split("\\|", 5);
                if (sp.length >= 5) {
                    long szKb = parseLongSafe(sp[3]);
                    long usedKb = parseLongSafe(sp[4]);
                    if (szKb > 0L) {
                        swapAreas.add(new SwapAreaStat(sp[1].trim(), sp[2].trim(),
                                (int) Math.round(usedKb / 1024.0), (int) Math.round(szKb / 1024.0)));
                    }
                }
            } else if (ln.startsWith("U39_RT_GPU=")) {
                String[] gp = ln.substring("U39_RT_GPU=".length()).trim().split("\\|");
                if (gp.length >= 5) {
                    String gName = gp[0].trim();
                    int gUtil = (int) Math.round(Math.max(0.0, parseDoubleSafe(gp[1])));
                    int gMemU = (int) Math.round(Math.max(0.0, parseDoubleSafe(gp[2])));
                    int gMemT = (int) Math.round(Math.max(0.0, parseDoubleSafe(gp[3])));
                    double gTemp = parseDoubleSafe(gp[4]);
                    double gPwr = gp.length >= 6 ? Math.max(0.0, parseDoubleSafe(gp[5])) : 0.0;
                    gpu = new GpuStat(gName, gUtil, gMemU, gMemT, gTemp < 0 ? 0.0 : gTemp, gPwr);
                }
            }
        }

        List<String> failedUnits = new ArrayList<>(failedUnitsSet);
        if (failedSvc == 0 && !failedUnits.isEmpty()) {
            failedSvc = failedUnits.size();
        }

        // 64-bit CPU% delta: prefer intra-poll CPU0->CPU1, then inter-poll prev->now; never fabricate from load1!
        int cpuPct = -1;
        double cpuPrecise = -1.0, cpuUserPct = -1.0, cpuSysPct = -1.0, cpuIowaitPct = -1.0;
        if (cpu0 != null && cpu1 != null && cpu1[0] > cpu0[0]) {
            long dTot = cpu1[0] - cpu0[0];
            long dIdle = Math.max(0L, cpu1[1] - cpu0[1]);
            long dUser = Math.max(0L, cpu1[2] - cpu0[2]);
            long dSys = Math.max(0L, cpu1[3] - cpu0[3]);
            long dIo = Math.max(0L, cpu1[4] - cpu0[4]);
            cpuPrecise = clampPctDouble((dTot - dIdle) * 100.0 / dTot);
            cpuPct = clampPct((int) Math.round(cpuPrecise));
            cpuUserPct = clampPctDouble(dUser * 100.0 / dTot);
            cpuSysPct = clampPctDouble(dSys * 100.0 / dTot);
            cpuIowaitPct = clampPctDouble(dIo * 100.0 / dTot);
            rawCpuTotal = cpu1[0];
            rawCpuIdle = cpu1[1];
            rawCpuUser = cpu1[2];
            rawCpuSys = cpu1[3];
            rawCpuIowait = cpu1[4];
        } else {
            if (cpu1 != null) {
                rawCpuTotal = cpu1[0];
                rawCpuIdle = cpu1[1];
                rawCpuUser = cpu1[2];
                rawCpuSys = cpu1[3];
                rawCpuIowait = cpu1[4];
            } else if (cpu0 != null) {
                rawCpuTotal = cpu0[0];
                rawCpuIdle = cpu0[1];
                rawCpuUser = cpu0[2];
                rawCpuSys = cpu0[3];
                rawCpuIowait = cpu0[4];
            }
            if (prev != null && rawCpuTotal > prev.rawCpuTotal && prev.rawCpuTotal > 0L) {
                long dTot = rawCpuTotal - prev.rawCpuTotal;
                long dIdle = Math.max(0L, rawCpuIdle - prev.rawCpuIdle);
                cpuPrecise = clampPctDouble((dTot - dIdle) * 100.0 / dTot);
                cpuPct = clampPct((int) Math.round(cpuPrecise));
                if (prev.rawCpuUser > 0L || prev.rawCpuSys > 0L || prev.rawCpuIowait > 0L) {
                    cpuUserPct = clampPctDouble(Math.max(0L, rawCpuUser - prev.rawCpuUser) * 100.0 / dTot);
                    cpuSysPct = clampPctDouble(Math.max(0L, rawCpuSys - prev.rawCpuSys) * 100.0 / dTot);
                    cpuIowaitPct = clampPctDouble(Math.max(0L, rawCpuIowait - prev.rawCpuIowait) * 100.0 / dTot);
                }
            }
        }

        // Per-core CPU% spectrum
        Map<String, long[]> activeCoreCur = !core1.isEmpty() ? core1 : core0;
        Map<String, long[]> activeCoreBase = (!core0.isEmpty() && !core1.isEmpty())
                ? core0
                : (prev != null ? prev.rawCoreCpu : Collections.<String, long[]>emptyMap());
        double[] perCorePct = computePerCorePcts(activeCoreCur, activeCoreBase);

        // 64-bit Network RX/TX B/s delta & per-interface breakdown
        long rxBps = 0L, txBps = 0L;
        boolean hasNetRate = false;
        double intraDtSec = (t0 >= 0.0 && t1 > t0) ? (t1 - t0) : 0.35;
        double interDtSec = (prev != null && nowMs > prev.sampledAtMs && prev.sampledAtMs > 0L)
                ? (nowMs - prev.sampledAtMs) / 1000.0 : -1.0;

        Map<String, long[]> activeNetCur = !net1.isEmpty() ? net1 : net0;
        Map<String, long[]> activeNetBase = Collections.emptyMap();
        double netDtSec = -1.0;
        if (!net0.isEmpty() && !net1.isEmpty()) {
            long[] s0 = sumNetInterfaces(net0);
            long[] s1 = sumNetInterfaces(net1);
            netRx = s1[0];
            netTx = s1[1];
            if (intraDtSec >= 0.05) {
                rxBps = Math.round(Math.max(0L, s1[0] - s0[0]) / intraDtSec);
                txBps = Math.round(Math.max(0L, s1[1] - s0[1]) / intraDtSec);
                hasNetRate = true;
                activeNetBase = net0;
                netDtSec = intraDtSec;
            }
        } else {
            if (!activeNetCur.isEmpty()) {
                long[] s = sumNetInterfaces(activeNetCur);
                netRx = s[0];
                netTx = s[1];
            }
            if ((hasLegacyNet || !activeNetCur.isEmpty()) && prev != null && interDtSec >= 0.2) {
                if (netRx >= prev.netRxBytes) rxBps = Math.round((netRx - prev.netRxBytes) / interDtSec);
                if (netTx >= prev.netTxBytes) txBps = Math.round((netTx - prev.netTxBytes) / interDtSec);
                hasNetRate = true;
                if (prev.rawNetIfaces != null && !prev.rawNetIfaces.isEmpty()) {
                    activeNetBase = prev.rawNetIfaces;
                    netDtSec = interDtSec;
                }
            }
        }
        List<NetIfaceStat> netIfaces = buildNetIfaceStats(activeNetCur, activeNetBase, netDtSec, linkSpeeds);

        // 64-bit Block Disk I/O Read/Write B/s
        long rawDiskRead = 0L, rawDiskWrite = 0L;
        long diskReadBps = 0L, diskWriteBps = 0L;
        boolean hasDiskIoRate = false;
        if (diskIo0 != null && diskIo1 != null) {
            rawDiskRead = diskIo1[0];
            rawDiskWrite = diskIo1[1];
            if (intraDtSec >= 0.05) {
                diskReadBps = Math.round(Math.max(0L, diskIo1[0] - diskIo0[0]) / intraDtSec);
                diskWriteBps = Math.round(Math.max(0L, diskIo1[1] - diskIo0[1]) / intraDtSec);
                hasDiskIoRate = true;
            }
        } else if (diskIo1 != null || diskIo0 != null) {
            long[] cur = diskIo1 != null ? diskIo1 : diskIo0;
            rawDiskRead = cur[0];
            rawDiskWrite = cur[1];
            if (prev != null && interDtSec >= 0.2
                    && (prev.rawDiskReadBytes > 0L || prev.rawDiskWriteBytes > 0L)) {
                diskReadBps = Math.round(Math.max(0L, rawDiskRead - prev.rawDiskReadBytes) / interDtSec);
                diskWriteBps = Math.round(Math.max(0L, rawDiskWrite - prev.rawDiskWriteBytes) / interDtSec);
                hasDiskIoRate = true;
            }
        }

        return new RichTelemetry(host, osName, kernel, arch, formatUptime(uptimeSec),
                cores, cpuPct, cpuPrecise, cpuUserPct, cpuSysPct, cpuIowaitPct, cpuBrand, perCorePct,
                load1, load5, load15,
                memUsed, memTotal, memBuffers, memCached, swapUsed, swapTotal,
                diskSummary, diskPct, diskReadBps, diskWriteBps, hasDiskIoRate, rawDiskRead, rawDiskWrite,
                netRx, netTx, rxBps, txBps, hasNetRate, netIfaces,
                tempCelsius, tempLabel,
                dockerVer, runConts, totConts, failedSvc, failedUnits,
                cpuFreqMhz, tasksRunning, tasksTotal, fdOpen, fdMax, rootInodePct,
                tcpEstab, tcpListen, tcpTimeWait, tcpOther, hasTcpStats, gpu, swapAreas,
                rawCpuTotal, rawCpuIdle, rawCpuUser, rawCpuSys, rawCpuIowait,
                activeCoreCur, activeNetCur, nowMs);
    }

    private static void parseCoreStatLine(String body, Map<String, long[]> out) {
        if (body == null || body.isEmpty()) return;
        String[] toks = body.split("[ \\t]+");
        if (toks.length < 5 || !toks[0].startsWith("cpu")) return;
        long[] parsed = parseProcStatLine(body);
        if (parsed != null) out.put(toks[0], parsed);
    }

    private static double[] computePerCorePcts(Map<String, long[]> cur, Map<String, long[]> base) {
        if (cur == null || cur.isEmpty() || base == null || base.isEmpty()) return new double[0];
        List<String> keys = new ArrayList<>(cur.keySet());
        Collections.sort(keys, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(coreIndex(a), coreIndex(b));
            }
        });
        double[] out = new double[keys.size()];
        boolean anyValid = false;
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            long[] c = cur.get(k);
            long[] b = base.get(k);
            if (c != null && b != null && c[0] > b[0]) {
                long dTot = c[0] - b[0];
                long dIdle = Math.max(0L, c[1] - b[1]);
                out[i] = clampPctDouble((dTot - dIdle) * 100.0 / dTot);
                anyValid = true;
            } else {
                out[i] = -1.0;
            }
        }
        return anyValid ? out : new double[0];
    }

    private static int coreIndex(String name) {
        if (name == null || name.length() <= 3) return 9999;
        try { return Integer.parseInt(name.substring(3)); } catch (Exception e) { return 9999; }
    }

    private static long[] accumulateDiskIo(String line, long[] acc) {
        String[] p = line.split("\\|");
        if (p.length < 4) return acc;
        long rSectors = parseLongSafe(p[2]);
        long wSectors = parseLongSafe(p[3]);
        long[] out = acc == null ? new long[2] : acc;
        out[0] += Math.max(0L, rSectors) * 512L;
        out[1] += Math.max(0L, wSectors) * 512L;
        return out;
    }

    private static List<NetIfaceStat> buildNetIfaceStats(Map<String, long[]> cur,
                                                         Map<String, long[]> base,
                                                         double dtSec,
                                                         Map<String, Integer> linkSpeeds) {
        if (cur == null || cur.isEmpty()) return Collections.emptyList();
        List<NetIfaceStat> out = new ArrayList<>(cur.size());
        for (Map.Entry<String, long[]> e : cur.entrySet()) {
            String name = e.getKey();
            long[] v = e.getValue();
            boolean phys = isRealIfacePrefix(name.toLowerCase(Locale.ROOT));
            long rxBps = 0L, txBps = 0L;
            if (dtSec >= 0.05 && base != null) {
                long[] b = base.get(name);
                if (b != null) {
                    rxBps = Math.round(Math.max(0L, v[0] - b[0]) / dtSec);
                    txBps = Math.round(Math.max(0L, v[1] - b[1]) / dtSec);
                }
            }
            int spd = linkSpeeds != null && linkSpeeds.containsKey(name) ? linkSpeeds.get(name) : 0;
            out.add(new NetIfaceStat(name, v[0], v[1], rxBps, txBps, phys, spd));
        }
        Collections.sort(out, (a, b) -> {
            if (a.physical != b.physical) return a.physical ? -1 : 1;
            int rateCmp = Long.compare(b.rxBps + b.txBps, a.rxBps + a.txBps);
            if (rateCmp != 0) return rateCmp;
            return a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    /** Returns {total, idle+iowait, user+nice, sys+irq+softirq+steal, iowait}, or null if invalid. */
    private static long[] parseProcStatLine(String line) {
        if (line == null || line.trim().isEmpty()) return null;
        String[] toks = line.trim().split("[ \\t]+");
        int start = 0;
        if (toks[0].startsWith("cpu")) start = 1;
        if (toks.length - start < 4) return null;
        long[] c = new long[8];
        for (int i = 0; i < 8 && (start + i) < toks.length; i++) {
            c[i] = parseLongSafe(toks[start + i]);
        }
        long user = c[0], nice = c[1], sys = c[2], idle = c[3];
        long iowait = c[4], irq = c[5], softirq = c[6], steal = c[7];
        long total = user + nice + sys + idle + iowait + irq + softirq + steal;
        if (total <= 0L) return null;
        long idleTotal = idle + iowait;
        long userTotal = user + nice;
        long sysTotal = sys + irq + softirq + steal;
        return new long[]{total, idleTotal, userTotal, sysTotal, iowait};
    }

    private static void parseNetIfLine(String line, Map<String, long[]> out) {
        String[] p = line.split("\\|");
        if (p.length < 4) return;
        String iface = p[1].trim();
        if (iface.isEmpty() || "lo".equals(iface)) return;
        long rx = parseLongSafe(p[2]);
        long tx = parseLongSafe(p[3]);
        out.put(iface, new long[]{Math.max(0L, rx), Math.max(0L, tx)});
    }

    private static long[] sumNetInterfaces(Map<String, long[]> map) {
        long rxReal = 0L, txReal = 0L;
        boolean anyReal = false;
        long rxAll = 0L, txAll = 0L;
        for (Map.Entry<String, long[]> e : map.entrySet()) {
            String name = e.getKey().toLowerCase(Locale.ROOT);
            long[] v = e.getValue();
            rxAll += v[0];
            txAll += v[1];
            if (isRealIfacePrefix(name)) {
                anyReal = true;
                rxReal += v[0];
                txReal += v[1];
            }
        }
        return anyReal ? new long[]{rxReal, txReal} : new long[]{rxAll, txAll};
    }

    private static boolean isRealIfacePrefix(String lowerName) {
        for (String pref : REAL_IFACE_PREFIXES) {
            if (lowerName.startsWith(pref)) return true;
        }
        return false;
    }

    static String formatUptime(long totalSeconds) {
        if (totalSeconds <= 0) return "-";
        long days = totalSeconds / 86400L;
        long hours = (totalSeconds % 86400L) / 3600L;
        long mins = (totalSeconds % 3600L) / 60L;
        if (days > 0) return days + "天 " + hours + "小时";
        if (hours > 0) return hours + "小时 " + mins + "分";
        return mins + "分钟";
    }

    static List<String> extractTags(String notes) {
        List<String> out = new ArrayList<>();
        if (notes == null || notes.trim().isEmpty()) return out;
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = TAG_PATTERN.matcher(notes);
        while (m.find()) {
            String t = m.group(1).trim();
            if (!t.isEmpty()) seen.add(t);
        }
        out.addAll(seen);
        return out;
    }

    private static int clampPct(int v) {
        return Math.max(0, Math.min(100, v));
    }

    private static double clampPctDouble(double v) {
        return Math.max(0.0, Math.min(100.0, v));
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0L; }
    }

    private static double parseDoubleSafe(String s) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return -1.0; }
    }
}
